import AVFoundation
import SwiftData
import XCTest
@testable import MyAudiobooks

private actor FixtureNativeTorrentEngine: NativeTorrentEngineProtocol {
    let metadata: NativeTorrentMetadata
    let audio: Data
    var metadataCalls = 0, downloadCalls = 0, cancelCalls = 0
    var receivedHints: [String] = [], receivedMagnet = ""
    var progressSink: (@Sendable (NativeTorrentProgress) -> Void)?
    var initialProgress: NativeTorrentProgress?
    var holdMetadata = false
    var metadataHeld: CheckedContinuation<Void, Never>?
    var hold = false
    var held: CheckedContinuation<Void, Never>?
    init(metadata: NativeTorrentMetadata, audio: Data, hold: Bool = false, holdMetadata: Bool = false, initialProgress: NativeTorrentProgress? = nil) { self.metadata = metadata; self.audio = audio; self.hold = hold; self.holdMetadata = holdMetadata; self.initialProgress = initialProgress }
    func fetchMetadata(magnet: String, directory: URL, timeoutSeconds: Int) async throws -> NativeTorrentMetadata {
        metadataCalls += 1
        guard timeoutSeconds == 90 else { throw NativeTorrentError.metadataTimeout }
        if holdMetadata { await withCheckedContinuation { metadataHeld = $0 } }
        return metadata
    }
    func download(metadata: NativeTorrentMetadata, magnet: String, infoHash: String, directory: URL, resumeURL: URL,
                  selected: Set<Int>, generation: UUID, onProgress: @escaping @Sendable (NativeTorrentProgress) -> Void) async throws -> [NativeTorrentFile] {
        downloadCalls += 1; receivedHints = metadata.peerHints; receivedMagnet = magnet
        guard !metadata.peerHints.isEmpty, magnet.contains("x.pe="), infoHash == metadata.infoHash else { throw NativeTorrentError.invalidMetadata }
        progressSink = onProgress
        if hold {
            let selectedBytes = metadata.files.filter { selected.contains($0.index) }.reduce(Int64(0)) { $0 + $1.bytes }
            onProgress(initialProgress ?? NativeTorrentProgress(totalBytes: metadata.totalBytes, selectedBytes: selectedBytes,
                selectedCompletedBytes: selectedBytes / 2, downloadedBytes: selectedBytes * 2, verifiedComplete: false))
            await withCheckedContinuation { held = $0 }
        }
        let files = metadata.files.filter { selected.contains($0.index) }
        for file in files {
            let url = directory.appending(path: file.path)
            try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
            try audio.write(to: url)
        }
        let selectedBytes = files.reduce(Int64(0)) { $0 + $1.bytes }
        onProgress(NativeTorrentProgress(totalBytes: metadata.totalBytes, selectedBytes: selectedBytes,
            selectedCompletedBytes: selectedBytes, downloadedBytes: selectedBytes + 100, verifiedComplete: true))
        // Simulates atomic engine checkpoint; actual piece verification is covered by the native engine fixtures.
        try Data("synthetic resume + peers".utf8).write(to: resumeURL, options: .atomic)
        return files
    }
    func cancel() async { cancelCalls += 1 }
    func releaseMetadata() { metadataHeld?.resume(); metadataHeld = nil }
    func emit(_ progress: NativeTorrentProgress) { progressSink?(progress) }
    func release() { held?.resume(); held = nil }
    func started() -> Bool { downloadCalls > 0 }
}
private actor FixtureSavedVerifier: NativeTorrentSavedVerifying {
    let expected: Data
    var calls = 0
    init(expected: Data) { self.expected = expected }
    func verify(metadata: NativeTorrentMetadata, magnet: String, directory: URL, resumeURL: URL, selected: Set<Int>) async throws {
        calls += 1
        for file in metadata.files where selected.contains(file.index) {
            guard try Data(contentsOf: directory.appending(path: file.path)) == expected else { throw NativeTorrentError.invalidMetadata }
        }
    }
}
private final class NativeFixtureFactory: @unchecked Sendable {
    private let lock = NSLock()
    private var engines: [any NativeTorrentEngineProtocol]
    init(_ engines: [any NativeTorrentEngineProtocol]) { self.engines = engines }
    func make() -> any NativeTorrentEngineProtocol { lock.withLock { engines.count > 1 ? engines.removeFirst() : engines[0] } }
}
private actor FixtureTorrentStorageChecker: NativeTorrentStorageChecking {
    var denied = false
    var holdAttachment = false, attachmentEntered = false
    var heldAttachment: CheckedContinuation<Void, Never>?
    func holdCopy() { holdAttachment = true }
    func releaseCopy() { heldAttachment?.resume(); heldAttachment = nil }
    func setDenied(_ value: Bool) { denied = value }
    func check(selectedBytes: Int64, stagingRoot: URL, audioRoot: URL, attachmentOnly: Bool) async throws {
        if denied { throw NativeTorrentStorageError.unknown }
        if attachmentOnly && holdAttachment { attachmentEntered = true; await withCheckedContinuation { heldAttachment = $0 } }
    }
}
@MainActor private final class FixtureTorrentNetworkWatcher: DownloadNetworkWatching {
    var snapshot = DownloadNetworkSnapshot(satisfied: true, expensive: false, constrained: false)
    var onChange: ((DownloadNetworkSnapshot) -> Void)?
    func setExpensive(_ value: Bool) { snapshot.expensive = value; onChange?(snapshot) }
}
@MainActor private final class TorrentContinuedTask: ContinuedDownloadTask {
    var onExpiration: (() -> Void)?
    var completions: [Bool] = []
    var progress: [(Int64, Int64)] = []
    func update(title: String, subtitle: String, completed: Int64, total: Int64) { progress.append((completed, total)) }
    func complete(success: Bool) { completions.append(success) }
}
@MainActor private final class TorrentContinuedScheduler: ContinuedDownloadScheduling {
    var deny = false
    var rejections: [@MainActor (Int) -> Void] = []
    var launches: [@MainActor (any ContinuedDownloadTask) -> Void] = []
    func submit(identifier: String, title: String, launched: @escaping @MainActor (any ContinuedDownloadTask) -> Void) throws {
        if deny { throw NativeTorrentError.unavailable }
        launches.append(launched)
    }
    func submit(identifier: String, title: String, launched: @escaping @MainActor (any ContinuedDownloadTask) -> Void, rejected: @escaping @MainActor (Int) -> Void) throws {
        try submit(identifier: identifier, title: title, launched: launched)
        rejections.append(rejected)
    }
    func cancel(identifier: String) {}
}
@MainActor final class NativeTorrentStoreTests: XCTestCase {
    func testDiscoverySummaryCountsEachDiagnosticIndependently() {
        let status = NativeTorrentDiscoveryStatus(peers: 1, dhtNodes: 2, trackerReplies: 1, trackerFailures: 1,
                                                  listenFailures: 1, listenFailure: .other, dhtFailures: 3)
        XCTAssertEqual(status.userFacingSummary,
                       "1 peer · 2 discovery nodes · 1 tracker reply · 1 tracker failure · 1 connection setup failure · 3 discovery errors")
        let empty = NativeTorrentDiscoveryStatus(peers: 0, dhtNodes: 1, trackerReplies: 0, trackerFailures: 0,
                                                 listenFailures: 0, listenFailure: .none, dhtFailures: 0)
        XCTAssertEqual(empty.userFacingSummary, "0 peers · 1 discovery node · 0 tracker replies · 0 tracker failures")
    }

