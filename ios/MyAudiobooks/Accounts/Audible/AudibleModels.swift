import Foundation

struct AudibleMarket: Identifiable, Codable, Equatable, Sendable {
    let id: String
    let label: String
    let domain: String
    let marketplaceID: String
    var loginHost: String { "www.amazon.\(domain)" }
    var apiHost: String { "api.audible.\(domain)" }
    var registrationHost: String { "api.amazon.\(domain)" }
    static let all = [
        AudibleMarket(id: "us", label: "United States", domain: "com", marketplaceID: "AF2M0KC94RCEA"),
        AudibleMarket(id: "uk", label: "United Kingdom", domain: "co.uk", marketplaceID: "A2I9A3Q2GNFNGQ"),
        AudibleMarket(id: "de", label: "Germany", domain: "de", marketplaceID: "AN7V1F1VY261K"),
        AudibleMarket(id: "ca", label: "Canada", domain: "ca", marketplaceID: "A2CQZ5RBY40XE"),
        AudibleMarket(id: "br", label: "Brazil", domain: "com.br", marketplaceID: "A10J1VAYUDTYRN"),
        AudibleMarket(id: "fr", label: "France", domain: "fr", marketplaceID: "A2728XDNODOQ8T"),
        AudibleMarket(id: "it", label: "Italy", domain: "it", marketplaceID: "A2N7FU2W2BU2ZC"),
        AudibleMarket(id: "es", label: "Spain", domain: "es", marketplaceID: "ALMIKO4SZCSAR"),
        AudibleMarket(id: "au", label: "Australia", domain: "com.au", marketplaceID: "AN7EY7DTAW63G"),
        AudibleMarket(id: "in", label: "India", domain: "in", marketplaceID: "AJO3FBRUE6J4S"),
        AudibleMarket(id: "jp", label: "Japan", domain: "co.jp", marketplaceID: "A1QAP3MOU4173J")
    ]
}

/// Credentials are Keychain-only. Explicit redaction also protects accidental debugger/log descriptions.
struct AudibleCredentials: Codable, Sendable, CustomStringConvertible, CustomDebugStringConvertible {
    let marketID: String
    let adpToken: String
    let privateKeyPEM: String
    var accessToken: String
    let refreshToken: String
    var expiresAt: Date
    let deviceSerial: String
    let deviceType: String
    let customerID: String
    var description: String { "AudibleCredentials(<redacted>)" }
    var debugDescription: String { description }
}

struct AudibleChapter: Equatable, Sendable {
    let title: String
    let startSeconds: Double
    let durationSeconds: Double
}
struct AudibleLibraryItem: Identifiable, Equatable, Sendable {
    let id: String // ASIN, scoped to service's selected marketplace.
    let title: String
    let author: String
    let narrator: String?
    let summary: String
    let coverURL: URL?
    let durationSeconds: Double?
    let isPlayable: Bool?
    let isFinished: Bool?
    var series: String? = nil
    var releaseDate: String? = nil
}
struct AudibleLibrarySnapshot: Sendable {
    let market: AudibleMarket
    let items: [AudibleLibraryItem]
}

/// Never persisted in a download task, backup, command string, or log.
enum AudibleProtection: Sendable, CustomStringConvertible, CustomDebugStringConvertible {
    case none
    case aax(activationBytes: Data)
    case aaxc(key: Data, iv: Data)
    var description: String { switch self { case .none: return "Unprotected"; case .aax: return "AAX(<redacted>)"; case .aaxc: return "AAXC(<redacted>)" } }
    var debugDescription: String { description }
}
struct AudibleDownloadLicense: Sendable, CustomStringConvertible, CustomDebugStringConvertible {
    let asin: String
    let downloadURL: URL
    let contentFormat: String
    let fileExtension: String
    let chapters: [AudibleChapter]
    let protection: AudibleProtection
    var description: String { "AudibleDownloadLicense(<redacted>)" }
    var debugDescription: String { description }
}
enum AudibleLicenseOutcome: Sendable {
    case ready(AudibleDownloadLicense)
    case denied(AudibleLicenseDenial)
    case unsupported(String)
}
enum AudibleLicenseDenial: String, Sendable { case denied, throttled }

enum AudibleError: LocalizedError, Equatable {
    case unsupportedMarket, noAccount, invalidCallback, noPendingLogin, loginExpired, malformedResponse
    case invalidKey, unsupportedSigningKey, invalidVoucher, invalidDownloadURL, cancelled, staleOperation, paginationLimit
    case rateLimited(Int?)
    case http(Int), keychain(Int32), randomFailure
    var errorDescription: String? {
        switch self {
        case .unsupportedMarket: return "Choose a supported Audible marketplace."
        case .noAccount: return "Sign in to Audible first."
        case .invalidCallback: return "This is not the expected Amazon sign-in return URL."
        case .noPendingLogin: return "Start a new sign-in. This attempt has already ended."
        case .loginExpired: return "Sign-in expired. Start again."
        case .malformedResponse: return "Audible returned an unexpected response."
        case .invalidKey: return "The Audible device signing key is invalid. Sign in again."
        case .unsupportedSigningKey: return "This Audible device key can’t be used on this iPhone. Your saved account was kept. Try signing in again."
        case .invalidVoucher: return "Audible returned an invalid download license."
        case .invalidDownloadURL: return "Audible returned an unsupported download address."
        case .cancelled: return "Sign-in was cancelled."
        case .staleOperation: return "The account changed during this request. Try again."
        case .paginationLimit: return "The library could not be read completely. Try again later."
        case .rateLimited(let seconds): return seconds.map { "Audible asked you to wait \($0) seconds before trying again. Your account and book were kept." } ?? "Audible asked you to wait before trying again. Your account and book were kept."
        case .http(let code): return "Audible request failed (HTTP \(code)). Try again later."
        case .keychain: return "Secure account storage is unavailable."
        case .randomFailure: return "A secure sign-in attempt could not be created."
        }
    }
}
