import SwiftData
import XCTest
@testable import MyAudiobooks

private final class LibroTransfers: DownloadTransferring {
    struct Start {
        let token: DownloadToken
        let url: URL
        let policy: DownloadRedirectPolicy
    }
    var onEvent: (@Sendable (DownloadTransferEvent) -> Void)?
    var starts: [Start] = []
    func start(url: URL, token: DownloadToken, resumeData: Data?, policy: DownloadRedirectPolicy) -> Int {
        XCTAssertNil(resumeData)
        starts.append(Start(token: token, url: url, policy: policy))
        return starts.count
    }
    func cancel(id: Int) {
        guard starts.indices.contains(id - 1) else { return }
        onEvent?(.failed(starts[id - 1].token, cancelled: true, resumeData: nil))
    }
    func invalidate() {}
}

@MainActor final class LibroDownloadTests: XCTestCase {
    private typealias F = LibroFixture

    @MainActor private final class Setup {
        let root = URL.temporaryDirectory.appending(path: UUID().uuidString).resolvingSymlinksInPath()
        let fixture: LibroFixtureSession
        let store: LibraryStore
        let transfers = LibroTransfers()
        let queue: DownloadStore
        var provider: LibroProvider { fixture.provider }

        init(libraries: [LibroReply] = [F.owned], links: [LibroReply] = [F.link("fixture-link")]) throws {
            fixture = LibroFixtureSession([F.token: [F.login], F.library: libraries, F.delivery(F.isbn): links])
            let schema = Schema(versionedSchema: LibrarySchema.self)
            let database = try ModelContainer(for: schema, migrationPlan: LibraryMigrationPlan.self,
                configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
            store = try LibraryStore(container: database, audioRoot: root.appending(path: "Audio"))
            queue = DownloadStore(library: store, defaults: fixture.defaults, rootURL: root.appending(path: "Downloads"),
                transport: transfers, observeSuspension: false, directSecrets: fixture.secrets)
            fixture.provider.connectDownloads(queue, store: store)
        }

        func target(source: String = "audiobookbay", recording: String = "other-origin") throws -> LibraryBook {
            let offer = try F.book()
            let book = try store.saveCatalogBook(sourceID: source, sourceBookID: recording, title: offer.title,
                author: offer.author, summary: "My saved description", coverURL: nil, series: nil,
                narrator: "Saved reader", releaseDate: nil, durationSeconds: 0, sizeBytes: 0)
            book.positionSeconds = 1
            try store.context.save()
            return book
        }

        func cleanUp() {
            fixture.cleanUp()
            try? FileManager.default.removeItem(at: root)
        }
    }

    private func connectResolver(_ provider: LibroProvider, queue: DownloadStore, store: LibraryStore) {
        provider.connectDownloads(queue, store: store)
        queue.resolve = { job in
            guard let plan = try await provider.refreshDownload(job) else { throw LibroError.recording }
            return plan
        }
    }

    func testGenericResolutionOfOwnedEditionNeverRequestsOrReturnsSignedDelivery() async throws {
        let setup = try Setup()
        defer { setup.cleanUp() }
        try await setup.fixture.signIn()
        let answer = try await setup.provider.resolve(F.book())
        guard case .external(let url, _) = answer else { return XCTFail("Expected the official library page.") }
        XCTAssertEqual(url, LibroRecording.libraryURL)
        let deliveries = await setup.fixture.http.count(F.delivery(F.isbn))
        XCTAssertEqual(deliveries, 0)
        XCTAssertTrue(setup.queue.jobs.isEmpty && setup.transfers.starts.isEmpty)
        let sibling = try F.book(F.sibling)
        let other = try await setup.provider.resolve(sibling)
        guard case .external(let page, _) = other else { return XCTFail("Expected an exact product page.") }
        XCTAssertEqual(page, try LibroRecording.product(sibling.bookID))
    }

