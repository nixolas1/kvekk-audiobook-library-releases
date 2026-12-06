import AVFoundation
import SwiftData
import XCTest
@testable import MyAudiobooks

@MainActor private final class GeneralNetworkWatcher: DownloadNetworkWatching {
    var snapshot = DownloadNetworkSnapshot(satisfied: true, expensive: false, constrained: false)
    var onChange: ((DownloadNetworkSnapshot) -> Void)?
    func expensive(_ value: Bool) { snapshot.expensive = value; onChange?(snapshot) }
}
private final class GeneralNetworkTransport: DownloadTransferring, @unchecked Sendable {
    var onEvent: (@Sendable (DownloadTransferEvent) -> Void)?
    struct Start { let token: DownloadToken; let resumeData: Data? }
    var starts: [Start] = [], modes: [Bool] = [], cancellations = 0
    func setUnmeteredOnly(_ value: Bool) { modes.append(value) }
    func start(url: URL, token: DownloadToken, resumeData: Data?, policy: DownloadRedirectPolicy) -> Int {
        starts.append(Start(token: token, resumeData: resumeData)); return starts.count
    }
    func cancel(id: Int) {
        cancellations += 1
        if starts.indices.contains(id - 1) { onEvent?(.failed(starts[id - 1].token, cancelled: true, resumeData: Data("resume".utf8))) }
    }
    func invalidate() {}
}
private actor BlockedNetworkTorrentEngine: NativeTorrentEngineProtocol {
    func fetchMetadata(magnet: String, directory: URL, timeoutSeconds: Int) async throws -> NativeTorrentMetadata { throw NativeTorrentError.failed }
    func download(metadata: NativeTorrentMetadata, magnet: String, infoHash: String, directory: URL, resumeURL: URL, selected: Set<Int>, generation: UUID, onProgress: @escaping @Sendable (NativeTorrentProgress) -> Void) async throws -> [NativeTorrentFile] { throw NativeTorrentError.failed }
    func cancel() async {}
}
@MainActor final class GeneralDownloadNetworkTests: XCTestCase {
    private func setup() throws -> (LibraryStore, LibraryBook, UserDefaults, String, URL) {
        let root = URL.temporaryDirectory.appending(path: UUID().uuidString)
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let container = try ModelContainer(for: schema, migrationPlan: LibraryMigrationPlan.self, configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        let library = try LibraryStore(container: container, audioRoot: root.appending(path: "Audio"))
        let book = try library.saveCatalogBook(sourceID: "fixture", sourceBookID: "recording", title: "Original", author: "Writer", summary: "", coverURL: nil, series: nil, narrator: nil, releaseDate: nil, durationSeconds: 0, sizeBytes: 0)
        let suite = "general-download-network-" + UUID().uuidString
        return (library, book, try XCTUnwrap(UserDefaults(suiteName: suite)), suite, root)
    }
    private var files: [DownloadFile] { [DownloadFile(url: URL(string: "https://audio.example/one.wav")!, filename: "one.wav", title: "One"), DownloadFile(url: URL(string: "https://audio.example/two.wav")!, filename: "two.wav", title: "Two")] }
    private func wait(_ predicate: () -> Bool) async throws {
        let deadline = Date().addingTimeInterval(5)
        while !predicate() && Date() < deadline { try await Task.sleep(for: .milliseconds(10)) }
        guard predicate() else {
            XCTFail("The expected download prerequisite did not complete.")
            throw NSError(domain: "GeneralNetworkTestTimeout", code: 1)
        }
    }
    func testBlockedEnqueueAndRetryNeverStartOrResolveAndRequireManualResume() async throws {
        let (library, book, defaults, suite, root) = try setup(); defer { defaults.removePersistentDomain(forName: suite); try? FileManager.default.removeItem(at: root) }
        try library.updatePortablePreferences(unmeteredOnly: true)
        let watcher = GeneralNetworkWatcher(); watcher.expensive(true)
        let policy = DownloadNetworkPolicy(library: library, watcher: watcher), transport = GeneralNetworkTransport()
        let downloads = DownloadStore(library: library, defaults: defaults, rootURL: root.appending(path: "Downloads"), transport: transport, observeSuspension: false, networkPolicy: policy)
        XCTAssertThrowsError(try policy.requireTransferAllowed())
        let id = try downloads.enqueue(bookID: book.id, title: book.title, files: files, allowedHosts: ["audio.example"])
        var resolutions = 0
        downloads.resolve = { _ in resolutions += 1; return DownloadPlan(files: self.files, allowedHosts: ["audio.example"]) }
        await downloads.retry(id: id)
        XCTAssertEqual(downloads.jobs.first?.state, .paused); XCTAssertTrue(transport.starts.isEmpty); XCTAssertEqual(resolutions, 0)
        watcher.expensive(false); XCTAssertNoThrow(try policy.requireTransferAllowed()); XCTAssertTrue(transport.starts.isEmpty)
        await downloads.retry(id: id)
        XCTAssertEqual(transport.starts.count, 1); XCTAssertEqual(resolutions, 0, "Explicit resume reuses the retained validated plan"); XCTAssertEqual(transport.modes.last, true)
    }
    func testCostlyTransitionKeepsCompletedChapterAndResumeWithoutNewLicenseResolution() async throws {
        let (library, book, defaults, suite, root) = try setup(); defer { defaults.removePersistentDomain(forName: suite); try? FileManager.default.removeItem(at: root) }
        try library.updatePortablePreferences(unmeteredOnly: true)
        let watcher = GeneralNetworkWatcher(), policy = DownloadNetworkPolicy(library: library, watcher: watcher), transport = GeneralNetworkTransport()
        let downloads = DownloadStore(library: library, defaults: defaults, rootURL: root.appending(path: "Downloads"), transport: transport, observeSuspension: false, networkPolicy: policy)
        let id = try downloads.enqueue(bookID: book.id, title: book.title, files: files, allowedHosts: ["audio.example"])
        let audio = downloads.inbox.appending(path: "fixture.wav")
        let format = try XCTUnwrap(AVAudioFormat(standardFormatWithSampleRate: 8_000, channels: 1))
        let buffer = try XCTUnwrap(AVAudioPCMBuffer(pcmFormat: format, frameCapacity: 8_000)); buffer.frameLength = 8_000
        try XCTUnwrap(buffer.floatChannelData)[0].update(repeating: 0, count: 8_000)
        // AVAudioFile finalizes the WAV header on close; release the writer before
        // handing this finished-transfer fixture to the production validator.
        func writeFixture() throws {
            let writer = try AVAudioFile(forWriting: audio, settings: format.settings, commonFormat: .pcmFormatFloat32, interleaved: false)
            try writer.write(from: buffer)
        }
        try writeFixture()
        let fixtureBytes = try await DownloadAudioValidator.shared.validate(audio, expectedBytes: nil)
        XCTAssertGreaterThan(fixtureBytes, 0)
        transport.onEvent?(.finished(transport.starts[0].token, file: audio))
        try await wait { transport.starts.count == 2 }
        watcher.expensive(true)
        try await wait { downloads.jobs.first?.state == .paused }
        await Task.yield()
        XCTAssertEqual(downloads.jobs.first?.completedFiles, 1); XCTAssertEqual(transport.cancellations, 1)
        var resolutions = 0; downloads.resolve = { _ in resolutions += 1; return DownloadPlan(files: self.files, allowedHosts: ["audio.example"]) }
        watcher.expensive(false); XCTAssertEqual(transport.starts.count, 2)
        await downloads.retry(id: id)
        XCTAssertEqual(resolutions, 0); XCTAssertEqual(transport.starts.count, 3)
        XCTAssertEqual(transport.starts.last?.resumeData, Data("resume".utf8)); XCTAssertEqual(downloads.jobs.first?.completedFiles, 1)
    }
    func testPortablePreferenceRefreshFansOutToHTTPAndTorrentAndObserversCanDetach() async throws {
        let (library, book, defaults, suite, root) = try setup(); defer { defaults.removePersistentDomain(forName: suite); try? FileManager.default.removeItem(at: root) }
        let watcher = GeneralNetworkWatcher(), policy = DownloadNetworkPolicy(library: library, watcher: watcher), transport = GeneralNetworkTransport()
        let downloads = DownloadStore(library: library, defaults: defaults, rootURL: root.appending(path: "Downloads"), transport: transport, observeSuspension: false, networkPolicy: policy)
        let torrents = NativeTorrentStore(library: library, defaults: defaults, rootURL: root.appending(path: "Torrents"), observeSuspension: false, networkPolicy: policy, engineFactory: { BlockedNetworkTorrentEngine() })
        XCTAssertTrue(downloads.networkPolicy === torrents.networkPolicy)
        _ = try downloads.enqueue(bookID: book.id, title: book.title, files: files, allowedHosts: ["audio.example"])
        var notifications = 0; let token = policy.observeBlockedChange { notifications += 1 }
        // This is the same persisted preference mutated by portable backup restore.
        try library.updatePortablePreferences(unmeteredOnly: true); policy.refreshFromPortableSettings(); watcher.expensive(true)
        XCTAssertEqual(downloads.jobs.first?.state, .paused); XCTAssertEqual(policy.mode, .unmetered); XCTAssertGreaterThan(notifications, 0)
        let id = try await torrents.start(bookID: book.id, title: book.title, magnet: "magnet:?xt=urn:btih:" + String(repeating: "a", count: 40))
        XCTAssertEqual(torrents.jobs.first { $0.id == id }?.state, .paused)
        policy.removeObserver(token); let before = notifications; watcher.expensive(false); XCTAssertEqual(notifications, before)
    }
    func testProductionOrdinaryResumeSessionsAndRedirectRequestsEnforceNetworkChoice() throws {
        let restricted = GuardedDownloadTransport.configuration(unmeteredOnly: true)
        XCTAssertFalse(restricted.allowsCellularAccess); XCTAssertFalse(restricted.allowsExpensiveNetworkAccess)
        let ordinary = GuardedDownloadTransport.configuration(unmeteredOnly: false)
        XCTAssertTrue(ordinary.allowsCellularAccess); XCTAssertTrue(ordinary.allowsExpensiveNetworkAccess)
        var request = URLRequest(url: URL(string: "https://audio.example/recording")!); request.setValue("secret", forHTTPHeaderField: "Authorization")
        let redirected = try DownloadURLPolicy.redirected(request, count: 1)
        let safe = GuardedDownloadTransport.restricted(redirected, unmeteredOnly: true)
        XCTAssertFalse(safe.allowsCellularAccess); XCTAssertFalse(safe.allowsExpensiveNetworkAccess); XCTAssertNil(safe.value(forHTTPHeaderField: "Authorization"))
    }
    func testHTTPRemainingTimeUsesCurrentFileAndResetsOnPauseResume() async throws {
        let (library, book, defaults, suite, root) = try setup(); defer { defaults.removePersistentDomain(forName: suite); try? FileManager.default.removeItem(at: root) }
        let watcher = GeneralNetworkWatcher(), policy = DownloadNetworkPolicy(library: library, watcher: watcher), transport = GeneralNetworkTransport()
        var now = 0.0
        let downloads = DownloadStore(library: library, defaults: defaults, rootURL: root.appending(path: "Downloads"), transport: transport, observeSuspension: false, networkPolicy: policy, progressClock: { now })
        let id = try downloads.enqueue(bookID: book.id, title: book.title, files: files, allowedHosts: ["audio.example"])
        transport.onEvent?(.progress(transport.starts[0].token, received: 100, expected: 1000))
        try await wait { downloads.jobs.first?.receivedBytes == 100 }
        XCTAssertNil(downloads.estimatedRemainingSeconds(id: id))
        now = 2; transport.onEvent?(.progress(transport.starts[0].token, received: 300, expected: 1000))
        try await wait { downloads.jobs.first?.receivedBytes == 300 }
        XCTAssertEqual(downloads.estimatedRemainingSeconds(id: id), 7)
        now = 17; XCTAssertNil(downloads.estimatedRemainingSeconds(id: id))
        downloads.pause(id: id); XCTAssertNil(downloads.estimatedRemainingSeconds(id: id))
        await Task.yield(); await downloads.retry(id: id)
        now = 20; transport.onEvent?(.progress(transport.starts.last!.token, received: 400, expected: 1000))
        try await wait { downloads.jobs.first?.receivedBytes == 400 }
        XCTAssertNil(downloads.estimatedRemainingSeconds(id: id))
        now = 22; transport.onEvent?(.progress(transport.starts.last!.token, received: 600, expected: 1000))
        try await wait { downloads.jobs.first?.receivedBytes == 600 }
        XCTAssertEqual(downloads.estimatedRemainingSeconds(id: id), 4)
    }

}
