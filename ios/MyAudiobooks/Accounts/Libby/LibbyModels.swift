import Foundation
import CryptoKit

struct LibbyDeviceIdentity: Codable, Sendable, Equatable {
    let identity: String
    let chip: String
}
struct LibbyLoan: Identifiable, Sendable, Equatable {
    let titleID: String
    let cardID: String
    let title: String
    let author: String
    let coverURL: URL?
    let libraryKey: String?
    let websiteID: String?
    let dueAt: Date?
    let libraryName: String?
    var id: String { cardID + ":" + titleID }
}
struct LibbyAudioPart: Sendable, Equatable {
    let url: URL
    let expectedBytes: Int64?
    let durationSeconds: Double
}
struct LibbyAudioPlan: Sendable, Equatable {
    let parts: [LibbyAudioPart]
    let chapters: [ProtectedAudioChapter]
    /// Stable representation identity excludes signatures, cookies and passport queries.
    var revision: String {
        struct Part: Codable { let origin: String; let path: String; let bytes: Int64?; let duration: Double }
        struct Chapter: Codable { let title: String; let start: Double; let duration: Double }
        struct Representation: Codable { let parts: [Part]; let chapters: [Chapter] }
        let value = Representation(parts: parts.map { Part(origin: ($0.url.scheme ?? "") + "://" + ($0.url.host ?? ""), path: $0.url.path, bytes: $0.expectedBytes, duration: $0.durationSeconds) },
            chapters: chapters.map { Chapter(title: $0.title, start: $0.startSeconds, duration: $0.durationSeconds) })
        let encoder = JSONEncoder(); encoder.outputFormatting = .sortedKeys
        return SHA256.hash(data: (try? encoder.encode(value)) ?? Data()).map { String(format: "%02x", $0) }.joined()
    }
}
enum LibbyError: Error, LocalizedError {
    case invalidCode, notConnected, noCards, invalidResponse, unsafeURL, staleOperation, expiredLoan, denied, unavailable
    var errorDescription: String? {
        switch self {
        case .invalidCode: "Enter the eight-digit setup code from your signed-in Libby device."
        case .notConnected: "Connect Libby before loading your loans."
        case .noCards: "No library card was shared. Get a new setup code from your signed-in Libby device."
        case .invalidResponse: "Libby returned information this version could not read. Your library was kept."
        case .unsafeURL: "Libby returned an unexpected playback address. No audio was downloaded."
        case .staleOperation: "The Libby connection changed. Refresh your loans and try again."
        case .expiredLoan: "This loan has expired. Open Libby to renew or borrow it again."
        case .denied: "Libby did not authorize this request. Refresh your loans or reconnect Libby."
        case .unavailable: "Libby could not complete the request. Try again."
        }
    }
}
