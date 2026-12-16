import Foundation
import Observation
import SwiftData
import SwiftUI

enum KoboOwnership: Equatable {
    case signedOut, checking, unavailable, unverified
    case exact(SourceBook)
    case alternatives([SourceBook])

    static func match(_ offer: SourceBook, in books: [SourceBook]) -> Self {
        if offer.sourceID == "kobo", let exact = books.first(where: { $0.sourceID == "kobo" && $0.bookID == offer.bookID }) {
            return .exact(exact)
        }
        let title = normalize(offer.title), author = normalize(offer.author)
        guard !title.isEmpty, !author.isEmpty, author != "unknown author" else { return .unverified }
        let alternatives = books.filter {
            $0.sourceID == "kobo" && normalize($0.title) == title && normalize($0.author) == author
        }
        return alternatives.isEmpty ? .unverified : .alternatives(alternatives)
    }

    static func normalize(_ value: String) -> String {
        value.folding(options: [.caseInsensitive, .diacriticInsensitive, .widthInsensitive], locale: Locale(identifier: "en_US_POSIX"))
            .split(whereSeparator: { !$0.isLetter && !$0.isNumber }).joined(separator: " ")
    }
}

@MainActor @Observable final class KoboProvider: NativeSourceProvider {
    let id = "kobo"
    let name = "Kobo"
    let summary = "Search Kobo and download supported audiobooks you own."
    let hosts = KoboURL.publicHosts.union([KoboURL.auth, KoboURL.store, KoboURL.download, "cdn.kobo.com"])
    let account: KoboAccount
    private let catalog: KoboCatalog
    private let covers: KoboCoverCache
    private(set) var books: [SourceBook] = []
    private(set) var lastSync: Date?
    private(set) var syncError: String?
    private(set) var activationMessage: String?
    private(set) var signingIn = false
    private(set) var syncing = false
    @ObservationIgnored private weak var downloads: DownloadStore?
    @ObservationIgnored private weak var library: LibraryStore?
    @ObservationIgnored private var libraryRequest: Task<[KoboRecording], Error>?
    @ObservationIgnored private var repairTask: Task<Void, Never>?
    @ObservationIgnored private var activationRequest = UUID()

    convenience init(defaults: UserDefaults, secrets: any AccountSecretStore) {
        self.init(defaults: defaults, secrets: secrets, transport: KoboURLSessionTransport())
    }

    init(defaults: UserDefaults, secrets: any AccountSecretStore, transport: any KoboTransport, covers: KoboCoverCache = .shared) {
        self.account = KoboAccount(defaults: defaults, secrets: secrets, transport: transport)
        self.catalog = KoboCatalog(transport: transport)
        self.covers = covers
    }

    func connectDownloads(_ downloads: DownloadStore, store: LibraryStore) {
        self.downloads = downloads
        library = store
    }

    func beginActivation() async {
        guard !signingIn else { return }
        let request = UUID()
        activationRequest = request
        signingIn = true
        activationMessage = nil
        defer { if activationRequest == request { signingIn = false } }
        do { try await account.beginActivation() }
        catch is CancellationError {}
        catch { if activationRequest == request { activationMessage = KoboError.message(error) } }
    }

    func checkActivation() async {
        guard account.code != nil, !signingIn else { return }
        let request = activationRequest
        signingIn = true
        activationMessage = nil
        defer { if activationRequest == request { signingIn = false } }
        do {
            if try await account.checkActivation() {
                resetShelf()
                await sync()
            } else {
                activationMessage = "Finish signing in on Kobo, then check again."
            }
        } catch is CancellationError {}
        catch { if activationRequest == request { activationMessage = KoboError.message(error) } }
    }

    func cancelActivation() {
        activationRequest = UUID()
        signingIn = false
        activationMessage = nil
        account.cancelActivation()
    }

    func sceneBecameActive() {
        guard account.code != nil else { return }
        Task { [weak self] in await self?.checkActivation() }
    }

    func disconnect() {
        cancelActivation()
        resetShelf()
        do { try account.disconnect() }
        catch { activationMessage = KoboError.message(error) }
    }

    private func resetShelf() {
        downloads?.discardTransientPlans(sourceID: id)
        libraryRequest?.cancel()
        libraryRequest = nil
        repairTask?.cancel()
        repairTask = nil
        books = []
        lastSync = nil
        syncError = nil
        syncing = false
    }

    func ownership(of book: SourceBook) -> KoboOwnership {
        guard account.connected else { return .signedOut }
        guard syncError == nil else { return .unavailable }
        guard lastSync != nil else { return .checking }
        return .match(book, in: books)
    }

