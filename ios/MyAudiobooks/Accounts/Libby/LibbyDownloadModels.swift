import Foundation
import SwiftData

enum LibbyDownloadMethod: String, Codable, Sendable {
    case native, web
    var label: String { self == .native ? "Native" : "Web" }
}

enum LibbyDownloadOutput: String, Codable, Sendable {
    case originalParts, singleM4B
    var label: String { self == .originalParts ? "Original files" : "Single M4B" }
}

struct LibbyDownloadPreferences: Codable, Equatable, Sendable {
    static let methodKey = "libby.download.method.v1"
    static let singleFileKey = "libby.download.singleM4B.v1"
    let method: LibbyDownloadMethod
    let output: LibbyDownloadOutput

    static func read(from defaults: UserDefaults) -> Self {
        let method = defaults.string(forKey: methodKey).flatMap(LibbyDownloadMethod.init(rawValue:)) ?? .native
        return Self(method: method, output: defaults.bool(forKey: singleFileKey) ? .singleM4B : .originalParts)
    }

    // The previous queue requested a native passport and always produced book.m4b.
    static let legacy = Self(method: .native, output: .singleM4B)
}

/// This is the loan that was confirmed when the listener tapped Download. A later
/// sync may add a card alias or renew the same loan, but may not change its owner or edition.
struct LibbyDownloadLoan: Codable, Equatable, Sendable {
    let id: String
    let title: String
    let libraryKey: String?
    let websiteID: String?
    let edition: String?

    init(_ loan: LibbyLoan) {
        id = loan.id
        title = Self.normalizedTitle(loan.title)
        libraryKey = loan.libraryKey
        websiteID = loan.websiteID
        edition = loan.reserveID?.lowercased()
    }

    static func normalizedTitle(_ text: String) -> String {
        text.split(whereSeparator: { $0.isWhitespace }).joined(separator: " ").lowercased()
    }

    func matches(_ loan: LibbyLoan) -> Bool {
        guard id == loan.id, title == Self.normalizedTitle(loan.title),
              websiteID == loan.websiteID, edition == loan.reserveID?.lowercased() else { return false }
        if libraryKey == loan.libraryKey { return true }
        guard let libraryKey, let current = loan.libraryKey else { return false }
        return loan.libraryKeys.contains(libraryKey) && loan.libraryKeys.contains(current)
    }

    static func confirm(_ expected: LibbyLoan, in loans: [LibbyLoan], now: Date = Date()) throws {
        let matching = loans.filter { $0.id == expected.id }
        guard matching.count == 1, let loan = matching.first, Self(expected).matches(loan),
              loan.accountID == expected.accountID else { throw LibbyError.staleOperation }
        if let due = loan.dueAt, due <= now { throw LibbyError.expiredLoan }
        if let due = expected.dueAt, due <= now { throw LibbyError.expiredLoan }
    }
}

struct LibbyDownloadJob: Codable, Identifiable, Sendable {
    enum State: String, Codable, Sendable {
        case authorizing, waitingForWeb, downloading, preparing, checking, saving, ready, paused, failed, cancelled
        var isActive: Bool {
            switch self {
            case .authorizing, .downloading, .preparing, .checking, .saving: true
            case .waitingForWeb, .ready, .paused, .failed, .cancelled: false
            }
        }
    }
    // State is presentation. Phase survives pause/failure and controls side effects on retry.
    enum Phase: String, Codable, Sendable { case transfer, convert, publish }
    let id: UUID
    let loanID: String
    let bookID: String
    let title: String
    var generation: UUID
    var state: State
    var receivedBytes: Int64 = 0
    var completedParts: Int = 0
    var totalParts: Int = 0
    var error: String?
    var accountFingerprint: String?
    var planRevision: String?
    private let selection: LibbyDownloadPreferences?
    var confirmedLoan: LibbyDownloadLoan?
    var phase: Phase?
    var expectedBytes: Int64?
    var savedBytes: Int64?
    var savedFileCount: Int?
    var savedDirectory: String?
    var targetIdentifier: PersistentIdentifier?

    var preferences: LibbyDownloadPreferences { selection ?? .legacy }
    var method: LibbyDownloadMethod { preferences.method }
    var output: LibbyDownloadOutput { preferences.output }
    var isLegacy: Bool { selection == nil }
    var needsWeb: Bool { method == .web && (phase ?? .transfer) == .transfer }
    var canRetry: Bool { state == .paused || state == .failed || state == .waitingForWeb }

    init(id: UUID, loanID: String, bookID: String, title: String, generation: UUID, state: State,
         receivedBytes: Int64 = 0, completedParts: Int = 0, totalParts: Int = 0, error: String? = nil,
         accountFingerprint: String? = nil, planRevision: String? = nil,
         preferences: LibbyDownloadPreferences? = nil, confirmedLoan: LibbyDownloadLoan? = nil) {
        self.id = id
        self.loanID = loanID
        self.bookID = bookID
        self.title = title
        self.generation = generation
        self.state = state
        self.receivedBytes = receivedBytes
        self.completedParts = completedParts
        self.totalParts = totalParts
        self.error = error
        self.accountFingerprint = accountFingerprint
        self.planRevision = planRevision
        self.selection = preferences
        self.confirmedLoan = confirmedLoan
    }
}

enum LibbyTransferError: Error, LocalizedError, Equatable {
    case browserRequired, browserBusy, browserExpired, wrongLoan, unsafeRepresentation
    case incomplete, temporary, duplicate, insufficientSpace, stagingLost, changedAudio, invalidOutput
    var errorDescription: String? {
        switch self {
        case .browserRequired: "Refresh your loans to confirm this title and library before opening Libby."
        case .browserBusy: "Finish preparing the other Libby loan, then try again."
        case .browserExpired: "Open the Libby web player again to continue downloading this loan."
        case .wrongLoan: "Libby could not confirm this card and edition. Refresh your loans and try again."
        case .unsafeRepresentation: "Libby returned different audio for this part. Refresh the loan and try again."
        case .incomplete: "A part was incomplete. Retry to download the missing audio."
        case .temporary: "The transfer was interrupted. Retry to continue from the saved parts."
        case .duplicate: "Libby returned the same audio twice. Retry to request fresh audio."
        case .insufficientSpace: "Free some storage, then resume this download."
        case .stagingLost: "Some saved audio is missing or has changed. Retry to download the missing parts."
        case .changedAudio: "This book already has audio. Its files have been kept."
        case .invalidOutput: "The finished audio could not be verified. Retry to prepare it again."
        }
    }
}