    func testCheckDoesNotQueueColdRetryUsesFreshSignedFileAndAttachesRealFixtureToSelectedRecord() async throws {
        let setup = try Setup(links: [F.link("preflight-only"), F.link("first-private-link"), F.link("renewed-private-link")])
        defer { setup.cleanUp() }
        try await setup.fixture.signIn()
        let saved = try setup.target()
        var book = try F.book()
        book.audioURL = "https://cdn.libro.fm/book?Signature=caller-injected"
        book.sourceURL = "https://libro.fm/audiobooks/9780593825969?access_token=caller-injected"
        let access = try await setup.provider.check(book)
        XCTAssertEqual(access, .ready)
        XCTAssertTrue(setup.queue.jobs.isEmpty && setup.transfers.starts.isEmpty)
        let id = try await setup.provider.enqueue(book, targetBookID: saved.id)
        let first = try XCTUnwrap(setup.transfers.starts.first)
        XCTAssertTrue(first.url.query == "Signature=first-private-link")
        XCTAssertEqual(first.policy, .libroFM)
        let job = try XCTUnwrap(setup.queue.jobs.first)
        XCTAssertEqual(job.bookID, saved.id)
        XCTAssertEqual(job.libraryRecordID, saved.persistentModelID)
        XCTAssertEqual(job.sourceBookID, F.isbn)
        XCTAssertEqual(job.acquisitionBook?.sourceURL, "https://libro.fm/audiobooks/" + F.isbn)
        XCTAssertNil(job.acquisitionBook?.audioURL)
        XCTAssertNil(job.progress)
        XCTAssertNil(job.descriptors.first?.expectedBytes)
        let ledger = try String(contentsOf: setup.queue.root.appending(path: "jobs.json"), encoding: .utf8)
        let defaults = String(describing: setup.fixture.defaults.persistentDomain(forName: setup.fixture.suite))
        for value in ["caller-injected", "preflight-only", "first-private-link", "fixture-access", "fixture-renew", "Signature="] {
            XCTAssertFalse(ledger.contains(value) || defaults.contains(value))
        }
        setup.queue.pause(id: id)

        let next = LibroTransfers()
        let queue = DownloadStore(library: setup.store, defaults: setup.fixture.defaults, rootURL: setup.queue.root,
            transport: next, observeSuspension: false, directSecrets: setup.fixture.secrets)
        let provider = LibroProvider(defaults: setup.fixture.defaults, secrets: setup.fixture.secrets, transport: setup.fixture.http)
        connectResolver(provider, queue: queue, store: setup.store)
        await queue.retry(id: id)
        let second = try XCTUnwrap(next.starts.first)
        XCTAssertTrue(second.url.query == "Signature=renewed-private-link")
        XCTAssertEqual(second.policy, .libroFM)
        XCTAssertEqual(queue.jobs.first?.descriptors.first?.identity, job.descriptors.first?.identity)
        let libraryCalls = await setup.fixture.http.count(F.library)
        XCTAssertEqual(libraryCalls, 3)
        let fixture = try XCTUnwrap(Bundle(for: Self.self).url(forResource: "chapters", withExtension: "m4b"))
        let incoming = queue.inbox.appending(path: UUID().uuidString + ".m4b")
        try FileManager.default.copyItem(at: fixture, to: incoming)
        next.onEvent?(.finished(second.token, file: incoming))
        let deadline = ContinuousClock.now.advanced(by: .seconds(10))
        while queue.jobs.first?.state.isActive == true && ContinuousClock.now < deadline {
            try await Task.sleep(for: .milliseconds(10))
        }
        XCTAssertEqual(queue.jobs.first?.state, .ready, queue.jobs.first?.errorMessage ?? "")
        XCTAssertEqual(setup.store.books.count, 1)
        XCTAssertTrue(setup.store.hasAudio(saved))
        XCTAssertEqual(saved.sourceID, "audiobookbay")
        XCTAssertEqual(saved.sourceBookID, "other-origin")
        XCTAssertEqual(saved.summary, "My saved description")
        XCTAssertEqual(saved.narrator, "Saved reader")
        XCTAssertEqual(saved.positionSeconds, 1, accuracy: 0.01)
        XCTAssertEqual(setup.store.acquisitionSourceID(for: saved.id), "librofm")
        let attached = try XCTUnwrap(setup.store.urls(for: saved).first)
        XCTAssertEqual(try Data(contentsOf: attached), try Data(contentsOf: fixture))
        do { _ = try await provider.enqueue(book, targetBookID: saved.id); XCTFail("Existing audio must be preserved") }
        catch { XCTAssertEqual(error as? LibroError, .existingAudio) }
        XCTAssertEqual(next.starts.count, 1)

        // Exercise the actual deletion path against the private fixture copy.
        try setup.store.remove(saved, deleteAudio: true)
        XCTAssertTrue(saved.canReceiveNewAudio)
        XCTAssertFalse(FileManager.default.fileExists(atPath: attached.path))
        let replacement = try await provider.enqueue(book, targetBookID: saved.id)
        XCTAssertNotEqual(replacement, id)
        XCTAssertEqual(next.starts.count, 2)
        XCTAssertEqual(queue.jobs.first?.bookID, saved.id)
        XCTAssertEqual(saved.positionSeconds, 1, accuracy: 0.01)
    }

