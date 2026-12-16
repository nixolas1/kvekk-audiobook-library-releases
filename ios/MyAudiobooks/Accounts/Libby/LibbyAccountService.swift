import Foundation
import Observation

@MainActor @Observable final class LibbyAccountService {
    enum Activity { case pairing, refreshing, checking, submitting }

    private(set) var loans: [LibbyLoan] = []
    private(set) var cards: [LibbyCard] = []
    private(set) var holds: [LibbyHold] = []
    private(set) var failedAccountIDs: Set<String> = []
    private(set) var activity: Activity?
    private(set) var pairingCode: LibbyPairingCode?
    private(set) var errorMessage: String?
    private(set) var accountGeneration = UUID()
    private(set) var connectionUnreadable = false
    private var saved: [LibbySavedAccount] = []
    @ObservationIgnored let client: LibbyClient
    @ObservationIgnored private let storage: LibbyAccountStorage
    @ObservationIgnored private let preferences: UserDefaults?
    @ObservationIgnored private var operation = UUID()
    @ObservationIgnored private var lastRefresh: Date?

    var isConnected: Bool { !saved.isEmpty }
    var isBusy: Bool { activity != nil }
    var accounts: [LibbyAccountSummary] {
        saved.map { account in
            LibbyAccountSummary(id: account.id, cards: cards.filter { $0.accountID == account.id },
                                refreshFailed: failedAccountIDs.contains(account.id),
                                savedCardLabels: account.cardIDs.sorted().map { "Card …" + String($0.suffix(4)) })
        }
    }
    var activeLibraries: [LibbyLibrary] {
        preferences.map { LibbyLibrary.selectedLibraries(in: $0) } ?? []
    }
    func isSelected(_ reference: LibbyTitleReference) -> Bool {
        preferences == nil || activeLibraries.contains { $0.key == reference.libraryKey }
    }

    init(client: LibbyClient = LibbyClient(), secrets: any AccountSecretStore = KeychainAccountSecretStore(),
         preferences: UserDefaults? = nil) {
        self.client = client
        self.storage = LibbyAccountStorage(secrets: secrets)
        self.preferences = preferences
        restoreConnections()
    }

    func restoreConnections() {
        guard saved.isEmpty, !isBusy else { return }
        do {
            saved = try storage.read()
            connectionUnreadable = false
            errorMessage = nil
        } catch {
            connectionUnreadable = true
            errorMessage = LibbyError.connectionUnreadable.localizedDescription
        }
    }

    func pair() async {
        guard !isBusy, !connectionUnreadable else { return }
        let token = begin(.pairing)
        defer { finish(token) }
        do {
            let paired = try await client.pairDevice { [weak self] code in
                guard let self else { throw CancellationError() }
                try self.validate(token)
                self.pairingCode = code
            }
            try validate(token)
            try await synchronize(token, pairing: paired)
        } catch is CancellationError { }
        catch {
            guard token == operation else { return }
            errorMessage = (error as? LibbyError)?.localizedDescription ?? "Couldn’t pair this device. Request a new code and try again."
        }
    }

    func refreshIfNeeded() async {
        guard isConnected, lastRefresh.map({ Date().timeIntervalSince($0) >= 60 }) ?? true else { return }
        await refresh()
    }

    func refresh() async {
        guard !isBusy else { return }
        guard isConnected else { errorMessage = LibbyError.notConnected.localizedDescription; return }
        let token = begin(.refreshing)
        defer { finish(token) }
        do { try await synchronize(token) }
        catch is CancellationError { }
        catch {
            guard token == operation else { return }
            errorMessage = (error as? LibbyError)?.localizedDescription ?? LibbyError.syncFailed.localizedDescription
        }
    }

    func cancelLookup() {
        guard activity != .submitting else { return }
        operation = UUID()
        activity = nil
        pairingCode = nil
    }

    func disconnect(accountID: String) throws {
        guard saved.contains(where: { $0.id == accountID }) else { throw LibbyError.staleOperation }
        try replaceConnections(with: saved.filter { $0.id != accountID })
    }

