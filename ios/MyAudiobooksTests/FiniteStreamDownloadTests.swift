import AVFoundation
import Foundation
import SwiftData
import XCTest
@testable import MyAudiobooks

private final class StreamTestSecrets: AccountSecretStore, @unchecked Sendable {
    private let lock = NSLock(); private var values: [String: Data] = [:]
    func read(account: String) throws -> Data? { lock.withLock { values[account] } }
    func write(_ data: Data, account: String) throws { lock.withLock { values[account] = data } }
    func remove(account: String) throws { _ = lock.withLock { values.removeValue(forKey: account) } }
}
private struct StreamTestManifest: AudioStreamManifestFetching {
    let data: Data
    func fetch(_ url: URL, unmeteredOnly: Bool) async throws -> Data { try Task.checkCancellation(); return data }
}
private actor SuspendedStreamManifest: AudioStreamManifestFetching {
    var requested = false
    func fetch(_ url: URL, unmeteredOnly: Bool) async throws -> Data {
        requested = true
        try await Task.sleep(for: .seconds(30)); throw CancellationError()
    }
}
private actor DelayedStreamManifest: AudioStreamManifestFetching {
    let data: Data
    var requested = false
    init(data: Data) { self.data = data }
    func fetch(_ url: URL, unmeteredOnly: Bool) async throws -> Data {
        requested = true; try await Task.sleep(for: .milliseconds(100)); return data
    }
}
private final class StreamTestTransport: DownloadTransferring, @unchecked Sendable {
    var onEvent: (@Sendable (DownloadTransferEvent) -> Void)?
    var starts: [(URL, DownloadToken)] = []
    func start(url: URL, token: DownloadToken, resumeData: Data?, policy: DownloadRedirectPolicy) -> Int { starts.append((url, token)); return starts.count }
    func cancel(id: Int) {
        if starts.indices.contains(id - 1) { onEvent?(.failed(starts[id - 1].1, cancelled: true, resumeData: nil)) }
    }
    func invalidate() {}
}
@MainActor private final class StreamTestWatcher: DownloadNetworkWatching {
    var snapshot = DownloadNetworkSnapshot(satisfied: true, expensive: false, constrained: false)
    var onChange: ((DownloadNetworkSnapshot) -> Void)?
}
@MainActor final class FiniteStreamDownloadTests: XCTestCase {
    private let manifestURL = URL(string: "https://audio.example/playlist.m3u8?private=secret")!
    private func fixture(_ name: String) throws -> URL {
        let folder = try XCTUnwrap(Bundle(for: Self.self).url(forResource: "FiniteStreams", withExtension: nil))
        return folder.appending(path: name)
    }
    private func setup() throws -> (LibraryStore, UserDefaults, URL, String) {
        let root = URL.temporaryDirectory.appending(path: UUID().uuidString), suite = "finite-stream-" + UUID().uuidString
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let container = try ModelContainer(for: schema, migrationPlan: LibraryMigrationPlan.self, configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        return (try LibraryStore(container: container, audioRoot: root.appending(path: "Audio")), try XCTUnwrap(UserDefaults(suiteName: suite)), root, suite)
    }
    private func waitUntil(_ predicate: () -> Bool, file: StaticString = #filePath, line: UInt = #line) async throws {
        for _ in 0..<1_000 { if predicate() { return }; try await Task.sleep(for: .milliseconds(10)) }
        XCTFail("Stream state did not settle", file: file, line: line); throw DownloadFailure.invalid("Test timed out")
    }
    private func waitForRequest(_ predicate: () async -> Bool) async throws {
        for _ in 0..<1_000 { if await predicate() { return }; try await Task.sleep(for: .milliseconds(1)) }
        XCTFail("Manifest fetch was not requested"); throw DownloadFailure.invalid("Test timed out")
    }
    func testBothFiniteManifestsAssembleAndFullyDecodeOriginalAudio() async throws {
        let root = URL.temporaryDirectory.appending(path: UUID().uuidString)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: root) }
        for (format, name) in [(ManualStreamFormat.hls, "playlist.m3u8"), (.dash, "manifest.mpd")] {
            let parsed = try AudioStreamParser.parse(Data(contentsOf: fixture(name)), format: format, baseURL: URL(string: "https://audio.example/\(name)")!)
            let parts = try parsed.resources.map { (try fixture($0.url.lastPathComponent), $0.role) }
            let output = root.appending(path: format.rawValue + ".m4a")
            let bytes = try await AudioStreamAssembler.assemble(parts, destination: output)
            XCTAssertGreaterThan(bytes, 0)
            let file = try AVAudioFile(forReading: output)
            XCTAssertEqual(file.length, 133_056); XCTAssertEqual(file.processingFormat.sampleRate, 44_100)
            let buffer = try XCTUnwrap(AVAudioPCMBuffer(pcmFormat: file.processingFormat, frameCapacity: 4096))
            var decoded: Int64 = 0
            while file.framePosition < file.length { try file.read(into: buffer); decoded += Int64(buffer.frameLength) }
            XCTAssertEqual(decoded, file.length)
        }
    }
    func testStagedFragmentsNeverPublishUntilSingleValidatedAssemblyAndColdRetryKeepsParts() async throws {
        let (library, defaults, root, suite) = try setup()
        defer { defaults.removePersistentDomain(forName: suite); try? FileManager.default.removeItem(at: root) }
        let manifest = try Data(contentsOf: fixture("playlist.m3u8")), secrets = StreamTestSecrets(), transport = StreamTestTransport()
        let policy = DownloadNetworkPolicy(read: { false }, write: { _ in }, watcher: StreamTestWatcher())
        let queueRoot = root.appending(path: "Downloads")
        let queue = DownloadStore(library: library, defaults: defaults, rootURL: queueRoot, transport: transport, observeSuspension: false, networkPolicy: policy)
        let manual = ManualAudioStore(secrets: secrets, defaults: defaults, manifestTransport: StreamTestManifest(data: manifest))
        let book = try library.saveCatalogBook(sourceID: "audible.owned", sourceBookID: "B000000001", title: "Existing", author: "Writer", summary: "Kept", coverURL: nil, series: nil, narrator: nil, releaseDate: nil, durationSeconds: 0, sizeBytes: 0)
        book.positionSeconds = 1; try library.context.save()
        let id = try await manual.enqueueStream(url: manifestURL.absoluteString, title: "Ignored", author: "", format: .hls, targetBookID: book.id, library: library, downloads: queue)
        try await waitUntil { transport.starts.count == 1 }
        let initFile = queue.inbox.appending(path: UUID().uuidString + ".part")
        try FileManager.default.copyItem(at: fixture("init.mp4"), to: initFile)
        transport.onEvent?(.finished(transport.starts[0].1, file: initFile))
        try await waitUntil { transport.starts.count == 2 }
        XCTAssertFalse(library.hasAudio(book)); XCTAssertNotEqual(queue.jobs.first?.state, .ready)
        queue.pause(id: id)
        let ledger = try String(contentsOf: queueRoot.appending(path: "jobs.json"), encoding: .utf8)
        XCTAssertFalse(ledger.contains("https://")); XCTAssertFalse(ledger.contains("secret"))
        let nextTransport = StreamTestTransport()
        let restored = DownloadStore(library: library, defaults: defaults, rootURL: queueRoot, transport: nextTransport, observeSuspension: false, networkPolicy: policy)
        restored.resolve = { try await manual.refreshedPlan(job: $0, library: library, networkPolicy: policy) }
        await restored.retry(id: id)
        XCTAssertEqual(nextTransport.starts.first?.0.lastPathComponent, "segment-000.m4s")
        for index in 0..<4 {
            try await waitUntil { nextTransport.starts.count > index }
            let part = restored.inbox.appending(path: UUID().uuidString + ".part")
            try FileManager.default.copyItem(at: fixture(String(format: "segment-%03d.m4s", index)), to: part)
            nextTransport.onEvent?(.finished(nextTransport.starts[index].1, file: part))
            if index < 3 { XCTAssertFalse(library.hasAudio(book)) }
        }
        try await waitUntil { restored.jobs.first?.state == .ready }
        XCTAssertTrue(library.hasAudio(book)); XCTAssertEqual(library.books.count, 1)
        XCTAssertEqual(book.sourceID, "audible.owned"); XCTAssertEqual(book.positionSeconds, 1)
    }
    func testCancelledInitialManifestDoesNotSaveBookOrMutatePlayback() async throws {
        let (library, defaults, root, suite) = try setup()
        defer { defaults.removePersistentDomain(forName: suite); try? FileManager.default.removeItem(at: root) }
        let fetcher = SuspendedStreamManifest(), manual = ManualAudioStore(secrets: StreamTestSecrets(), defaults: defaults, manifestTransport: fetcher)
        let queue = DownloadStore(library: library, defaults: defaults, rootURL: root.appending(path: "Downloads"), transport: StreamTestTransport(), observeSuspension: false,
                                  networkPolicy: DownloadNetworkPolicy(read: { false }, write: { _ in }, watcher: StreamTestWatcher()))
        var mutated = false
        let task = Task {
            try await manual.enqueueStream(url: manifestURL.absoluteString, title: "No stale book", author: "",
                format: .hls, library: library, downloads: queue, prepareTarget: { _ in mutated = true })
        }
        try await waitForRequest { await fetcher.requested }
        task.cancel()
        do { _ = try await task.value; XCTFail("Expected cancellation") } catch is CancellationError {} catch { XCTFail("Unexpected error") }
        XCTAssertTrue(library.books.isEmpty); XCTAssertTrue(queue.jobs.isEmpty); XCTAssertFalse(mutated)
    }
    func testMalformedAndTruncatedPartsAreRejected() async throws {
        let root = URL.temporaryDirectory.appending(path: UUID().uuidString)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: root) }
        let bad = root.appending(path: "bad.m4s"); try Data("not audio".utf8).write(to: bad)
        XCTAssertThrowsError(try AudioStreamAssembler.validatePart(bad, role: .media))
        let truncated = root.appending(path: "truncated.m4s"); try Data([0,0,0,20,109,111,111,102]).write(to: truncated)
        XCTAssertThrowsError(try AudioStreamAssembler.validatePart(truncated, role: .media))
    }
    func testRedirectedManifestBaseAndOversizedResponsesAreRejected() throws {
        let accepted = try XCTUnwrap(HTTPURLResponse(url: manifestURL, statusCode: 200, httpVersion: nil, headerFields: ["Content-Length": "100"]))
        XCTAssertNoThrow(try AudioStreamManifestTransport.validateResponse(accepted, selectedURL: manifestURL))
        for url in ["https://cdn.example/different/playlist.m3u8", "http://audio.example/playlist.m3u8", "https://127.0.0.1/playlist.m3u8"] {
            let response = try XCTUnwrap(HTTPURLResponse(url: URL(string: url)!, statusCode: 200, httpVersion: nil, headerFields: nil))
            XCTAssertThrowsError(try AudioStreamManifestTransport.validateResponse(response, selectedURL: manifestURL))
        }
        let large = try XCTUnwrap(HTTPURLResponse(url: manifestURL, statusCode: 200, httpVersion: nil, headerFields: ["Content-Length": "524289"]))
        XCTAssertThrowsError(try AudioStreamManifestTransport.validateResponse(large, selectedURL: manifestURL))
    }
    func testAggregateAndPerPartByteLimitsWithoutAllocatingPayloads() {
        let total = AudioStreamAssembler.totalLimit, part = AudioStreamAssembler.mediaLimit
        XCTAssertTrue(AudioStreamAssembler.acceptsTransfer(role: .media, completed: total - part, received: part, expected: nil))
        XCTAssertFalse(AudioStreamAssembler.acceptsTransfer(role: .media, completed: total - part + 1, received: part, expected: nil))
        XCTAssertFalse(AudioStreamAssembler.acceptsTransfer(role: .media, completed: total - 1, received: 0, expected: 2))
        XCTAssertFalse(AudioStreamAssembler.acceptsTransfer(role: .initialization, completed: 0, received: AudioStreamAssembler.initializationLimit + 1, expected: nil))
        XCTAssertFalse(AudioStreamAssembler.acceptsTransfer(role: .media, completed: 0, received: -1, expected: nil))
    }
    func testUnknownLengthPartOverflowStopsBeforePublication() async throws {
        let (library, defaults, root, suite) = try setup()
        defer { defaults.removePersistentDomain(forName: suite); try? FileManager.default.removeItem(at: root) }
        let manifest = try Data(contentsOf: fixture("playlist.m3u8")), transport = StreamTestTransport()
        let policy = DownloadNetworkPolicy(read: { false }, write: { _ in }, watcher: StreamTestWatcher())
        let queue = DownloadStore(library: library, defaults: defaults, rootURL: root.appending(path: "Downloads"), transport: transport, observeSuspension: false, networkPolicy: policy)
        let manual = ManualAudioStore(secrets: StreamTestSecrets(), defaults: defaults, manifestTransport: StreamTestManifest(data: manifest))
        _ = try await manual.enqueueStream(url: manifestURL.absoluteString, title: "Overflow", author: "", format: .hls, library: library, downloads: queue)
        try await waitUntil { transport.starts.count == 1 }
        transport.onEvent?(.progress(transport.starts[0].1, received: AudioStreamAssembler.initializationLimit + 1, expected: nil))
        try await waitUntil { queue.jobs.first?.state == .failed }
        XCTAssertFalse(library.hasAudio(try XCTUnwrap(library.books.first)))
        XCTAssertEqual(transport.starts.count, 1)
    }
    func testCostlyNetworkCancelsInitialManifestBeforeAnyBookMutation() async throws {
        let (library, defaults, root, suite) = try setup()
        defer { defaults.removePersistentDomain(forName: suite); try? FileManager.default.removeItem(at: root) }
        let watcher = StreamTestWatcher(), fetcher = SuspendedStreamManifest()
        let policy = DownloadNetworkPolicy(read: { true }, write: { _ in }, watcher: watcher)
        let queue = DownloadStore(library: library, defaults: defaults, rootURL: root.appending(path: "Downloads"), transport: StreamTestTransport(), observeSuspension: false, networkPolicy: policy)
        let manual = ManualAudioStore(secrets: StreamTestSecrets(), defaults: defaults, manifestTransport: fetcher)
        let task = Task { try await manual.enqueueStream(url: manifestURL.absoluteString, title: "No costly download", author: "", format: .hls, library: library, downloads: queue) }
        try await waitForRequest { await fetcher.requested }
        watcher.snapshot.expensive = true; watcher.onChange?(watcher.snapshot)
        do { _ = try await task.value; XCTFail("Expected cancellation") } catch is CancellationError {} catch { XCTFail("Unexpected error") }
        XCTAssertTrue(library.books.isEmpty); XCTAssertTrue(queue.jobs.isEmpty)
    }
    func testColdResumeChangedManifestInvalidatesPreviouslyStagedInitialization() async throws {
        let (library, defaults, root, suite) = try setup()
        defer { defaults.removePersistentDomain(forName: suite); try? FileManager.default.removeItem(at: root) }
        let manifest = try Data(contentsOf: fixture("playlist.m3u8")), secrets = StreamTestSecrets(), transport = StreamTestTransport()
        let policy = DownloadNetworkPolicy(read: { false }, write: { _ in }, watcher: StreamTestWatcher())
        let queue = DownloadStore(library: library, defaults: defaults, rootURL: root.appending(path: "Downloads"), transport: transport, observeSuspension: false, networkPolicy: policy)
        let manual = ManualAudioStore(secrets: secrets, defaults: defaults, manifestTransport: StreamTestManifest(data: manifest))
        let id = try await manual.enqueueStream(url: manifestURL.absoluteString, title: "Changed", author: "", format: .hls, library: library, downloads: queue)
        let staged = queue.inbox.appending(path: UUID().uuidString + ".part")
        try FileManager.default.copyItem(at: fixture("init.mp4"), to: staged)
        transport.onEvent?(.finished(try XCTUnwrap(transport.starts.first?.1), file: staged))
        try await waitUntil { transport.starts.count == 2 }; queue.pause(id: id)
        let changed = Data(String(decoding: manifest, as: UTF8.self).replacingOccurrences(of: "segment-000.m4s", with: "changed-000.m4s").utf8)
        let refreshed = ManualAudioStore(secrets: secrets, defaults: defaults, manifestTransport: StreamTestManifest(data: changed))
        // Relaunch requires fresh manifest resolution; a warm paused transfer
        // deliberately retains its already validated plan.
        let restored = DownloadStore(library: library, defaults: defaults, rootURL: root.appending(path: "Downloads"),
            transport: transport, observeSuspension: false, networkPolicy: policy)
        restored.resolve = { try await refreshed.refreshedPlan(job: $0, library: library, networkPolicy: policy) }
        await restored.retry(id: id)
        XCTAssertEqual(transport.starts.count, 3); XCTAssertEqual(transport.starts.last?.0.lastPathComponent, "init.mp4")
        XCTAssertEqual(restored.jobs.first?.completedFiles, 0)
    }
    func testDeletedTargetDuringManifestFetchCannotBeRecreated() async throws {
        let (library, defaults, root, suite) = try setup()
        defer { defaults.removePersistentDomain(forName: suite); try? FileManager.default.removeItem(at: root) }
        let fetcher = DelayedStreamManifest(data: try Data(contentsOf: fixture("playlist.m3u8")))
        let manual = ManualAudioStore(secrets: StreamTestSecrets(), defaults: defaults, manifestTransport: fetcher)
        let queue = DownloadStore(library: library, defaults: defaults, rootURL: root.appending(path: "Downloads"), transport: StreamTestTransport(), observeSuspension: false,
                                  networkPolicy: DownloadNetworkPolicy(read: { false }, write: { _ in }, watcher: StreamTestWatcher()))
        let book = try library.saveCatalogBook(sourceID: "metadata", sourceBookID: "book", title: "Deleted", author: "Writer", summary: "", coverURL: nil, series: nil, narrator: nil, releaseDate: nil, durationSeconds: 0, sizeBytes: 0)
        let target = book.id
        let task = Task { try await manual.enqueueStream(url: manifestURL.absoluteString, title: "No recreate", author: "", format: .hls, targetBookID: target, library: library, downloads: queue) }
        try await waitForRequest { await fetcher.requested }
        try library.remove(book, deleteAudio: false)
        do { _ = try await task.value; XCTFail("Expected removed target rejection") } catch LibraryError.staleAttachment {} catch { XCTFail("Unexpected error") }
        XCTAssertTrue(library.books.isEmpty); XCTAssertTrue(queue.jobs.isEmpty)
    }
    func testPersistedFiniteHLSJourneyForNativeQueueReview() async throws {
        // Deliberately retain only this isolated QA fixture for the designated UI reviewer.
        // It is produced by the real staged pipeline, never a fabricated Ready ledger.
        let namespace = UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: "app.mybooks.qa." + namespace))
        let root = URL.applicationSupportDirectory.appending(path: "QA", directoryHint: .isDirectory).appending(path: namespace, directoryHint: .isDirectory)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let container = try ModelContainer(for: schema, migrationPlan: LibraryMigrationPlan.self,
            configurations: [ModelConfiguration(schema: schema, url: root.appending(path: "library.store"))])
        let library = try LibraryStore(container: container, audioRoot: root.appending(path: "Audio"))
        let transport = StreamTestTransport()
        let policy = DownloadNetworkPolicy(read: { false }, write: { _ in }, watcher: StreamTestWatcher())
        let queue = DownloadStore(library: library, defaults: defaults, transport: transport, observeSuspension: false, networkPolicy: policy)
        let manual = ManualAudioStore(secrets: StreamTestSecrets(), defaults: defaults,
            manifestTransport: StreamTestManifest(data: try Data(contentsOf: fixture("playlist.m3u8"))))
        _ = try await manual.enqueueStream(url: manifestURL.absoluteString, title: "Original finite HLS audio", author: "Controlled test tone", format: .hls, library: library, downloads: queue)
        let names = ["init.mp4"] + (0..<4).map { String(format: "segment-%03d.m4s", $0) }
        for (index, name) in names.enumerated() {
            try await waitUntil { transport.starts.count > index }
            let part = queue.inbox.appending(path: UUID().uuidString + ".part")
            try FileManager.default.copyItem(at: fixture(name), to: part)
            transport.onEvent?(.finished(transport.starts[index].1, file: part))
        }
        try await waitUntil { queue.jobs.first?.state == .ready }
        let book = try XCTUnwrap(library.books.first)
        XCTAssertEqual(library.books.count, 1); XCTAssertTrue(library.hasAudio(book))
        XCTAssertEqual(queue.jobs.first?.streamFormat, .hls)
        XCTAssertEqual(library.urls(for: book).count, 1)
        defaults.synchronize()
        let attachment = XCTAttachment(data: Data(namespace.utf8), uniformTypeIdentifier: "public.plain-text")
        attachment.name = "stream-qa-namespace.txt"; attachment.lifetime = .keepAlways; add(attachment)
    }
}
