import Foundation
import Observation
import SwiftData
import SwiftUI
import WebKit

@MainActor @Observable final class DownpourProvider: NativeSourceProvider {
    let id = "downpour"
    let name = "Downpour"
    let summary = "Compare audiobooks and download eligible purchases from your Downpour library."
    let hosts = DownpourCatalog.imageHosts.union(DownpourCatalog.searchHost).union(DownpourDelivery.hosts)

    private let client: DownpourCatalog
    private let clock: () -> Date
    private let probe: (URL) async throws -> HTTPURLResponse
    @ObservationIgnored private var dataStore: WKWebsiteDataStore?
    @ObservationIgnored private var reading: Task<DownpourShelf, Never>?
    @ObservationIgnored private var grants: [String: Grant] = [:]
    @ObservationIgnored private weak var downloads: DownloadStore?
    @ObservationIgnored private weak var library: LibraryStore?
    @ObservationIgnored private weak var browser: DownpourWebPage?
    private(set) var revision = UUID()
    private(set) var session = UUID()
    private(set) var verification: DownpourVerification?
    private var checkingPlayers = Set<String>()
    private(set) var checking = false

    init(defaults _: UserDefaults, secrets _: any AccountSecretStore,
         client: DownpourCatalog = DownpourCatalog(), clock: @escaping () -> Date = Date.init,
         probe: @escaping (URL) async throws -> HTTPURLResponse = DownpourDelivery.probe) {
        // WebKit owns this session. No password, cookie, bookshelf or file link is restored.
        self.client = client
        self.clock = clock
        self.probe = probe
    }

    func search(_ query: String) async throws -> [SourceBook] { try await client.search(query) }

    func details(_ book: SourceBook) async throws -> SourceBook {
        guard let detail = try await client.detail(book) else {
            throw SourceError.invalid("Downpour no longer lists this edition as an audiobook.")
        }
        return detail
    }

    func resolve(_ book: SourceBook) async throws -> SourceAcquisition {
        guard book.sourceID == id, let url = DownpourCatalog.product(book.bookID) else { throw SourceError.unknownSource }
        return .external(url, label: "View edition on Downpour")
    }

    func accountView(catalog: SourceCatalog, store: LibraryStore) -> AnyView {
        AnyView(DownpourAccountView(provider: self, catalog: catalog, store: store))
    }

    func offerView(book: SourceBook, targetBookID: String?, catalog: SourceCatalog, store: LibraryStore) -> AnyView {
        AnyView(DownpourOfferView(provider: self, book: book, targetBookID: targetBookID, catalog: catalog, store: store)
            .id(DownpourVerification.key(book) + "|" + (targetBookID ?? "")))
    }

    func connectDownloads(_ downloads: DownloadStore, store: LibraryStore) {
        if self.library !== store || self.downloads !== downloads { grants.removeAll() }
        self.downloads = downloads
        library = store
    }

    private var website: WKWebsiteDataStore {
        if let dataStore { return dataStore }
        let store = WKWebsiteDataStore.nonPersistent()
        dataStore = store
        return store
    }

    var shelf: DownpourShelf {
        guard let verification, verification.current(session: session, now: clock()) else { return .unverified }
        return verification.shelf
    }

    func access(for book: SourceBook) -> DownpourAccess {
        verification?.access(for: book, session: session, now: clock()) ?? .unverified
    }

    func isChecking(_ book: SourceBook) -> Bool {
        checking || checkingPlayers.contains(DownpourVerification.key(book))
    }

    private func invalidate() {
        reading?.cancel()
        reading = nil
        checking = false
        checkingPlayers.removeAll()
        verification = nil
        revision = UUID()
    }

    private func changeSession() {
        session = UUID()
        grants.removeAll()
        invalidate()
    }

    func disconnect() {
        browser?.stop()
        browser = nil
        dataStore = nil
        changeSession()
        downloads?.discardTransientPlans(sourceID: id)
        verification = DownpourVerification(session: session, observedAt: clock(), shelf: .signedOut)
    }

    func sceneBecameActive() { invalidate() }

