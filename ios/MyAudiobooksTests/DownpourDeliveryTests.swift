import Foundation
import SwiftData
import XCTest
@testable import MyAudiobooks

private final class DownpourTransferFixture: DownloadTransferring, @unchecked Sendable {
    var onEvent: (@Sendable (DownloadTransferEvent) -> Void)?
    var starts: [(url: URL, token: DownloadToken, policy: DownloadRedirectPolicy)] = []
    func start(url: URL, token: DownloadToken, resumeData: Data?, policy: DownloadRedirectPolicy) -> Int {
        starts.append((url, token, policy))
        return starts.count
    }
    func cancel(id: Int) {
        if starts.indices.contains(id - 1) { onEvent?(.failed(starts[id - 1].token, cancelled: true, resumeData: nil)) }
    }
    func invalidate() { }
}

private func downpourResponse(_ url: URL, type: String = "audio/mpeg", disposition: String = "attachment", status: Int = 206) throws -> HTTPURLResponse {
    try XCTUnwrap(HTTPURLResponse(url: url, statusCode: status, httpVersion: nil,
        headerFields: ["Content-Type": type, "Content-Disposition": disposition]))
}

@MainActor final class DownpourDeliveryTests: XCTestCase {
    private let book = DownpourFixture.book
    private let entry = DownpourFixture.entry
    private let url = URL(string: "https://my.downpour.com/files/audio.mp3?sig=fictional-private-link")!

    private struct Environment {
        let store: LibraryStore
        let downloads: DownloadStore
        let transport: DownpourTransferFixture
        let defaults: UserDefaults
        let suite: String
    }

