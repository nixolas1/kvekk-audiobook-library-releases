import Foundation
import Network

struct SoulseekRequest: Sendable {
    let credentials: SoulseekCredentials
    let peer: String
    let file: SoulseekFile
    let offset: Int64
    let unmetered: Bool
}

protocol SoulseekClient: Sendable {
    func verify(_ credentials: SoulseekCredentials) async throws
    func search(_ credentials: SoulseekCredentials, query: String, unmetered: Bool) async throws -> [SoulseekResponse]
    func download(_ request: SoulseekRequest, queued: @escaping @Sendable (UInt32) async -> Void,
                  consume: @escaping @Sendable (Data) async throws -> Void) async throws
    func disconnect() async
}

/// One authenticated TCP session for the enabled account. Searches and file
/// control messages share the session, but file bytes never enter the catalog.
actor SoulseekNetworkClient: SoulseekClient {
    private final class Transfer {
        let user: String
        let queued: @Sendable (UInt32) async -> Void
        let address = SoulseekSignal<SoulseekEndpoint>()
        let control = SoulseekSignal<SoulseekSocket>()
        let stream = SoulseekSignal<SoulseekSocket>()
        var indirectToken: UInt32?
        var handshake: SoulseekTransferHandshake?

        init(_ request: SoulseekRequest, queued: @escaping @Sendable (UInt32) async -> Void) {
            user = request.peer
            self.queued = queued
        }
        func matches(_ name: String) -> Bool { user.lowercased() == name.lowercased() }
        func fail(_ error: SoulseekError) {
            address.fail(error)
            control.fail(error)
            stream.fail(error)
        }
    }

    private struct Peer {
        let socket: SoulseekSocket
        let address: UInt32
        var download: Bool
    }
    private var server: SoulseekSocket?
    private var listener: NWListener?
    private var opening: Task<Void, Error>?
    private var reading: Task<Void, Never>?
    private var accepting: Task<Void, Never>?
    private var ping: Task<Void, Never>?
    private var idle: Task<Void, Never>?
    private var account: String?
    private var unmetered = false
    private var excluded: Set<UInt32> = []
    private var peers: [UUID: Peer] = [:]
    private var transfer: Transfer?
    private var searches: [UInt32: SoulseekSearchBudget] = [:]
    private var rateWindow = ContinuousClock.now
    private var rateCount = 0

    func verify(_ credentials: SoulseekCredentials) async throws {
        try credentials.validate()
        let socket = try SoulseekSocket.server(unmetered: false)
        defer { socket.close() }
        _ = try await socket.authenticate(credentials)
    }

    func search(_ credentials: SoulseekCredentials, query: String, unmetered: Bool) async throws -> [SoulseekResponse] {
        let term = SoulseekQuery.clean(query)
        guard !term.isEmpty else { return [] }
        guard searches.count < 4 else { throw SoulseekError.busy }
        resetIdleSession(for: credentials, unmetered: unmetered)
        var token: UInt32
        repeat { token = UInt32.random(in: 1...Int32.max.magnitude) } while searches[token] != nil
        searches[token] = SoulseekSearchBudget()
        defer {
            searches[token] = nil
            releaseInactive()
        }
        let socket = try await connect(credentials, unmetered: unmetered)
        try await socket.send(SoulseekWire.frame(26) { $0.word(token); $0.string(term) })
        try await Task.sleep(for: .milliseconds(4500))
        guard server === socket, let budget = searches[token] else { throw SoulseekError.disconnected }
        return budget.responses
    }

    func download(_ request: SoulseekRequest, queued: @escaping @Sendable (UInt32) async -> Void,
                  consume: @escaping @Sendable (Data) async throws -> Void) async throws {
        guard transfer == nil else { throw SoulseekError.busy }
        guard SoulseekIdentity.validUser(request.peer), request.file.valid,
              (0..<request.file.size).contains(request.offset) else { throw SoulseekError.unsafeFile }
        resetIdleSession(for: request.credentials, unmetered: request.unmetered)
        let current = Transfer(request, queued: queued)
        transfer = current
        defer {
            if transfer === current { transfer = nil }
            releaseInactive()
        }
        let socket = try await connect(request.credentials, unmetered: request.unmetered)
        let control = try await contact(current, server: socket, username: request.credentials.username)
        guard transfer === current, let peer = peers[control.id] else { throw SoulseekError.disconnected }
        current.handshake = SoulseekTransferHandshake(peer: request.peer, address: peer.address, file: request.file)
        try await control.send(SoulseekWire.queue(request.file.path))
        let stream = try await current.stream.wait(seconds: 90)
        defer { remove(stream) }
        try await stream.send(SoulseekWire.offset(request.offset))
        var remaining = request.file.size - request.offset
        while remaining > 0 {
            try Task.checkCancellation()
            guard transfer === current else { throw SoulseekError.disconnected }
            let bytes = try await stream.receive(Int(min(remaining, 64 * 1024)), exact: false, seconds: 30)
            try await consume(bytes)
            remaining -= Int64(bytes.count)
        }
    }

    func disconnect() {
        opening?.cancel()
        reading?.cancel()
        accepting?.cancel()
        ping?.cancel()
        idle?.cancel()
        server?.close()
        listener?.cancel()
        for peer in peers.values { peer.socket.close() }
        transfer?.fail(.disconnected)
        transfer = nil
        peers.removeAll()
        searches.removeAll()
        server = nil
        listener = nil
        opening = nil
        account = nil
    }

    private func resetIdleSession(for credentials: SoulseekCredentials, unmetered: Bool) {
        guard server != nil, searches.isEmpty, transfer == nil else { return }
        if account != credentials.accountID || self.unmetered != unmetered { disconnect() }
    }

    private func connect(_ credentials: SoulseekCredentials, unmetered: Bool) async throws -> SoulseekSocket {
        try credentials.validate()
        try Task.checkCancellation()
        idle?.cancel()
        if let server {
            guard credentials.accountID == account, self.unmetered == unmetered else { throw SoulseekError.busy }
            if let opening { try await opening.value }
            try Task.checkCancellation()
            guard self.server === server else { throw SoulseekError.disconnected }
            return server
        }
        let socket = try SoulseekSocket.server(unmetered: unmetered)
        server = socket
        account = credentials.accountID
        self.unmetered = unmetered
        let task = Task { try await self.open(socket, credentials: credentials) }
        opening = task
        do {
            try await task.value
            guard server === socket else { throw SoulseekError.disconnected }
            opening = nil
        } catch {
            if server === socket { disconnect() }
            throw error
        }
        try Task.checkCancellation()
        return socket
    }

    private func open(_ socket: SoulseekSocket, credentials: SoulseekCredentials) async throws {
        let own = try await socket.authenticate(credentials)
        try Task.checkCancellation()
        guard server === socket else { throw SoulseekError.disconnected }
        excluded = try SoulseekSocket.localAddresses()
        excluded.insert(own)
        let listener = try NWListener(using: SoulseekSocket.parameters(unmetered: unmetered))
        self.listener = listener
        let ready = SoulseekSignal<UInt16>()
        let (incoming, sender) = AsyncStream<NWConnection>.makeStream(bufferingPolicy: .bufferingOldest(8))
        listener.newConnectionHandler = { connection in
            if case .enqueued = sender.yield(connection) { return }
            connection.cancel()
        }
        listener.stateUpdateHandler = { [weak listener] state in
            switch state {
            case .ready:
                if let port = listener?.port { ready.resolve(port.rawValue) }
                else { ready.fail(.unavailable) }
            case .failed, .cancelled:
                sender.finish()
                ready.fail(.unavailable)
            default: break
            }
        }
        listener.start(queue: SoulseekSocket.queue)
        let port = try await ready.wait(seconds: 8)
        try await socket.send(SoulseekWire.presence(port: port))
        guard server === socket else { throw SoulseekError.disconnected }
        accepting = Task { [weak self] in
            for await connection in incoming {
                guard let self else { connection.cancel(); break }
                await self.accept(connection, server: socket)
            }
        }
        reading = Task { [weak self] in
            do {
                while !Task.isCancelled {
                    let data = try await socket.frame(maximum: 64 * 1024, idle: 3600)
                    guard let self else { break }
                    await self.handle(try SoulseekWire.server(data), server: socket)
                }
            } catch { await self?.closed(socket) }
        }
        ping = Task { [weak self] in
            do {
                while !Task.isCancelled {
                    try await Task.sleep(for: .seconds(60))
                    try await socket.send(SoulseekWire.frame(32))
                }
            } catch { await self?.closed(socket) }
        }
    }
    private func closed(_ socket: SoulseekSocket) {
        if server === socket { disconnect() }
    }

    private func releaseInactive() {
        let stale = peers.values.filter { $0.download ? transfer == nil : searches.isEmpty }
        for peer in stale { remove(peer.socket) }
        guard transfer == nil, searches.isEmpty, let server else { return }
        // Briefly reuse the authenticated session across tracks and search variants.
        // No unsolicited peer connection is admitted in the meantime.
        idle?.cancel()
        idle = Task { [weak self] in
            do { try await Task.sleep(for: .seconds(10)) } catch { return }
            await self?.expire(server)
        }
    }
    private func expire(_ socket: SoulseekSocket) {
        if server === socket, searches.isEmpty, transfer == nil { disconnect() }
    }

    private func admit(_ endpoint: SoulseekEndpoint, download: Bool, requested: Bool = false) -> Bool {
        guard endpoint.isPublic(excluding: excluded), peers.count < 8,
              peers.values.filter({ $0.address == endpoint.address }).count < 2 else { return false }
        if !download && peers.values.filter({ !$0.download }).count >= 6 { return false }
        if requested { return true }
        if rateWindow.duration(to: .now) >= .seconds(60) {
            rateWindow = .now
            rateCount = 0
        }
        guard rateCount < 64 else { return false }
        rateCount += 1
        return true
    }

    private func remove(_ socket: SoulseekSocket) {
        peers[socket.id] = nil
        socket.close()
    }
    private func accept(_ connection: NWConnection, server: SoulseekSocket) {
        guard self.server === server, let endpoint = SoulseekSocket.remote(connection) else { connection.cancel(); return }
        let download = transfer?.indirectToken != nil || transfer?.handshake?.address == endpoint.address
        guard !searches.isEmpty || download, admit(endpoint, download: download) else { connection.cancel(); return }
        let socket = SoulseekSocket(connection)
        peers[socket.id] = Peer(socket: socket, address: endpoint.address, download: download)
        Task { await self.runPeer(socket, handshake: nil, pierce: nil) }
    }
    private func handle(_ message: SoulseekWire.Server, server: SoulseekSocket) {
        guard self.server === server else { return }
        switch message {
        case .address(let name, let endpoint):
            if let transfer, transfer.matches(name) { transfer.address.resolve(endpoint) }
        case .unreachable(let token):
            if transfer?.indirectToken == token { transfer?.control.fail(.disconnected) }
        case .connect(let name, let kind, let endpoint, let token):
            let download = transfer?.matches(name) == true
            let requestedFile = transfer?.handshake.map {
                $0.matches(peer: name, address: endpoint.address) && $0.token != nil && !$0.delivered
            } ?? false
            guard (kind == "P" && (download || !searches.isEmpty)) || (kind == "F" && requestedFile),
                  admit(endpoint, download: download),
                  let socket = try? SoulseekSocket.peer(endpoint, excluding: excluded, unmetered: unmetered) else { return }
            peers[socket.id] = Peer(socket: socket, address: endpoint.address, download: download)
            Task { await self.runPeer(socket, handshake: .direct(name, kind), pierce: token) }
        default: break
        }
    }

    private func contact(_ current: Transfer, server: SoulseekSocket, username: String) async throws -> SoulseekSocket {
        try await server.send(SoulseekWire.frame(3) { $0.string(current.user) })
        let endpoint = try? await current.address.wait(seconds: 8)
        try Task.checkCancellation()
        guard transfer === current else { throw SoulseekError.disconnected }
        if let endpoint, admit(endpoint, download: true, requested: true) {
            let socket = try SoulseekSocket.peer(endpoint, excluding: excluded, unmetered: unmetered)
            peers[socket.id] = Peer(socket: socket, address: endpoint.address, download: true)
            do {
                try await socket.send(SoulseekWire.direct(username), seconds: 4)
                Task { await self.runPeer(socket, handshake: .direct(current.user, "P"), pierce: nil) }
                return socket
            } catch {
                remove(socket)
                try Task.checkCancellation()
            }
        }
        guard transfer === current else { throw SoulseekError.disconnected }
        let token = UInt32.random(in: 1...Int32.max.magnitude)
        current.indirectToken = token
        try await server.send(SoulseekWire.frame(18) { $0.word(token); $0.string(current.user); $0.string("P") })
        return try await current.control.wait(seconds: 12)
    }

    private func runPeer(_ socket: SoulseekSocket, handshake: SoulseekWire.Handshake?, pierce: UInt32?) async {
        var handedOff = false
        defer { if !handedOff { remove(socket) } }
        do {
            if let pierce { try await socket.send(SoulseekWire.pierce(pierce)) }
            let identity: SoulseekWire.Handshake
            if let handshake { identity = handshake }
            else { identity = try SoulseekWire.handshake(await socket.frame(maximum: 4096, idle: 12)) }
            guard let peer = peers[socket.id] else { return }
            let user: String, kind: String
            switch identity {
            case .indirect(let token):
                guard let transfer, transfer.indirectToken == token else { return }
                user = transfer.user
                kind = "P"
                transfer.indirectToken = nil
                transfer.control.resolve(socket)
            case .direct(let name, let type):
                user = name
                kind = type
            }
            let requested = transfer?.matches(user) == true
            if !requested && peers.values.filter({ !$0.download && $0.socket !== socket }).count >= 6 { return }
            peers[socket.id]?.download = requested
            if kind == "F" {
                guard let current = transfer, requested, current.handshake?.address == peer.address,
                      current.handshake?.token != nil, current.handshake?.delivered == false else { return }
                var reader = SoulseekReader(try await socket.receive(4))
                let token = try reader.word()
                guard transfer === current, current.handshake?.takeStream(token: token, peer: user, address: peer.address) == true else { return }
                current.stream.resolve(socket)
                handedOff = true
                return
            }
            guard kind == "P" else { return }
            for _ in 0..<128 {
                guard !searches.isEmpty || transfer?.matches(user) == true else { return }
                let frame = try await socket.frame(maximum: SoulseekWire.maxFrame, idle: requested ? 90 : 12, peer: true)
                guard peers[socket.id] != nil else { return }
                var reader = SoulseekReader(frame)
                if try reader.word() == 9 {
                    if let (token, response) = try SoulseekWire.search(Data(frame.dropFirst(4)), peer: user, tokens: Set(searches.keys)) {
                        searches[token]?.admit(response)
                    }
                    if !requested { return }
                    continue
                }
                guard let current = transfer, current.matches(user),
                      let action = try current.handshake?.receive(SoulseekWire.peer(frame), peer: user, address: peer.address) else { continue }
                switch action {
                case .queued(let place): await current.queued(place)
                case .fail(let error): current.stream.fail(error); return
                case .accept(let token):
                    do { try await socket.send(SoulseekWire.accept(token)) }
                    catch { current.stream.fail(.disconnected); return }
                case .ignore: break
                }
            }
        } catch {
            // Malformed or disconnected peers are local to this socket. Other
            // peers may still complete a search or a server-assisted transfer.
        }
    }
}
