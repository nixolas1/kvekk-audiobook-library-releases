import Foundation
import SwiftData
import XCTest
@testable import MyAudiobooks

private final class ManualTestSecrets: AccountSecretStore, @unchecked Sendable {
    private let lock = NSLock()
    private var values: [String: Data] = [:]
    var count: Int { lock.withLock { values.count } }
    func read(account: String) throws -> Data? { lock.withLock { values[account] } }
    func write(_ data: Data, account: String) throws { lock.withLock { values[account] = data } }
    func remove(account: String) throws { _ = lock.withLock { values.removeValue(forKey: account) } }
}
private final class ManualTestTransport: DownloadTransferring, @unchecked Sendable {
    var onEvent: (@Sendable (DownloadTransferEvent) -> Void)?
    var starts = 0
    func start(url: URL, token: DownloadToken, resumeData: Data?, policy: DownloadRedirectPolicy) -> Int { starts += 1; return starts }
    func cancel(id: Int) {}
    func invalidate() {}
}
@MainActor private final class ManualTestWatcher: DownloadNetworkWatching {
    var snapshot = DownloadNetworkSnapshot(satisfied: true, expensive: false, constrained: false)
    var onChange: ((DownloadNetworkSnapshot) -> Void)?
}
@MainActor final class ManualAudioTests: XCTestCase {
    private struct Setup {
        let library: LibraryStore, defaults: UserDefaults, suite: String, root: URL, secrets: ManualTestSecrets
        func clean() { defaults.removePersistentDomain(forName: suite); try? FileManager.default.removeItem(at: root) }
    }
    private func setup() throws -> Setup {
        let root = URL.temporaryDirectory.appending(path: UUID().uuidString), suite = "manual-audio-" + UUID().uuidString
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let container = try ModelContainer(for: schema, migrationPlan: LibraryMigrationPlan.self, configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        return Setup(library: try LibraryStore(container: container, audioRoot: root.appending(path: "Audio")), defaults: try XCTUnwrap(UserDefaults(suiteName: suite)), suite: suite, root: root, secrets: ManualTestSecrets())
    }
    private func downloads(_ s: Setup, _ transport: ManualTestTransport) -> DownloadStore {
        DownloadStore(library: s.library, defaults: s.defaults, rootURL: s.root.appending(path: "Downloads"), transport: transport, observeSuspension: false,
                      networkPolicy: DownloadNetworkPolicy(read: { false }, write: { _ in }, watcher: ManualTestWatcher()))
    }
    func testManualAndDirectAcquisitionAuthoritiesCannotBeCombined() throws {
        let s = try setup(); defer { s.clean() }
        let book = try s.library.createLocalBook(title: "Separate acquisition authorities")
        let queue = downloads(s, ManualTestTransport())
        let url = URL(string: "https://audio.example/book.mp3")!
        let direct = DirectDownloadAcquisition(locator: url, title: book.title)
        let plan = try direct.plan()
        XCTAssertThrowsError(try queue.enqueue(bookID: book.id, title: book.title,
            files: plan.files, allowedHosts: plan.allowedHosts, manualLocatorID: UUID().uuidString,
            directAcquisition: direct))
        XCTAssertTrue(queue.jobs.isEmpty)
    }
    func testManualLedgerRejectsProviderStreamKind() throws {
        let s = try setup(); defer { s.clean() }
        let queue = downloads(s, ManualTestTransport())
        let manager = ManualAudioStore(secrets: s.secrets, defaults: s.defaults)
        let id = try manager.enqueue(url: "https://audio.example/book.mp3", filename: "", title: "Private audio", author: "", library: s.library, downloads: queue) { _ in }
        queue.pause(id: id)
        let ledger = queue.root.appending(path: "jobs.json")
        var records = try JSONDecoder().decode([DownloadJob].self, from: Data(contentsOf: ledger))
        records[0].streamKind = .hls
        try JSONEncoder().encode(records).write(to: ledger)
        let restored = downloads(s, ManualTestTransport())
        XCTAssertNotNil(restored.errorMessage)
        XCTAssertTrue(restored.jobs.isEmpty)
        XCTAssertTrue(FileManager.default.fileExists(atPath: ledger.path))
    }
    func testPublicHTTPSAndSafeAudioFilenameBoundary() throws {
        XCTAssertEqual(try ManualAudioInput.validate(url: "https://audio.example/download?token=private", filename: "Book.m4b").filename, "Book.m4b")
        for url in ["http://audio.example/book.mp3", "https://127.0.0.1/book.mp3", "https://localhost/book.mp3", "https://u:p@audio.example/book.mp3", "https://audio.example/book.mp3#fragment"] {
            XCTAssertThrowsError(try ManualAudioInput.validate(url: url, filename: "Book.mp3"))
        }
        for filename in ["../Book.mp3", "Folder/Book.mp3", "Book\\chapter.mp3", ".Book.mp3", "playlist.m3u8", "manifest.mpd", "page.html", "Book"] {
            XCTAssertThrowsError(try ManualAudioInput.validate(url: "https://audio.example/download", filename: filename))
        }
        XCTAssertEqual(try ManualAudioInput.validate(url: "https://audio.example/Chapter.mp3?private=1", filename: "").filename, "Chapter.mp3")
    }
    func testColdRetryUsesPrivateLocatorWithoutURLInJobOrPreferences() async throws {
        let s = try setup(); defer { s.clean() }
        let manager = ManualAudioStore(secrets: s.secrets, defaults: s.defaults), first = downloads(s, ManualTestTransport())
        let id = try manager.enqueue(url: "https://audio.example/book.mp3?token=private-token", filename: "", title: "Manual book", author: "Manual author", library: s.library, downloads: first)
        first.pause(id: id)
        let bytes = try Data(contentsOf: first.root.appending(path: "jobs.json")), ledger = String(decoding: bytes, as: UTF8.self)
        XCTAssertFalse(ledger.contains("https://")); XCTAssertFalse(ledger.contains("private-token"))
        XCTAssertFalse(String(describing: s.defaults.dictionaryRepresentation()).contains("private-token"))
        let secondTransport = ManualTestTransport(), reopened = downloads(s, secondTransport)
        let restoredManager = ManualAudioStore(secrets: s.secrets, defaults: s.defaults)
        reopened.resolve = { try restoredManager.plan(job: $0, library: s.library) }
        await reopened.retry(id: id)
        XCTAssertEqual(secondTransport.starts, 1)
        let job = try XCTUnwrap(reopened.jobs.first)
        XCTAssertEqual(job.acquisitionProvider, ManualAudioStore.provider); XCTAssertEqual(job.sourceID, ManualAudioStore.sourceID)
        XCTAssertEqual(try restoredManager.plan(job: job, library: s.library).files.first?.url.query, "token=private-token")
        XCTAssertEqual(s.library.books.count, 1)
    }
    func testExplicitTargetKeepsOriginalProviderIdentityMetadataAndProgressAndRejectsDeletedTarget() throws {
        let s = try setup(); defer { s.clean() }
        let book = try s.library.saveCatalogBook(sourceID: "audible.owned", sourceBookID: "B000000001", title: "Existing book", author: "Writer", summary: "Kept", coverURL: nil, series: "Series #1", narrator: "Existing narrator", releaseDate: nil, durationSeconds: 100, sizeBytes: 42)
        book.positionSeconds = 37; try s.library.context.save()
        let manager = ManualAudioStore(secrets: s.secrets, defaults: s.defaults), queue = downloads(s, ManualTestTransport())
        _ = try manager.enqueue(url: "https://audio.example/book.mp3?token=private", filename: "", title: "Ignored alternate title", author: "Ignored alternate author", targetBookID: book.id, library: s.library, downloads: queue)
        let job = try XCTUnwrap(queue.jobs.first)
        XCTAssertEqual(job.bookID, book.id); XCTAssertEqual(job.sourceID, ManualAudioStore.sourceID)
        XCTAssertEqual(book.sourceID, "audible.owned"); XCTAssertEqual(book.sourceBookID, "B000000001"); XCTAssertEqual(book.positionSeconds, 37)
        XCTAssertEqual(book.title, "Existing book"); XCTAssertEqual(book.summary, "Kept"); XCTAssertEqual(book.narrator, "Existing narrator"); XCTAssertEqual(book.recordingSizeBytes, 42)
        queue.cancelForBook(book.id); try s.library.remove(book, deleteAudio: false)
        XCTAssertThrowsError(try manager.plan(job: job, library: s.library))
        XCTAssertThrowsError(try manager.enqueue(url: "https://audio.example/book.mp3", filename: "", title: "No recreate", author: "", targetBookID: job.bookID, library: s.library, downloads: queue))
        try manager.removeLocatorsForMissingBooks(library: s.library)
        XCTAssertEqual(s.secrets.count, 0); XCTAssertTrue(s.library.books.isEmpty)
    }
    func testRestorationRejectsUnknownProviderAndMalformedManualLocator() throws {
        let s = try setup(); defer { s.clean() }
        let manager = ManualAudioStore(secrets: s.secrets, defaults: s.defaults)
        let queue = downloads(s, ManualTestTransport())
        let id = try manager.enqueue(url: "https://audio.example/book.mp3", filename: "", title: "Manual book", author: "", library: s.library, downloads: queue)
        queue.pause(id: id)
        let ledgerURL = queue.root.appending(path: "jobs.json")
        let original = try Data(contentsOf: ledgerURL)
        for (key, value) in [("acquisitionProvider", "unknown-provider"), ("sourceBookID", "not-a-locator-uuid")] {
            var records = try XCTUnwrap(JSONSerialization.jsonObject(with: original) as? [[String: Any]])
            records[0][key] = value
            try JSONSerialization.data(withJSONObject: records).write(to: ledgerURL, options: .atomic)
            let restored = downloads(s, ManualTestTransport())
            XCTAssertTrue(restored.jobs.isEmpty, "Rejected malformed field: \(key)")
            XCTAssertNotNil(restored.errorMessage)
        }
    }
    func testBlockedNetworkDoesNotSaveBookSecretOrInvokePlaybackMutation() throws {
        let s = try setup(); defer { s.clean() }
        let watcher = ManualTestWatcher(); watcher.snapshot.expensive = true
        let policy = DownloadNetworkPolicy(read: { true }, write: { _ in }, watcher: watcher)
        let transport = ManualTestTransport(), queue = DownloadStore(library: s.library, defaults: s.defaults, rootURL: s.root.appending(path: "Downloads"), transport: transport, observeSuspension: false, networkPolicy: policy)
        let manager = ManualAudioStore(secrets: s.secrets, defaults: s.defaults); var mutatedPlayback = false
        XCTAssertThrowsError(try manager.enqueue(url: "https://audio.example/book.mp3", filename: "", title: "Blocked", author: "", library: s.library, downloads: queue) { _ in mutatedPlayback = true })
        XCTAssertFalse(mutatedPlayback); XCTAssertTrue(s.library.books.isEmpty); XCTAssertEqual(s.secrets.count, 0); XCTAssertEqual(transport.starts, 0)
    }
}
