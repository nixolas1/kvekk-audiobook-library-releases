import SwiftData
import XCTest
@testable import MyAudiobooks

private struct BookActionSecrets: AccountSecretStore {
    func read(account: String) throws -> Data? { nil }
    func write(_ data: Data, account: String) throws {}
    func remove(account: String) throws {}
}
private final class BookActionTransfer: DownloadTransferring, @unchecked Sendable {
    var onEvent: (@Sendable (DownloadTransferEvent) -> Void)?
    var count = 0
    func start(url: URL, token: DownloadToken, resumeData: Data?, policy: DownloadRedirectPolicy) -> Int { count += 1; return count }
    func cancel(id: Int) {}
    func invalidate() {}
}
private actor BookActionTorrent: NativeTorrentEngineProtocol {
    func fetchMetadata(magnet: String, directory: URL, timeoutSeconds: Int) async throws -> NativeTorrentMetadata { throw NativeTorrentError.unavailable }
    func download(metadata: NativeTorrentMetadata, magnet: String, infoHash: String, directory: URL, resumeURL: URL, selected: Set<Int>, generation: UUID,
                  onProgress: @escaping @Sendable (NativeTorrentProgress) -> Void) async throws -> [NativeTorrentFile] { throw NativeTorrentError.unavailable }
    func cancel() async {}
}