    /// A shared short-lived shelf avoids one library request per visible offer.
    /// Only safe catalog metadata is retained after sync. Acquisition always
    /// asks for a fresh entitlement, even if the shelf was just displayed.
    func sync(force: Bool = true) async {
        guard account.connected, force || (lastSync.map({ Date().timeIntervalSince($0) >= 120 }) ?? true) else { return }
        let epoch = account.generation
        do {
            let records = try await freshLibrary()
            guard account.generation == epoch, !Task.isCancelled, repairTask == nil else { return }
            repairTask = Task { [weak self] in
                await self?.repair(records, epoch: epoch)
                if self?.account.generation == epoch { self?.repairTask = nil }
            }
        } catch { /* freshLibrary publishes the safe account error. */ }
    }

    private func freshLibrary() async throws -> [KoboRecording] {
        guard account.connected else { throw KoboError.signIn }
        if let libraryRequest {
            let value = try await libraryRequest.value
            try Task.checkCancellation()
            return value
        }
        let epoch = account.generation
        let request = Task { [account] in try await account.library() }
        libraryRequest = request
        syncing = true
        defer {
            if account.generation == epoch { libraryRequest = nil; syncing = false }
        }
        do {
            let records = try await request.value
            guard account.generation == epoch else { throw CancellationError() }
            books = records.map(\.book)
            lastSync = Date()
            syncError = nil
            try Task.checkCancellation()
            return records
        } catch is CancellationError { throw CancellationError() }
        catch {
            guard account.generation == epoch else { throw CancellationError() }
            syncError = KoboError.message(error)
            throw error
        }
    }

    func search(_ query: String) async throws -> [SourceBook] {
        let search = KoboCatalog.query(query)
        guard !search.isEmpty else { return [] }
        async let publicResults = catalog.search(search)
        if account.connected { await sync(force: false) }
        try Task.checkCancellation()
        let results: [SourceBook]
        var failure: Error?
        do { results = try await publicResults }
        catch is CancellationError { throw CancellationError() }
        catch { failure = error; results = [] }
        try Task.checkCancellation()
        let terms = KoboOwnership.normalize(search).split(separator: " ").map(String.init)
        let owned = account.connected && syncError == nil && !terms.isEmpty ? books.filter { book in
            let text = KoboOwnership.normalize(book.title + " " + book.author)
            return terms.allSatisfy { text.contains($0) }
        } : []
        if let failure, owned.isEmpty { throw failure }
        let ids = Set(owned.map(\.bookID))
        let matches = owned.prefix(50).map { book in
            var edition = book
            edition.sourceURL = results.first { $0.bookID == book.bookID }?.sourceURL
            return edition
        }
        return Array((matches + results.filter { !ids.contains($0.bookID) }).prefix(50))
    }

    func details(_ book: SourceBook) async throws -> SourceBook {
        guard book.sourceID == id else { throw KoboError.product }
        guard let raw = book.sourceURL else { return book }
        guard let url = KoboCatalog.productURL(raw), url.lastPathComponent == book.bookID else { throw KoboError.product }
        return try await catalog.product(url)
    }

    func resolve(_ book: SourceBook) async throws -> SourceAcquisition {
        guard book.sourceID == id else { throw SourceError.unknownSource }
        // Generic SourceFile cannot carry per-hop credentials. offerView uses
        // enqueue directly and retry always goes through refreshDownload.
        if let raw = book.sourceURL, let url = KoboCatalog.productURL(raw), url.lastPathComponent == book.bookID {
            return .external(url, label: "View on Kobo")
        }
        return .unavailable("Choose an owned recording in your Kobo library to download it.")
    }

    func accountView(catalog: SourceCatalog, store: LibraryStore) -> AnyView {
        AnyView(KoboAccountView(provider: self, catalog: catalog, store: store))
    }

    func offerView(book: SourceBook, targetBookID: String?, catalog: SourceCatalog, store: LibraryStore) -> AnyView {
        AnyView(KoboOfferView(provider: self, book: book, targetBookID: targetBookID, catalog: catalog, store: store))
    }

    func manualSearchView(seed: SourceBook, targetBookID: String?, catalog: SourceCatalog, store: LibraryStore) -> AnyView? {
        AnyView(KoboSearchFallback(query: seed.detailSearchTitle, catalog: catalog, store: store, targetBookID: targetBookID))
    }
}

