import SwiftData
import XCTest
@testable import MyAudiobooks

private final class DirectMemorySecrets: AccountSecretStore, @unchecked Sendable {
    private let lock = NSLock()
    private var values: [String: Data] = [:]
    func read(account: String) throws -> Data? { lock.withLock { values[account] } }
    func write(_ data: Data, account: String) throws { lock.withLock { values[account] = data } }
    func remove(account: String) throws { _ = lock.withLock { values.removeValue(forKey: account) } }
}
private final class DirectIdleTransport: DownloadTransferring, @unchecked Sendable {
    var onEvent: (@Sendable (DownloadTransferEvent) -> Void)?
    var urls: [URL] = []
    private var tokens: [Int: DownloadToken] = [:]
    func start(url: URL, token: DownloadToken, resumeData: Data?, policy: DownloadRedirectPolicy) -> Int {
        urls.append(url); tokens[urls.count] = token; return urls.count
    }
    func cancel(id: Int) {
        if let token = tokens.removeValue(forKey: id) { onEvent?(.failed(token, cancelled: true, resumeData: nil)) }
    }
    func invalidate() {}
}
private actor DirectStreamRecorder: OfflineStreamPreparingService {
    var acquisitions: [StreamAcquisition] = []
    func prepare(acquisition: StreamAcquisition, allowedHosts: Set<String>, workspace: URL, unmeteredOnly: Bool, cancelled: @escaping @Sendable () -> Bool, progress: @escaping @Sendable (Double) -> Void) async throws -> URL {
        acquisitions.append(acquisition)
        try await Task.sleep(for: .seconds(60))
        throw CancellationError()
    }
    func count() -> Int { acquisitions.count }
    func last() -> StreamAcquisition? { acquisitions.last }
}
@MainActor final class DirectDownloadRetryParityTests: XCTestCase {
    private func withLibrary(_ body: (LibraryStore, URL, UserDefaults) async throws -> Void) async throws {
        let root = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        let suite = UUID().uuidString, defaults = UserDefaults(suiteName: suite)!
        defer { defaults.removePersistentDomain(forName: suite); try? FileManager.default.removeItem(at: root) }
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let database = try ModelContainer(for: schema, migrationPlan: LibraryMigrationPlan.self, configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        try await body(LibraryStore(container: database, audioRoot: root.appending(path: "Audio")), root.appending(path: "Downloads"), defaults)
    }
    func testDirectHTTPPauseAndColdResumeBypassCatalogResolverWithoutLeakingURL() async throws {
        try await withLibrary { library, root, defaults in
            let book = try library.createLocalBook(title: "Public domain")
            let secrets = DirectMemorySecrets(), transport = DirectIdleTransport()
            let store = DownloadStore(library: library, defaults: defaults, rootURL: root, transport: transport, observeSuspension: false, directSecrets: secrets)
            store.resolve = { _ in XCTFail("Direct URL must not require a catalog provider"); throw SourceError.unknownSource }
            let url = URL(string: "https://archive.org/download/book/chapter.mp3?token=private-token")!
            let id = try store.enqueueDirect(bookID: book.id, title: book.title, locator: url)
            store.pause(id: id); await store.retry(id: id)
            XCTAssertEqual(transport.urls, [url, url])
            store.pause(id: id)
            let duplicate = try store.enqueueDirect(bookID: book.id, title: book.title, locator: url)
            XCTAssertEqual(duplicate, id)
            XCTAssertEqual(store.jobs.count, 1)
            let nextTransport = DirectIdleTransport()
            let restored = DownloadStore(library: library, defaults: defaults, rootURL: root, transport: nextTransport, observeSuspension: false, directSecrets: secrets)
            restored.resolve = { _ in XCTFail("Cold direct resume must use private locator"); throw SourceError.unknownSource }
            XCTAssertEqual(restored.jobs.first?.acquisitionProvider, "direct")
            await restored.retry(id: id)
            XCTAssertEqual(nextTransport.urls, [url])
            let ledger = try String(contentsOf: root.appending(path: "jobs.json"), encoding: .utf8)
            XCTAssertFalse(ledger.contains("archive.org")); XCTAssertFalse(ledger.contains("private-token"))
            restored.pause(id: id); try restored.delete(id: id)
            XCTAssertNil(try secrets.read(account: id))
        }
    }
    func testDirectHLSAndDASHPauseAndColdResumeRetainManifestKind() async throws {
        for (suffix, kind) in [("m3u8", StreamAcquisition.Kind.hls), ("mpd", .dash)] {
            try await withLibrary { library, root, defaults in
                let book = try library.createLocalBook(title: "Public stream")
                let secrets = DirectMemorySecrets(), recorder = DirectStreamRecorder()
                let store = DownloadStore(library: library, defaults: defaults, rootURL: root, transport: DirectIdleTransport(), observeSuspension: false, streamPreparer: recorder, directSecrets: secrets)
                let url = URL(string: "https://audio.example.com/book.\(suffix)?token=private-token")!
                let id = try store.enqueueDirect(bookID: book.id, title: book.title, locator: url)
                try await wait { await recorder.count() == 1 }
                store.pause(id: id); await store.retry(id: id)
                try await wait { await recorder.count() == 2 }
                store.pause(id: id)
                let restored = DownloadStore(library: library, defaults: defaults, rootURL: root, transport: DirectIdleTransport(), observeSuspension: false, streamPreparer: recorder, directSecrets: secrets)
                restored.resolve = { _ in XCTFail("Direct stream must bypass catalog"); throw SourceError.unknownSource }
                await restored.retry(id: id)
                try await wait { await recorder.count() == 3 }
                let last = await recorder.last()
                XCTAssertEqual(last?.kind, kind); XCTAssertEqual(last?.manifestURL, url)
                XCTAssertEqual(restored.jobs.first?.bookID, book.id)
                restored.pause(id: id)
            }
        }
    }
    func testMissingPrivateLocatorOnColdResumeFailsTruthfullyAndKeepsLibrary() async throws {
        try await withLibrary { library, root, defaults in
            let book = try library.createLocalBook(title: "Book"), secrets = DirectMemorySecrets()
            let store = DownloadStore(library: library, defaults: defaults, rootURL: root, transport: DirectIdleTransport(), observeSuspension: false, directSecrets: secrets)
            let id = try store.enqueueDirect(bookID: book.id, title: book.title, locator: URL(string: "https://audio.example.com/book.mp3")!)
            store.pause(id: id); try secrets.remove(account: id)
            // A warm pause retains a valid in-memory plan. A cold resume must
            // recover its private locator and fail honestly when that is missing.
            let restored = DownloadStore(library: library, defaults: defaults, rootURL: root,
                transport: DirectIdleTransport(), observeSuspension: false, directSecrets: secrets)
            await restored.retry(id: id)
            XCTAssertEqual(restored.jobs.first?.state, .failed)
            XCTAssertTrue(restored.jobs.first?.errorMessage?.contains("Add the link again") == true)
            XCTAssertEqual(library.books.map(\.id), [book.id])
        }
    }
    private func wait(_ condition: () async -> Bool) async throws {
        let limit = Date().addingTimeInterval(2)
        while !(await condition()), Date() < limit { try await Task.sleep(for: .milliseconds(5)) }
        let done = await condition(); XCTAssertTrue(done)
    }
}
