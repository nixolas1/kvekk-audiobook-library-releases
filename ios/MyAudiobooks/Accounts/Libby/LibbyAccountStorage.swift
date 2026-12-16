import Foundation

struct LibbyAccountSummary: Identifiable, Sendable, Equatable {
    let id: String
    let cards: [LibbyCard]
    let refreshFailed: Bool
    let savedCardLabels: [String]

    var displayLabels: [String] {
        cards.isEmpty ? savedCardLabels : cards.map { $0.libraryLabel + " · " + $0.label }
    }
}

/// The entire set is one Keychain item so a failed write cannot leave a half-replaced account.
/// Card IDs stay here as well. Public library choices are the only data copied to preferences.
struct LibbySavedAccount: Codable, Equatable, Sendable, LibbyPrivateValue {
    let device: LibbyDeviceIdentity
    var cardIDs: Set<String> = []
    var supersededCardIDs: Set<String> = []
    var id: String { device.fingerprint }
}

struct LibbyAccountStorage {
    private let key = "libby.device.v1"
    let secrets: any AccountSecretStore
    private struct Envelope: Codable {
        let version: Int
        let accounts: [LibbySavedAccount]
    }

    func read() throws -> [LibbySavedAccount] {
        guard let saved = try secrets.read(account: key) else { return [] }
        let decoder = JSONDecoder()
        if let single = try? decoder.decode(LibbyDeviceIdentity.self, from: saved), single.valid {
            return [LibbySavedAccount(device: single)]
        }
        let envelope = try decoder.decode(Envelope.self, from: saved)
        var seen = Set<String>()
        guard envelope.version == 2, !envelope.accounts.isEmpty,
              envelope.accounts.allSatisfy({ account in
                  account.device.valid && seen.insert(account.id).inserted &&
                      account.cardIDs.isDisjoint(with: account.supersededCardIDs) &&
                      account.cardIDs.allSatisfy(LibbyProtocol.validCardID) &&
                      account.supersededCardIDs.allSatisfy(LibbyProtocol.validCardID)
              }) else { throw LibbyError.connectionUnreadable }
        return envelope.accounts
    }

    func write(_ accounts: [LibbySavedAccount]) throws {
        if accounts.isEmpty { try secrets.remove(account: key) }
        else { try secrets.write(try JSONEncoder().encode(Envelope(version: 2, accounts: accounts)), account: key) }
    }
}

struct LibbyAccountSync {
    var accounts: [LibbySavedAccount] = []
    var failed: Set<String> = []
    var cards: [LibbyCard] = []
    var loans: [LibbyLoan] = []
    var holds: [LibbyHold] = []
    private var claimed = Set<String>()

    /// Freshly paired devices are visited first. A chip sharing one card with a newer
    /// device keeps its other cards, even if that older chip cannot sync today.
    mutating func add(_ saved: LibbySavedAccount, snapshot: LibbySnapshot?) {
        var account = saved
        let reported = snapshot.map { Set($0.cards.map(\.id)) } ?? saved.cardIDs
        account.supersededCardIDs.formUnion(reported.intersection(claimed))
        account.cardIDs = reported.subtracting(account.supersededCardIDs)
        if !reported.isEmpty, account.cardIDs.isEmpty { return }
        claimed.formUnion(account.cardIDs)
        accounts.append(account)
        guard let snapshot else { failed.insert(account.id); return }
        cards += snapshot.cards.filter { account.cardIDs.contains($0.id) && $0.accountID == account.id }
        loans += snapshot.loans.filter { account.cardIDs.contains($0.cardID) && $0.accountID == account.id }
        holds += snapshot.holds.filter { account.cardIDs.contains($0.card.id) && $0.card.accountID == account.id }
    }
}
