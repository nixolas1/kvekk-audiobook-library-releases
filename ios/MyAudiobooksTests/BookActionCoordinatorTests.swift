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
        let downloads = DownloadStore(library: library, defaults: defaults, rootURL: root.appending(path: "Downloads"), transport: BookActionTransfer(), observeSuspension: false)
        let torrents = NativeTorrentStore(library: library, defaults: defaults, rootURL: root.appending(path: "Torrents"), observeSuspension: false, engineFactory: { BookActionTorrent() })
        let account = TorBoxAccountService(secrets: BookActionSecrets(), defaults: defaults, api: FixtureTorBoxAPI())
        let cloud = TorBoxTransferStore(account: account, library: library, defaults: defaults, rootURL: root.appending(path: "Cloud"))
        return Fixture(root: root, library: library, player: player, downloads: downloads, torrents: torrents, cloud: cloud, defaults: defaults, suite: suite)
    }
    private func book(_ fixture: Fixture, id: String, author: String = "Writer", series: String? = "Saga #1") throws -> LibraryBook {
        try fixture.library.saveCatalogBook(sourceID: "fixture", sourceBookID: id, title: id, author: author, summary: "", coverURL: nil,
            series: series, narrator: nil, releaseDate: nil, durationSeconds: 0, sizeBytes: 0)
    }
    private func perform(_ action: BookMutation, ids: [String], fixture: Fixture) throws -> Int {
        try BookActionCoordinator.perform(action, bookIDs: ids, library: fixture.library, player: fixture.player, downloads: fixture.downloads, torrents: fixture.torrents, cloud: fixture.cloud)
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
        let source = try XCTUnwrap(Bundle(for: Self.self).url(forResource: "tone", withExtension: "m4b"))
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