@MainActor final class BookActionCoordinatorTests: XCTestCase {
    private struct Fixture {
        let root: URL; let library: LibraryStore; let player: PlaybackService; let downloads: DownloadStore
        let transport: BookActionTransfer
        let torrents: NativeTorrentStore; let cloud: TorBoxTransferStore
        let defaults: UserDefaults; let suite: String
        @MainActor func cleanup() { player.stop(); defaults.removePersistentDomain(forName: suite); try? FileManager.default.removeItem(at: root) }
    }
    private func fixture() throws -> Fixture {
        let root = URL.temporaryDirectory.appending(path: UUID().uuidString), suite = "book-actions." + UUID().uuidString
        let defaults = UserDefaults(suiteName: suite)!
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let container = try ModelContainer(for: schema, migrationPlan: LibraryMigrationPlan.self,
            configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        let library = try LibraryStore(container: container, audioRoot: root.appending(path: "Audio"))
        let player = PlaybackService(defaults: defaults)
        let transport = BookActionTransfer()
        let downloads = DownloadStore(library: library, defaults: defaults, rootURL: root.appending(path: "Downloads"), transport: transport, observeSuspension: false)
        let torrents = NativeTorrentStore(library: library, defaults: defaults, rootURL: root.appending(path: "Torrents"), observeSuspension: false, engineFactory: { BookActionTorrent() })
        let account = TorBoxAccountService(secrets: BookActionSecrets(), defaults: defaults, api: FixtureTorBoxAPI())
        let cloud = TorBoxTransferStore(account: account, library: library, defaults: defaults, rootURL: root.appending(path: "Cloud"))
        return Fixture(root: root, library: library, player: player, downloads: downloads, transport: transport, torrents: torrents, cloud: cloud, defaults: defaults, suite: suite)
    }
    private func book(_ fixture: Fixture, id: String, author: String = "Writer", series: String? = "Saga #1") throws -> LibraryBook {
        try fixture.library.saveCatalogBook(sourceID: "fixture", sourceBookID: id, title: id, author: author, summary: "", coverURL: nil,
            series: series, narrator: nil, releaseDate: nil, durationSeconds: 0, sizeBytes: 0)
    }
    private func perform(_ action: BookMutation, ids: [String], fixture: Fixture) throws -> Int {
        try BookActionCoordinator.perform(action, bookIDs: ids, library: fixture.library, player: fixture.player, downloads: fixture.downloads, torrents: fixture.torrents, cloud: fixture.cloud)
    }
    func testBatchCompletionEmitsOnlySuccessfullyPersistedProgressAndDoesNotToggleAlreadyFinishedBooks() async throws {
        let f = try fixture(); defer { f.cleanup() }
        let transport = try ABSFixtureTransport([["id": "reader", "permissions": [:]],
            ["libraries": [["id": "lib", "name": "Books", "mediaType": "book"]]]])
        let service = AudiobookshelfService(library: f.library, secrets: ABSFixtureSecrets(),
            root: f.root.appending(path: "Server"), transport: transport)
        await service.connect(endpoint: "https://books.example/abs/", username: "", password: "", apiKey: "fixture")
        try service.selectLibrary("lib")
        func mapped(_ id: String) throws -> LibraryBook {
            try service.importItem(AudiobookshelfItem(id: id, libraryID: "lib", title: id, author: "Writer",
                narrator: "", summary: "", series: nil, duration: 60, bytes: 100,
                tracks: [AudiobookshelfTrack(index: 0, title: "Audio", reference: "/abs/audio.mp3", duration: 60, offset: 0, inode: id)]))
        }
        let first = try mapped("one"), second = try mapped("two"), last = try mapped("three")
        try f.library.setLibraryFinished(second, true)
        let progress = AudiobookshelfProgressOutbox(service: service, defaults: f.defaults)
        progress.setActive(false)
        func apply(_ action: BookMutation, ids: [String]) throws {
            try BookActionCoordinator.perform(action, bookIDs: ids, library: f.library, player: f.player, downloads: f.downloads,
                torrents: f.torrents, cloud: f.cloud, progress: progress)
        }
        XCTAssertThrowsError(try apply(.finished, ids: [first.id, second.id, "removed", last.id])) {
            XCTAssertEqual(($0 as? BookBatchActionError)?.completed, 2)
        }
        XCTAssertTrue(first.finished && second.finished)
        XCTAssertFalse(last.finished)
        XCTAssertEqual(progress.pending.map(\.bookID), [first.id])
        XCTAssertTrue(try XCTUnwrap(progress.pending.first).finished)
        try apply(.unread, ids: [first.id, second.id, last.id])
        XCTAssertEqual(Set(progress.pending.map(\.bookID)), [first.id, second.id])
        XCTAssertTrue(progress.pending.allSatisfy { !$0.finished && $0.listened == 0 })
        XCTAssertFalse(first.finished || second.finished || last.finished)
    }
    func testSeriesMembershipUsesAllBooksAndCompleteAuthorIdentity() throws {
        let f = try fixture(); defer { f.cleanup() }
        let first = try book(f, id: "first", author: "Writer A and Writer B")
        let second = try book(f, id: "second", author: "Writer B, Writer A", series: "Saga #2")
        _ = try book(f, id: "other", author: "Writer A", series: "Saga #3")
        let standalone = try book(f, id: "standalone", series: nil)
        XCTAssertEqual(Set(BookActionCoordinator.seriesMembers(of: first, in: f.library.books).map(\.id)), [first.id, second.id])
        XCTAssertEqual(BookActionCoordinator.seriesMembers(of: standalone, in: f.library.books).map(\.id), [standalone.id])
        first.positionSeconds = 12; second.positionSeconds = 23
        XCTAssertEqual(try perform(.finished, ids: [first.id, second.id, first.id], fixture: f), 2)
        XCTAssertTrue(first.finished && second.finished)
        XCTAssertEqual(first.positionSeconds, 12); XCTAssertEqual(second.positionSeconds, 23)
        _ = try perform(.unread, ids: [first.id, second.id], fixture: f)
        XCTAssertFalse(first.finished || second.finished); XCTAssertEqual(second.positionSeconds, 23)
    }
    func testDeleteAudioStopsAffectedPlaybackCancelsItsProducerAndKeepsBookHistoryOriginalAndUnrelatedTransfer() async throws {
        let f = try fixture(); defer { f.cleanup() }
        let first = try book(f, id: "first"), second = try book(f, id: "second")
        let source = try XCTUnwrap(Bundle(for: Self.self).url(forResource: "tone", withExtension: "m4b", subdirectory: "Playback")
            ?? Bundle(for: Self.self).url(forResource: "tone", withExtension: "m4b"))
        let original = f.root.appending(path: "Original.m4b")
        try FileManager.default.createDirectory(at: f.root, withIntermediateDirectories: true)
        let bytes = try Data(contentsOf: source); try bytes.write(to: original)
        await f.library.importAudio([original], relinkBookID: first.id)
        XCTAssertTrue(f.library.hasAudio(first))
        first.positionSeconds = 0.5
        let mark = try f.library.addBookmark(bookID: first.id, trackIndex: 0, positionSeconds: 0.25)
        try f.player.load(bookID: first.id, title: first.title, urls: f.library.urls(for: first), positionSeconds: 0.5)
        let files = [DownloadFile(url: URL(string: "https://audio.example.org/tone.m4b")!, filename: "tone.m4b")]
        let affected = try f.downloads.enqueue(bookID: first.id, title: first.title, files: files, allowedHosts: ["audio.example.org"])
        let unrelated = try f.downloads.enqueue(bookID: second.id, title: second.title, files: files, allowedHosts: ["audio.example.org"])
        XCTAssertEqual(try perform(.deleteAudio, ids: [first.id], fixture: f), 1)
        XCTAssertNil(f.player.currentBookID); XCTAssertFalse(f.library.hasAudio(first))
        XCTAssertEqual(f.library.books.count, 2); XCTAssertEqual(first.positionSeconds, 0.5)
        XCTAssertEqual(f.library.bookmarks(for: first.id).first?.id, mark.id)
        XCTAssertEqual(try Data(contentsOf: original), bytes)
        XCTAssertEqual(f.downloads.jobs.first { $0.id == affected }?.state, .cancelled)
        XCTAssertEqual(f.downloads.jobs.first { $0.id == unrelated }?.state, .downloading)
    }
    func testIndexHidesCompletedHTTPJobAfterVerifiedDeletionButKeepsMissingFileRecovery() async throws {
        let f = try fixture(); defer { f.cleanup() }
        let saved = try book(f, id: "verified")
        let source = try XCTUnwrap(Bundle(for: Self.self).url(forResource: "tone", withExtension: "m4b", subdirectory: "Playback")
            ?? Bundle(for: Self.self).url(forResource: "tone", withExtension: "m4b"))
        let file = DownloadFile(url: URL(string: "https://audio.example.org/tone.m4b")!, filename: "tone.m4b")
        let jobID = try f.downloads.enqueue(bookID: saved.id, title: saved.title, files: [file], allowedHosts: ["audio.example.org"])
        let job = try XCTUnwrap(f.downloads.jobs.first { $0.id == jobID })
        let inbox = f.downloads.inbox.appending(path: UUID().uuidString + ".m4b")
        try FileManager.default.copyItem(at: source, to: inbox)
        let token = DownloadToken(jobID: jobID, generation: job.generation, fileIndex: 0)
        f.transport.onEvent?(.finished(token, file: inbox))
        let deadline = ContinuousClock.now.advanced(by: .seconds(5))
        while f.downloads.jobs.first?.state != .ready && ContinuousClock.now < deadline {
            try await Task.sleep(for: .milliseconds(10))
        }
        let ready = try XCTUnwrap(f.downloads.jobs.first { $0.id == jobID && $0.state == .ready })
        let recorded = try XCTUnwrap(f.library.urls(for: saved).first)
        var index = await AcquisitionStatusIndex.snapshot(library: f.library, downloads: f.downloads, torrents: f.torrents)
        XCTAssertEqual(index.route(for: saved.sourceSeed, targetBookID: saved.id), .listen(bookID: saved.id))
        try FileManager.default.removeItem(at: recorded)
        XCTAssertTrue(ready.isVisible(in: f.library))
        index = await AcquisitionStatusIndex.snapshot(library: f.library, downloads: f.downloads, torrents: f.torrents)
        XCTAssertEqual(index.route(for: saved.sourceSeed, targetBookID: saved.id), .download(jobID: jobID, bookID: saved.id))
        try FileManager.default.copyItem(at: source, to: recorded)
        try f.library.remove(saved, deleteAudio: true)
        XCTAssertFalse(ready.isVisible(in: f.library))
        index = await AcquisitionStatusIndex.snapshot(library: f.library, downloads: f.downloads, torrents: f.torrents)
        XCTAssertNil(index.route(for: saved.sourceSeed, targetBookID: saved.id))
    }

    func testSupportRequiresSuccessfulABBAttachmentAndDoesNotSurviveLocalRelink() async throws {
        let f = try fixture(); defer { f.cleanup() }
        let saved = try f.library.saveCatalogBook(sourceID: "audiobookbay", sourceBookID: "chrysalis-1",
            title: "Chrysalis", author: "RinoZ", summary: "", coverURL: nil, series: "Chrysalis #1",
            narrator: nil, releaseDate: nil, durationSeconds: 0, sizeBytes: 0)
        let original = try XCTUnwrap(Bundle(for: Self.self).url(forResource: "tone", withExtension: "m4b", subdirectory: "Playback")
            ?? Bundle(for: Self.self).url(forResource: "tone", withExtension: "m4b"))
        let file = DownloadedAudioFile(url: original, title: "One", filename: original.lastPathComponent)
        func eligible() -> Bool {
            BookSupport.eligible(finished: saved.finished, feedback: "liked", acquisitionSourceID: f.library.acquisitionSourceID(for: saved.id))
        }
        try BookActionCoordinator.toggleFinished(saved, library: f.library, player: f.player, progress: nil)
        XCTAssertTrue(saved.finished)
        XCTAssertFalse(eligible(), "A source listing alone proves no acquisition")
        try await f.library.attachDownloadedAudio([file], to: saved.id, acquisitionBook: saved.sourceSeed) { true }
        XCTAssertTrue(f.library.hasAudio(saved))
        if !saved.finished { try BookActionCoordinator.toggleFinished(saved, library: f.library, player: f.player, progress: nil) }
        XCTAssertTrue(eligible())
        try BookActionCoordinator.toggleFinished(saved, library: f.library, player: f.player, progress: nil)
        XCTAssertFalse(eligible())
        await f.library.importAudio([original], relinkBookID: saved.id)
        XCTAssertTrue(f.library.hasAudio(saved))
        XCTAssertNil(f.library.acquisitionSourceID(for: saved.id))
        XCTAssertFalse(eligible())
    }
    func testPartialBatchFailureReportsProgressAndInvalidatesAllSelectedProducersFirst() throws {
        let f = try fixture(); defer { f.cleanup() }
        let first = try book(f, id: "first"), last = try book(f, id: "last")
        let file = DownloadFile(url: URL(string: "https://audio.example.org/tone.m4b")!, filename: "tone.m4b")
        _ = try f.downloads.enqueue(bookID: last.id, title: last.title, files: [file], allowedHosts: ["audio.example.org"])
        do {
            _ = try perform(.removeLibrary, ids: [first.id, "missing", last.id], fixture: f)
            XCTFail("The missing record must be reported, not silently skipped")
        } catch let error as BookBatchActionError {
            XCTAssertEqual(error.completed, 1); XCTAssertEqual(error.remaining, 2)
        }
        XCTAssertFalse(f.library.books.contains { $0.id == first.id }); XCTAssertTrue(f.library.books.contains { $0.id == last.id })
        XCTAssertEqual(f.downloads.jobs.first?.state, .cancelled, "All selected producers invalidate before the first mutation")
    }
}