    func disconnect() throws { try replaceConnections(with: []) }

    private func replaceConnections(with retained: [LibbySavedAccount]) throws {
        try storage.write(retained)
        operation = UUID()
        accountGeneration = UUID()
        saved = retained
        let ids = Set(retained.map(\.id))
        cards.removeAll { !ids.contains($0.accountID) }
        loans.removeAll { !ids.contains($0.accountID ?? "") }
        holds.removeAll { !ids.contains($0.card.accountID) }
        failedAccountIDs.formIntersection(ids)
        activity = nil
        pairingCode = nil
        connectionUnreadable = false
        lastRefresh = nil
        errorMessage = failedAccountIDs.isEmpty ? nil : LibbyError.syncFailed.localizedDescription
    }

    func accountFingerprint(for loan: LibbyLoan) -> String? {
        guard let id = loan.accountID, loans.contains(loan),
              !failedAccountIDs.contains(id),
              saved.contains(where: { $0.id == id && $0.cardIDs.contains(loan.cardID) }) else { return nil }
        return id
    }

    func authorizedIdentity(for loan: LibbyLoan, generation: UUID, now: Date = Date()) throws -> LibbyDeviceIdentity {
        guard generation == accountGeneration, let id = accountFingerprint(for: loan) else { throw LibbyError.staleOperation }
        if let due = loan.dueAt, due <= now { throw LibbyError.expiredLoan }
        return try device(accountID: id, cardID: loan.cardID)
    }

    func device(accountID: String, cardID: String) throws -> LibbyDeviceIdentity {
        guard !failedAccountIDs.contains(accountID),
              let owner = saved.first(where: { $0.id == accountID && $0.cardIDs.contains(cardID) }),
              cards.contains(where: { $0.id == cardID && $0.accountID == accountID }) else { throw LibbyError.staleOperation }
        return owner.device
    }

    func begin(_ next: Activity) -> UUID {
        operation = UUID()
        activity = next
        errorMessage = nil
        return operation
    }

    func validate(_ token: UUID) throws {
        try Task.checkCancellation()
        guard token == operation else { throw LibbyError.staleOperation }
    }

    func finish(_ token: UUID) {
        guard token == operation else { return }
        activity = nil
        pairingCode = nil
    }

    /// Build a complete snapshot before publication. An unavailable chip keeps its Keychain entry and its
    /// claim on known card IDs, but its last loans cannot authorize a new transfer or a circulation request.
    func synchronize(_ token: UUID, pairing: (LibbyDeviceIdentity, LibbySnapshot)? = nil) async throws {
        try validate(token)
        var result = LibbyAccountSync()
        var failure: LibbyError?
        if let (device, snapshot) = pairing {
            result.add(LibbySavedAccount(device: device), snapshot: snapshot)
        }
        for existing in saved where existing.id != pairing?.0.fingerprint {
            try validate(token)
            do {
                let snapshot = try await client.sync(identity: existing.device)
                try validate(token)
                result.add(existing, snapshot: snapshot)
            } catch is CancellationError { throw CancellationError() }
            catch {
                try validate(token)
                failure = error as? LibbyError ?? .syncFailed
                result.add(existing, snapshot: nil)
            }
        }
        try validate(token)
        let changed = result.accounts.map(\.device) != saved.map(\.device)
        if result.accounts != saved {
            do { try storage.write(result.accounts) }
            catch { throw LibbyError.connectionUnreadable }
        }
        if changed { accountGeneration = UUID() }
        saved = result.accounts
        cards = result.cards
        loans = result.loans
        holds = result.holds
        failedAccountIDs = result.failed
        lastRefresh = Date()
        guard failedAccountIDs.count < saved.count else { throw failure ?? LibbyError.syncFailed }
        if !failedAccountIDs.isEmpty {
            errorMessage = "Some Libby accounts couldn’t refresh. Only loans from the other accounts are shown."
        }
        if let preferences {
            do { try LibbyLibrary.merge(cards: cards, in: preferences) }
            catch { errorMessage = "Cards refreshed. Check your selected libraries in Sources." }
        }
    }
}