    private struct Setup {
        let library: LibraryStore, book: LibraryBook
        let root: URL, defaults: UserDefaults, audio: Data, metadata: NativeTorrentMetadata
        let suite: String
        let magnet = "magnet:?xt=urn:btih:" + String(repeating: "a", count: 40) + "&tr=http%3A%2F%2F127.0.0.1%3A9999%2Fannounce&x.pe=127.0.0.1%3A9999"
        func cleanup() { defaults.removePersistentDomain(forName: suite); try? FileManager.default.removeItem(at: root) }
    }
    private func setup(hash: String = String(repeating: "a", count: 40), path: String = "Book/One.wav") throws -> Setup {
        let root = URL.temporaryDirectory.appending(path: UUID().uuidString)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        let audioURL = root.appending(path: "original.wav")
        let format = try XCTUnwrap(AVAudioFormat(standardFormatWithSampleRate: 8000, channels: 1))
        let buffer = try XCTUnwrap(AVAudioPCMBuffer(pcmFormat: format, frameCapacity: 8000)); buffer.frameLength = 8000
        try XCTUnwrap(buffer.floatChannelData)[0].update(repeating: 0, count: 8000)
        do { let writer = try AVAudioFile(forWriting: audioURL, settings: format.settings); try writer.write(from: buffer) }
        let audio = try Data(contentsOf: audioURL)
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let database = try ModelContainer(for: schema, migrationPlan: LibraryMigrationPlan.self,
            configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        let library = try LibraryStore(container: database, audioRoot: root.appending(path: "Audio"))
        let book = try library.saveCatalogBook(sourceID: "audiobookbay", sourceBookID: "recording", title: "Original work", author: "Author",
            summary: "", coverURL: nil, series: nil, narrator: nil, releaseDate: nil, durationSeconds: 0, sizeBytes: 0)
        let metadata = NativeTorrentMetadata(name: "Original multifile WAV torrent", infoHash: hash,
            files: [NativeTorrentFile(index: 0, path: path, bytes: Int64(audio.count)), NativeTorrentFile(index: 1, path: "Book/Two.wav", bytes: Int64(audio.count)),
                    NativeTorrentFile(index: 2, path: "Book/notes.txt", bytes: 100)], torrentData: Data("synthetic metadata fixture".utf8), peerHints: ["127.0.0.1:9999"])
        let suite = "native-torrent-" + UUID().uuidString
        return Setup(library: library, book: book, root: root, defaults: UserDefaults(suiteName: suite)!, audio: audio, metadata: metadata, suite: suite)
    }
    private func waitForDownload(_ engine: FixtureNativeTorrentEngine) async throws {
        for _ in 0..<500 { if await engine.started() { return }; try await Task.sleep(for: .milliseconds(10)) }
        XCTFail("Timed out awaiting held fixture download")
    }
    private func wait(_ condition: () -> Bool) async throws {
        for _ in 0..<500 { if condition() { return }; try await Task.sleep(for: .milliseconds(10)) }
        XCTFail("Timed out awaiting native torrent state")
    }
    func testDefaultTwoPayloadSlotsQueueThirdAndKeepPauseExpiryAndCompletionIndependent() async throws {
        for ending in ["finish", "pause", "expire"] {
            let f = try setup(); defer { f.cleanup() }
            let books = [f.book, try f.library.createLocalBook(title: "Second recording"), try f.library.createLocalBook(title: "Third recording")]
            let hashes = ["a", "b", "c"].map { String(repeating: $0, count: 40) }
            let metadata = hashes.map { NativeTorrentMetadata(name: "Original", infoHash: $0, files: f.metadata.files,
                torrentData: f.metadata.torrentData, peerHints: f.metadata.peerHints) }
            let lookups = metadata.map { FixtureNativeTorrentEngine(metadata: $0, audio: f.audio) }
            let payloads = metadata.map { FixtureNativeTorrentEngine(metadata: $0, audio: f.audio, hold: true) }
            let factory = NativeFixtureFactory(lookups + payloads), scheduler = TorrentContinuedScheduler()
            let continuation = DownloadContinuation(scheduler: scheduler, allowQueuedAdmission: true, isForeground: { true })
            let store = NativeTorrentStore(library: f.library, defaults: f.defaults, rootURL: f.root.appending(path: "Jobs"), observeSuspension: false,
                continuation: continuation, storageChecker: FixtureTorrentStorageChecker(), engineFactory: { factory.make() })
            XCTAssertEqual(store.maximumConcurrentDownloads, 2)
            var ids: [String] = []
            for index in books.indices {
                ids.append(try await store.start(bookID: books[index].id, title: books[index].title,
                    magnet: f.magnet.replacingOccurrences(of: hashes[0], with: hashes[index])))
            }
            try await store.select(id: ids[0], fileIndices: [0]); try await waitForDownload(payloads[0])
            let firstTask = TorrentContinuedTask(); try XCTUnwrap(scheduler.launches.last)(firstTask)
            try await store.select(id: ids[1], fileIndices: [0]); try await waitForDownload(payloads[1])
            let secondTask = TorrentContinuedTask(); try XCTUnwrap(scheduler.launches.last)(secondTask)
            let submissions = scheduler.launches.count
            try await store.select(id: ids[2], fileIndices: [0])
            XCTAssertEqual(store.jobs.filter { $0.state == .downloading }.count, 2)
            XCTAssertEqual(store.jobs.first(where: { $0.id == ids[2] })?.state, .queued)
            XCTAssertEqual(scheduler.launches.count, submissions)
            if ending == "pause" { store.pause(id: ids[0]) }
            if ending == "expire" { firstTask.onExpiration?(); try await wait { store.jobs.first(where: { $0.id == ids[0] })?.state == .paused } }
            if ending != "finish" {
                let before = await payloads[2].downloadCalls
                XCTAssertEqual(before, 0, "A paused writer holds its slot until checkpoint/join finishes")
                await payloads[1].emit(NativeTorrentProgress(totalBytes: metadata[1].totalBytes, selectedBytes: metadata[1].files[0].bytes,
                    selectedCompletedBytes: metadata[1].files[0].bytes / 2, downloadedBytes: 999999, verifiedComplete: false))
                try await wait { store.jobs.first(where: { $0.id == ids[1] })?.downloadedBytes == 999999 }
                XCTAssertEqual(store.jobs.first(where: { $0.id == ids[1] })?.state, .downloading)
                XCTAssertTrue(secondTask.completions.isEmpty)
            }
            await payloads[0].release(); try await waitForDownload(payloads[2])
            XCTAssertEqual(store.jobs.first(where: { $0.id == ids[1] })?.state, .downloading)
            XCTAssertEqual(store.jobs.first(where: { $0.id == ids[2] })?.state, .downloading)
            if ending == "finish" { XCTAssertTrue(f.library.hasAudio(books[0])); XCTAssertEqual(firstTask.completions, [true]) }
            else {
                XCTAssertFalse(f.library.hasAudio(books[0]))
                XCTAssertEqual(firstTask.completions, [false])
                let pausedBytes = store.jobs.first(where: { $0.id == ids[0] })?.selectedCompletedBytes
                await payloads[0].emit(NativeTorrentProgress(totalBytes: metadata[0].totalBytes, selectedBytes: metadata[0].files[0].bytes,
                    selectedCompletedBytes: metadata[0].files[0].bytes, downloadedBytes: 9999999, verifiedComplete: true))
                for _ in 0..<10 { await Task.yield() }
                XCTAssertEqual(store.jobs.first(where: { $0.id == ids[0] })?.selectedCompletedBytes, pausedBytes, "Stale generation cannot finish or alter a paused sibling")
            }
            await payloads[1].release(); await payloads[2].release()
            try await wait { store.jobs.filter { $0.state == .ready }.count == (ending == "finish" ? 3 : 2) }
            XCTAssertTrue(f.library.hasAudio(books[1])); XCTAssertTrue(f.library.hasAudio(books[2]))
        }
    }
    func testPauseOrCancelWhileWaitingForLibraryImportSlotNeverAttachesAfterSlotBecomesFree() async throws {
        for cancel in [false, true] {
        let f = try setup(); defer { f.cleanup() }
        let lookup = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio)
        let payload = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio)
        let factory = NativeFixtureFactory([lookup, payload])
        var busy = true
        let store = NativeTorrentStore(library: f.library, defaults: f.defaults, rootURL: f.root.appending(path: "Jobs"), observeSuspension: false,
            storageChecker: FixtureTorrentStorageChecker(), attachmentIsBusy: { busy }, engineFactory: { factory.make() })
        let id = try await store.start(bookID: f.book.id, title: f.book.title, magnet: f.magnet)
        try await store.select(id: id, fileIndices: [0])
        try await wait { store.localProcessingStage(id: id) == "Waiting to save audio to Library" }
        XCTAssertEqual(store.jobs.first?.state, .saving)
        XCTAssertTrue(f.book.tracks.isEmpty)
        if cancel { store.cancel(id: id) } else { store.pause(id: id) }
        busy = false
        try await Task.sleep(for: .milliseconds(150))
        XCTAssertEqual(store.jobs.first?.state, cancel ? .cancelled : .paused)
        XCTAssertEqual(store.jobs.first?.pauseReason, cancel ? nil : .manual)
        XCTAssertTrue(f.book.tracks.isEmpty)
        XCTAssertFalse(f.library.hasAudio(f.book))
        XCTAssertTrue(FileManager.default.fileExists(atPath: store.root.appending(path: id + "/Payload/" + f.metadata.files[0].path).path), "Pausing keeps verified payload for a later explicit resume")
        }
    }
    func testConcurrencyPreferencePersistsClampsAndDefaultIsTwo() throws {
        let f = try setup(); defer { f.cleanup() }
        let engine = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio)
        let first = NativeTorrentStore(library: f.library, defaults: f.defaults, rootURL: f.root.appending(path: "First"), observeSuspension: false, engineFactory: { engine })
        XCTAssertEqual(first.maximumConcurrentDownloads, 2)
        first.setMaximumConcurrentDownloads(99); XCTAssertEqual(first.maximumConcurrentDownloads, 3)
        let second = NativeTorrentStore(library: f.library, defaults: f.defaults, rootURL: f.root.appending(path: "Second"), observeSuspension: false, engineFactory: { engine })
        XCTAssertEqual(second.maximumConcurrentDownloads, 3)
        second.setMaximumConcurrentDownloads(-1); XCTAssertEqual(second.maximumConcurrentDownloads, 1)
    }
    func testRepeatedCanonicalMagnetReusesOnlyOriginalTargetWithoutCreatingAnotherBook() async throws {
        let f = try setup(); defer { f.cleanup() }
        let engine = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio)
        let store = NativeTorrentStore(library: f.library, defaults: f.defaults, rootURL: f.root.appending(path: "Jobs"), observeSuspension: false, engineFactory: { engine })
        let first = try await store.start(bookID: f.book.id, title: f.book.title, magnet: f.magnet)
        let other = try f.library.saveCatalogBook(sourceID: "other", sourceBookID: "different", title: "Different book", author: "Other", summary: "", coverURL: nil, series: nil, narrator: nil, releaseDate: nil, durationSeconds: 0, sizeBytes: 0)
        let second = try await store.startManual(book: f.book, title: f.book.title, magnet: f.magnet)
        XCTAssertEqual(first, second)
        do {
            try await store.start(bookID: other.id, title: other.title, magnet: f.magnet, awaitMetadata: false)
            XCTFail("An unrelated book cannot claim the existing transfer")
        } catch NativeTorrentError.conflictingDestination {}
        do {
            try await store.startManual(book: nil, title: "Should not be created", magnet: f.magnet)
            XCTFail("A duplicate magnet must be rejected before creating a placeholder")
        } catch NativeTorrentError.conflictingDestination {}
        XCTAssertEqual(f.library.books.count, 2)
        XCTAssertEqual(store.jobs.count, 1)
        XCTAssertEqual(store.jobs.first?.bookID, f.book.id)
        XCTAssertEqual(store.jobs.first?.state, .choosing)
        let calls = await engine.metadataCalls
        XCTAssertEqual(calls, 1)
    }
    func testCompletedHashChecksAudioBeforeReuseAndAllowsRedownloadOnlyAfterVerifiedDetach() async throws {
        let f = try setup(); defer { f.cleanup() }
        let engine = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio)
        let store = NativeTorrentStore(library: f.library, defaults: f.defaults, rootURL: f.root.appending(path: "Jobs"),
            observeSuspension: false, storageChecker: FixtureTorrentStorageChecker(), engineFactory: { engine })
        let first = try await store.start(bookID: f.book.id, title: f.book.title, magnet: f.magnet)
        try await store.select(id: first, fileIndices: [1])
        try await wait { store.jobs.first?.state == .ready && !FileManager.default.fileExists(atPath: store.root.appending(path: first + "/Payload").path) }
        let original = try XCTUnwrap(store.existingJob(infoHash: f.metadata.infoHash.uppercased()))
        XCTAssertEqual(original.id, first)
        XCTAssertEqual(original.savedAudioDirectory, f.book.audioDirectory)
        let duplicate = try await store.start(bookID: f.book.id, title: f.book.title, magnet: f.magnet)
        XCTAssertEqual(duplicate, first)
        let url = try XCTUnwrap(f.library.urls(for: f.book).first)
        let displaced = f.root.appending(path: "displaced.wav")
        try FileManager.default.moveItem(at: url, to: displaced)
        XCTAssertNil(store.existingJob(infoHash: f.metadata.infoHash))
        do {
            try await store.start(bookID: f.book.id, title: f.book.title, magnet: f.magnet)
            XCTFail("Unverified absence must not enable replacement")
        } catch NativeTorrentError.audioAlreadyAttached {}
        try FileManager.default.moveItem(at: displaced, to: url)
        try f.library.remove(f.book, deleteAudio: true)
        XCTAssertFalse(store.isCurrentTransfer(original))
        XCTAssertNil(store.existingJob(infoHash: f.metadata.infoHash))
        let fresh = try await store.start(bookID: f.book.id, title: f.book.title, magnet: f.magnet)
        XCTAssertNotEqual(fresh, first)
        XCTAssertEqual(store.jobs.first?.state, .choosing)
        do {
            try await store.downloadAgain(id: first)
            XCTFail("The detached historical job cannot supersede the new owner")
        } catch NativeTorrentError.invalidMetadata {}
        try await store.select(id: fresh, fileIndices: [1])
        try await wait { store.jobs.first?.state == .ready && !FileManager.default.fileExists(atPath: store.root.appending(path: fresh + "/Payload").path) }
        XCTAssertEqual(store.existingJob(infoHash: f.metadata.infoHash)?.id, fresh)
        XCTAssertFalse(store.isCurrentTransfer(original))
        XCTAssertNil(store.attachedBook(for: original))
        XCTAssertNotEqual(f.book.audioDirectory, original.savedAudioDirectory)
        XCTAssertEqual(try Data(contentsOf: XCTUnwrap(f.library.urls(for: f.book).first)), f.audio)
        let calls = await engine.metadataCalls
        XCTAssertEqual(calls, 2)
    }
    func testRemovedRecordCannotBeReusedThroughSamePublicBookID() async throws {
        let f = try setup(); defer { f.cleanup() }
        let engine = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio)
        let store = NativeTorrentStore(library: f.library, defaults: f.defaults, rootURL: f.root.appending(path: "Jobs"),
            observeSuspension: false, engineFactory: { engine })
        let id = f.book.id, first = try await store.start(bookID: f.book.id, title: f.book.title, magnet: f.magnet)
        let original = try XCTUnwrap(store.jobs.first)
        try f.library.remove(f.book, deleteAudio: false)
        let replacement = LibraryBook(id: id, title: "Different recording")
        f.library.context.insert(replacement)
        try f.library.context.save()
        try f.library.reload()
        XCTAssertFalse(store.isCurrentTransfer(original))
        XCTAssertNil(store.existingJob(infoHash: f.metadata.infoHash))
        let fresh = try await store.start(bookID: id, title: replacement.title, magnet: f.magnet)
        XCTAssertNotEqual(fresh, first)
        XCTAssertEqual(store.jobs.first?.libraryRecordID, replacement.persistentModelID)
        XCTAssertTrue(replacement.tracks.isEmpty)
    }
    func testAdmittedTorrentContinuesInBackgroundAndExpiryWaitsForNativeQuiescence() async throws {
        let f = try setup(); defer { f.cleanup() }
        let lookup = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio)
        let held = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio, hold: true)
        let factory = NativeFixtureFactory([lookup, held]), scheduler = TorrentContinuedScheduler()
        let continuation = DownloadContinuation(scheduler: scheduler, isForeground: { true })
        let store = NativeTorrentStore(library: f.library, defaults: f.defaults, rootURL: f.root.appending(path: "Jobs"),
            observeSuspension: false, continuation: continuation, storageChecker: FixtureTorrentStorageChecker(), engineFactory: { factory.make() })
        let id = try await store.start(bookID: f.book.id, title: f.book.title, magnet: f.magnet)
        try await store.select(id: id, fileIndices: [0])
        let task = TorrentContinuedTask(); try XCTUnwrap(scheduler.launches.last)(task)
        try await wait { store.jobs.first?.selectedCompletedBytes ?? 0 > 0 }
        store.handleSuspension()
        XCTAssertEqual(store.jobs.first?.state, .downloading)
        let progress = try XCTUnwrap(task.progress.last)
        XCTAssertEqual(progress.0, f.metadata.files[0].bytes / 2)
        XCTAssertEqual(progress.1, NativeTorrentWorkBudget(selectedBytes: f.metadata.files[0].bytes).total, "Overall work reserves validation and attachment milestones")
        XCTAssertEqual(store.jobs.first?.selectedCompletedBytes, f.metadata.files[0].bytes / 2)
        task.onExpiration?()
        try await wait { store.jobs.first?.state == .paused }
        XCTAssertEqual(store.jobs.first?.pauseReason, .backgroundTaskEnded)
        XCTAssertTrue(task.completions.isEmpty, "Expiration must await held native writer/checkpoint, not report completion immediately")
        XCTAssertTrue(f.book.tracks.isEmpty)
        await held.release()
        try await wait { !task.completions.isEmpty }
        XCTAssertEqual(task.completions, [false]); XCTAssertTrue(f.book.tracks.isEmpty)
    }
    func testDeniedTorrentPausesDurablyAndColdRestartDoesNotRequestAdmission() async throws {
        let f = try setup(); defer { f.cleanup() }
        let lookup = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio)
        let held = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio, hold: true)
        let factory = NativeFixtureFactory([lookup, held]), scheduler = TorrentContinuedScheduler(); scheduler.deny = true
        var foreground = true
        let continuation = DownloadContinuation(scheduler: scheduler, isForeground: { foreground }), root = f.root.appending(path: "Jobs")
        let store = NativeTorrentStore(library: f.library, defaults: f.defaults, rootURL: root,
            observeSuspension: false, continuation: continuation, storageChecker: FixtureTorrentStorageChecker(), engineFactory: { factory.make() })
        let id = try await store.start(bookID: f.book.id, title: f.book.title, magnet: f.magnet)
        try await store.select(id: id, fileIndices: [0])
        try await wait { store.jobs.first?.selectedCompletedBytes ?? 0 > 0 }
        XCTAssertEqual(continuation.statuses[id], .foregroundOnly)
        foreground = false
        store.handleSuspension()
        try await wait { store.jobs.first?.state == .paused }
        XCTAssertEqual(store.jobs.first?.pauseReason, .backgroundUnavailable)
        await held.release()
        for _ in 0..<30 { await Task.yield() }
        let restartedScheduler = TorrentContinuedScheduler()
        let restarted = NativeTorrentStore(library: f.library, defaults: f.defaults, rootURL: root, observeSuspension: false,
            continuation: DownloadContinuation(scheduler: restartedScheduler, isForeground: { true }), storageChecker: FixtureTorrentStorageChecker(), engineFactory: { lookup })
        XCTAssertEqual(restarted.jobs.first?.state, .paused)
        XCTAssertEqual(restarted.jobs.first?.selectedIndices, [0])
        XCTAssertTrue(restartedScheduler.launches.isEmpty, "Cold restart cannot manufacture user intent")
    }
    func testAsyncExpiryAndLateAdmissionCannotFinishReplacementAdmission() async throws {
        let scheduler = TorrentContinuedScheduler()
        // Separate scheduler retains launch closures even after cancellation, like a delayed system callback.
        let subject = DownloadContinuation(scheduler: scheduler, isForeground: { true })
        var release: CheckedContinuation<Void, Never>?, entered = false
        subject.onAsyncExpiration = { _, _ in entered = true; await withCheckedContinuation { release = $0 } }
        let oldToken = subject.beginWithToken(id: "job", title: "Audio")
        let oldTask = TorrentContinuedTask(); scheduler.launches[0](oldTask); oldTask.onExpiration?()
        try await wait { entered }
        let newToken = subject.beginWithToken(id: "job", title: "Audio")
        let newTask = TorrentContinuedTask(); scheduler.launches[1](newTask)
        release?.resume()
        for _ in 0..<30 { await Task.yield() }
        XCTAssertFalse(subject.isCurrent(id: "job", token: oldToken)); XCTAssertTrue(subject.isCurrent(id: "job", token: newToken))
        XCTAssertTrue(subject.isAdmitted(id: "job")); XCTAssertTrue(newTask.completions.isEmpty)
        let late = TorrentContinuedTask(); scheduler.launches[0](late)
        XCTAssertEqual(late.completions, [false]); XCTAssertTrue(newTask.completions.isEmpty)
        subject.finish(id: "job", success: false, token: newToken)
    }
    func testUnknownCapacityRetainsPickerAndPausedPiecesWithoutStartingEngine() async throws {
        let f = try setup(); defer { f.cleanup() }
        let lookup = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio)
        let held = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio, hold: true)
        let factory = NativeFixtureFactory([lookup, held]), storage = FixtureTorrentStorageChecker()
        let store = NativeTorrentStore(library: f.library, defaults: f.defaults, rootURL: f.root.appending(path: "Jobs"),
            observeSuspension: false, storageChecker: storage, engineFactory: { factory.make() })
        let id = try await store.start(bookID: f.book.id, title: f.book.title, magnet: f.magnet)
        await storage.setDenied(true)
        do { try await store.select(id: id, fileIndices: [0]); XCTFail("Unknown capacity must block selection") } catch {}
        XCTAssertEqual(store.jobs.first?.state, .choosing); XCTAssertTrue(store.jobs.first?.selectedIndices.isEmpty == true)
        let starts = await held.downloadCalls; XCTAssertEqual(starts, 0)
        await storage.setDenied(false); try await store.select(id: id, fileIndices: [0])
        try await wait { store.jobs.first?.selectedCompletedBytes ?? 0 > 0 }
        store.pause(id: id); await held.release()
        for _ in 0..<30 { await Task.yield() }
        await storage.setDenied(true); await store.resume(id: id)
        XCTAssertEqual(store.jobs.first?.state, .paused); XCTAssertNotNil(store.jobs.first?.errorMessage)
        XCTAssertTrue(FileManager.default.fileExists(atPath: store.root.appending(path: id + "/resume.bin").path))
    }
    func testUnmeteredPolicyStopsPayloadAndRequiresExplicitResumeAfterAllowance() async throws {
        let f = try setup(); defer { f.cleanup() }
        let watcher = FixtureTorrentNetworkWatcher(), policy = DownloadNetworkPolicy(library: f.library, watcher: watcher)
        try policy.setMode(.unmetered); watcher.setExpensive(true)
        let lookup = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio)
        let held = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio, hold: true)
        let factory = NativeFixtureFactory([lookup, held])
        let store = NativeTorrentStore(library: f.library, defaults: f.defaults, rootURL: f.root.appending(path: "Jobs"),
            observeSuspension: false, networkPolicy: policy, storageChecker: FixtureTorrentStorageChecker(), engineFactory: { factory.make() })
        let id = try await store.start(bookID: f.book.id, title: f.book.title, magnet: f.magnet)
        let metadataCalls = await lookup.metadataCalls; XCTAssertEqual(metadataCalls, 0)
        XCTAssertEqual(store.jobs.first?.state, .paused)
        watcher.setExpensive(false)
        for _ in 0..<20 { await Task.yield() }; XCTAssertEqual(store.jobs.first?.state, .paused)
        await store.resume(id: id); try await store.select(id: id, fileIndices: [0])
        try await wait { store.jobs.first?.selectedCompletedBytes ?? 0 > 0 }
        watcher.setExpensive(true); XCTAssertEqual(store.jobs.first?.state, .paused)
        watcher.setExpensive(false); await held.release()
        for _ in 0..<30 { await Task.yield() }
        XCTAssertEqual(store.jobs.first?.state, .paused); XCTAssertTrue(f.book.tracks.isEmpty)
    }
    func testNetworkPolicyDoesNotPauseCompletedLocalValidationAndAttachment() async throws {
        let f = try setup(); defer { f.cleanup() }
        let watcher = FixtureTorrentNetworkWatcher(), policy = DownloadNetworkPolicy(library: f.library, watcher: watcher)
        try policy.setMode(.unmetered)
        let engine = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio), storage = FixtureTorrentStorageChecker()
        await storage.holdCopy()
        let store = NativeTorrentStore(library: f.library, defaults: f.defaults, rootURL: f.root.appending(path: "Jobs"),
            observeSuspension: false, networkPolicy: policy, storageChecker: storage, engineFactory: { engine })
        let id = try await store.start(bookID: f.book.id, title: f.book.title, magnet: f.magnet)
        try await store.select(id: id, fileIndices: [0])
        for _ in 0..<500 { if await storage.attachmentEntered { break }; try await Task.sleep(for: .milliseconds(10)) }
        XCTAssertEqual(store.jobs.first?.state, .checking)
        watcher.setExpensive(true); XCTAssertEqual(store.jobs.first?.state, .checking)
        await storage.releaseCopy(); try await wait { store.jobs.first?.state == .ready }
        XCTAssertTrue(f.library.hasAudio(f.book))
    }
    func testMetadataOnlyUntilExplicitSelectionThenValidatedSelectedAudioAttaches() async throws {
        let f = try setup(); defer { f.cleanup() }
        let lookup = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio), payload = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio)
        let factory = NativeFixtureFactory([lookup, payload])
        let store = NativeTorrentStore(library: f.library, defaults: f.defaults, rootURL: f.root.appending(path: "Jobs"), observeSuspension: false, storageChecker: FixtureTorrentStorageChecker(), engineFactory: { factory.make() })
        let id = try await store.start(bookID: f.book.id, title: f.book.title, magnet: f.magnet)
        XCTAssertEqual(store.jobs.first?.state, .choosing); XCTAssertTrue(f.book.tracks.isEmpty)
        let before = await payload.downloadCalls; XCTAssertEqual(before, 0)
        try await store.select(id: id, fileIndices: [1])
        try await wait { store.jobs.first?.state == .ready }
        try await wait { !FileManager.default.fileExists(atPath: store.root.appending(path: id + "/Payload").path) && !FileManager.default.fileExists(atPath: store.root.appending(path: id + "/resume.bin").path) }
        XCTAssertFalse(FileManager.default.fileExists(atPath: store.root.appending(path: id + "/resume.bin").path))
        XCTAssertEqual(try Data(contentsOf: XCTUnwrap(f.library.urls(for: f.book).first)), f.audio,
            "Staging cleanup must preserve the independently attached audio bytes")
        // Simulate interruption after durable Ready but before a previous cleanup completed.
        let jobRoot = store.root.appending(path: id), leftover = jobRoot.appending(path: "Payload")
        try FileManager.default.createDirectory(at: leftover, withIntermediateDirectories: true)
        try f.audio.write(to: leftover.appending(path: "leftover.wav"))
        try Data("resume".utf8).write(to: jobRoot.appending(path: "resume.bin"))
        let note = jobRoot.appending(path: "retained-note")
        try Data("keep".utf8).write(to: note)
        let restarted = NativeTorrentStore(library: f.library, defaults: f.defaults, rootURL: store.root,
            observeSuspension: false, storageChecker: FixtureTorrentStorageChecker(), engineFactory: { factory.make() })
        XCTAssertEqual(restarted.jobs.first?.state, .ready)
        try await wait { !FileManager.default.fileExists(atPath: leftover.path) && !FileManager.default.fileExists(atPath: jobRoot.appending(path: "resume.bin").path) }
        XCTAssertFalse(FileManager.default.fileExists(atPath: leftover.path))
        XCTAssertFalse(FileManager.default.fileExists(atPath: jobRoot.appending(path: "resume.bin").path))
        XCTAssertTrue(FileManager.default.fileExists(atPath: note.path), "Cleanup must touch only enumerated job-owned staging names")
        XCTAssertEqual(try Data(contentsOf: XCTUnwrap(f.library.urls(for: f.book).first)), f.audio)
        XCTAssertEqual(f.book.tracks.count, 1); XCTAssertEqual(f.book.tracks.first?.originalFilename, "Two.wav")
        XCTAssertEqual(f.book.sourceID, "audiobookbay"); XCTAssertEqual(f.book.sourceBookID, "recording")
        XCTAssertEqual(try Data(contentsOf: f.root.appending(path: "original.wav")), f.audio)
        XCTAssertFalse(FileManager.default.fileExists(atPath: store.root.appending(path: id + "/Payload/Book/One.wav").path))
        let hints = await payload.receivedHints; XCTAssertEqual(hints, f.metadata.peerHints)
        let magnet = await payload.receivedMagnet; XCTAssertEqual(magnet, f.magnet)
        let backup = String(decoding: try f.library.exportBackup(), as: UTF8.self)
        XCTAssertFalse(backup.contains("magnet:")); XCTAssertFalse(backup.contains("127.0.0.1")); XCTAssertFalse(backup.contains("torrentData"))
    }
    func testDurableReadyCompletesClaimBeforeReadyCallbackAndLateExpiration() async throws {
        let f = try setup(); defer { f.cleanup() }
        let lookup = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio)
        let payload = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio, hold: true)
        let factory = NativeFixtureFactory([lookup, payload]), scheduler = TorrentContinuedScheduler()
        let continuation = DownloadContinuation(scheduler: scheduler, isForeground: { true })
        let store = NativeTorrentStore(library: f.library, defaults: f.defaults, rootURL: f.root.appending(path: "Jobs"), observeSuspension: false,
            continuation: continuation, storageChecker: FixtureTorrentStorageChecker(), engineFactory: { factory.make() })
        let id = try await store.start(bookID: f.book.id, title: f.book.title, magnet: f.magnet)
        try await store.select(id: id, fileIndices: [0])
        for _ in 0..<100 { if await payload.started() { break }; await Task.yield() }
        let task = TorrentContinuedTask(); try XCTUnwrap(scheduler.launches.last)(task)
        let expired = task.onExpiration
        var readyCalls = 0
        store.onReady = { _ in
            readyCalls += 1
            XCTAssertTrue(f.library.hasAudio(f.book))
            XCTAssertEqual(task.completions, [true], "Complete durable success before callbacks or asynchronous cleanup")
            expired?()
        }
        await payload.release()
        try await wait { store.jobs.first?.state == .ready && readyCalls == 1 }
        for _ in 0..<10 { await Task.yield() }
        XCTAssertEqual(task.completions, [true])
        XCTAssertEqual(store.jobs.first?.state, .ready)
        XCTAssertTrue(f.library.hasAudio(f.book))
    }
    func testWrongInfoHashAndUnsafePathsNeverStartPayload() async throws {
        for (hash, path) in [(String(repeating: "b", count: 40), "Book/One.wav"), (String(repeating: "a", count: 40), "../outside.wav")] {
            let f = try setup(hash: hash, path: path); defer { f.cleanup() }
            let engine = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio)
            let store = NativeTorrentStore(library: f.library, defaults: f.defaults, rootURL: f.root.appending(path: "Jobs"), observeSuspension: false, storageChecker: FixtureTorrentStorageChecker(), engineFactory: { engine })
            _ = try await store.start(bookID: f.book.id, title: f.book.title, magnet: f.magnet)
            XCTAssertEqual(store.jobs.first?.state, .failed); XCTAssertTrue(f.book.tracks.isEmpty)
            let downloads = await engine.downloadCalls; XCTAssertEqual(downloads, 0)
        }
    }
    func testCompleteQueuedRecoveryFinishesLocallyDespiteUnrelatedPendingMetadataAdmission() async throws {
        let f = try setup(); defer { f.cleanup() }
        let otherBook = try f.library.createLocalBook(title: "Other metadata request")
        let otherHash = String(repeating: "c", count: 40)
        let otherMetadata = NativeTorrentMetadata(name: "Other", infoHash: otherHash, files: f.metadata.files, torrentData: f.metadata.torrentData)
        let full = NativeTorrentProgress(totalBytes: f.metadata.totalBytes, selectedBytes: f.metadata.files[0].bytes,
            selectedCompletedBytes: f.metadata.files[0].bytes, downloadedBytes: f.metadata.files[0].bytes, verifiedComplete: false)
        let lookup = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio)
        let held = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio, hold: true, initialProgress: full)
        let other = FixtureNativeTorrentEngine(metadata: otherMetadata, audio: f.audio, holdMetadata: true)
        let never = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio)
        let factory = NativeFixtureFactory([lookup, held, other, never]), scheduler = TorrentContinuedScheduler()
        let verifier = FixtureSavedVerifier(expected: f.audio)
        var foreground = true
        let continuation = DownloadContinuation(scheduler: scheduler, allowQueuedAdmission: true, admissionGrace: .zero, isForeground: { foreground })
        let store = NativeTorrentStore(library: f.library, defaults: f.defaults, rootURL: f.root.appending(path: "Jobs"), observeSuspension: false,
            continuation: continuation, storageChecker: FixtureTorrentStorageChecker(), savedVerifier: verifier,
            isForeground: { foreground }, engineFactory: { factory.make() })
        let id = try await store.start(bookID: f.book.id, title: f.book.title, magnet: f.magnet)
        try await store.select(id: id, fileIndices: [0]); try await wait { store.jobs.first(where: { $0.id == id })?.selectedCompletedBytes == full.selectedBytes }
        let admitComplete = try XCTUnwrap(scheduler.launches.last)
        let otherID = try await store.start(bookID: otherBook.id, title: otherBook.title,
            magnet: f.magnet.replacingOccurrences(of: String(repeating: "a", count: 40), with: otherHash), awaitMetadata: false)
        for _ in 0..<100 { if await other.metadataCalls > 0 { break }; await Task.yield() }
        foreground = false; store.handleSuspension()
        try await wait { store.jobs.filter { $0.pauseReason == .waitingForBackground }.count == 2 }
        admitComplete(TorrentContinuedTask())
        // The admitted recovery itself transitions the complete job to Queued;
        // do not send another foreground notification to rescue the old implementation.
        foreground = true; await held.release()
        try await wait { store.jobs.first(where: { $0.id == id })?.state == .ready }
        XCTAssertEqual(store.jobs.first(where: { $0.id == otherID })?.pauseReason, .waitingForBackground)
        let checks = await verifier.calls; let downloads = await never.downloadCalls
        XCTAssertEqual(checks, 1); XCTAssertEqual(downloads, 0, "A complete queued transfer must not enter a fresh network engine")
        XCTAssertTrue(f.library.hasAudio(f.book)); XCTAssertFalse(f.library.hasAudio(otherBook))
        store.cancel(id: otherID); await other.releaseMetadata()
    }
    func testMultipleLocalCandidatesDrainUnderBlockedNetworkWithoutFetching() async throws {
        let f = try setup(); defer { f.cleanup() }
        let root = f.root.appending(path: "Jobs"), lookup = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio)
        let initial = NativeTorrentStore(library: f.library, defaults: f.defaults, rootURL: root, observeSuspension: false,
            storageChecker: FixtureTorrentStorageChecker(), engineFactory: { lookup })
        _ = try await initial.start(bookID: f.book.id, title: f.book.title, magnet: f.magnet)
        var first = try XCTUnwrap(initial.jobs.first)
        first.state = .paused; first.pauseReason = .backgroundTaskEnded; first.selectedIndices = [0]
        first.selectedBytes = f.metadata.files[0].bytes; first.selectedCompletedBytes = first.selectedBytes
        let secondBook = try f.library.createLocalBook(title: "Second complete recording")
        let secondHash = String(repeating: "b", count: 40)
        let metadata = NativeTorrentMetadata(name: "Second", infoHash: secondHash, files: f.metadata.files, torrentData: f.metadata.torrentData)
        let second = NativeTorrentJob(id: UUID().uuidString, bookID: secondBook.id, libraryRecordID: secondBook.persistentModelID,
            title: secondBook.title, createdAt: first.createdAt.addingTimeInterval(1),
            magnet: f.magnet.replacingOccurrences(of: String(repeating: "a", count: 40), with: secondHash), infoHash: secondHash,
            generation: UUID(), state: .paused, metadata: metadata, selectedIndices: [0], selectedBytes: first.selectedBytes,
            selectedCompletedBytes: first.selectedBytes, pauseReason: .interrupted)
        for job in [first, second] {
            let file = root.appending(path: job.id + "/Payload/" + f.metadata.files[0].path)
            try FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
            try f.audio.write(to: file)
        }
        try JSONEncoder().encode([first, second]).write(to: root.appending(path: "jobs.json"), options: .atomic)
        let watcher = FixtureTorrentNetworkWatcher(), policy = DownloadNetworkPolicy(library: f.library, watcher: watcher)
        try policy.setMode(.unmetered); watcher.setExpensive(true)
        let verifier = FixtureSavedVerifier(expected: f.audio), never = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio)
        let reopened = NativeTorrentStore(library: f.library, defaults: f.defaults, rootURL: root, observeSuspension: false,
            networkPolicy: policy, storageChecker: FixtureTorrentStorageChecker(), savedVerifier: verifier, engineFactory: { never })
        try await wait { reopened.jobs.filter { $0.state == .ready }.count == 2 }
        let checks = await verifier.calls; let fetches = await never.downloadCalls
        XCTAssertEqual(checks, 2); XCTAssertEqual(fetches, 0)
        XCTAssertTrue(f.library.hasAudio(f.book)); XCTAssertTrue(f.library.hasAudio(secondBook))
    }
    func testNetworkCompletionPersistsProofAndReservesTaskCompletionUntilLibraryAttachment() async throws {
        let f = try setup(); defer { f.cleanup() }
        let engine = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio)
        let storage = FixtureTorrentStorageChecker(); await storage.holdCopy()
        let scheduler = TorrentContinuedScheduler(), continuation = DownloadContinuation(scheduler: scheduler, isForeground: { true })
        let store = NativeTorrentStore(library: f.library, defaults: f.defaults, rootURL: f.root.appending(path: "Jobs"), observeSuspension: false,
            continuation: continuation, storageChecker: storage, engineFactory: { engine })
        let id = try await store.start(bookID: f.book.id, title: f.book.title, magnet: f.magnet)
        try await store.select(id: id, fileIndices: [0])
        let task = TorrentContinuedTask(); try XCTUnwrap(scheduler.launches.last)(task)
        for _ in 0..<500 { if await storage.attachmentEntered { break }; try await Task.sleep(for: .milliseconds(10)) }
        XCTAssertEqual(store.jobs.first?.selectedCompletedBytes, store.jobs.first?.selectedBytes)
        XCTAssertEqual(store.jobs.first?.verifiedPayloadComplete, true)
        let ledger = try JSONDecoder().decode([NativeTorrentJob].self, from: Data(contentsOf: store.root.appending(path: "jobs.json")))
        XCTAssertEqual(ledger.first?.verifiedPayloadComplete, true, "Authoritative native completion survives a later interruption")
        let progress = try XCTUnwrap(task.progress.last)
        XCTAssertLessThan(progress.0, progress.1, "Network completion is not whole user-task completion")
        XCTAssertTrue(task.completions.isEmpty); XCTAssertFalse(f.library.hasAudio(f.book))
        await storage.releaseCopy(); try await wait { store.jobs.first?.state == .ready }
        try await wait { !task.completions.isEmpty }
        XCTAssertEqual(task.completions, [true]); XCTAssertTrue(f.library.hasAudio(f.book))
    }
    func testAutomaticLegacyFullPayloadFinalizesWithoutNetworkAfterRelaunchAndCorruptionFailsClosed() async throws {
        for corrupt in [false, true] {
            let f = try setup(); defer { f.cleanup() }
            let root = f.root.appending(path: "Jobs")
            let lookup = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio)
            let initial = NativeTorrentStore(library: f.library, defaults: f.defaults, rootURL: root, observeSuspension: false,
                storageChecker: FixtureTorrentStorageChecker(), engineFactory: { lookup })
            let id = try await initial.start(bookID: f.book.id, title: f.book.title, magnet: f.magnet)
            var job = try XCTUnwrap(initial.jobs.first)
            job.state = .paused; job.pauseReason = .backgroundTaskEnded; job.selectedIndices = [0]
            job.selectedBytes = f.metadata.files[0].bytes; job.selectedCompletedBytes = job.selectedBytes
            job.verifiedPayloadComplete = nil // Legacy progress is not itself hash proof.
            let payload = root.appending(path: id + "/Payload")
            let file = payload.appending(path: f.metadata.files[0].path)
            try FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
            var contents = f.audio; if corrupt { contents[contents.count - 1] ^= 1 }
            try contents.write(to: file)
            try JSONEncoder().encode([job]).write(to: root.appending(path: "jobs.json"), options: .atomic)
            let verifier = FixtureSavedVerifier(expected: f.audio), never = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio)
            let scheduler = TorrentContinuedScheduler()
            let reopened = NativeTorrentStore(library: f.library, defaults: f.defaults, rootURL: root, observeSuspension: false,
                continuation: DownloadContinuation(scheduler: scheduler, isForeground: { true }), storageChecker: FixtureTorrentStorageChecker(), savedVerifier: verifier, engineFactory: { never })
            try await wait { reopened.jobs.first?.state == (corrupt ? .failed : .ready) }
            let checks = await verifier.calls; XCTAssertEqual(checks, 1)
            let requests = await never.downloadCalls; let metadataCalls = await never.metadataCalls
            XCTAssertEqual(requests, 0); XCTAssertEqual(metadataCalls, 0); XCTAssertTrue(scheduler.launches.isEmpty, "Automatic local saving does not fabricate a new background request")
            XCTAssertEqual(f.library.hasAudio(f.book), !corrupt)
            if corrupt {
                XCTAssertTrue(FileManager.default.fileExists(atPath: file.path))
                reopened.handleForegroundReturn(); for _ in 0..<20 { await Task.yield() }
                let repeated = await verifier.calls; XCTAssertEqual(repeated, 1, "Failed verification is not retried in a loop")
            } else {
                XCTAssertEqual(reopened.jobs.first?.bookID, f.book.id)
                XCTAssertEqual(f.book.tracks.count, 1)
            }
        }
    }
    func testAutomaticFinalizationIgnoresIncompleteManualAndCancelledTransfers() async throws {
        for kind in ["incomplete", "manual", "cancelled"] {
            let f = try setup(); defer { f.cleanup() }
            let root = f.root.appending(path: "Jobs"), engine = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio)
            let first = NativeTorrentStore(library: f.library, defaults: f.defaults, rootURL: root, observeSuspension: false,
                storageChecker: FixtureTorrentStorageChecker(), engineFactory: { engine })
            _ = try await first.start(bookID: f.book.id, title: f.book.title, magnet: f.magnet)
            var job = try XCTUnwrap(first.jobs.first); job.selectedIndices = [0]; job.selectedBytes = f.metadata.files[0].bytes
            job.selectedCompletedBytes = job.selectedBytes - (kind == "incomplete" ? 1 : 0)
            job.state = kind == "cancelled" ? .cancelled : .paused
            job.pauseReason = kind == "manual" ? .manual : .backgroundTaskEnded
            try JSONEncoder().encode([job]).write(to: root.appending(path: "jobs.json"), options: .atomic)
            let verifier = FixtureSavedVerifier(expected: f.audio)
            let reopened = NativeTorrentStore(library: f.library, defaults: f.defaults, rootURL: root, observeSuspension: false,
                storageChecker: FixtureTorrentStorageChecker(), savedVerifier: verifier, engineFactory: { engine })
            reopened.handleForegroundReturn(); for _ in 0..<30 { await Task.yield() }
            let checks = await verifier.calls; XCTAssertEqual(checks, 0)
            XCTAssertEqual(reopened.jobs.first?.state, job.state); XCTAssertFalse(f.library.hasAudio(f.book))
        }
    }
    func testPartialWantedBlocksAdvanceDeterminateSystemProgressBeforeFirstVerifiedPiece() async throws {
        let f = try setup(); defer { f.cleanup() }
        let lookup = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio)
        let bytes = f.metadata.files[0].bytes
        let partial = NativeTorrentProgress(totalBytes: f.metadata.totalBytes, selectedBytes: bytes,
            selectedCompletedBytes: 0, downloadedBytes: 120, verifiedComplete: false, wantedDoneBytes: 120, wantedTotalBytes: bytes + 512)
        let held = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio, hold: true, initialProgress: partial)
        let factory = NativeFixtureFactory([lookup, held]), scheduler = TorrentContinuedScheduler()
        let continuation = DownloadContinuation(scheduler: scheduler, isForeground: { true })
        let store = NativeTorrentStore(library: f.library, defaults: f.defaults, rootURL: f.root.appending(path: "Jobs"), observeSuspension: false,
            continuation: continuation, storageChecker: FixtureTorrentStorageChecker(), engineFactory: { factory.make() })
        let id = try await store.start(bookID: f.book.id, title: f.book.title, magnet: f.magnet)
        try await store.select(id: id, fileIndices: [0])
        let task = TorrentContinuedTask(); try XCTUnwrap(scheduler.launches.last)(task)
        try await wait { store.jobs.first?.downloadedBytes == 120 }
        XCTAssertEqual(store.jobs.first?.selectedCompletedBytes, 0, "Unhashed blocks are not verified selected audio")
        let reported = try XCTUnwrap(task.progress.last)
        XCTAssertEqual(reported.0, Int64(Double(120) / Double(bytes + 512) * Double(bytes)))
        XCTAssertEqual(reported.1, NativeTorrentWorkBudget(selectedBytes: bytes).total)
        XCTAssertGreaterThan(Double(reported.0) / Double(reported.1), 0)
        await held.release(); try await wait { store.jobs.first?.state == .ready }
    }
    func testSlowLargeTransferReportsEachRealBlockButNeverInventsIdleProgressAndExpiryJoins() async throws {
        let f = try setup(); defer { f.cleanup() }
        let bytes: Int64 = 1_510_000_000
        let metadata = NativeTorrentMetadata(name: "Large slow original fixture", infoHash: f.metadata.infoHash,
            files: [NativeTorrentFile(index: 0, path: f.metadata.files[0].path, bytes: bytes)], torrentData: f.metadata.torrentData,
            peerHints: f.metadata.peerHints)
        let lookup = FixtureNativeTorrentEngine(metadata: metadata, audio: f.audio)
        let initial = NativeTorrentProgress(totalBytes: bytes, selectedBytes: bytes, selectedCompletedBytes: 0,
            downloadedBytes: 0, verifiedComplete: false, wantedDoneBytes: 0, wantedTotalBytes: bytes)
        let held = FixtureNativeTorrentEngine(metadata: metadata, audio: f.audio, hold: true, initialProgress: initial)
        let factory = NativeFixtureFactory([lookup, held]), scheduler = TorrentContinuedScheduler()
        var foreground = true
        let continuation = DownloadContinuation(scheduler: scheduler, isForeground: { foreground })
        let store = NativeTorrentStore(library: f.library, defaults: f.defaults, rootURL: f.root.appending(path: "Jobs"), observeSuspension: false,
            continuation: continuation, storageChecker: FixtureTorrentStorageChecker(), isForeground: { foreground }, engineFactory: { factory.make() })
        let id = try await store.start(bookID: f.book.id, title: f.book.title, magnet: f.magnet)
        try await store.select(id: id, fileIndices: [0]); try await waitForDownload(held)
        let task = TorrentContinuedTask(); try XCTUnwrap(scheduler.launches.last)(task)
        XCTAssertEqual(store.jobs.first?.state, .downloading)
        XCTAssertTrue(continuation.isAdmitted(id: id))
        foreground = false; store.handleSuspension()
        let expectedTotal = NativeTorrentWorkBudget(selectedBytes: bytes).total
        for block in 1...4 {
            let done = Int64(block * 16384)
            await held.emit(NativeTorrentProgress(totalBytes: bytes, selectedBytes: bytes, selectedCompletedBytes: 0,
                downloadedBytes: done, verifiedComplete: false, wantedDoneBytes: done, wantedTotalBytes: bytes))
            try await wait { store.jobs.first?.downloadedBytes == done }
            XCTAssertEqual(task.progress.last?.0, done, "Each actual block must reach system Progress, even below old 1/8000 threshold")
            XCTAssertEqual(task.progress.last?.1, expectedTotal)
        }
        let actual = try XCTUnwrap(task.progress.last)
        await held.emit(NativeTorrentProgress(totalBytes: bytes, selectedBytes: bytes, selectedCompletedBytes: 0,
            downloadedBytes: 65536, verifiedComplete: false, wantedDoneBytes: 65536, wantedTotalBytes: bytes))
        for _ in 0..<10 { await Task.yield() }
        XCTAssertEqual(task.progress.last?.0, actual.0, "Repeated idle polls are not a heartbeat or fabricated work")
        XCTAssertEqual(store.jobs.first?.selectedCompletedBytes, 0)
        task.onExpiration?(); try await wait { store.jobs.first?.state == .paused }
        XCTAssertEqual(store.jobs.first?.pauseReason, .backgroundTaskEnded)
        XCTAssertTrue(task.completions.isEmpty)
        await held.release(); try await wait { task.completions == [false] }
        foreground = true; store.handleForegroundReturn()
        for _ in 0..<10 { await Task.yield() }
        XCTAssertEqual(store.jobs.first?.state, .paused, "Ambiguous system/user expiration requires explicit resume")
        XCTAssertFalse(f.library.hasAudio(f.book))
    }
    func testByteScaleWorkBudgetRemainsBoundedAndReservesRealFinishingMilestones() {
        for size: Int64 in [0, 1, 1_510_000_000, Int64.max] {
            let budget = NativeTorrentWorkBudget(selectedBytes: size)
            XCTAssertGreaterThan(budget.total, budget.network)
            XCTAssertEqual(budget.networkCompleted(done: Int64.max, total: 100), budget.network)
            XCTAssertEqual(budget.networkCompleted(done: -1, total: 100), 0)
            XCTAssertLessThan(budget.phaseCompleted(9000), budget.total)
            XCTAssertEqual(budget.phaseCompleted(10000), budget.total)
        }
    }
    func testWantedProgressClampsInvalidCountersAndUsesKnownVerifiedFallback() {
        var value = NativeTorrentProgress(totalBytes: 1000, selectedBytes: 500, selectedCompletedBytes: 100,
            downloadedBytes: 2000, verifiedComplete: false, wantedDoneBytes: 900, wantedTotalBytes: 600)
        XCTAssertEqual(value.systemProgress.completed, 600); XCTAssertEqual(value.systemProgress.total, 600)
        value.wantedDoneBytes = -10; XCTAssertEqual(value.systemProgress.completed, 0)
        value.wantedTotalBytes = 0
        XCTAssertEqual(value.systemProgress.completed, 100); XCTAssertEqual(value.systemProgress.total, 500)
        value.wantedTotalBytes = nil
        XCTAssertEqual(value.systemProgress.completed, 100); XCTAssertEqual(value.systemProgress.total, 500)
    }
    func testStagingProtectionPreparationPreservesExistingBytesAndCompletes() async throws {
        _ = try await prepareProtectedExistingJobFixture()
    }
    func testPrivateExistingJobCheckpointAndPayloadUseAfterFirstUnlockProtectionOnResume() async throws {
        let result = try await prepareProtectedExistingJobFixture()
        #if targetEnvironment(simulator)
        if result.probe == nil {
            XCTAssertTrue(result.applied.allSatisfy { $0 == nil }, "Inconsistent attributes are a regression, not unsupported capability")
            throw XCTSkip("Simulator Foundation omits protectionKey even for an independently protected probe; verify protection classes and locked access on physical iPhone.")
        }
        #endif
        // Physical devices never skip a missing or wrong protection class.
        XCTAssertEqual(result.probe, FileProtectionType.completeUntilFirstUserAuthentication.rawValue)
        for value in result.applied { XCTAssertEqual(value, FileProtectionType.completeUntilFirstUserAuthentication.rawValue) }
    }
    private func prepareProtectedExistingJobFixture() async throws -> (probe: String?, applied: [String?]) {
        let f = try setup(); defer { f.cleanup() }
        // Independent Foundation-only probe: no Store or app preparation code.
        let probe = f.root.appending(path: "protection-capability-probe")
        try Data("probe".utf8).write(to: probe, options: [.completeFileProtection])
        try FileManager.default.setAttributes([.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication], ofItemAtPath: probe.path)
        func protection(_ url: URL) throws -> String? {
            let attributes = try FileManager.default.attributesOfItem(atPath: url.path)
            return (attributes[.protectionKey] as? FileProtectionType)?.rawValue ?? (attributes[.protectionKey] as? String)
        }
        let probeValue = try protection(probe)
        let lookup = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio)
        let held = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio, hold: true)
        let factory = NativeFixtureFactory([lookup, held])
        let store = NativeTorrentStore(library: f.library, defaults: f.defaults, rootURL: f.root.appending(path: "Jobs"), observeSuspension: false,
            storageChecker: FixtureTorrentStorageChecker(), engineFactory: { factory.make() })
        let id = try await store.start(bookID: f.book.id, title: f.book.title, magnet: f.magnet)
        let directory = store.root.appending(path: id), payload = directory.appending(path: "Payload")
        let original = payload.appending(path: f.metadata.files[0].path), checkpoint = directory.appending(path: "resume.bin")
        try FileManager.default.createDirectory(at: original.deletingLastPathComponent(), withIntermediateDirectories: true)
        try f.audio.write(to: original, options: [.completeFileProtection])
        try Data("old checkpoint".utf8).write(to: checkpoint, options: [.completeFileProtection])
        try FileManager.default.setAttributes([.protectionKey: FileProtectionType.complete], ofItemAtPath: payload.path)
        try await store.select(id: id, fileIndices: [0]); try await wait { store.jobs.first?.selectedCompletedBytes ?? 0 > 0 }
        XCTAssertEqual(try Data(contentsOf: original), f.audio, "Preparation cannot rewrite existing payload")
        XCTAssertEqual(try Data(contentsOf: checkpoint), Data("old checkpoint".utf8), "Preparation cannot rewrite the checkpoint")
        XCTAssertEqual(try Data(contentsOf: probe), Data("probe".utf8), "Unrelated sibling remains unchanged")
        let applied = try [store.root, directory, payload, original, checkpoint].map(protection)
        await held.release(); try await wait { store.jobs.first?.state == .ready }
        return (probeValue, applied)
    }
    func testQueuedPayloadRequestsAdmissionOnlyWhenItCanStartAndBackgroundHandoffWaits() async throws {
        for background in [false, true] {
            let f = try setup(); defer { f.cleanup() }
            let secondBook = try f.library.createLocalBook(title: "Second original work")
            let secondHash = String(repeating: "b", count: 40)
            let secondMetadata = NativeTorrentMetadata(name: "Second", infoHash: secondHash, files: f.metadata.files,
                torrentData: f.metadata.torrentData, peerHints: f.metadata.peerHints)
            let firstLookup = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio)
            let secondLookup = FixtureNativeTorrentEngine(metadata: secondMetadata, audio: f.audio)
            let firstPayload = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio, hold: true)
            let secondPayload = FixtureNativeTorrentEngine(metadata: secondMetadata, audio: f.audio, hold: true)
            let factory = NativeFixtureFactory([firstLookup, secondLookup, firstPayload, secondPayload])
            let scheduler = TorrentContinuedScheduler()
            var foreground = true
            let continuation = DownloadContinuation(scheduler: scheduler, allowQueuedAdmission: true, isForeground: { foreground })
            let store = NativeTorrentStore(library: f.library, defaults: f.defaults, rootURL: f.root.appending(path: "Jobs"), observeSuspension: false,
                continuation: continuation, storageChecker: FixtureTorrentStorageChecker(), isForeground: { foreground }, engineFactory: { factory.make() })
            store.setMaximumConcurrentDownloads(1) // Explicit serial-mode regression.
            let firstID = try await store.start(bookID: f.book.id, title: f.book.title, magnet: f.magnet)
            let secondID = try await store.start(bookID: secondBook.id, title: secondBook.title,
                magnet: f.magnet.replacingOccurrences(of: String(repeating: "a", count: 40), with: secondHash))
            try await store.select(id: firstID, fileIndices: [0])
            try await wait { store.jobs.first(where: { $0.id == firstID })?.selectedCompletedBytes ?? 0 > 0 }
            let submissions = scheduler.launches.count
            try await store.select(id: secondID, fileIndices: [0])
            XCTAssertEqual(store.jobs.first(where: { $0.id == secondID })?.state, .queued)
            XCTAssertEqual(scheduler.launches.count, submissions, "Waiting payload must not consume a system slot")
            foreground = !background
            await firstPayload.release()
            try await wait { store.jobs.first(where: { $0.id == firstID })?.state == .ready }
            if background {
                XCTAssertEqual(store.jobs.first(where: { $0.id == secondID })?.state, .queued)
                XCTAssertNil(store.jobs.first(where: { $0.id == secondID })?.pauseReason)
                XCTAssertEqual(scheduler.launches.count, submissions)
                let calls = await secondPayload.downloadCalls; XCTAssertEqual(calls, 0)
                foreground = true; store.handleForegroundReturn()
                try await wait { store.jobs.first(where: { $0.id == secondID })?.state == .downloading }
                XCTAssertEqual(scheduler.launches.count, submissions + 1)
                try await waitForDownload(secondPayload)
                await secondPayload.release()
                try await wait { store.jobs.first(where: { $0.id == secondID })?.state == .ready }
            } else {
                try await wait { store.jobs.first(where: { $0.id == secondID })?.state == .downloading }
                XCTAssertEqual(scheduler.launches.count, submissions + 1)
                try await waitForDownload(secondPayload)
                await secondPayload.release()
                try await wait { store.jobs.first(where: { $0.id == secondID })?.state == .ready }
            }
        }
    }
    func testDelayedSubmissionRejectionBeforeDuringAndAfterCheckpointRecoversOnlyCurrentIntent() async throws {
        for timing in ["before", "during", "after"] {
            let f = try setup(); defer { f.cleanup() }
            let lookup = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio)
            let held = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio, hold: true)
            let restored = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio, hold: true)
            let factory = NativeFixtureFactory([lookup, held, restored]), scheduler = TorrentContinuedScheduler()
            var foreground = true
            let continuation = DownloadContinuation(scheduler: scheduler, allowQueuedAdmission: true, admissionGrace: .zero, isForeground: { foreground })
            let store = NativeTorrentStore(library: f.library, defaults: f.defaults, rootURL: f.root.appending(path: "Jobs"), observeSuspension: false,
                continuation: continuation, storageChecker: FixtureTorrentStorageChecker(), isForeground: { foreground }, engineFactory: { factory.make() })
            let id = try await store.start(bookID: f.book.id, title: f.book.title, magnet: f.magnet)
            try await store.select(id: id, fileIndices: [0]); try await wait { store.jobs.first?.selectedCompletedBytes ?? 0 > 0 }
            let reject = try XCTUnwrap(scheduler.rejections.last)
            if timing == "before" {
                reject(1)
                XCTAssertEqual(store.jobs.first?.state, .downloading, "Foreground rejection cannot stop foreground work")
            }
            foreground = false; store.handleSuspension()
            if timing == "before" { try await wait { store.jobs.first?.pauseReason == .backgroundUnavailable } }
            else {
                try await wait { store.jobs.first?.pauseReason == .waitingForBackground }
                if timing == "after" {
                    await held.release()
                    for _ in 0..<100 { if await held.cancelCalls >= 2 { break }; await Task.yield() }
                    for _ in 0..<10 { await Task.yield() }
                }
                reject(1)
                XCTAssertEqual(store.jobs.first?.pauseReason, .backgroundUnavailable)
            }
            foreground = true; store.handleForegroundReturn()
            if timing != "after" {
                let before = await restored.downloadCalls; XCTAssertEqual(before, 0)
                await held.release()
            }
            try await waitForDownload(restored)
            reject(1) // Rejection from the superseded token must not affect this generation.
            XCTAssertEqual(store.jobs.first?.state, .downloading)
            await restored.release(); try await wait { store.jobs.first?.state == .ready }
        }
    }
    func testDeniedActiveTransferRestoresBeforeQueuedBookAfterCheckpointOnForegroundReturn() async throws {
        let f = try setup(); defer { f.cleanup() }
        let secondBook = try f.library.createLocalBook(title: "Second work")
        let secondHash = String(repeating: "b", count: 40)
        let secondMetadata = NativeTorrentMetadata(name: "Second", infoHash: secondHash, files: f.metadata.files,
            torrentData: f.metadata.torrentData, peerHints: f.metadata.peerHints)
        let firstLookup = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio)
        let secondLookup = FixtureNativeTorrentEngine(metadata: secondMetadata, audio: f.audio)
        let held = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio, hold: true)
        let restored = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio, hold: true)
        let secondPayload = FixtureNativeTorrentEngine(metadata: secondMetadata, audio: f.audio, hold: true)
        let factory = NativeFixtureFactory([firstLookup, secondLookup, held, restored, secondPayload])
        let scheduler = TorrentContinuedScheduler(); scheduler.deny = true
        var foreground = true
        let continuation = DownloadContinuation(scheduler: scheduler, allowQueuedAdmission: true, admissionGrace: .zero, isForeground: { foreground })
        let store = NativeTorrentStore(library: f.library, defaults: f.defaults, rootURL: f.root.appending(path: "Jobs"), observeSuspension: false,
            continuation: continuation, storageChecker: FixtureTorrentStorageChecker(), isForeground: { foreground }, engineFactory: { factory.make() })
        store.setMaximumConcurrentDownloads(1) // Explicit serial-mode regression.
        let firstID = try await store.start(bookID: f.book.id, title: f.book.title, magnet: f.magnet)
        let secondID = try await store.start(bookID: secondBook.id, title: secondBook.title,
            magnet: f.magnet.replacingOccurrences(of: String(repeating: "a", count: 40), with: secondHash))
        try await store.select(id: firstID, fileIndices: [0]); try await wait { store.jobs.first(where: { $0.id == firstID })?.selectedCompletedBytes ?? 0 > 0 }
        try await store.select(id: secondID, fileIndices: [0])
        foreground = false; store.handleSuspension()
        try await wait { store.jobs.first(where: { $0.id == firstID })?.pauseReason == .backgroundUnavailable }
        foreground = true; store.handleForegroundReturn(); store.handleForegroundReturn()
        let before = await restored.downloadCalls; XCTAssertEqual(before, 0, "Writer must join before recovery")
        XCTAssertEqual(store.jobs.first(where: { $0.id == secondID })?.state, .queued)
        await held.release(); try await waitForDownload(restored)
        XCTAssertEqual(store.jobs.first(where: { $0.id == firstID })?.state, .downloading)
        XCTAssertEqual(store.jobs.first(where: { $0.id == secondID })?.state, .queued)
        let secondBefore = await secondPayload.downloadCalls; XCTAssertEqual(secondBefore, 0)
        await restored.release(); try await wait { store.jobs.first(where: { $0.id == firstID })?.state == .ready }
        try await waitForDownload(secondPayload)
        await secondPayload.release(); try await wait { store.jobs.first(where: { $0.id == secondID })?.state == .ready }
    }
    func testManualPauseAfterBackgroundDenialRevokesForegroundRecovery() async throws {
        let f = try setup(); defer { f.cleanup() }
        let lookup = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio)
        let held = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio, hold: true)
        let never = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio)
        let factory = NativeFixtureFactory([lookup, held, never]), scheduler = TorrentContinuedScheduler(); scheduler.deny = true
        var foreground = true
        let continuation = DownloadContinuation(scheduler: scheduler, allowQueuedAdmission: true, admissionGrace: .zero, isForeground: { foreground })
        let store = NativeTorrentStore(library: f.library, defaults: f.defaults, rootURL: f.root.appending(path: "Jobs"), observeSuspension: false,
            continuation: continuation, storageChecker: FixtureTorrentStorageChecker(), isForeground: { foreground }, engineFactory: { factory.make() })
        let id = try await store.start(bookID: f.book.id, title: f.book.title, magnet: f.magnet)
        try await store.select(id: id, fileIndices: [0]); try await wait { store.jobs.first?.selectedCompletedBytes ?? 0 > 0 }
        foreground = false; store.handleSuspension(); try await wait { store.jobs.first?.pauseReason == .backgroundUnavailable }
        store.pause(id: id)
        scheduler.rejections.last?(1)
        foreground = true; store.handleForegroundReturn()
        await held.release(); for _ in 0..<50 { await Task.yield() }
        XCTAssertEqual(store.jobs.first?.pauseReason, .manual)
        let calls = await never.downloadCalls; XCTAssertEqual(calls, 0)
        XCTAssertTrue(f.book.tracks.isEmpty)
    }
    func testLateQueuedAdmissionWaitsForCheckpointThenResumesSameIntentInBackground() async throws {
        let f = try setup(); defer { f.cleanup() }
        let lookup = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio)
        let held = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio, hold: true)
        let resumed = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio, hold: true)
        let factory = NativeFixtureFactory([lookup, held, resumed]), scheduler = TorrentContinuedScheduler()
        var foreground = true
        let continuation = DownloadContinuation(scheduler: scheduler, allowQueuedAdmission: true, admissionGrace: .zero, isForeground: { foreground })
        let store = NativeTorrentStore(library: f.library, defaults: f.defaults, rootURL: f.root.appending(path: "Jobs"), observeSuspension: false,
            continuation: continuation, storageChecker: FixtureTorrentStorageChecker(), isForeground: { foreground }, engineFactory: { factory.make() })
        let id = try await store.start(bookID: f.book.id, title: f.book.title, magnet: f.magnet)
        try await store.select(id: id, fileIndices: [0])
        try await wait { store.jobs.first?.selectedCompletedBytes ?? 0 > 0 }
        foreground = false; store.handleSuspension()
        try await wait { store.jobs.first?.pauseReason == .waitingForBackground }
        let submitted = scheduler.launches.count
        let task = TorrentContinuedTask(); try XCTUnwrap(scheduler.launches.last)(task)
        for _ in 0..<20 { await Task.yield() }
        let before = await resumed.downloadCalls; XCTAssertEqual(before, 0, "Admission cannot overtake the old writer")
        await held.release()
        try await wait { store.jobs.first?.state == .downloading }
        XCTAssertEqual(scheduler.launches.count, submitted, "Reuse admitted claim, do not request another")
        XCTAssertNil(store.jobs.first?.pauseReason)
        try await waitForDownload(resumed)
        await resumed.release(); try await wait { store.jobs.first?.state == .ready }
    }
    func testExplicitActionsAndNetworkRevokeQueuedIntentBeforeLateAdmission() async throws {
        for action in ["manual", "cancel", "network", "remove", "expiry"] {
            let f = try setup(); defer { f.cleanup() }
            let lookup = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio)
            let held = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio, hold: true)
            let never = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio)
            let factory = NativeFixtureFactory([lookup, held, never]), scheduler = TorrentContinuedScheduler()
            let watcher = FixtureTorrentNetworkWatcher()
            let policy = DownloadNetworkPolicy(library: f.library, watcher: watcher)
            try policy.setMode(.unmetered)
            var foreground = true
            let continuation = DownloadContinuation(scheduler: scheduler, allowQueuedAdmission: true, admissionGrace: .zero, isForeground: { foreground })
            let store = NativeTorrentStore(library: f.library, defaults: f.defaults, rootURL: f.root.appending(path: "Jobs"), observeSuspension: false,
                continuation: continuation, networkPolicy: policy, storageChecker: FixtureTorrentStorageChecker(), isForeground: { foreground }, engineFactory: { factory.make() })
            let id = try await store.start(bookID: f.book.id, title: f.book.title, magnet: f.magnet)
            try await store.select(id: id, fileIndices: [0]); try await wait { store.jobs.first?.selectedCompletedBytes ?? 0 > 0 }
            foreground = false; store.handleSuspension(); try await wait { store.jobs.first?.pauseReason == .waitingForBackground }
            var removal: Task<Void, Error>?
            let late = TorrentContinuedTask()
            switch action {
            case "manual": store.pause(id: id)
            case "cancel": store.cancel(id: id)
            case "network": watcher.setExpensive(true)
            case "remove": removal = Task { try await store.remove(id: id) }; try await wait { store.jobs.first?.state == .cancelled }
            default:
                try XCTUnwrap(scheduler.launches.last)(late)
                late.onExpiration?()
                try await wait { store.jobs.first?.pauseReason == .backgroundTaskEnded }
            }
            if action == "manual" { scheduler.rejections.last?(1) }
            if action != "expiry" { try XCTUnwrap(scheduler.launches.last)(late) }
            await held.release(); try await removal?.value
            for _ in 0..<50 { await Task.yield() }
            switch action {
            case "manual": XCTAssertEqual(store.jobs.first?.pauseReason, .manual)
            case "cancel": XCTAssertEqual(store.jobs.first?.state, .cancelled)
            case "network": XCTAssertEqual(store.jobs.first?.pauseReason, .network)
            case "remove": XCTAssertTrue(store.jobs.isEmpty)
            default: XCTAssertEqual(store.jobs.first?.pauseReason, .backgroundTaskEnded)
            }
            let calls = await never.downloadCalls; XCTAssertEqual(calls, 0, action)
            foreground = true; watcher.setExpensive(false); store.handleForegroundReturn()
            for _ in 0..<10 { await Task.yield() }
            XCTAssertTrue(f.book.tracks.isEmpty, "Revoked intent must not attach or automatically restart")
        }
    }
    func testForegroundAdmissionDuringCheckpointReusesLiveTaskWithoutFalseFailureForMetadataAndPayload() async throws {
        for metadataOnly in [false, true] {
            let f = try setup(); defer { f.cleanup() }
            let lookup = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio)
            let held = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio, hold: !metadataOnly, holdMetadata: metadataOnly)
            let resumed = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio, hold: !metadataOnly)
            let factory = NativeFixtureFactory(metadataOnly ? [held, resumed] : [lookup, held, resumed])
            let scheduler = TorrentContinuedScheduler()
            var foreground = true
            let continuation = DownloadContinuation(scheduler: scheduler, allowQueuedAdmission: true, admissionGrace: .zero, isForeground: { foreground })
            let store = NativeTorrentStore(library: f.library, defaults: f.defaults, rootURL: f.root.appending(path: "Jobs"), observeSuspension: false,
                continuation: continuation, storageChecker: FixtureTorrentStorageChecker(), isForeground: { foreground }, engineFactory: { factory.make() })
            let id = try await store.start(bookID: f.book.id, title: f.book.title, magnet: f.magnet, awaitMetadata: !metadataOnly)
            if metadataOnly {
                for _ in 0..<100 { if await held.metadataCalls > 0 { break }; await Task.yield() }
            } else {
                try await store.select(id: id, fileIndices: [0]); try await wait { store.jobs.first?.selectedCompletedBytes ?? 0 > 0 }
            }
            foreground = false; store.handleSuspension(); try await wait { store.jobs.first?.pauseReason == .waitingForBackground }
            let submissions = scheduler.launches.count
            foreground = true; store.handleForegroundReturn()
            let live = TorrentContinuedTask(); try XCTUnwrap(scheduler.launches.last)(live)
            XCTAssertTrue(live.completions.isEmpty)
            if metadataOnly { await held.releaseMetadata() }
            else { await held.release() }
            if metadataOnly { try await wait { store.jobs.first?.state == .choosing } }
            else {
                try await waitForDownload(resumed)
                XCTAssertTrue(live.completions.isEmpty, "Normal foreground handoff must not publish Task Failed")
                await resumed.release(); try await wait { store.jobs.first?.state == .ready }
            }
            XCTAssertEqual(scheduler.launches.count, submissions, "Reuse the already admitted claim/token")
            try await wait { !live.completions.isEmpty }
            XCTAssertEqual(live.completions, [true])
        }
    }
    func testForegroundReturnDuringCheckpointUsesFreshIntentAndRejectsLateOldAdmission() async throws {
        let f = try setup(); defer { f.cleanup() }
        let lookup = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio)
        let held = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio, hold: true)
        let resumed = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio, hold: true)
        let factory = NativeFixtureFactory([lookup, held, resumed]), scheduler = TorrentContinuedScheduler()
        var foreground = true
        let continuation = DownloadContinuation(scheduler: scheduler, allowQueuedAdmission: true, admissionGrace: .zero, isForeground: { foreground })
        let store = NativeTorrentStore(library: f.library, defaults: f.defaults, rootURL: f.root.appending(path: "Jobs"), observeSuspension: false,
            continuation: continuation, storageChecker: FixtureTorrentStorageChecker(), isForeground: { foreground }, engineFactory: { factory.make() })
        let id = try await store.start(bookID: f.book.id, title: f.book.title, magnet: f.magnet)
        try await store.select(id: id, fileIndices: [0]); try await wait { store.jobs.first?.selectedCompletedBytes ?? 0 > 0 }
        foreground = false; store.handleSuspension(); try await wait { store.jobs.first?.pauseReason == .waitingForBackground }
        let oldLaunch = try XCTUnwrap(scheduler.launches.last), count = scheduler.launches.count
        foreground = true; store.handleForegroundReturn(); store.handleForegroundReturn()
        let before = await resumed.downloadCalls; XCTAssertEqual(before, 0)
        await held.release(); try await wait { store.jobs.first?.state == .downloading }
        XCTAssertEqual(scheduler.launches.count, count + 1)
        let late = TorrentContinuedTask(); oldLaunch(late)
        XCTAssertEqual(late.completions, [false])
        try await waitForDownload(resumed)
        await resumed.release(); try await wait { store.jobs.first?.state == .ready }
        let calls = await resumed.downloadCalls; XCTAssertEqual(calls, 1)
    }
    func testWaitingIntentIsNotReconstructedAfterColdStartAndLegacyLedgerDecodes() async throws {
        let f = try setup(); defer { f.cleanup() }
        let lookup = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio)
        let held = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio, hold: true)
        let factory = NativeFixtureFactory([lookup, held]), scheduler = TorrentContinuedScheduler()
        var foreground = true
        let continuation = DownloadContinuation(scheduler: scheduler, allowQueuedAdmission: true, admissionGrace: .zero, isForeground: { foreground })
        let root = f.root.appending(path: "Jobs")
        let store = NativeTorrentStore(library: f.library, defaults: f.defaults, rootURL: root, observeSuspension: false,
            continuation: continuation, storageChecker: FixtureTorrentStorageChecker(), isForeground: { foreground }, engineFactory: { factory.make() })
        let id = try await store.start(bookID: f.book.id, title: f.book.title, magnet: f.magnet)
        try await store.select(id: id, fileIndices: [0]); try await wait { store.jobs.first?.selectedCompletedBytes ?? 0 > 0 }
        // An older ledger lacks the optional reason key entirely.
        let oldData = try JSONEncoder().encode(try XCTUnwrap(store.jobs.first))
        var oldObject = try XCTUnwrap(JSONSerialization.jsonObject(with: oldData) as? [String: Any])
        oldObject.removeValue(forKey: "pauseReason")
        let decoded = try JSONDecoder().decode(NativeTorrentJob.self, from: JSONSerialization.data(withJSONObject: oldObject))
        XCTAssertNil(decoded.pauseReason)
        foreground = false; store.handleSuspension(); try await wait { store.jobs.first?.pauseReason == .waitingForBackground }
        await held.release(); for _ in 0..<50 { await Task.yield() }
        let newScheduler = TorrentContinuedScheduler()
        let reopened = NativeTorrentStore(library: f.library, defaults: f.defaults, rootURL: root, observeSuspension: false,
            continuation: DownloadContinuation(scheduler: newScheduler, allowQueuedAdmission: true, isForeground: { true }),
            storageChecker: FixtureTorrentStorageChecker(), engineFactory: { lookup })
        reopened.handleForegroundReturn()
        XCTAssertEqual(reopened.jobs.first?.state, .paused)
        XCTAssertEqual(reopened.jobs.first?.pauseReason, .interrupted)
        XCTAssertTrue(newScheduler.launches.isEmpty)
        store.cancel(id: id)
    }
    func testQueuedMetadataAdmissionResumesOnlyAfterOldMetadataWorkerJoins() async throws {
        let f = try setup(); defer { f.cleanup() }
        let held = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio, holdMetadata: true)
        let lookup = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio)
        let factory = NativeFixtureFactory([held, lookup]), scheduler = TorrentContinuedScheduler()
        var foreground = true
        let continuation = DownloadContinuation(scheduler: scheduler, allowQueuedAdmission: true, admissionGrace: .zero, isForeground: { foreground })
        let store = NativeTorrentStore(library: f.library, defaults: f.defaults, rootURL: f.root.appending(path: "Jobs"), observeSuspension: false,
            continuation: continuation, storageChecker: FixtureTorrentStorageChecker(), isForeground: { foreground }, engineFactory: { factory.make() })
        _ = try await store.start(bookID: f.book.id, title: f.book.title, magnet: f.magnet, awaitMetadata: false)
        for _ in 0..<100 { if await held.metadataCalls > 0 { break }; await Task.yield() }
        foreground = false; store.handleSuspension(); try await wait { store.jobs.first?.pauseReason == .waitingForBackground }
        let task = TorrentContinuedTask(); try XCTUnwrap(scheduler.launches.last)(task)
        let before = await lookup.metadataCalls; XCTAssertEqual(before, 0)
        await held.releaseMetadata()
        try await wait { store.jobs.first?.state == .choosing }
        let calls = await lookup.metadataCalls; XCTAssertEqual(calls, 1)
        XCTAssertEqual(scheduler.launches.count, 1, "Metadata restart must reuse queued admission")
        XCTAssertTrue(f.book.tracks.isEmpty)
    }
    func testSavedPieceCheckRetainsHistoricalProgressThenUsesActualRecheckedBytes() async throws {
        let f = try setup(); defer { f.cleanup() }
        let lookup = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio)
        let held = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio, hold: true)
        let factory = NativeFixtureFactory([lookup, held])
        let store = NativeTorrentStore(library: f.library, defaults: f.defaults, rootURL: f.root.appending(path: "Jobs"), observeSuspension: false,
            storageChecker: FixtureTorrentStorageChecker(), engineFactory: { factory.make() })
        let id = try await store.start(bookID: f.book.id, title: f.book.title, magnet: f.magnet)
        try await store.select(id: id, fileIndices: [0])
        try await wait { store.jobs.first?.selectedCompletedBytes ?? 0 > 0 }
        let previous = try XCTUnwrap(store.jobs.first)
        await held.emit(NativeTorrentProgress(totalBytes: f.metadata.totalBytes, selectedBytes: previous.selectedBytes,
            selectedCompletedBytes: 0, downloadedBytes: 0, verifiedComplete: false, checkingSavedPieces: true))
        try await wait { store.checkingSavedPieceIDs.contains(id) }
        XCTAssertEqual(store.jobs.first?.state, .checking)
        XCTAssertEqual(store.jobs.first?.selectedCompletedBytes, previous.selectedCompletedBytes)
        XCTAssertEqual(store.jobs.first?.downloadedBytes, previous.downloadedBytes)
        XCTAssertNil(store.estimatedRemainingSeconds(id: id), "Rehashing is not network downloading")
        // A damaged previously saved piece must reduce the actual verified result;
        // preserving the historical display must never fake completion.
        let actual = previous.selectedBytes / 4
        await held.emit(NativeTorrentProgress(totalBytes: f.metadata.totalBytes, selectedBytes: previous.selectedBytes,
            selectedCompletedBytes: actual, downloadedBytes: previous.downloadedBytes + 10, verifiedComplete: false))
        try await wait { store.jobs.first?.state == .downloading && store.jobs.first?.selectedCompletedBytes == actual }
        XCTAssertFalse(store.checkingSavedPieceIDs.contains(id))
        XCTAssertEqual(store.jobs.first?.downloadedBytes, previous.downloadedBytes + 10)
        await held.release()
        try await wait { store.jobs.first?.state == .ready }
        XCTAssertEqual(store.jobs.first?.selectedCompletedBytes, previous.selectedBytes)
        XCTAssertFalse(store.checkingSavedPieceIDs.contains(id))
        XCTAssertTrue(f.library.hasAudio(f.book))
    }
    func testPauseAndRelaunchPreserveMetadataSelectionAndPeerBootstrapWithoutAutoPayload() async throws {
        let f = try setup(); defer { f.cleanup() }
        let lookup = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio), held = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio, hold: true)
        let factory = NativeFixtureFactory([lookup, held]), root = f.root.appending(path: "Jobs")
        let store = NativeTorrentStore(library: f.library, defaults: f.defaults, rootURL: root, observeSuspension: false, storageChecker: FixtureTorrentStorageChecker(), engineFactory: { factory.make() })
        let id = try await store.start(bookID: f.book.id, title: f.book.title, magnet: f.magnet)
        try await store.select(id: id, fileIndices: [0])
        for _ in 0..<500 { if await held.started() { break }; try await Task.sleep(for: .milliseconds(10)) }
        try await wait { store.jobs.first?.selectedCompletedBytes ?? 0 > 0 }
        XCTAssertGreaterThan(store.jobs.first?.downloadedBytes ?? 0, store.jobs.first?.selectedBytes ?? 0)
        XCTAssertEqual(try XCTUnwrap(store.jobs.first?.progress), 0.5, accuracy: 0.001)
        store.pause(id: id)
        let firstResume = Task { await store.resume(id: id) }, secondResume = Task { await store.resume(id: id) }
        for _ in 0..<10 { await Task.yield() }
        store.pause(id: id) // New user intent invalidates both callers waiting on the old writer.
        await held.release(); await firstResume.value; await secondResume.value
        try await wait { store.jobs.first?.state == .paused }
        // Wait for the old writer to quiesce before reconstructing a process-local owner.
        for _ in 0..<30 { await Task.yield() }
        XCTAssertTrue(FileManager.default.fileExists(atPath: root.appending(path: id + "/Payload").path), "Paused pieces must be retained")
        XCTAssertTrue(FileManager.default.fileExists(atPath: root.appending(path: id + "/resume.bin").path), "Paused resume checkpoint must be retained")
        let resumed = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio)
        let reopened = NativeTorrentStore(library: f.library, defaults: f.defaults, rootURL: root, observeSuspension: false, storageChecker: FixtureTorrentStorageChecker(), engineFactory: { resumed })
        XCTAssertEqual(reopened.jobs.first?.selectedIndices, [0]); XCTAssertEqual(reopened.jobs.first?.metadata?.peerHints, f.metadata.peerHints)
        let before = await resumed.downloadCalls; XCTAssertEqual(before, 0)
        await reopened.resume(id: id)
        try await wait { reopened.jobs.first?.state == .ready }
        let hints = await resumed.receivedHints; XCTAssertEqual(hints, f.metadata.peerHints)
        XCTAssertEqual(f.book.tracks.count, 1)
    }
    func testRemovedLibraryRecordRejectsLateEngineCompletion() async throws {
        let f = try setup(); defer { f.cleanup() }
        let lookup = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio), held = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio, hold: true)
        let factory = NativeFixtureFactory([lookup, held])
        let store = NativeTorrentStore(library: f.library, defaults: f.defaults, rootURL: f.root.appending(path: "Jobs"), observeSuspension: false, storageChecker: FixtureTorrentStorageChecker(), engineFactory: { factory.make() })
        let id = try await store.start(bookID: f.book.id, title: f.book.title, magnet: f.magnet)
        try await store.select(id: id, fileIndices: [0])
        for _ in 0..<500 { if await held.started() { break }; try await Task.sleep(for: .milliseconds(10)) }
        try f.library.remove(f.book, deleteAudio: false); store.cancelForBook(f.book.id); await held.release()
        for _ in 0..<30 { await Task.yield() }
        XCTAssertTrue(f.library.books.isEmpty); XCTAssertEqual(store.jobs.first?.state, .cancelled)
    }
    func testDecodedAudioValidationFailurePreservesExistingProgress() async throws {
        let f = try setup(); defer { f.cleanup() }
        let invalid = Data("not audio".utf8)
        let metadata = NativeTorrentMetadata(name: "Bad audio", infoHash: f.metadata.infoHash,
            files: [NativeTorrentFile(index: 0, path: "Bad.wav", bytes: Int64(invalid.count))], torrentData: f.metadata.torrentData, peerHints: f.metadata.peerHints)
        let engine = FixtureNativeTorrentEngine(metadata: metadata, audio: invalid)
        let store = NativeTorrentStore(library: f.library, defaults: f.defaults, rootURL: f.root.appending(path: "Jobs"), observeSuspension: false, storageChecker: FixtureTorrentStorageChecker(), engineFactory: { engine })
        f.book.positionSeconds = 18; try f.library.context.save()
        let id = try await store.start(bookID: f.book.id, title: f.book.title, magnet: f.magnet)
        try await store.select(id: id, fileIndices: [0]); try await wait { store.jobs.first?.state == .failed }
        XCTAssertTrue(f.book.tracks.isEmpty); XCTAssertEqual(f.book.positionSeconds, 18)
    }
    func testNonAudioSelectionAndPreexistingPayloadSymlinkAreRejected() async throws {
        let f = try setup(); defer { f.cleanup() }
        let engine = FixtureNativeTorrentEngine(metadata: f.metadata, audio: f.audio)
        let store = NativeTorrentStore(library: f.library, defaults: f.defaults, rootURL: f.root.appending(path: "Jobs"), observeSuspension: false, storageChecker: FixtureTorrentStorageChecker(), engineFactory: { engine })
        let id = try await store.start(bookID: f.book.id, title: f.book.title, magnet: f.magnet)
        do { try await store.select(id: id, fileIndices: [2]); XCTFail("Non-audio selection must fail") } catch {}
        let outside = f.root.appending(path: "Outside"); try FileManager.default.createDirectory(at: outside, withIntermediateDirectories: true)
        try FileManager.default.createSymbolicLink(at: store.root.appending(path: id + "/Payload"), withDestinationURL: outside)
        try await store.select(id: id, fileIndices: [0]); try await wait { store.jobs.first?.state == .failed }
        let downloads = await engine.downloadCalls; XCTAssertEqual(downloads, 0)
        XCTAssertTrue(try FileManager.default.contentsOfDirectory(atPath: outside.path).isEmpty)
    }
}
