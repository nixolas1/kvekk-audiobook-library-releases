import CryptoKit
import Foundation
import zlib

struct SoulseekEndpoint: Sendable, Equatable {
    let address: UInt32
    let port: UInt32

    var host: String {
        [24, 16, 8, 0].map { String((address >> $0) & 255) }.joined(separator: ".")
    }

    // Server messages contain numeric IPv4 addresses in little-endian order.
    // Deny local interfaces, our public address, and non-routable address space.
    func isPublic(excluding local: Set<UInt32>) -> Bool {
        guard (1...65_535).contains(port), !local.contains(address) else { return false }
        let a = address >> 24, b = (address >> 16) & 255, c = (address >> 8) & 255
        if a == 0 || a == 10 || a == 127 || a >= 224 { return false }
        if (a == 100 && (64...127).contains(b)) || (a == 169 && b == 254) ||
            (a == 172 && (16...31).contains(b)) || (a == 192 && b == 168) { return false }
        if a == 192 && ((b == 0 && (c == 0 || c == 2)) || (b == 88 && c == 99)) { return false }
        if a == 198 && (b == 18 || b == 19 || (b == 51 && c == 100)) { return false }
        return !(a == 203 && b == 0 && c == 113)
    }
}

struct SoulseekReader {
    private let data: Data
    private var offset = 0
    init(_ data: Data) { self.data = data }
    var remaining: Int { data.count - offset }

    mutating func integer<T: FixedWidthInteger>(_ type: T.Type) throws -> T {
        guard remaining >= MemoryLayout<T>.size else { throw SoulseekError.malformed }
        defer { offset += MemoryLayout<T>.size }
        return data.withUnsafeBytes { (raw: UnsafeRawBufferPointer) in
            T(littleEndian: raw.loadUnaligned(fromByteOffset: offset, as: T.self))
        }
    }
    mutating func byte() throws -> UInt8 { try integer(UInt8.self) }
    mutating func word() throws -> UInt32 { try integer(UInt32.self) }
    mutating func count(upTo limit: Int) throws -> Int {
        let size = Int(try word())
        guard size <= limit else { throw SoulseekError.malformed }
        return size
    }
    mutating func string(_ limit: Int = 4096) throws -> String {
        let length = try count(upTo: limit)
        guard remaining >= length,
              let value = String(data: data.dropFirst(offset).prefix(length), encoding: .utf8) else {
            throw SoulseekError.malformed
        }
        offset += length
        return value
    }
    mutating func user() throws -> String {
        let username = try string(30)
        guard SoulseekIdentity.validUser(username) else { throw SoulseekError.malformed }
        return username
    }
}

struct SoulseekWriter {
    var data = Data()
    mutating func word(_ value: UInt32) {
        withUnsafeBytes(of: value.littleEndian) { data.append(contentsOf: $0) }
    }
    mutating func string(_ value: String) {
        word(UInt32(value.utf8.count))
        data.append(contentsOf: value.utf8)
    }
}

enum SoulseekWire {
    static let host = "server.slsknet.org"
    static let port: UInt16 = 2242
    static let maxFrame = 512 * 1024
    static let maxControl = 16 * 1024
    static let maxSearchBytes = 1024 * 1024

    enum Server: Equatable, Sendable {
        case signedIn(UInt32)
        case address(String, SoulseekEndpoint)
        case connect(String, String, SoulseekEndpoint, UInt32)
        case unreachable(UInt32)
        case other
    }
    enum Handshake: Equatable, Sendable {
        case indirect(UInt32)
        case direct(String, String)
    }
    enum Peer: Equatable, Sendable {
        case queued(String, UInt32)
        case denied(String)
        case upload(String, UInt32, Int64)
        case other
    }