    /// One shelf request covers all visible editions. Never check a public product
    /// for Play until the signed-in shelf has actually hydrated.
    func check(_ book: SourceBook? = nil) async {
        guard browser == nil, !Task.isCancelled else { return }
        let revision = revision
        if verification?.current(session: session, now: clock()) != true {
            let request: Task<DownpourShelf, Never>
            if let reading { request = reading }
            else {
                let page = DownpourWebPage(dataStore: website, book: nil, automatic: true)
                request = Task { @MainActor in
                    defer { page.stop() }
                    return (try? await page.readShelf()) ?? .unverified
                }
                reading = request
                checking = true
            }
            let result = await request.value
            guard self.revision == revision else { return }
            if reading != nil {
                reading = nil
                checking = false
                if result == .signedOut {
                    grants.removeAll()
                    if downloads?.jobs.contains(where: { $0.sourceID == id && ($0.state.isActive || $0.state == .queued) }) == true {
                        downloads?.discardTransientPlans(sourceID: id)
                    }
                }
                verification = DownpourVerification(session: session, observedAt: clock(), shelf: result)
            }
        }
        guard !Task.isCancelled, let book, book.sourceID == id, case .loaded = shelf,
              access(for: book) == .unverified, let observedAt = verification?.observedAt else { return }
        let key = DownpourVerification.key(book)
        guard checkingPlayers.insert(key).inserted else { return }
        let page = DownpourWebPage(dataStore: website, book: book, automatic: true)
        defer {
            page.stop()
            if self.revision == revision { checkingPlayers.remove(key) }
        }
        let played = try? await page.readPlayer(for: book, shelf: shelf)
        guard played == true, self.revision == revision, verification?.observedAt == observedAt,
              !Task.isCancelled else { return }
        verification?.players.insert(key)
    }

    func refresh() { invalidate() }

    func openBrowser(book: SourceBook? = nil, targetBookID: String? = nil, catalog: SourceCatalog,
                     store: LibraryStore) -> DownpourWebPage {
        browser?.stop()
        let page = DownpourWebPage(dataStore: website, book: book, automatic: false)
        browser = page
        changeSession()
        page.onNavigate = { [weak self] in self?.changeSession() }
        if let book {
            let target = Target(book: book, targetBookID: targetBookID, store: store)
            page.onDownload = { [weak self, weak page, weak catalog, weak store] entry, url in
                guard let self, let page, self.browser === page, let catalog, let store,
                      self.library === store, catalog.enabledIDs.contains(self.id) else {
                    throw DownloadFailure.invalid(DownpourDelivery.reverify)
                }
                try await self.enqueue(book: book, target: target, entry: entry, url: url, session: self.session) {
                    catalog.enabledIDs.contains(self.id) && self.browser === page
                }
            }
        }
        page.open(DownpourCatalog.library)
        return page
    }

    func finishBrowser() {
        browser?.stop()
        browser = nil
        invalidate()
    }

    /// Capture the selected record before opening the website or picker. A book
    /// removed and re-created under the same display ID is a different target.
    struct Target {
        let epoch: UUID
        let editionID: String
        let id: String?
        let recordID: PersistentIdentifier?
        let identity: String?

        @MainActor init(book: SourceBook, targetBookID: String?, store: LibraryStore) {
            epoch = store.removalGeneration
            editionID = book.recordingID
            let saved: LibraryBook?
            if let targetBookID { saved = store.books.first { $0.id == targetBookID } }
            else { saved = store.books.first { $0.sourceID == "downpour" && $0.sourceBookID == book.bookID } }
            id = targetBookID ?? saved?.id
            recordID = saved?.persistentModelID
            identity = saved.map { AcquisitionStatusIndex.identity($0.sourceSeed) }
        }

        @MainActor func existing(for offer: SourceBook, in store: LibraryStore) throws -> LibraryBook? {
            guard epoch == store.removalGeneration, editionID == offer.recordingID else {
                throw DownloadFailure.invalid(DownpourDelivery.changed)
            }
            if let id {
                guard let target = store.books.first(where: { $0.id == id }), target.persistentModelID == recordID,
                      AcquisitionStatusIndex.identity(target.sourceSeed) == identity,
                      DownpourDelivery.accepts(offer, target: target) else { throw DownloadFailure.invalid(DownpourDelivery.changed) }
                return target
            }
            guard !store.books.contains(where: { $0.sourceID == "downpour" && $0.sourceBookID == offer.bookID }) else {
                throw DownloadFailure.invalid(DownpourDelivery.changed)
            }
            return nil
        }

        @MainActor func saved(for offer: SourceBook, in store: LibraryStore) throws -> LibraryBook {
            if let saved = try existing(for: offer, in: store) { return saved }
            guard offer.sourceID == "downpour", DownpourCatalog.product(offer.bookID) != nil else { throw SourceError.unknownSource }
            let saved = try store.saveCatalogBook(sourceID: offer.sourceID, sourceBookID: offer.bookID,
                title: offer.title, author: offer.author, summary: offer.summary, coverURL: DownpourCatalog.cover(offer.coverURL),
                series: offer.series, narrator: offer.narrator, releaseDate: offer.releaseDate,
                durationSeconds: offer.durationSeconds, sizeBytes: offer.sizeBytes)
            try store.setSourceFacts(bookID: saved.id, from: offer)
            return saved
        }
    }

    private struct Grant {
        let session: UUID
        let observedAt: Date
        let url: URL
        let edition: String
        let target: Target

        func current(_ session: UUID, at now: Date) -> Bool {
            self.session == session && (0...DownpourVerification.lifetime).contains(now.timeIntervalSince(observedAt))
        }
    }

