import Foundation
import Observation
import SwiftData
import SwiftUI
import UIKit

@MainActor @Observable final class SoulseekProvider: NativeSourceProvider {
    let id = "soulseek"
    let name = "Soulseek"
    let summary = "Search peers for audiobook files with a Soulseek or Seeker account. Only searches you request are sent."
    let hosts: Set<String> = [SoulseekWire.host]
    private static let key = "soulseek.account.v1"
    private let defaults: UserDefaults
    private let secrets: any AccountSecretStore
    private let client: any SoulseekClient
    private let storage: any NativeTorrentStorageChecking
    @ObservationIgnored private weak var library: LibraryStore?
    @ObservationIgnored private weak var downloads: DownloadStore?
    @ObservationIgnored private var observers: [NSObjectProtocol] = []
    @ObservationIgnored private var searches: [UUID: Task<[SoulseekOffer], Error>] = [:]
    @ObservationIgnored private var signInTask: Task<Void, Error>?
    @ObservationIgnored private var disconnecting: Task<Void, Never>?
    private var offers: [String: CachedOffer] = [:]
    private var previouslyEnabled: Bool
    private(set) var username: String?
    private(set) var accountError: String?
    private(set) var transferError: String?
    private(set) var transfers: SoulseekTransferStore?
    private(set) var scope = UUID()
    private(set) var signingIn = false
    var isSignedIn: Bool { username != nil }
    var jobs: [SoulseekJob] { transfers?.jobs ?? [] }
    var representedBookIDs: Set<String> {
        guard let library else { return [] }
        return Set(jobs.compactMap { $0.playable(in: library)?.id })
    }
    var enabled: Bool { Self.enabled(defaults) }
    private static func enabled(_ defaults: UserDefaults) -> Bool {
        guard let consent = defaults.object(forKey: "sources.terms.soulseek.v1") as? NSNumber,
              CFGetTypeID(consent) == CFBooleanGetTypeID(), consent.boolValue else { return false }
        return defaults.stringArray(forKey: "sources.enabled.v1")?.contains("soulseek") == true
    }
    private struct SearchTarget: Equatable {
        let recordID: PersistentIdentifier
        let recording: String
    }
    private func searchTarget(_ id: String) -> SearchTarget? {
        guard let book = library?.books.first(where: { $0.id == id }) else { return nil }
        return SearchTarget(recordID: book.persistentModelID, recording: AcquisitionStatusIndex.identity(book.sourceSeed))
    }
    private struct CachedOffer {
        let offer: SoulseekOffer
        let epoch: UUID?
        let target: SearchTarget?
        let received: ContinuousClock.Instant
    }