extension KoboProvider {
    /// A title match can offer a different recording. It must never select an
    /// existing destination or establish that two editions share local audio.
    func savedBook(revision: String, targetBookID: String? = nil) -> LibraryBook? {
        guard let library else { return nil }
        if let targetBookID { return library.books.first { $0.id == targetBookID } }
        if let linked = downloads?.jobs.first(where: { $0.sourceID == id && $0.sourceBookID == revision && $0.state == .ready }),
           let saved = library.books.first(where: { $0.persistentModelID == linked.libraryRecordID }),
           linked.targetRecordingIdentity.map({ $0 == saved.sourceSeed.recordingID }) ?? true,
           self.revision(for: saved) == revision {
            return saved
        }
        return library.books.first { $0.sourceID == id && $0.sourceBookID == revision }
    }

    /// A playable library match may be a different recording, a manual import,
    /// or an older download. Export only the current account’s exact receipt.
    func copyReceipt(for owned: SourceBook, saved: LibraryBook) -> DownloadJob? {
        guard let library, let downloads, let scope = account.scope, syncError == nil,
              owned.sourceID == id, books.contains(where: { $0.sourceID == id && $0.bookID == owned.bookID }),
              library.books.contains(where: { $0 === saved }),
              library.acquisitionSourceID(for: saved.id) == id,
              let job = downloads.jobs.first(where: { $0.libraryRecordID == saved.persistentModelID && $0.state == .ready }),
              job.bookID == saved.id, job.sourceID == id, job.sourceBookID == owned.bookID,
              job.targetRecordingIdentity == saved.sourceSeed.recordingID,
              job.acquisitionBook?.sourceID == id, job.acquisitionBook?.bookID == owned.bookID,
              job.acquisitionBook?.sourceMarketplace == scope,
              job.acquisitionProvider == nil, job.streamKind == nil, job.streamFormat == nil,
              !library.isImporting, saved.audioDirectory.flatMap(UUID.init(uuidString:)) != nil,
              KoboLocalCopy.eligibleTracks(saved.tracks, descriptors: job.descriptors) else { return nil }
        return job
    }

    func localCopy(for owned: SourceBook, savedID: String) throws -> KoboLocalCopy {
        guard let library, let saved = library.books.first(where: { $0.id == savedID }),
              let job = copyReceipt(for: owned, saved: saved) else { throw KoboCopyError.unavailable }
        return try KoboLocalCopy(job: job, saved: saved, library: library, accountGeneration: account.generation)
    }

    func job(revision: String, targetBookID: String?) -> DownloadJob? {
        guard let library else { return nil }
        return downloads?.jobs.first { job in
            job.sourceID == id && job.sourceBookID == revision && job.state != .ready &&
            (targetBookID == nil || job.bookID == targetBookID) &&
            library.books.contains { $0.persistentModelID == job.libraryRecordID }
        }
    }

    @discardableResult
    func enqueue(_ selected: SourceBook, targetBookID: String?) async throws -> String {
        guard selected.sourceID == id else { throw KoboError.noRecording }
        guard let downloads, let library else { throw KoboError.unavailable }
        guard let scope = account.scope else { throw KoboError.signIn }
        let epoch = account.generation
        let removal = library.removalGeneration
        let revision = selected.bookID
        let existing = savedBook(revision: revision, targetBookID: targetBookID)
        let identity = existing?.persistentModelID
        let original = existing.map { AcquisitionStatusIndex.identity($0.sourceSeed) }
        if targetBookID != nil && identity == nil { throw LibraryError.missingBook }
        if let existing { try validateTarget(existing, offer: selected) }
        if let pending = job(revision: revision, targetBookID: targetBookID) {
            guard pending.acquisitionBook?.sourceMarketplace == scope else { throw KoboError.accountChanged }
            return pending.id
        }
        try downloads.networkPolicy.requireTransferAllowed()
        let (recording, plan) = try await delivery(revision: revision, epoch: epoch)
        try Task.checkCancellation()
        guard account.generation == epoch, self.library === library, self.downloads === downloads,
              removal == library.removalGeneration else { throw CancellationError() }
        try downloads.networkPolicy.requireTransferAllowed()
        let book = recording.book
        let target: LibraryBook
        if let saved = savedBook(revision: revision, targetBookID: targetBookID) {
            guard saved.persistentModelID == identity, original == AcquisitionStatusIndex.identity(saved.sourceSeed) else { throw LibraryError.staleAttachment }
            try validateTarget(saved, offer: book)
            target = saved
        } else {
            guard identity == nil, targetBookID == nil else { throw LibraryError.missingBook }
            target = try library.saveCatalogBook(sourceID: id, sourceBookID: revision, title: book.title,
                author: book.author, summary: book.summary, coverURL: book.coverURL, series: book.series, narrator: book.narrator,
                releaseDate: book.releaseDate, durationSeconds: book.durationSeconds, sizeBytes: book.sizeBytes)
        }
        let request = recording.queueReference(scope: scope)
        let jobID = try downloads.enqueue(bookID: target.id, title: target.title, files: plan.files,
                                         allowedHosts: plan.allowedHosts, acquisitionBook: request)
        if KoboMetadata.mayUpdateCover(target.coverURL), let cover = book.coverURL, let url = URL(string: cover) {
            try? KoboMetadata.apply(to: target, store: library, cover: cover, names: nil, repairTitles: false)
            Task { [covers, transport = catalog.transport] in try? await covers.cache(url, transport: transport) }
        }
        return jobID
    }