    /// Keep only public recording metadata on the durable job, even if a previous
    /// source or a restored library supplied an arbitrary URL on the input book.
    static func publicRecording(_ book: SourceBook) throws -> SourceBook {
        guard book.sourceID == "downpour", let product = DownpourCatalog.product(book.bookID),
              book.isbn == nil || book.isbn.flatMap(LibraryThingProtocol.isbn) != nil else { throw SourceError.unknownSource }
        return SourceBook(sourceID: book.sourceID, bookID: book.bookID, title: book.title, author: book.author,
            summary: book.summary, coverURL: DownpourCatalog.cover(book.coverURL), series: book.series,
            narrator: book.narrator, releaseDate: book.releaseDate, durationSeconds: book.durationSeconds,
            sizeBytes: book.sizeBytes, price: book.price, availability: nil, tags: [],
            sourceURL: product.absoluteString, language: book.language, isbn: book.isbn.flatMap(LibraryThingProtocol.isbn))
    }

    @discardableResult
    func enqueue(book: SourceBook, target: Target, entry: DownpourEntry, url: URL, session: UUID,
                 isCurrent: () -> Bool = { true }) async throws -> String {
        let offer = try Self.publicRecording(book)
        guard let downloads, let library, self.session == session, entry.access(for: offer) == .downloadable,
              isCurrent() else { throw DownloadFailure.invalid(DownpourDelivery.reverify) }
        _ = try target.existing(for: offer, in: library)
        try DownpourDelivery.validate(url)
        let observed = clock()
        let response = try await probe(url)
        try Task.checkCancellation()
        guard self.session == session, self.downloads === downloads, self.library === library, isCurrent(),
              (0...DownpourVerification.lifetime).contains(clock().timeIntervalSince(observed)) else {
            throw DownloadFailure.invalid(DownpourDelivery.reverify)
        }
        let plan = try DownpourDelivery.plan(url: url, response: response, title: offer.title)
        let saved = try target.saved(for: offer, in: library)
        guard DownpourDelivery.accepts(offer, target: saved) else { throw DownloadFailure.invalid(DownpourDelivery.changed) }
        let jobs = downloads.jobs.filter { $0.bookID == saved.id && $0.libraryRecordID == saved.persistentModelID }
        guard !jobs.contains(where: { $0.state.isActive || $0.state == .queued }) else {
            throw DownloadFailure.invalid("This book is already downloading. Open Downloads to manage it.")
        }
        let prior = jobs.first { $0.sourceID == id && $0.sourceBookID == offer.bookID && $0.state != .ready }
        if let prior {
            guard DownpourDelivery.matches(prior, target: saved), let previous = prior.acquisitionBook,
                  previous.isbn == nil || previous.isbn == offer.isbn else { throw DownloadFailure.invalid(DownpourDelivery.changed) }
        }
        let jobID = try downloads.enqueue(bookID: saved.id, title: saved.title, files: plan.files,
            allowedHosts: plan.allowedHosts, acquisitionBook: offer, redirectPolicy: .downpour)
        grants = grants.filter { $0.value.current(session, at: clock()) }
        // A restored job may predate ISBN enrichment. Bind retry to its original
        // public identity after the stronger, newly selected evidence matched.
        let durable = prior?.acquisitionBook ?? offer
        grants[jobID] = Grant(session: session, observedAt: observed, url: url, edition: DownpourVerification.key(durable),
            target: Target(book: offer, targetBookID: saved.id, store: library))
        if let prior, prior.id == jobID {
            await downloads.retry(id: jobID)
            guard let row = downloads.jobs.first(where: { $0.id == jobID }), row.state != .failed else {
                throw DownloadFailure.invalid(DownpourDelivery.reverify)
            }
        }
        return jobID
    }

    func refreshDownload(_ job: DownloadJob) async throws -> DownloadPlan? {
        guard job.sourceID == id else { return nil }
        guard let library, let offer = job.acquisitionBook,
              let saved = library.books.first(where: { $0.id == job.bookID }), DownpourDelivery.matches(job, target: saved) else {
            throw DownloadFailure.invalid(DownpourDelivery.changed)
        }
        guard let grant = grants[job.id], grant.current(session, at: clock()), grant.target.id == job.bookID,
              grant.target.recordID == job.libraryRecordID, grant.edition == DownpourVerification.key(offer),
              try grant.target.existing(for: offer, in: library) != nil else {
            grants[job.id] = nil
            throw DownloadFailure.invalid(DownpourDelivery.reverify)
        }
        let response = try await probe(grant.url)
        try Task.checkCancellation()
        guard self.library === library, grants[job.id]?.url == grant.url, grant.current(session, at: clock()),
              try grant.target.existing(for: offer, in: library) != nil else { throw DownloadFailure.invalid(DownpourDelivery.reverify) }
        return try DownpourDelivery.plan(url: grant.url, response: response, title: offer.title)
    }
}
