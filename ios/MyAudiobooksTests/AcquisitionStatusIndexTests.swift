import XCTest
import SwiftData
@testable import MyAudiobooks

final class AcquisitionStatusIndexTests: XCTestCase {
    private func book(_ source: String, _ id: String, _ title: String = "Example", _ author: String = "Author") -> SourceBook {
        SourceBook(sourceID: source, bookID: id, title: title, author: author, summary: "", coverURL: nil, series: nil, narrator: nil, releaseDate: nil, durationSeconds: 0, sizeBytes: 0, price: nil, availability: nil, tags: [])
    }
    func testExactRecordingDoesNotBlockAnotherEdition() {
        let first = book("archive", "edition-one")
        let index = AcquisitionStatusIndex(entries: [.init(book: first, route: .download(jobID: "job", bookID: "saved"))])
        XCTAssertEqual(index.route(for: first), .download(jobID: "job", bookID: "saved"))
        XCTAssertNil(index.route(for: book("archive", "edition-two")))
    }
    func testMetadataFallbackRequiresUniqueKnownAuthorWork() {
        let first = book("archive", "one")
        let metadata = book("goodreads", "metadata")
        let index = AcquisitionStatusIndex(entries: [.init(book: first, route: .listen(bookID: "saved"))])
        XCTAssertEqual(index.route(for: metadata, metadataOnly: true), .listen(bookID: "saved"))
        XCTAssertNil(index.route(for: book("goodreads", "other", "Example", "Different Author"), metadataOnly: true))
        let ambiguous = AcquisitionStatusIndex(entries: [.init(book: first, route: .listen(bookID: "one")), .init(book: book("archive", "two"), route: .listen(bookID: "two"))])
        XCTAssertNil(ambiguous.route(for: metadata, metadataOnly: true))
    }
    func testPlayableRecordWinsOverHistoricalTransfer() {
        let seed = book("archive", "one")
        let index = AcquisitionStatusIndex(entries: [.init(book: seed, route: .listen(bookID: "saved")), .init(book: seed, route: .torrent(jobID: "old", bookID: "saved"))])
        XCTAssertEqual(index.route(for: seed), .listen(bookID: "saved"))
        XCTAssertEqual(index.route(for: book("goodreads", "metadata"), metadataOnly: true), .listen(bookID: "saved"))
    }
    func testBulkSelectionExcludesUnsupportedEmptyAndStaleFiles() {
        let files = [NativeTorrentFile(index: 0, path: "one.m4b", bytes: 100),
                     NativeTorrentFile(index: 1, path: "two.ogg", bytes: 200),
                     NativeTorrentFile(index: 2, path: "notes.txt", bytes: 100),
                     NativeTorrentFile(index: 3, path: "empty.mp3", bytes: 0)]
        XCTAssertEqual(TorrentAudioSelection.eligible(files), [0, 1])
        XCTAssertEqual(TorrentAudioSelection.sanitized([1, 2, 99], files: files), [1])
        XCTAssertEqual(TorrentAudioSelection.sanitized([], files: files), [])
    }
    func testAudibleMarketplaceMustMatch() {
        var us = book("audible", "ASIN"); us.sourceMarketplace = "us"
        var uk = book("audible.catalog", "ASIN"); uk.sourceMarketplace = "uk"
        let index = AcquisitionStatusIndex(entries: [.init(book: us, route: .listen(bookID: "us"))])
        XCTAssertNil(index.route(for: uk))
    }

}

private actor IndexIdleTorrentEngine: NativeTorrentEngineProtocol {
    func fetchMetadata(magnet: String, directory: URL, timeoutSeconds: Int) async throws -> NativeTorrentMetadata { throw NativeTorrentError.metadataTimeout }
    func download(metadata: NativeTorrentMetadata, magnet: String, infoHash: String, directory: URL, resumeURL: URL, selected: Set<Int>, generation: UUID, onProgress: @escaping @Sendable (NativeTorrentProgress) -> Void) async throws -> [NativeTorrentFile] { throw NativeTorrentError.failed }
    func cancel() async {}
}
@MainActor final class AcquisitionStatusSnapshotTests: XCTestCase {
    func testMissingAndEmptyAudioNeverBecomesListenAndFileRepairRefreshes() async throws {
        let root = URL.temporaryDirectory.appending(path: UUID().uuidString)
        let suite = UUID().uuidString, defaults = UserDefaults(suiteName: suite)!
        defer { defaults.removePersistentDomain(forName: suite); try? FileManager.default.removeItem(at: root) }
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let database = try ModelContainer(for: schema, migrationPlan: LibraryMigrationPlan.self, configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        let library = try LibraryStore(container: database, audioRoot: root.appending(path: "Audio"))
        let book = try library.createLocalBook(title: "Public Domain")
        book.tracks = [AudioTrack(filename: "one.m4b", title: "One", duration: 1)]
        let downloads = DownloadStore(library: library, defaults: defaults, rootURL: root.appending(path: "Downloads"), observeSuspension: false)
        let torrents = NativeTorrentStore(library: library, defaults: defaults, rootURL: root.appending(path: "Torrents"), observeSuspension: false, engineFactory: { IndexIdleTorrentEngine() })
        let seed = SourceBook(libraryBook: book)
        var index = await AcquisitionStatusIndex.snapshot(library: library, downloads: downloads, torrents: torrents)
        XCTAssertNil(index.route(for: seed))
        let directory = library.audioRoot.appending(path: book.id)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let file = directory.appending(path: "one.m4b")
        try Data().write(to: file)
        index = await AcquisitionStatusIndex.snapshot(library: library, downloads: downloads, torrents: torrents)
        XCTAssertNil(index.route(for: seed))
        try Data([1, 2, 3]).write(to: file)
        index = await AcquisitionStatusIndex.snapshot(library: library, downloads: downloads, torrents: torrents)
        XCTAssertEqual(index.route(for: seed), .listen(bookID: book.id))
        try FileManager.default.removeItem(at: file)
        index = await AcquisitionStatusIndex.snapshot(library: library, downloads: downloads, torrents: torrents)
        XCTAssertNil(index.route(for: seed))
    }
}