    func testRetryAfterDisconnectRequiresCurrentExactOwnershipWithoutReusingSignedLink() async throws {
        let setup = try Setup(libraries: [F.owned, LibroReply(#"{"audiobooks":[\#(F.sibling)]}"#)])
        defer { setup.cleanUp() }
        try await setup.fixture.signIn()
        connectResolver(setup.provider, queue: setup.queue, store: setup.store)
        let id = try await setup.provider.enqueue(F.book(), targetBookID: nil)
        try setup.provider.disconnect()
        XCTAssertEqual(setup.queue.jobs.first?.state, .paused)
        try await setup.fixture.signIn()
        await setup.queue.retry(id: id)
        XCTAssertEqual(setup.queue.jobs.first?.state, .failed)
        XCTAssertEqual(setup.transfers.starts.count, 1)
        XCTAssertEqual(setup.store.books.first?.sourceBookID, F.isbn)
        let deliveries = await setup.fixture.http.count(F.delivery(F.isbn))
        XCTAssertEqual(deliveries, 1)
    }

    func testMismatchedSavedEditionAndMissingM4BDoNotCreateTransfersOrDuplicateBooks() async throws {
        let setup = try Setup(links: [LibroReply("", status: 404)])
        defer { setup.cleanUp() }
        try await setup.fixture.signIn()
        let saved = try setup.target(source: "librofm", recording: F.other)
        do { _ = try await setup.provider.enqueue(F.book(), targetBookID: saved.id); XCTFail("Wrong saved ISBN") }
        catch { XCTAssertEqual(error as? LibroError, .recording) }
        do { _ = try await setup.provider.enqueue(F.book(), targetBookID: nil); XCTFail("MP3 archives cannot be queued") }
        catch { XCTAssertEqual(error as? LibroError, .files) }
        XCTAssertEqual(setup.store.books.map(\.id), [saved.id])
        XCTAssertTrue(setup.queue.jobs.isEmpty)
        XCTAssertTrue(setup.transfers.starts.isEmpty)
    }

    func testRemovingLibraryDuringDeliveryLookupCannotRecreateAnUnsavedBook() async throws {
        let gate = LibroGate()
        let setup = try Setup(links: [LibroReply(#"{"m4b_url":"https://cdn.libro.fm/file.m4b?Signature=late"}"#, gate: gate)])
        defer { setup.cleanUp() }
        try await setup.fixture.signIn()
        _ = try setup.store.createLocalBook(title: "Other book")
        let work = Task { try await setup.provider.enqueue(F.book(), targetBookID: nil) }
        try await gate.waitForRequest()
        try setup.store.removeLibraryData()
        await gate.release()
        do { _ = try await work.value; XCTFail("Deletion must invalidate old requests") }
        catch { XCTAssertEqual(error as? LibroError, .unavailableTarget) }
        XCTAssertTrue(setup.store.books.isEmpty && setup.queue.jobs.isEmpty && setup.transfers.starts.isEmpty)
    }

    func testASelectedRecordRemovedDuringDeliveryLookupCannotBeReplacedByATitleMatch() async throws {
        let gate = LibroGate()
        let setup = try Setup(links: [LibroReply(#"{"m4b_url":"https://cdn.libro.fm/late.m4b"}"#, gate: gate)])
        defer { setup.cleanUp() }
        try await setup.fixture.signIn()
        let saved = try setup.target()
        let selectedID = saved.id
        let work = Task { try await setup.provider.enqueue(F.book(), targetBookID: selectedID) }
        try await gate.waitForRequest()
        try setup.store.remove(saved, deleteAudio: false)
        let replacement = try setup.target(recording: "new-record")
        await gate.release()
        do { _ = try await work.value; XCTFail("A new matching record was never selected") }
        catch { XCTAssertEqual(error as? LibroError, .unavailableTarget) }
        XCTAssertEqual(setup.store.books.map(\.id), [replacement.id])
        XCTAssertTrue(setup.queue.jobs.isEmpty && setup.transfers.starts.isEmpty)
    }

    func testRedownloadAllowsClearedFilenamesButNeverPartialOrCorruptTrackData() async throws {
        let setup = try Setup()
        defer { setup.cleanUp() }
        try await setup.fixture.signIn()
        let saved = try setup.target(source: "librofm", recording: F.isbn)
        let removed = AudioTrack(filename: "", title: "Removed", duration: 3)
        saved.tracksData = Data("malformed".utf8)
        do { _ = try await setup.provider.enqueue(F.book(), targetBookID: saved.id); XCTFail("Corrupt track list") }
        catch { XCTAssertEqual(error as? LibroError, .existingAudio) }
        saved.tracks = [removed, AudioTrack(filename: "kept.m4b", title: "Kept", duration: 2)]
        do { _ = try await setup.provider.enqueue(F.book(), targetBookID: saved.id); XCTFail("Partial deletion") }
        catch { XCTAssertEqual(error as? LibroError, .existingAudio) }
        XCTAssertTrue(setup.transfers.starts.isEmpty)
        saved.tracks = [removed]
        saved.audioDirectory = nil
        try setup.store.context.save()
        _ = try await setup.provider.enqueue(F.book(), targetBookID: saved.id)
        XCTAssertEqual(setup.transfers.starts.count, 1)
        XCTAssertEqual(setup.queue.jobs.first?.bookID, saved.id)
        XCTAssertEqual(saved.positionSeconds, 1)
        XCTAssertEqual(saved.tracks, [removed])
    }
}
