import Foundation
import CryptoKit

/// Diagnostic interpolation, reflection and dump must not expose credentials
/// held by these values or by their children.
protocol LibbyPrivateValue: CustomStringConvertible, CustomDebugStringConvertible, CustomReflectable {}
extension LibbyPrivateValue {
    var description: String { "\(Self.self)(redacted)" }
    var debugDescription: String { description }
    var customMirror: Mirror { Mirror(self, unlabeledChildren: [Any](), displayStyle: .struct) }
}

struct LibbyDeviceIdentity: Codable, Sendable, Equatable, LibbyPrivateValue {
    let identity: String
    let chip: String

    var valid: Bool {
        !identity.isEmpty && identity.utf8.count <= 16_384 &&
        identity.utf8.allSatisfy { (33...126).contains($0) } &&
        LibbyProtocol.validCardID(chip)
    }

    /// Survives token rotation. Neither the bearer nor the chip belongs in a download job.
    var fingerprint: String {
        SHA256.hash(data: Data(("libby.device:" + chip).utf8)).map { String(format: "%02x", $0) }.joined()
    }
}

struct LibbyPairingCode: Sendable, Equatable, LibbyPrivateValue {
    let code: String
    let expiresAt: Date
}

struct LibbyCard: Identifiable, Sendable, Equatable, Codable {
    let cardID: String
    let accountID: String
    let name: String?
    let libraryName: String?
    let libraryKey: String?
    let libraryKeys: Set<String>
    let websiteID: String?
    let isExpired: Bool
    let isSuspended: Bool
    let canPlaceHolds: Bool
    let counts: [String: Int]
    let limits: [String: Int]
    let preferredPeriod: LibbyPeriod?
    var id: String { cardID }
    var label: String { name ?? "Card …\(cardID.suffix(4))" }
    var libraryLabel: String { libraryName ?? libraryKey ?? "Library card" }

    func atLimit(_ kind: String) -> Bool {
        guard let count = counts[kind], let limit = limits[kind] else { return false }
        return count >= limit
    }
}

struct LibbyPeriod: Codable, Equatable, Sendable {
    let amount: Int
    let units: String
}

struct LibbyHold: Identifiable, Sendable, Equatable {
    let titleID: String
    let title: String
    let card: LibbyCard
    let position: Int?
    var id: String { card.id + ":" + titleID }
}

struct LibbySnapshot: Sendable, Equatable {
    var cards: [LibbyCard]
    var loans: [LibbyLoan]
    var holds: [LibbyHold]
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
    var reserveID: String? = nil
    var accountID: String? = nil
    var cardName: String? = nil
    var libraryKeys: Set<String> = []
    var id: String { cardID + ":" + titleID }
    var titleURL: URL? {
        guard let libraryKey else { return nil }
        return LibbyTitleReference(libraryKey: libraryKey, titleID: titleID)?.url
    }
    func matches(_ reference: LibbyTitleReference) -> Bool {
        guard titleID == reference.titleID, let libraryKey else { return false }
        return libraryKey == reference.libraryKey ||
            (libraryKeys.contains(libraryKey) && libraryKeys.contains(reference.libraryKey))
    }
}
struct LibbyAudioPart: Sendable, Equatable, LibbyPrivateValue {
    let url: URL
    let expectedBytes: Int64?
    let durationSeconds: Double
}
struct LibbyAudioPlan: Sendable, Equatable, LibbyPrivateValue {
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
    case pairingDenied, connectionUnreadable, offerChanged, titleUnverified, busy, noMatchingCards
    case unconfirmed(Bool), rejected(Bool, Int), syncFailed
    var errorDescription: String? {
        switch self {
        case .invalidCode: "Libby could not verify this setup code. Request a new code."
        case .notConnected: "Connect Libby before loading your loans."
        case .noCards: "No card was shared. Enter a new code in Libby on a device with a library card."
        case .invalidResponse: "Libby returned information this version could not read. Your library was kept."
        case .unsafeURL: "Libby returned an unexpected playback address. No audio was downloaded."
        case .staleOperation: "The Libby connection changed. Refresh your loans and try again."
        case .expiredLoan: "This loan has expired. Open Libby to renew or borrow it again."
        case .denied: "Libby did not authorize this request. Refresh your loans or reconnect Libby."
        case .unavailable: "Libby could not complete the request. Try again."
        case .pairingDenied: "Libby did not approve this code. Request a new code and try again."
        case .connectionUnreadable: "Kvekk couldn’t open the saved Libby connection. Unlock your iPhone and try again. Your books and audio are safe."
        case .offerChanged: "This offer changed. Check the card and availability again."
        case .titleUnverified: "Libby couldn’t verify this audiobook. Open the title in Libby to continue."
        case .busy: "Wait for the current Libby request to finish."
        case .noMatchingCards: "Connect a card for this library to borrow or place a hold."
        case .syncFailed: "Couldn’t refresh your Libby cards. Refresh loans before trying again."
        case .unconfirmed(let borrow):
            "Libby hasn’t confirmed the \(borrow ? "loan" : "hold"). Check Libby or refresh before trying again."
        case .rejected(let borrow, let status):
            "Libby declined the \(borrow ? "loan" : "hold") (\(status)). Open the title in Libby for details."
        }
    }
}