    static func frameLength(_ header: Data, max: Int = maxFrame) throws -> Int {
        var reader = SoulseekReader(header)
        let length = try reader.count(upTo: max)
        guard length > 0 else { throw SoulseekError.malformed }
        return length
    }
    static func frame(_ code: UInt32, handshake: Bool = false,
                      _ payload: (inout SoulseekWriter) -> Void = { _ in }) -> Data {
        var body = SoulseekWriter()
        if handshake { body.data.append(UInt8(code)) } else { body.word(code) }
        payload(&body)
        var result = SoulseekWriter()
        result.word(UInt32(body.data.count))
        result.data.append(body.data)
        return result.data
    }
    static func login(_ credentials: SoulseekCredentials) throws -> Data {
        try credentials.validate()
        // The server requires this legacy checksum as well as the plaintext password.
        let digest = Insecure.MD5.hash(data: Data((credentials.username + credentials.password).utf8))
        return frame(1) {
            $0.string(credentials.username)
            $0.string(credentials.password)
            $0.word(177)
            $0.string(digest.map { String(format: "%02x", $0) }.joined())
            $0.word(1)
        }
    }
    static func presence(port: UInt16) -> Data {
        var data = frame(2) { $0.word(UInt32(port)); $0.word(0); $0.word(0) }
        data.append(frame(28) { $0.word(2) })
        data.append(frame(35) { $0.word(0); $0.word(0) }) // No shared folders or files.
        data.append(frame(71) { $0.data.append(0) })
        data.append(frame(100) { $0.data.append(0) })
        return data
    }
    static func server(_ body: Data) throws -> Server {
        var reader = SoulseekReader(body)
        switch try reader.word() {
        case 1:
            let success = try reader.byte()
            if success == 0 {
                switch try reader.string().uppercased() {
                case "INVALIDPASS", "EMPTYPASSWORD": throw SoulseekError.invalidPassword
                case "INVALIDUSERNAME": throw SoulseekError.invalidUsername
                case "SVRFULL", "SVRPRIVATE", "INVALIDVERSION": throw SoulseekError.unavailable
                default: throw SoulseekError.rejected
                }
            }
            guard success == 1 else { throw SoulseekError.malformed }
            _ = try reader.string()
            return .signedIn(try reader.word())
        case 3:
            let user = try reader.user()
            return .address(user, try SoulseekEndpoint(address: reader.word(), port: reader.word()))
        case 18:
            let user = try reader.user(), kind = try reader.string(1)
            let endpoint = try SoulseekEndpoint(address: reader.word(), port: reader.word())
            return .connect(user, kind, endpoint, try reader.word())
        case 1001: return .unreachable(try reader.word())
        default: return .other
        }
    }
    static func direct(_ username: String) -> Data {
        frame(1, handshake: true) { $0.string(username); $0.string("P"); $0.word(0) }
    }
    static func pierce(_ token: UInt32) -> Data {
        frame(0, handshake: true) { $0.word(token) }
    }
    static func handshake(_ body: Data) throws -> Handshake {
        var reader = SoulseekReader(body)
        switch try reader.byte() {
        case 0: return .indirect(try reader.word())
        case 1:
            let user = try reader.user(), kind = try reader.string(1)
            _ = try reader.word()
            return .direct(user, kind)
        default: throw SoulseekError.malformed
        }
    }
    static func queue(_ path: String) -> Data {
        frame(43) { $0.string(path) } + frame(51) { $0.string(path) }
    }
    static func accept(_ token: UInt32) -> Data {
        frame(41) { $0.word(token); $0.data.append(1) }
    }
    static func offset(_ value: Int64) -> Data {
        withUnsafeBytes(of: value.littleEndian) { Data($0) }
    }
    static func peer(_ body: Data) throws -> Peer {
        guard body.count <= maxControl else { throw SoulseekError.malformed }
        var reader = SoulseekReader(body)
        switch try reader.word() {
        case 40:
            guard try reader.word() == 1 else { return .other } // Never serve downloads.
            let token = try reader.word(), path = try reader.string()
            return .upload(path, token, try reader.integer(Int64.self))
        case 44: return .queued(try reader.string(), try reader.word())
        case 46, 50: return .denied(try reader.string())
        default: return .other
        }
    }

