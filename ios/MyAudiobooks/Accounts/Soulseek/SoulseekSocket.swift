import Darwin
import Foundation
import Network

/// One-shot events bridge independently arriving server, peer and file sockets.
/// Cancellation of an awaiting task also stops its timeout.
struct SoulseekSignal<Value: Sendable>: Sendable {
    private let events = AsyncThrowingStream<Value, Error>.makeStream(bufferingPolicy: .bufferingOldest(1))

    func resolve(_ value: Value) {
        events.continuation.yield(value)
        events.continuation.finish()
    }
    func fail(_ reason: SoulseekError) { events.continuation.finish(throwing: reason) }
    func wait(seconds: Int) async throws -> Value {
        try await withThrowingTaskGroup(of: Value.self) { group in
            defer { group.cancelAll() }
            group.addTask {
                for try await next in events.stream { return next }
                try Task.checkCancellation()
                throw SoulseekError.disconnected
            }
            group.addTask {
                try await Task.sleep(for: .seconds(seconds))
                throw SoulseekError.timedOut
            }
            guard let value = try await group.next() else { throw SoulseekError.disconnected }
            return value
        }
    }
}

final class SoulseekSocket: Sendable {
    static let queue = DispatchQueue(label: "app.mybooks.soulseek.io", qos: .utility)
    let id = UUID()
    private let connection: NWConnection

    static func parameters(unmetered: Bool) -> NWParameters {
        let parameters = NWParameters.tcp
        parameters.prohibitExpensivePaths = unmetered
        return parameters
    }
    static func server(unmetered: Bool) throws -> SoulseekSocket {
        guard let port = NWEndpoint.Port(rawValue: SoulseekWire.port) else { throw SoulseekError.unavailable }
        let server = NWConnection(host: .name(SoulseekWire.host, nil), port: port, using: parameters(unmetered: unmetered))
        return SoulseekSocket(server)
    }
    static func peer(_ endpoint: SoulseekEndpoint, excluding local: Set<UInt32>, unmetered: Bool) throws -> SoulseekSocket {
        guard endpoint.isPublic(excluding: local), let address = IPv4Address(endpoint.host),
              let port = NWEndpoint.Port(rawValue: UInt16(endpoint.port)) else { throw SoulseekError.malformed }
        return SoulseekSocket(NWConnection(host: .ipv4(address), port: port, using: parameters(unmetered: unmetered)))
    }
    static func remote(_ connection: NWConnection) -> SoulseekEndpoint? {
        guard case .hostPort(let host, let port) = connection.endpoint else { return nil }
        let ipv4: IPv4Address?
        switch host {
        case .ipv4(let address): ipv4 = address
        case .ipv6(let address): ipv4 = address.isIPv4Mapped ? address.asIPv4 : nil
        default: ipv4 = nil
        }
        guard let bytes = ipv4?.rawValue, bytes.count == 4 else { return nil }
        let address = bytes.reduce(UInt32(0)) { ($0 << 8) | UInt32($1) }
        return SoulseekEndpoint(address: address, port: UInt32(port.rawValue))
    }
    static func localAddresses() throws -> Set<UInt32> {
        var head: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&head) == 0, let head else { throw SoulseekError.unavailable }
        defer { freeifaddrs(head) }
        var result: Set<UInt32> = []
        var cursor: UnsafeMutablePointer<ifaddrs>? = head
        while let item = cursor {
            cursor = item.pointee.ifa_next
            guard let addr = item.pointee.ifa_addr, Int32(addr.pointee.sa_family) == AF_INET else { continue }
            let address = addr.withMemoryRebound(to: sockaddr_in.self, capacity: 1) {
                UInt32(bigEndian: $0.pointee.sin_addr.s_addr)
            }
            result.insert(address)
        }
        return result
    }

    init(_ connection: NWConnection) {
        self.connection = connection
        connection.start(queue: Self.queue)
    }
    func close() { connection.forceCancel() }
    deinit { close() }

    private func perform<Value: Sendable>(
        seconds: Int, _ start: @escaping @Sendable (CheckedContinuation<Value, Error>) -> Void
    ) async throws -> Value {
        try Task.checkCancellation()
        let deadline = ContinuousClock.now.advanced(by: .seconds(seconds))
        let timer = Task { [connection] in
            try await Task.sleep(until: deadline, clock: .continuous)
            connection.forceCancel()
        }
        defer { timer.cancel() }
        do {
            return try await withTaskCancellationHandler {
                try await withCheckedThrowingContinuation { start($0) }
            } onCancel: { self.close() }
        } catch {
            try Task.checkCancellation()
            if ContinuousClock.now >= deadline { throw SoulseekError.timedOut }
            throw error
        }
    }
    func send(_ bytes: Data, seconds: Int = 12) async throws {
        try await perform(seconds: seconds) { [connection] (continuation: CheckedContinuation<Void, Error>) in
            connection.send(content: bytes, completion: .contentProcessed { error in
                if error != nil { continuation.resume(throwing: SoulseekError.disconnected) }
                else { continuation.resume() }
            })
        }
    }
    func receive(_ count: Int, exact: Bool = true, seconds: Int = 15) async throws -> Data {
        guard (1...SoulseekWire.maxFrame).contains(count) else { throw SoulseekError.malformed }
        return try await perform(seconds: seconds) { [connection] continuation in
            connection.receive(minimumIncompleteLength: exact ? count : min(16_384, count), maximumLength: count) { data, _, _, error in
                guard error == nil, let data, !data.isEmpty, !exact || data.count == count else {
                    continuation.resume(throwing: SoulseekError.disconnected)
                    return
                }
                continuation.resume(returning: data)
            }
        }
    }
    func frame(maximum: Int, idle: Int = 15, peer: Bool = false) async throws -> Data {
        let header = try await receive(4, seconds: idle)
        let length = try SoulseekWire.frameLength(header, max: maximum)
        if peer && length > SoulseekWire.maxControl {
            let prefix = try await receive(4)
            var reader = SoulseekReader(prefix)
            guard try reader.word() == 9 else { throw SoulseekError.malformed }
            return prefix + (try await receive(length - 4))
        }
        return try await receive(length)
    }

    func authenticate(_ credentials: SoulseekCredentials) async throws -> UInt32 {
        try await send(SoulseekWire.login(credentials))
        for _ in 0..<16 {
            let body = try await frame(maximum: 64 * 1024, idle: 12)
            if case .signedIn(let address) = try SoulseekWire.server(body) { return address }
        }
        throw SoulseekError.unavailable
    }
}
