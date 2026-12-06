import Foundation

struct StreamAcquisition: Codable, Equatable, Sendable {
    enum Kind: String, Codable, Sendable { case hls, dash }
    let kind: Kind
    let manifestURL: URL
}

struct StreamByteRange: Equatable, Sendable {
    let offset: Int64
    let length: Int64
    var validatedEnd: Int64? {
        guard length > 0, length <= 64 * 1024 * 1024, offset >= 0,
              offset <= Int64.max - (length - 1) else { return nil }
        return offset + (length - 1)
    }
}
struct StreamEncryption: Equatable, Sendable {
    let keyURL: URL
    let iv: Data
}
struct StreamSegment: Equatable, Sendable {
    let url: URL
    var range: StreamByteRange? = nil
    var encryption: StreamEncryption? = nil
    var wholeFile = false
}
struct StreamPart: Sendable {
    let segments: [StreamSegment]
}
struct StreamManifest: Sendable {
    var parts: [StreamPart]
    var childPlaylist: URL?
    var segments: [StreamSegment] { parts.flatMap(\.segments) }
    init(segments: [StreamSegment], childPlaylist: URL? = nil) {
        parts = segments.isEmpty ? [] : [StreamPart(segments: segments)]
        self.childPlaylist = childPlaylist
    }
    init(parts: [StreamPart]) { self.parts = parts; childPlaylist = nil }
    static let maximumSegments = 50_000
}

enum OfflineAudioBudget {
    static let reserve: Int64 = 128 * 1024 * 1024
    static let maximum: Int64 = 16 * 1024 * 1024 * 1024
    static func encodedBytes(duration: Double) -> Int64? {
        guard duration.isFinite, duration > 0, duration <= 7 * 86400 else { return nil }
        return Int64(ceil(duration * 24_000)) + 32 * 1024 * 1024
    }
    static func outputCapacity(available: Int64, libraryCopy: Bool) -> Int64? {
        guard available > reserve else { return nil }
        let capacity = min(maximum, (available - reserve) / (libraryCopy ? 2 : 1))
        return capacity > 44 ? capacity : nil
    }
}

enum StreamFailure: LocalizedError {
    case invalid(String)
    case preparation(Int32)
    var errorDescription: String? {
        switch self {
        case .invalid(let message): return message
        case .preparation: return "This recording could not be prepared safely. Free storage or choose another recording."
        }
    }
    static var unsupported: Self { .invalid("This stream uses an unsupported or protected format. Choose another recording.") }
}