    /// The search token lives *inside* the compressed message. Check its tiny
    /// prefix and the connection identity before allocating the full payload.
    static func search(_ compressed: Data, peer: String, tokens: Set<UInt32>) throws -> (UInt32, SoulseekResponse)? {
        guard !tokens.isEmpty, !compressed.isEmpty, compressed.count <= maxFrame else { return nil }
        return try compressed.withUnsafeBytes { (raw: UnsafeRawBufferPointer) in
            var stream = z_stream()
            guard inflateInit_(&stream, ZLIB_VERSION, Int32(MemoryLayout<z_stream>.size)) == Z_OK else {
                throw SoulseekError.malformed
            }
            defer { inflateEnd(&stream) }
            stream.next_in = UnsafeMutablePointer(mutating: raw.bindMemory(to: UInt8.self).baseAddress)
            stream.avail_in = uInt(raw.count)
            var bytes = Data()
            func read(_ count: Int) throws -> Bool {
                var chunk = [UInt8](repeating: 0, count: count)
                let status = chunk.withUnsafeMutableBufferPointer { buffer in
                    stream.next_out = buffer.baseAddress
                    stream.avail_out = uInt(buffer.count)
                    return inflate(&stream, Z_NO_FLUSH)
                }
                let written = count - Int(stream.avail_out)
                guard (status == Z_OK || status == Z_STREAM_END), written > 0,
                      bytes.count + written <= maxSearchBytes else { throw SoulseekError.malformed }
                bytes.append(contentsOf: chunk.prefix(written))
                return status == Z_STREAM_END
            }
            var finished = try read(38)
            var header = SoulseekReader(bytes)
            let user = try header.user(), token = try header.word()
            guard tokens.contains(token), user.lowercased() == peer.lowercased() else { return nil }
            while !finished { finished = try read(16 * 1024) }
            guard stream.avail_in == 0 else { throw SoulseekError.malformed }
            var reader = SoulseekReader(bytes)
            _ = try reader.user()
            _ = try reader.word()
            let count = try reader.count(upTo: 1000)
            var files: [SoulseekFile] = []
            for _ in 0..<count {
                let flag = try reader.byte(), path = try reader.string()
                let size = try reader.integer(Int64.self)
                _ = try reader.string() // Legacy extension field.
                let attributes = try reader.count(upTo: 64)
                var file = SoulseekFile(path: path, size: size)
                for _ in 0..<attributes {
                    let code = try reader.word(), value = Int(try reader.word())
                    if code == 0 && (1...65_535).contains(value) { file.bitrate = value }
                    if code == 1 && (1...31_536_000).contains(value) { file.seconds = value }
                }
                if flag != 0, file.valid { files.append(file) }
            }
            let hasSlot = try reader.byte() != 0, speed = try reader.word(), queue = try reader.word()
            // Optional locked-file entries following the public list are not offers.
            return (token, SoulseekResponse(username: user, files: files, hasSlot: hasSlot, speed: speed, queue: queue))
        }
    }
}

/// A control connection may authorize one raw file stream only. A transfer
/// token on its own is not a file identity and can be reused by another peer.
struct SoulseekTransferHandshake {
    enum Action: Equatable { case queued(UInt32), accept(UInt32), fail(SoulseekError), ignore }
    let peer: String
    let address: UInt32
    let file: SoulseekFile
    private(set) var token: UInt32?
    private(set) var delivered = false

    init(peer: String, address: UInt32, file: SoulseekFile) {
        self.peer = peer
        self.address = address
        self.file = file
    }

    func matches(peer: String, address: UInt32) -> Bool {
        self.address == address && self.peer.lowercased() == peer.lowercased()
    }
    mutating func receive(_ message: SoulseekWire.Peer, peer: String, address: UInt32) -> Action {
        guard token == nil, matches(peer: peer, address: address) else { return .ignore }
        let expected = file.normalized
        switch message {
        case .queued(let path, let place) where path.replacingOccurrences(of: "\\", with: "/") == expected:
            return .queued(place)
        case .denied(let path) where path.replacingOccurrences(of: "\\", with: "/") == expected:
            return .fail(.denied)
        case .upload(let path, let id, let size) where path.replacingOccurrences(of: "\\", with: "/") == expected:
            guard size == file.size else { return .fail(.changed) }
            token = id
            return .accept(id)
        default: return .ignore
        }
    }
    mutating func takeStream(token: UInt32, peer: String, address: UInt32) -> Bool {
        guard !delivered, matches(peer: peer, address: address), self.token == token else { return false }
        delivered = true
        return true
    }
}

struct SoulseekSearchBudget {
    private(set) var responses: [SoulseekResponse] = []
    private var files = 0
    private var pathBytes = 0
    private var counts: [String: Int] = [:]

    @discardableResult mutating func admit(_ response: SoulseekResponse) -> Bool {
        let key = response.username.lowercased()
        guard SoulseekIdentity.validUser(response.username), responses.count < 64,
              (counts[key] ?? 0) < 2, (1...1000).contains(response.files.count),
              files + response.files.count <= 4000, response.files.allSatisfy(\.valid) else { return false }
        let size = response.files.reduce(0) { $0 + $1.path.utf16.count * 2 }
        guard pathBytes + size <= 2 * 1024 * 1024 else { return false }
        files += response.files.count
        pathBytes += size
        counts[key, default: 0] += 1
        responses.append(response)
        return true
    }
}