    private func environment() throws -> Environment {
        let root = URL.temporaryDirectory.appending(path: UUID().uuidString)
        let suite = "Downpour.Tests." + UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        addTeardownBlock {
            UserDefaults(suiteName: suite)?.removePersistentDomain(forName: suite)
            try? FileManager.default.removeItem(at: root)
        }
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let database = try ModelContainer(for: schema, migrationPlan: LibraryMigrationPlan.self,
            configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        let store = try LibraryStore(container: database, audioRoot: root.appending(path: "Audio"))
        let transport = DownpourTransferFixture()
        let downloads = DownloadStore(library: store, defaults: defaults, rootURL: root.appending(path: "Downloads"),
            transport: transport, observeSuspension: false, directSecrets: DownpourUnusedSecrets())
        return Environment(store: store, downloads: downloads, transport: transport, defaults: defaults, suite: suite)
    }

    private func savedBook(_ store: LibraryStore, source: String = "fixture", handle: String = "seed") throws -> LibraryBook {
        try store.saveCatalogBook(sourceID: source, sourceBookID: handle, title: book.title, author: book.author,
            summary: "My notes", coverURL: nil, series: nil, narrator: "Original narrator", releaseDate: nil,
            durationSeconds: 1000, sizeBytes: 0)
    }

    func testSignedLinkPolicyRejectsForeignHostsPreviewsProtectionAndUnsupportedResponses() throws {
        let plan = try DownpourDelivery.plan(url: url, response: downpourResponse(url), title: book.title)
        XCTAssertEqual(plan.files.first?.redirectPolicy, .downpour)
        XCTAssertEqual(plan.files.first?.filename, "Downpour.mp3")
        XCTAssertNil(plan.files.first?.preparation)
        for raw in ["http://downpour.com/book.mp3", "https://user@downpour.com/book.mp3",
                    "https://downpour.com:444/book.mp3", "https://downpour.com.evil.example/book.mp3",
                    "https://downpour.com/products/book-jsm3", "https://downpour.com/%2573ample/a.mp3",
                    "https://downpour.com/audio.mp3?type=preview", "https://downpour.com/full.zip",
                    "https://cdn.shopify.com/recording.mp3", "https://my.downpour.com/recording.aax"] {
            XCTAssertThrowsError(try DownloadRedirectPolicy.downpour.validate(XCTUnwrap(URL(string: raw))))
        }
        for type in ["application/zip", "text/html", "application/octet-stream", "application/x-mpegURL"] {
            XCTAssertThrowsError(try DownpourDelivery.validate(downpourResponse(url, type: type)))
        }
        XCTAssertThrowsError(try DownpourDelivery.validate(downpourResponse(url, disposition: "attachment; filename=Trailer.mp3")))
        XCTAssertThrowsError(try DownpourDelivery.validate(downpourResponse(url, status: 403)))
        XCTAssertThrowsError(try DownpourDelivery.validate(downpourResponse(URL(string: "https://invalid.example/transfer.mp3")!)))
    }

    func testGestureQueuesOnceAndNewGestureRetriesTheExactCrossSourceRecordWithoutPersistingTheLink() async throws {
        let env = try environment()
        let saved = try savedBook(env.store)
        saved.positionSeconds = 141
        saved.finished = true
        var offer = book
        offer.audioURL = url.absoluteString
        offer.sampleURL = url.absoluteString
        offer.sourceURL = url.absoluteString
        var now = Date(timeIntervalSince1970: 1000)
        let provider = DownpourProvider(defaults: env.defaults, secrets: DownpourUnusedSecrets(),
            clock: { now }, probe: { try downpourResponse($0) })
        provider.connectDownloads(env.downloads, store: env.store)
        env.downloads.resolve = { job in
            guard let plan = try await provider.refreshDownload(job) else { throw DownloadFailure.invalid("Missing provider.") }
            return plan
        }
        let target = DownpourProvider.Target(book: offer, targetBookID: saved.id, store: env.store)
        let jobID = try await provider.enqueue(book: offer, target: target, entry: entry, url: url, session: provider.session)
        let initial = try XCTUnwrap(env.downloads.jobs.first)
        XCTAssertEqual(initial.bookID, saved.id)
        XCTAssertEqual(initial.libraryRecordID, saved.persistentModelID)
        XCTAssertEqual(initial.sourceBookID, book.bookID)
        XCTAssertEqual(initial.sourceID, provider.id)
        XCTAssertEqual(initial.acquisitionBook?.sourceURL, book.sourceURL)
        XCTAssertNil(initial.acquisitionBook?.sampleURL)
        XCTAssertNil(initial.acquisitionBook?.audioURL)
        XCTAssertEqual(env.transport.starts.first?.policy, .downpour)
        XCTAssertEqual(env.store.books.count, 1)
        XCTAssertEqual(saved.narrator, "Original narrator")
        XCTAssertEqual(saved.summary, "My notes")
        XCTAssertEqual(saved.positionSeconds, 141)
        XCTAssertTrue(saved.finished)
        let ledger = try String(contentsOf: env.downloads.root.appending(path: "jobs.json"), encoding: .utf8)
        XCTAssertFalse(ledger.contains("fictional-private-link"))
        XCTAssertFalse(String(describing: env.defaults.persistentDomain(forName: env.suite)).contains("fictional-private-link"))
        env.downloads.cancel(id: jobID)
        now.addTimeInterval(121)
        await env.downloads.retry(id: jobID)
        XCTAssertEqual(env.downloads.jobs.first?.state, .failed)
        XCTAssertEqual(env.transport.starts.count, 1)
        let fresh = try XCTUnwrap(URL(string: "https://my.downpour.com/files/full.mp3?sig=renewed"))
        let again = try await provider.enqueue(book: offer, target: target, entry: entry, url: fresh, session: provider.session)
        XCTAssertEqual(again, jobID)
        XCTAssertEqual(env.downloads.jobs.count, 1)
        XCTAssertEqual(env.transport.starts.last?.url, fresh)
        XCTAssertEqual(env.transport.starts.last?.policy, .downpour)
        provider.disconnect()
        await env.downloads.retry(id: jobID)
        XCTAssertEqual(env.downloads.jobs.first?.state, .failed)
        XCTAssertEqual(env.transport.starts.count, 2)
        XCTAssertEqual(saved.positionSeconds, 141)
    }

    func testWrongEditionExistingAudioAndStaleSessionFailBeforeProbe() async throws {
        let env = try environment()
        let provider = DownpourProvider(defaults: env.defaults, secrets: DownpourUnusedSecrets(), probe: {
            XCTFail("An unverified recording must not request a media URL.")
            return try downpourResponse($0)
        })
        provider.connectDownloads(env.downloads, store: env.store)
        let different = try savedBook(env.store, source: provider.id, handle: "book-other")
        let existing = try savedBook(env.store)
        let original = AudioTrack(filename: "existing.mp3", title: "Existing", duration: 100)
        existing.tracks = [original]
        existing.positionSeconds = 40
        for saved in [different, existing] {
            let target = DownpourProvider.Target(book: book, targetBookID: saved.id, store: env.store)
            do {
                try await provider.enqueue(book: book, target: target, entry: entry, url: url, session: provider.session)
                XCTFail("A changed target was accepted.")
            } catch { XCTAssertTrue(error is DownloadFailure) }
        }
        let new = DownpourProvider.Target(book: book, targetBookID: nil, store: env.store)
        var playOnly = entry
        playOnly.download = false
        playOnly.play = true
        for (item, session) in [(playOnly, provider.session), (entry, UUID())] {
            do {
                try await provider.enqueue(book: book, target: new, entry: item, url: url, session: session)
                XCTFail("Stale or Play-only evidence was accepted.")
            } catch { XCTAssertTrue(error is DownloadFailure) }
        }
        XCTAssertEqual(existing.tracks, [original])
        XCTAssertEqual(existing.positionSeconds, 40)
        XCTAssertTrue(env.downloads.jobs.isEmpty)
    }

    func testOrdinaryFilePublishesToRestoredTargetAndKeepsOriginalRecordingAndProgress() async throws {
        let env = try environment()
        let saved = try savedBook(env.store)
        let restored = AudioTrack(filename: "", title: "Earlier title", duration: 100)
        saved.tracks = [restored]
        saved.positionSeconds = 1
        XCTAssertTrue(DownpourDelivery.accepts(book, target: saved))
        let provider = DownpourProvider(defaults: env.defaults, secrets: DownpourUnusedSecrets(),
            probe: { try downpourResponse($0, type: "audio/mp4") })
        provider.connectDownloads(env.downloads, store: env.store)
        let target = DownpourProvider.Target(book: book, targetBookID: saved.id, store: env.store)
        let purchased = try XCTUnwrap(URL(string: "https://my.downpour.com/files/full.m4b?sig=fixture"))
        try await provider.enqueue(book: book, target: target, entry: entry, url: purchased, session: provider.session)
        let transfer = try XCTUnwrap(env.transport.starts.first)
        let fixture = try XCTUnwrap(Bundle(for: Self.self).url(forResource: "chapters", withExtension: "m4b"))
        let incoming = env.downloads.inbox.appending(path: UUID().uuidString + ".m4b")
        try FileManager.default.copyItem(at: fixture, to: incoming)
        env.transport.onEvent?(.finished(transfer.token, file: incoming))
        let until = ContinuousClock.now.advanced(by: .seconds(10))
        while env.downloads.jobs.first?.state.isActive == true, ContinuousClock.now < until {
            try await Task.sleep(for: .milliseconds(10))
        }
        XCTAssertEqual(env.downloads.jobs.first?.state, .ready, env.downloads.jobs.first?.errorMessage ?? "")
        XCTAssertEqual(env.store.books.count, 1)
        XCTAssertTrue(env.store.hasAudio(saved))
        XCTAssertEqual(saved.sourceID, "fixture")
        XCTAssertEqual(saved.narrator, "Original narrator")
        XCTAssertEqual(saved.positionSeconds, 1, accuracy: 0.01)
        XCTAssertEqual(env.store.acquisitionSourceID(for: saved.id), "downpour")
        let audio = try XCTUnwrap(env.store.urls(for: saved).first)
        XCTAssertEqual(try Data(contentsOf: audio), try Data(contentsOf: fixture))
        XCTAssertFalse(DownpourDelivery.accepts(book, target: saved))
    }

    func testPartialOrCorruptTrackReferencesAreNeverTreatedAsDeletedAudio() throws {
        let env = try environment()
        let saved = try savedBook(env.store)
        saved.tracks = [AudioTrack(filename: "", title: "Deleted", duration: 4),
                        AudioTrack(filename: "still-present.mp3", title: "Remaining", duration: 4)]
        XCTAssertFalse(DownpourDelivery.accepts(book, target: saved))
        saved.tracksData = Data("invalid".utf8)
        XCTAssertFalse(DownpourDelivery.accepts(book, target: saved))
    }

    func testRestartRequiresFreshOfficialGestureAndReusesDownpourJobAndBook() async throws {
        let env = try environment()
        let first = DownpourProvider(defaults: env.defaults, secrets: DownpourUnusedSecrets(),
            probe: { try downpourResponse($0) })
        first.connectDownloads(env.downloads, store: env.store)
        let target = DownpourProvider.Target(book: book, targetBookID: nil, store: env.store)
        let id = try await first.enqueue(book: book, target: target, entry: entry, url: url, session: first.session)
        let saved = try XCTUnwrap(env.store.books.first)
        XCTAssertEqual(saved.sourceID, "downpour")
        XCTAssertEqual(saved.sourceBookID, book.bookID)
        env.downloads.pause(id: id)
        let transport = DownpourTransferFixture()
        let queue = DownloadStore(library: env.store, defaults: env.defaults, rootURL: env.downloads.root,
            transport: transport, observeSuspension: false, directSecrets: DownpourUnusedSecrets())
        let restarted = DownpourProvider(defaults: env.defaults, secrets: DownpourUnusedSecrets(),
            probe: { try downpourResponse($0) })
        restarted.connectDownloads(queue, store: env.store)
        queue.resolve = { job in
            guard let plan = try await restarted.refreshDownload(job) else { throw DownloadFailure.invalid("Missing provider.") }
            return plan
        }
        await queue.retry(id: id)
        XCTAssertEqual(queue.jobs.first?.state, .failed)
        XCTAssertEqual(queue.jobs.first?.errorMessage, DownpourDelivery.reverify)
        XCTAssertTrue(transport.starts.isEmpty)
        let renewed = try XCTUnwrap(URL(string: "https://downpour.com/audio/renewed.mp3"))
        let selected = DownpourProvider.Target(book: book, targetBookID: saved.id, store: env.store)
        let retried = try await restarted.enqueue(book: book, target: selected, entry: entry, url: renewed, session: restarted.session)
        XCTAssertEqual(retried, id)
        XCTAssertEqual(queue.jobs.count, 1)
        XCTAssertEqual(queue.jobs.first?.libraryRecordID, saved.persistentModelID)
        XCTAssertEqual(transport.starts.first?.url, renewed)
        XCTAssertEqual(env.store.books.count, 1)
    }

    func testRemovingLibraryWhileProbingCannotRecreateAnUnsavedBook() async throws {
        let env = try environment()
        let provider = DownpourProvider(defaults: env.defaults, secrets: DownpourUnusedSecrets(), probe: { url in
            try await MainActor.run { try env.store.removeLibraryData() }
            return try downpourResponse(url)
        })
        provider.connectDownloads(env.downloads, store: env.store)
        let target = DownpourProvider.Target(book: book, targetBookID: nil, store: env.store)
        do {
            try await provider.enqueue(book: book, target: target, entry: entry, url: url, session: provider.session)
            XCTFail("Stale work recreated a removed library.")
        } catch { XCTAssertTrue(error is DownloadFailure) }
        XCTAssertTrue(env.store.books.isEmpty)
        XCTAssertTrue(env.downloads.jobs.isEmpty)
        XCTAssertTrue(env.transport.starts.isEmpty)
    }
}