    func refreshDownload(_ job: DownloadJob) async throws -> DownloadPlan? {
        guard job.sourceID == id else { return nil }
        guard let scope = account.scope else { throw KoboError.signIn }
        guard let offer = job.acquisitionBook, offer.sourceID == id, offer.bookID == job.sourceBookID,
              offer.sourceMarketplace == scope, offer.audioURL == nil else { throw KoboError.accountChanged }
        guard let library, let target = library.books.first(where: { $0.id == job.bookID }),
              target.persistentModelID == job.libraryRecordID else { throw LibraryError.missingBook }
        try validateTarget(target, offer: offer)
        let removal = library.removalGeneration
        let (recording, plan) = try await delivery(revision: job.sourceBookID, epoch: account.generation)
        guard self.library === library, library.removalGeneration == removal,
              let current = library.books.first(where: { $0.id == job.bookID }),
              current.persistentModelID == job.libraryRecordID else { throw LibraryError.staleAttachment }
        try validateTarget(current, offer: recording.book)
        return plan
    }

    private func validateTarget(_ target: LibraryBook, offer: SourceBook) throws {
        guard target.canReceiveNewAudio else { throw KoboError.existingAudio }
        guard target.sourceSeed.matchesDetailOffer(offer) else { throw KoboError.noRecording }
    }

    private func delivery(revision: String, epoch: UUID) async throws -> (KoboRecording, DownloadPlan) {
        let records = try await freshLibrary()
        try Task.checkCancellation()
        guard account.generation == epoch else { throw CancellationError() }
        guard let recording = records.first(where: { $0.book.bookID == revision }) else { throw KoboError.noRecording }
        let plan = try await account.plan(for: recording, generation: epoch)
        try Task.checkCancellation()
        guard account.generation == epoch else { throw CancellationError() }
        return (recording, plan)
    }

    private func revision(for book: LibraryBook) -> String? {
        if let source = library?.acquisitionSourceID(for: book.id), source != id { return nil }
        if let job = downloads?.jobs.first(where: { $0.libraryRecordID == book.persistentModelID && $0.state == .ready }) {
            return job.sourceID == id ? job.sourceBookID : nil
        }
        return book.sourceID == id ? book.sourceBookID : nil
    }

    private func repair(_ records: [KoboRecording], epoch: UUID) async {
        guard let library else { return }
        let removal = library.removalGeneration
        let byRevision = Dictionary(uniqueKeysWithValues: records.map { ($0.book.bookID, $0) })
        for book in library.books {
            guard !Task.isCancelled, account.generation == epoch, removal == library.removalGeneration else { return }
            guard let revision = revision(for: book), let recording = byRevision[revision] else { continue }
            let savedID = book.persistentModelID
            let tracks = book.tracks
            let cover = recording.book.coverURL
            if KoboMetadata.mayUpdateCover(book.coverURL), let url = cover.flatMap(URL.init(string:)) {
                try? await covers.cache(url, transport: catalog.transport)
            }
            var names: [String]?
            if KoboMetadata.needsTitleRepair(tracks), !Task.isCancelled {
                names = try? await account.chapters(for: recording, generation: epoch).map(\.title)
            }
            guard !Task.isCancelled, account.generation == epoch, removal == library.removalGeneration,
                  self.library === library else { return }
            guard let current = library.books.first(where: { $0.persistentModelID == savedID }),
                  self.revision(for: current) == revision, current.tracks == tracks else { continue }
            try? KoboMetadata.apply(to: current, store: library, cover: cover, names: names)
        }
    }
}