    init(defaults: UserDefaults, secrets: any AccountSecretStore,
         client: any SoulseekClient = SoulseekNetworkClient(),
         storage: any NativeTorrentStorageChecking = NativeTorrentStorageChecker()) {
        self.defaults = defaults
        self.secrets = secrets
        self.client = client
        self.storage = storage
        self.previouslyEnabled = Self.enabled(defaults)
        restoreAccount()
        let center = NotificationCenter.default
        observers.append(center.addObserver(forName: UserDefaults.didChangeNotification, object: defaults, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.settingsChanged() }
        })
        observers.append(center.addObserver(forName: UIApplication.didEnterBackgroundNotification, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated {
                self?.interrupt("Paused in the background. Resume while Kvekk is open.", clearOffers: false)
            }
        })
    }
    deinit {
        for token in observers { NotificationCenter.default.removeObserver(token) }
        for task in searches.values { task.cancel() }
        signInTask?.cancel()
        Task { [client] in await client.disconnect() }
    }

    func connectDownloads(_ downloads: DownloadStore, store: LibraryStore) {
        guard self.downloads !== downloads || library !== store || transfers == nil else { return }
        if transfers != nil { interrupt("The library changed. Resume to continue.") }
        self.library = store
        self.downloads = downloads
        do {
            let files = try SoulseekFiles(downloadRoot: downloads.root)
            let runner = SoulseekTransferRunner(client: client, files: files, storage: storage)
            transfers = SoulseekTransferStore(library: store, policy: downloads.networkPolicy, runner: runner,
                credentials: { [weak self] in
                    guard let self else { throw SoulseekError.signedOut }
                    return try self.credentials()
                }, ready: { [weak downloads] bookID in downloads?.onReady?(bookID) })
            transferError = nil
        } catch {
            transfers = nil
            transferError = SoulseekError.ledger.localizedDescription
        }
    }
    func cancelForBook(_ bookID: String) { transfers?.cancelForBook(bookID) }
    func sceneBecameActive() {
        settingsChanged()
        if accountError != nil { restoreAccount() }
    }

    private func settingsChanged() {
        let current = enabled
        guard previouslyEnabled != current else { return }
        previouslyEnabled = current
        if !current { interrupt("Soulseek is off. Enable it in Sources, then resume.") }
    }
    private func interrupt(_ reason: String, clearOffers: Bool = true) {
        scope = UUID()
        signInTask?.cancel()
        for search in searches.values { search.cancel() }
        if clearOffers { offers.removeAll() }
        transfers?.pauseAll(reason: reason)
        disconnecting = Task { [client] in await client.disconnect() }
    }
    private func readAccount() throws -> SoulseekCredentials? {
        guard let data = try secrets.read(account: Self.key) else { return nil }
        let value = try JSONDecoder().decode(SoulseekCredentials.self, from: data)
        try value.validate()
        return value
    }
    private func restoreAccount() {
        do {
            username = try readAccount()?.username
            accountError = nil
        } catch {
            username = nil
            accountError = "The saved Soulseek account could not be read. Unlock your iPhone and try again."
        }
    }
    private func credentials() throws -> SoulseekCredentials {
        guard enabled else { throw SoulseekError.disabled }
        guard let username, let value = try? readAccount(), username == value.username else { throw SoulseekError.signedOut }
        return value
    }

    func signIn(username: String, password: String) async throws {
        guard enabled else { throw SoulseekError.disabled }
        guard !signingIn, !isSignedIn else { throw SoulseekError.busy }
        let value = SoulseekCredentials(username: username.trimmingCharacters(in: .whitespacesAndNewlines), password: password)
        try value.validate()
        let session = scope
        signingIn = true
        defer { signingIn = false; signInTask = nil }
        let task = Task { [client, disconnecting] in
            await disconnecting?.value
            try Task.checkCancellation()
            try await client.verify(value)
        }
        signInTask = task
        try await withTaskCancellationHandler { try await task.value } onCancel: { task.cancel() }
        try Task.checkCancellation()
        guard enabled, scope == session else { throw CancellationError() }
        do { try secrets.write(JSONEncoder().encode(value), account: Self.key) }
        catch { throw SourceError.invalid("The Soulseek account could not be saved to Keychain.") }
        self.username = value.username
        accountError = nil
        scope = UUID()
    }

    func signOut() throws {
        do { try secrets.remove(account: Self.key) }
        catch { throw SourceError.invalid("The Soulseek account could not be removed from Keychain.") }
        username = nil
        accountError = nil
        interrupt("Sign in to the same Soulseek account to resume.")
    }

    // The provider defaults route browse/topic feeds through search. Soulseek
    // must never publish a topic, discovery suggestion or metadata lookup.
    func browse(_ topic: String) async throws -> [SourceBook] { [] }
    func books(topic: SourceTopicReference) async throws -> [SourceBook] { [] }
    func resolve(_ book: SourceBook) async throws -> SourceAcquisition {
        .unavailable("Choose a Soulseek folder to download its audio files.")
    }
    func search(_ query: String) async throws -> [SourceBook] {
        let results = try await searchOffers(query, allowFallback: true)
        return results.map(\.book)
    }
    func searchOffers(_ input: String, allowFallback: Bool = false, targetBookID: String? = nil) async throws -> [SoulseekOffer] {
        let query = SoulseekQuery.clean(input)
        guard !query.isEmpty else { return [] }
        let credentials = try self.credentials()
        let session = scope, epoch = library?.removalGeneration, operation = UUID()
        let target = targetBookID.flatMap { searchTarget($0) }
        if targetBookID != nil && target == nil { throw SoulseekError.missingTarget }
        let unmetered = downloads?.networkPolicy.mode == .unmetered
        guard searches.count < 4 else { throw SoulseekError.busy }
        let search = Task.detached(priority: .userInitiated) { [client, disconnecting] in
            await disconnecting?.value
            var choices = [query]
            if allowFallback, let shorter = SoulseekQuery.fallback(query) { choices.append(shorter) }
            for term in choices {
                try Task.checkCancellation()
                let responses = try await client.search(credentials, query: term, unmetered: unmetered)
                try Task.checkCancellation()
                let offers = SoulseekGrouping.offers(for: term, responses: responses)
                if !offers.isEmpty { return offers }
            }
            return [SoulseekOffer]()
        }
        searches[operation] = search
        defer { searches[operation] = nil }
        var found = try await withTaskCancellationHandler { try await search.value } onCancel: { search.cancel() }
        try Task.checkCancellation()
        guard session == scope, enabled, epoch == library?.removalGeneration,
              username == credentials.username else { throw CancellationError() }
        if let targetBookID, searchTarget(targetBookID) != target {
            throw SoulseekError.missingTarget
        }
        let now = ContinuousClock.now
        offers = offers.filter { $0.value.epoch == epoch && $0.value.received.duration(to: now) < .seconds(1800) }
        for index in found.indices {
            found[index].searchID = operation
            let offer = found[index]
            offers[offer.id] = CachedOffer(offer: offer, epoch: epoch, target: target, received: now)
        }
        if offers.count > 75 {
            let recent = offers.sorted { $0.value.received > $1.value.received }.prefix(75)
            offers = Dictionary(uniqueKeysWithValues: recent.map { ($0.key, $0.value) })
        }
        return found
    }
    func cachedOffer(_ bookID: String) -> SoulseekOffer? {
        guard enabled, isSignedIn, let entry = offers[bookID],
              entry.epoch == library?.removalGeneration, entry.received.duration(to: .now) < .seconds(1800) else { return nil }
        return entry.offer
    }

    @discardableResult
    func enqueue(_ offer: SoulseekOffer, seed: SourceBook?, targetBookID: String?, store: LibraryStore) throws -> UUID {
        _ = try credentials()
        guard let transfers, store === library, cachedOffer(offer.id) == offer else { throw SoulseekError.expired }
        if let original = offers[offer.id]?.target {
            guard let targetBookID, searchTarget(targetBookID) == original else {
                throw SoulseekError.missingTarget
            }
        }
        let target: LibraryBook
        if let targetBookID {
            guard let book = store.books.first(where: { $0.id == targetBookID }),
                  book.sourceSeed.matchesDetailOffer(seed ?? offer.book),
                  book.matchesRedownload(seed ?? offer.book) else { throw SoulseekError.missingTarget }
            target = book
        } else {
            // A manual search belongs to the catalog work the listener opened.
            // Keep its title, cover, contributors and series separate from peer facts.
            target = try store.acquisitionTarget(for: seed ?? offer.book)
        }
        guard target.canReceiveNewAudio else { throw SoulseekError.alreadySaved }
        guard downloads?.jobs.contains(where: { $0.libraryRecordID == target.persistentModelID && ($0.state.isActive || $0.state == .queued) }) != true else {
            throw SoulseekError.existingTransfer
        }
        return try transfers.enqueue(offer, for: target)
    }

    func accountView(catalog: SourceCatalog, store: LibraryStore) -> AnyView {
        AnyView(SoulseekAccountView(provider: self, catalog: catalog))
    }
    func manualSearchView(seed: SourceBook, targetBookID: String?, catalog: SourceCatalog, store: LibraryStore) -> AnyView? {
        guard enabled, isSignedIn, catalog.enabledIDs.contains(id) else { return nil }
        return AnyView(SoulseekSearchButton(provider: self, seed: seed, targetBookID: targetBookID,
                                            catalog: catalog, store: store).id(seed.id))
    }
    func offerView(book: SourceBook, targetBookID: String?, catalog: SourceCatalog, store: LibraryStore) -> AnyView {
        AnyView(SoulseekCatalogOffer(provider: self, book: book, targetBookID: targetBookID,
                                     catalog: catalog, store: store).id(book.id))
    }
}
