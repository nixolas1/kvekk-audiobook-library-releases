import Foundation

/// Transient license material. Never Codable, persisted in jobs, or interpolated into logs.
enum ProtectedAudioPreparation: Sendable, Equatable, CustomStringConvertible, CustomDebugStringConvertible {
    case aax(activationBytes: Data)
    case aaxc(key: Data, iv: Data)
    var kind: String { switch self { case .aax: return "aax"; case .aaxc: return "aaxc" } }
    var description: String { "ProtectedAudioPreparation(\(kind), redacted)" }
    var debugDescription: String { description }
    func validate() throws {
        switch self {
        case .aax(let activation): guard activation.count == 4 else { throw ProtectedAudioError.invalidCredential }
        case .aaxc(let key, let iv): guard key.count == 16, iv.count == 16 else { throw ProtectedAudioError.invalidCredential }
        }
    }
}
struct ProtectedAudioChapter: Sendable, Equatable {
    let title: String
    let startSeconds: Double
    let durationSeconds: Double
}
enum ProtectedAudioError: LocalizedError {
    case invalidCredential, invalidInput, unsupported, failed, cancelled
    var errorDescription: String? {
        switch self {
        case .invalidCredential: return "The source did not provide a valid audio license. Refresh the account and retry."
        case .invalidInput: return "The protected download is incomplete or invalid. Retry to request fresh audio."
        case .unsupported: return "This protected audio format is not supported by the native preparation engine."
        case .failed: return "Protected audio preparation failed. Existing library audio has been kept."
        case .cancelled: return "Audio preparation was interrupted. Resume to continue."
        }
    }
}

struct PreparedProtectedAudio: Sendable {
    let url: URL
    let inputBytes: Int64
    let outputBytes: Int64
    let duration: Double
}
protocol ProtectedAudioPreparing: Sendable {
    func prepare(input: URL, preparation: ProtectedAudioPreparation, chapters: [ProtectedAudioChapter],
                 expectedBytes: Int64?, progress: @escaping @Sendable (Double) -> Void) async throws -> PreparedProtectedAudio
}
