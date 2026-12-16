import Foundation

enum LibbyLendingAction: Equatable, Sendable {
    case borrow(LibbyPeriod), hold, blocked(String)

    var label: String {
        switch self {
        case .borrow: "Borrow and download"
        case .hold: "Place hold"
        case .blocked(let message): message
        }
    }
    var canSubmit: Bool {
        if case .blocked = self { return false }
        return true
    }
    var isBorrow: Bool {
        if case .borrow = self { return true }
        return false
    }
}

struct LibbyLendingOption: Equatable, Identifiable, Sendable {
    let reference: LibbyTitleReference
    let accountID: String
    let cardID: String
    let cardLabel: String
    let confirmedTitle: String
    let confirmedLibrary: String
    let websiteID: String?
    let reserveID: String?
    let action: LibbyLendingAction
    var id: String { accountID + ":" + cardID + ":" + reference.id }

    func matches(_ loan: LibbyLoan) -> Bool {
        loan.accountID == accountID && loan.cardID == cardID && loan.matches(reference) &&
            loan.websiteID == websiteID && (reserveID == nil || loan.reserveID == reserveID) &&
            LibbyDownloadLoan.normalizedTitle(loan.title) == LibbyDownloadLoan.normalizedTitle(confirmedTitle)
    }
    func matches(_ hold: LibbyHold) -> Bool {
        hold.card.accountID == accountID && hold.card.id == cardID && hold.titleID == reference.titleID &&
            hold.card.websiteID == websiteID && hold.card.libraryKeys.contains(reference.libraryKey)
    }
}

enum LibbyLendingOutcome: Equatable, Sendable {
    case borrowed(LibbyLoan), held(LibbyHold)
}

struct LibbyAvailability: Sendable {
    let title: String
    let reserveID: String?
    let copies: Int?
    let owned: Int?
    let available: Bool?
    let holdable: Bool
    let luckyDay: Bool

    init(reference: LibbyTitleReference, media: [String: Any], response: [String: Any]) throws {
        guard LibbyProtocol.identifier(media["id"]) == reference.titleID,
              let title = LibbyProtocol.text(media["title"], limit: 1000) else { throw LibbyError.titleUnverified }
        let type = (media["type"] as? [String: Any])?["id"] as? String ?? media["type"] as? String
        if let type, type != "audiobook" { throw LibbyError.titleUnverified }
        if let key = LibbyProtocol.text(media["libraryKey"]), key != reference.libraryKey { throw LibbyError.titleUnverified }
        self.title = title
        let mediaEdition = LibbyProtocol.reserveID(media["reserveId"])
        let items = (response["items"] as? [[String: Any]] ?? []).filter {
            LibbyProtocol.identifier($0["id"]) == reference.titleID
        }
        let row = items.count == 1 ? items[0] : [:]
        if let key = LibbyProtocol.text(row["libraryKey"]), key != reference.libraryKey { throw LibbyError.titleUnverified }
        let edition = LibbyProtocol.reserveID(row["reserveId"])
        if let edition, let mediaEdition, edition != mediaEdition {
            throw LibbyError.titleUnverified
        }
        reserveID = mediaEdition ?? edition
        copies = LibbyProtocol.number(row["availableCopies"])
        owned = LibbyProtocol.number(row["ownedCopies"])
        available = row["isAvailable"] as? Bool
        holdable = row["isHoldable"] as? Bool == true
        luckyDay = row["isLuckyDay"] as? Bool == true || (LibbyProtocol.number(row["luckyDayAvailableCopies"]) ?? 0) > 0
    }

    /// nil means the only remaining eligibility check is the selected card's loan period.
    func decision(for card: LibbyCard, borrowed: Bool, held: Bool) -> LibbyLendingAction? {
        if borrowed { return .blocked("Already borrowed on this card.") }
        if held { return .blocked("Already on hold on this card.") }
        if card.isExpired { return .blocked("This card has expired.") }
        if card.isSuspended { return .blocked("This card is suspended.") }
        guard let copies else { return .blocked("Libby couldn’t verify availability.") }
        if luckyDay { return .blocked("Borrow Lucky Day copies in Libby.") }
        if owned == 0 { return .blocked("This library has no copies.") }
        if copies > 0 {
            if card.atLimit("loan") || card.atLimit("audiobook") { return .blocked("Loan limit reached on this card.") }
            if available == false { return .blocked("Unavailable on this card.") }
            return nil
        }
        guard holdable, available != true else { return .blocked("This title can’t be placed on hold.") }
        if !card.canPlaceHolds { return .blocked("This card can’t place holds.") }
        if card.atLimit("hold") { return .blocked("Hold limit reached on this card.") }
        return .hold
    }
}

extension LibbyClient {
    func availability(for reference: LibbyTitleReference) async throws -> LibbyAvailability {
        let base = URL(string: "https://thunder.api.overdrive.com/v2/libraries/\(reference.libraryKey)/media/")!
        let media = try await json(base.appending(path: reference.titleID))
        let body = try JSONSerialization.data(withJSONObject: ["ids": [reference.titleID]])
        let response = try await json(base.appending(path: "availability"), method: "POST", body: body)
        return try LibbyAvailability(reference: reference, media: media, response: response)
    }

    func lendingPeriod(for reference: LibbyTitleReference, card: LibbyCard,
                       device: LibbyDeviceIdentity) async throws -> LibbyPeriod? {
        guard device.fingerprint == card.accountID, LibbyProtocol.validCardID(card.id),
              card.libraryKeys.contains(reference.libraryKey) else { throw LibbyError.staleOperation }
        let url = api.appending(path: "card/\(card.id)/loan/\(reference.titleID)/periods")
        let response = try await json(url, identity: device.identity)
        if let preference = response["preference"] { return LibbyProtocol.period(preference) }
        return card.preferredPeriod
    }

    func lendingBody(_ action: LibbyLendingAction) async throws -> Data {
        let payload: [String: Any]
        switch action {
        case .blocked: throw LibbyError.offerChanged
        case .hold: payload = ["days_to_suspend": 0]
        case .borrow(let period):
            let version = try await clientVersion()
            payload = ["period": period.amount, "units": period.units, "lucky_day": 0, "title_format": "audiobook",
                       "reporting_context": ["clientName": "Dewey", "clientVersion": version, "environment": "charlie"]]
        }
        return try JSONSerialization.data(withJSONObject: payload)
    }

    /// Exactly one circulation POST. Its HTTP response alone is never proof of a loan or hold.
    func submit(_ option: LibbyLendingOption, body: Data, device: LibbyDeviceIdentity) async throws {
        guard option.action.canSubmit, device.fingerprint == option.accountID, LibbyProtocol.validCardID(option.cardID) else {
            throw LibbyError.offerChanged
        }
        let kind = option.action.isBorrow ? "loan" : "hold"
        let url = api.appending(path: "card/\(option.cardID)/\(kind)/\(option.reference.titleID)")
        _ = try await request(url, identity: device.identity, method: "POST", body: body, reportStatus: true)
    }
}
