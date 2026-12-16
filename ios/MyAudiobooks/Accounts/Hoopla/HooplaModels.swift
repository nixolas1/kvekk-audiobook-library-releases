import Foundation

enum HooplaError: LocalizedError, Equatable {
    case invalidTitle, response, network, signIn, noCards, storage, busy, changed, unconfirmed, limited

    var errorDescription: String? {
        switch self {
        case .invalidTitle: "Choose a Hoopla audiobook."
        case .response: "Hoopla couldn’t confirm these details. Try again or open Hoopla."
        case .network: "Couldn’t reach Hoopla. Check your connection and try again."
        case .signIn: "Hoopla couldn’t verify your account. Check your sign-in details."
        case .noCards: "Add a library card in Hoopla, then sign in again."
        case .storage: "Couldn’t access your Hoopla connection in Keychain. Unlock your iPhone and try again."
        case .busy: "Wait for the current Hoopla request to finish."
        case .changed: "Your card or loan details changed. Refresh before trying again."
        case .unconfirmed: "Hoopla hasn’t confirmed the change. Check your loans before trying again."
        case .limited: "Hoopla is limiting requests. Try again later."
        }
    }
}

enum HooplaID {
    static let gateway = "patron-api-gateway.hoopladigital.com"
    static let website = "https://www.hoopladigital.com"
    static let accountURL = URL(string: website + "/my/hoopla")!

    static func valid(_ value: String, maxLength: Int = 120) -> Bool {
        guard !value.isEmpty, value.utf8.count <= maxLength, value != ".", value != ".." else { return false }
        return value.utf8.allSatisfy {
            (48...57).contains($0) || (65...90).contains($0) || (97...122).contains($0)
                || $0 == 45 || $0 == 46 || $0 == 95
        }
    }

    static func product(_ id: String) -> URL? {
        guard valid(id, maxLength: 64) else { return nil }
        return URL(string: website + "/audiobook/-/" + id)
    }

    static func cover(_ key: String?) -> String? {
        guard let key, valid(key) else { return nil }
        return "https://marvel-b1-cdn.bc0a.com/f00000000280066/cover.hoopladigital.com/\(key)_540.jpeg"
    }

    static func validToken(_ token: String) -> Bool {
        !token.isEmpty && token.utf8.count <= 16_384 && token.utf8.allSatisfy { (33...126).contains($0) }
            && token.rangeOfCharacter(from: CharacterSet(charactersIn: "<>\"{}[]")) == nil
            && !["null", "true", "false"].contains(token.lowercased())
    }
}

struct HooplaPatron: Codable, Identifiable, Equatable, Sendable {
    let id: String
    let libraryID: String?
    let library: String
}

struct HooplaSession: Codable, Sendable, CustomStringConvertible, CustomDebugStringConvertible {
    let token: String
    let userID: String
    let patrons: [HooplaPatron]
    var patronID: String

    var patron: HooplaPatron? { patrons.first { $0.id == patronID } }
    var isValid: Bool {
        HooplaID.validToken(token) && HooplaID.valid(userID) && patron != nil
            && patrons.count <= 100 && Set(patrons.map(\.id)).count == patrons.count
            && patrons.allSatisfy { HooplaID.valid($0.id) && !$0.library.isEmpty }
    }
    var description: String { "HooplaSession(redacted)" }
    var debugDescription: String { description }
}

enum HooplaLicense: String, Sendable {
    case instant = "Instant", flex = "Flex"

    init?(code: String?) {
        switch code?.uppercased() {
        case "PPU", "INSTANT": self = .instant
        case "EST", "FLEX": self = .flex
        default: return nil
        }
    }
}

struct HooplaLoan: Equatable, Sendable {
    let id: String
    let patronID: String
    let dueAt: Date
    let renewable: Bool
}

enum HooplaAccess: Equatable, Sendable {
    case unknown
    case borrowable(HooplaLicense)
    case borrowed(HooplaLoan)
}

struct HooplaAllowance: Equatable, Sendable {
    var instant: Int?
    var flex: Int?

    func permits(_ license: HooplaLicense) -> Bool {
        let remaining = license == .instant ? instant : flex
        return remaining != 0
    }

    var summary: String? {
        let counts = [instant.map { "\($0) instant" }, flex.map { "\($0) flex" }].compactMap { $0 }
        return counts.isEmpty ? nil : counts.joined(separator: " · ") + " borrows remaining"
    }
}

enum HooplaAction: String, Sendable {
    case borrow = "Borrow", renew = "Renew", returnLoan = "Return"
}

/// Only the public recording may enter shared catalog, library and backup records.
/// An offer is tied to one in-memory account generation, including across A → B → A.
struct HooplaOffer: Identifiable, Sendable {
    let book: SourceBook
    let access: HooplaAccess
    let scope: UUID
    var id: String { book.bookID }

    func allows(_ action: HooplaAction, patronID: String, allowance: HooplaAllowance, now: Date) -> Bool {
        switch (action, access) {
        case (.borrow, .borrowable(let license)): return allowance.permits(license)
        case (.renew, .borrowed(let loan)), (.returnLoan, .borrowed(let loan)):
            return loan.patronID == patronID && loan.dueAt > now && (action == .returnLoan || loan.renewable)
        default: return false
        }
    }
}

struct HooplaShelf: Sendable {
    var loans: [HooplaOffer] = []
    var allowance = HooplaAllowance()
}
