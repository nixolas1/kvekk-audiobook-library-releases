import AVFoundation
import SwiftData
import XCTest
@testable import MyAudiobooks

private final class TorBoxQueueTransport: DownloadTransferring, @unchecked Sendable {
    struct Start { let token: DownloadToken; let policy: DownloadRedirectPolicy }
    var starts: [Start] = []
    var cancelled: [Int] = []
    var onEvent: (@Sendable (DownloadTransferEvent) -> Void)?
    func start(url: URL, token: DownloadToken, resumeData: Data?, policy: DownloadRedirectPolicy) -> Int {
        starts.append(Start(token: token, policy: policy)); return starts.count
    }
    func cancel(id: Int) { cancelled.append(id) }
    func invalidate() {}
}
@MainActor final class TorBoxQueueTests: XCTestCase {
    private struct Fixture {
        let library: LibraryStore
        let root: URL
        let defaults: UserDefaults
        let suite: String
        func cleanup() { defaults.removePersistentDomain(forName: suite); try? FileManager.default.removeItem(at: root) }
    }
    private func fixture() throws -> Fixture {
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let database = try ModelContainer(for: schema, migrationPlan: LibraryMigrationPlan.self,
            configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        let root = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        let suite = "torbox-queue-" + UUID().uuidString, defaults = UserDefaults(suiteName: suite)!
        let library = try LibraryStore(container: database, audioRoot: root.appending(path: "Audio"))
        return Fixture(library: library, root: root, defaults: defaults, suite: suite)
    }
    private func book(_ fixture: Fixture) throws -> LibraryBook {
        try fixture.library.saveCatalogBook(sourceID: "abb", sourceBookID: "original-recording", title: "Canonical recording", author: "Author", summary: "", coverURL: nil, series: nil, narrator: nil, releaseDate: nil, durationSeconds: 0, sizeBytes: 0)
    }
    private func reference(bytes: Int64 = 100, count: Int = 1) -> TorBoxAcquisitionReference {
        TorBoxAcquisitionReference(remote: TorBoxRemoteReference(accountScope: UUID(), remoteID: 4242, infoHash: String(repeating: "a", count: 40)), selected: (0..<count).map {
            TorBoxFileReference(id: Int64($0), sourcePath: "Disc1/Chapter\($0 + 1).wav", expectedBytes: bytes)
        })
    }
    private func plan(_ reference: TorBoxAcquisitionReference, suffix: String = "first") throws -> DownloadPlan {
        DownloadPlan(files: try reference.selected.map {
            DownloadFile(url: URL(string: "https://cdn.example.org/\($0.id).wav?ticket=\(suffix)")!, filename: $0.sourcePath.split(separator: "/").last.map(String.init)!, title: $0.sourcePath,
                expectedBytes: $0.expectedBytes, stableIdentity: try reference.stableIdentity(for: $0), redirectPolicy: .torBox(try TorBoxSecret("synthetic-key")))
        }, allowedHosts: ["cdn.example.org"])
    }
    private func wait(_ condition: () -> Bool, file: StaticString = #filePath, line: UInt = #line) async throws {
        for _ in 0..<500 { if condition() { return }; try await Task.sleep(for: .milliseconds(10)) }
        XCTFail("Timed out waiting for queue state", file: file, line: line)
    }
    private func wav(_ url: URL) throws -> Int64 {
        let format = try XCTUnwrap(AVAudioFormat(standardFormatWithSampleRate: 8000, channels: 1))
        let buffer = try XCTUnwrap(AVAudioPCMBuffer(pcmFormat: format, frameCapacity: 8000)); buffer.frameLength = 8000
        try XCTUnwrap(buffer.floatChannelData)[0].update(repeating: 0, count: 8000)
        do { let writer = try AVAudioFile(forWriting: url, settings: format.settings); try writer.write(from: buffer) }
        return Int64(try url.resourceValues(forKeys: [.fileSizeKey]).fileSize!)
    }
    func testSourceChoicePersistsAndAppliesOnlyToNewTransfersAcrossBothQueues() async throws {
        let f = try fixture(); defer { f.cleanup() }
        let saved = try book(f), hash = String(repeating: "a", count: 40)
        let api = TorBoxDraftFixtureAPI(), secrets = TorBoxDraftSecrets()
        let account = TorBoxAccountService(secrets: secrets, defaults: f.defaults, api: api)
        let drafts = TorBoxTransferStore(account: account, library: f.library, defaults: f.defaults, rootURL: f.root.appending(path: "Cloud"), sleep: {})
        let queue = DownloadStore(library: f.library, defaults: f.defaults, rootURL: f.root.appending(path: "Downloads"),
            transport: TorBoxQueueTransport(), observeSuspension: false)
        let native = NativeTorrentStore(library: f.library, defaults: f.defaults, rootURL: f.root.appending(path: "Native"),
            observeSuspension: false, engineFactory: { RoutingTorrentEngine() })
        let acquisition = TorrentAcquisition(magnet: URL(string: "magnet:?xt=urn:btih:" + hash + "&xs=https%3A%2F%2Fignored.example%2F")!,
            infoHash: hash, trackers: [])
        var offer = saved.sourceSeed
        offer.audioURL = "https://example.org/audio?ticket=private"
        func route(_ target: String?) async throws -> SourceTorrentRoute {
            let request = SourceTorrentRequest(acquisition: acquisition, book: offer, targetBookID: target,
                allowLocalTorrentFixture: false, validate: {})
            return try await SourceTorrentRouter.start(request, library: f.library, downloads: queue,
                torrents: native, cloud: drafts, account: account)
        }
        let first = try await route(saved.id)
        XCTAssertEqual(first, .chooseProvider)
        XCTAssertTrue(native.jobs.isEmpty && drafts.drafts.isEmpty && queue.jobs.isEmpty)
        account.chooseProvider(.native)
        let direct = try await route(saved.id)
        guard case .native(let nativeID) = direct else { return XCTFail("Expected native admission") }
        try await wait { native.jobs.first?.state == .choosing }
        try await account.signIn(apiKey: "synthetic-key")
        let reopened = TorBoxAccountService(secrets: secrets, defaults: f.defaults, api: api)
        XCTAssertEqual(reopened.torrentProvider, .torBox)
        let retained = try await route(nil)
        XCTAssertEqual(retained, direct)
        XCTAssertTrue(drafts.drafts.isEmpty)
        native.cancel(id: nativeID)
        let cloud = try await route(saved.id)
        guard case .torBox(let draftID) = cloud else { return XCTFail("Expected TorBox admission") }
        try await wait { drafts.drafts.first?.state == .choosing }
        let submitted = await api.lastMagnet
        XCTAssertEqual(submitted, "magnet:?xt=urn:btih:" + hash)
        XCTAssertNil(drafts.drafts.first?.acquisitionBook?.audioURL)
        account.chooseProvider(.native)
        let stillCloud = try await route(nil)
        XCTAssertEqual(stillCloud, cloud)
        let other = try f.library.createLocalBook(title: saved.title)
        do {
            _ = try await route(other.id)
            XCTFail("A duplicate cloud hash cannot silently redirect to the original target")
        } catch NativeTorrentError.conflictingDestination {}
        XCTAssertEqual(drafts.drafts.first?.state, .choosing)
        let queued = try drafts.enqueue(id: draftID, selectedFileIDs: [2], downloads: queue)
        queue.pause(id: queued)
        let reopenedCloud = TorBoxTransferStore(account: account, library: f.library, defaults: f.defaults,
                                               rootURL: f.root.appending(path: "Cloud"), sleep: {})
        let submittedDraft = try XCTUnwrap(reopenedCloud.drafts.first)
        let receipt = try XCTUnwrap(submittedDraft.acceptedJob(in: queue.jobs))
        XCTAssertEqual(receipt.id, queued)
        XCTAssertEqual(receipt.torBoxAcquisition?.selected.map(\.id), [2])
        var wrongDraft = receipt
        wrongDraft.acquisitionRequestID = UUID().uuidString
        XCTAssertNil(submittedDraft.acceptedJob(in: [wrongDraft]))
        var wrongTarget = receipt
        wrongTarget.targetRecordingIdentity = "another edition"
        XCTAssertNil(submittedDraft.acceptedJob(in: [wrongTarget]))
        XCTAssertNil(submittedDraft.acceptedJob(in: []))
        let presented = try await route(saved.id)
        XCTAssertEqual(presented, .downloads)
        XCTAssertEqual(queue.jobs.first?.acquisitionBook?.recordingID, offer.recordingID)
        XCTAssertNil(queue.jobs.first?.acquisitionBook?.audioURL)
        XCTAssertEqual(queue.jobs.first?.targetRecordingIdentity, saved.sourceSeed.recordingID)
        let creates = await api.creates
        XCTAssertEqual(creates, 1)
        XCTAssertEqual(native.jobs.count, 1)
        XCTAssertEqual(f.library.books.count, 2)
        try account.signOut()
        XCTAssertEqual(account.torrentProvider, .native)
        XCTAssertEqual(TorBoxAccountService(secrets: secrets, defaults: f.defaults, api: api).torrentProvider, .native)
    }

    func testAcquisitionRequestIsIdempotentBeforeRetryAndAcrossReloadButNewDraftCanRedownload() throws {
        let f = try fixture(); defer { f.cleanup() }; let book = try book(f), ref = reference(), request = UUID().uuidString
        let root = f.root.appending(path: "Downloads"), transport = TorBoxQueueTransport()
        let queue = DownloadStore(library: f.library, defaults: f.defaults, rootURL: root, transport: transport, observeSuspension: false)
        let first = try queue.enqueueAcquisition(bookID: book.id, title: book.title, reference: ref, requestID: request)
        XCTAssertEqual(try queue.enqueueAcquisition(bookID: book.id, title: book.title, reference: ref, requestID: request), first)
        XCTAssertEqual(queue.jobs.count, 1)
        queue.pause(id: first)
        let reopened = DownloadStore(library: f.library, defaults: f.defaults, rootURL: root, transport: TorBoxQueueTransport(), observeSuspension: false)
        XCTAssertEqual(try reopened.enqueueAcquisition(bookID: book.id, title: book.title, reference: ref, requestID: request), first)
        XCTAssertThrowsError(try reopened.enqueueAcquisition(bookID: book.id, title: book.title, reference: reference(), requestID: request))
        let newDraft = try reopened.enqueueAcquisition(bookID: book.id, title: book.title, reference: ref, requestID: UUID().uuidString)
        XCTAssertNotEqual(newDraft, first); XCTAssertEqual(reopened.jobs.count, 2)
        XCTAssertEqual(book.sourceID, "abb"); XCTAssertEqual(book.sourceBookID, "original-recording")
    }
    func testAccountRevocationCancelsResolutionAndRejectsLatePlanWithoutLocalProgress() async throws {
        let f = try fixture(); defer { f.cleanup() }; let book = try book(f), ref = reference()
        let transport = TorBoxQueueTransport()
        let queue = DownloadStore(library: f.library, defaults: f.defaults, rootURL: f.root.appending(path: "Downloads"), transport: transport, observeSuspension: false)
        var held: CheckedContinuation<DownloadPlan, Error>?
        queue.resolve = { _ in try await withCheckedThrowingContinuation { held = $0 } }
        let id = try queue.enqueueAcquisition(bookID: book.id, title: book.title, reference: ref, requestID: UUID().uuidString)
        try await wait { held != nil }
        XCTAssertEqual(queue.jobs.first?.state, .resolving); XCTAssertEqual(queue.jobs.first?.downloadedBytes, 0)
        XCTAssertEqual(transport.starts.count, 0)
        queue.discardTransientPlans(acquisitionProvider: "torbox")
        let continuation = try XCTUnwrap(held); held = nil; continuation.resume(returning: try plan(ref))
        for _ in 0..<20 { await Task.yield() }
        XCTAssertEqual(queue.jobs.first { $0.id == id }?.state, .paused)
        XCTAssertEqual(transport.starts.count, 0); XCTAssertTrue(book.tracks.isEmpty)
    }
    func testAccountRevocationCancelsActiveTransferAndRejectsLateAudio() async throws {
        let f = try fixture(); defer { f.cleanup() }; let book = try book(f)
        let audio = f.root.appending(path: "fixture.wav"), bytes = try wav(audio), ref = reference(bytes: bytes)
        let transport = TorBoxQueueTransport()
        let queue = DownloadStore(library: f.library, defaults: f.defaults, rootURL: f.root.appending(path: "Downloads"), transport: transport, observeSuspension: false)
        queue.resolve = { _ in try self.plan(ref) }
        _ = try queue.enqueueAcquisition(bookID: book.id, title: book.title, reference: ref, requestID: UUID().uuidString)
        try await wait { transport.starts.count == 1 }
        let token = try XCTUnwrap(transport.starts.first?.token)
        queue.discardTransientPlans(acquisitionProvider: "torbox")
        XCTAssertEqual(transport.cancelled, [1])
        let late = queue.inbox.appending(path: UUID().uuidString + ".part")
        try FileManager.default.copyItem(at: audio, to: late); transport.onEvent?(.finished(token, file: late))
        try await wait { !FileManager.default.fileExists(atPath: late.path) }
        XCTAssertEqual(queue.jobs.first?.state, .paused); XCTAssertTrue(book.tracks.isEmpty)
    }
    func testSignedURLRotationReusesVerifiedCompletedChapterAfterReconstruction() async throws {
        let f = try fixture(); defer { f.cleanup() }; let book = try book(f)
        let audio = f.root.appending(path: "fixture.wav"), bytes = try wav(audio), ref = reference(bytes: bytes, count: 2)
        let transport = TorBoxQueueTransport(), root = f.root.appending(path: "Downloads")
        let queue = DownloadStore(library: f.library, defaults: f.defaults, rootURL: root, transport: transport, observeSuspension: false)
        queue.resolve = { _ in try self.plan(ref) }
        let id = try queue.enqueueAcquisition(bookID: book.id, title: book.title, reference: ref, requestID: UUID().uuidString)
        try await wait { transport.starts.count == 1 }
        let first = try XCTUnwrap(transport.starts.first?.token)
        let incoming = queue.inbox.appending(path: UUID().uuidString + ".part")
        try FileManager.default.copyItem(at: audio, to: incoming); transport.onEvent?(.finished(first, file: incoming))
        try await wait { transport.starts.count == 2 }
        queue.pause(id: id)
        let freshTransport = TorBoxQueueTransport()
        let reopened = DownloadStore(library: f.library, defaults: f.defaults, rootURL: root, transport: freshTransport, observeSuspension: false)
        reopened.resolve = { _ in try self.plan(ref, suffix: "rotated") }
        await reopened.retry(id: id)
        try await wait { freshTransport.starts.count == 1 }
        let second = try XCTUnwrap(freshTransport.starts.first?.token)
        XCTAssertEqual(second.fileIndex, 1, "Previously verified first chapter must not be downloaded again")
        let next = reopened.inbox.appending(path: UUID().uuidString + ".part")
        try FileManager.default.copyItem(at: audio, to: next); freshTransport.onEvent?(.finished(second, file: next))
        try await wait { reopened.jobs.first?.state == .ready }
        XCTAssertEqual(book.tracks.count, 2); XCTAssertEqual(book.sourceID, "abb")
        let ledger = String(decoding: try Data(contentsOf: root.appending(path: "jobs.json")), as: UTF8.self)
        XCTAssertFalse(ledger.contains("ticket=")); XCTAssertFalse(ledger.contains("synthetic-key")); XCTAssertFalse(ledger.contains("https://"))
    }
    func testDraftSaveFailureAfterQueueCommitCannotDuplicateAfterReconstruction() async throws {
        let f = try fixture(); defer { f.cleanup() }; let book = try book(f)
        let api = TorBoxDraftFixtureAPI(), secrets = TorBoxDraftSecrets()
        let account = TorBoxAccountService(secrets: secrets, defaults: f.defaults, api: api)
        try await account.signIn(apiKey: "synthetic-key")
        let draftRoot = f.root.appending(path: "Drafts")
        let drafts = TorBoxTransferStore(account: account, library: f.library, defaults: f.defaults, rootURL: draftRoot, sleep: {})
        let draftID = try await drafts.start(bookID: book.id, title: book.title, magnet: "magnet:?xt=urn:btih:" + String(repeating: "a", count: 40))
        let file = draftRoot.appending(path: "drafts.json"), prior = try Data(contentsOf: file)
        try FileManager.default.removeItem(at: file); try FileManager.default.createDirectory(at: file, withIntermediateDirectories: false)
        let queue = DownloadStore(library: f.library, defaults: f.defaults, rootURL: f.root.appending(path: "Downloads"), transport: TorBoxQueueTransport(), observeSuspension: false)
        XCTAssertThrowsError(try drafts.enqueue(id: draftID, selectedFileIDs: [2], downloads: queue)) { XCTAssertEqual($0 as? TorBoxError, .queuedLocally) }
        XCTAssertEqual(queue.jobs.count, 1)
        let jobID = try XCTUnwrap(queue.jobs.first?.id); queue.pause(id: jobID)
        try FileManager.default.removeItem(at: file); try prior.write(to: file)
        let reopenedDrafts = TorBoxTransferStore(account: account, library: f.library, defaults: f.defaults, rootURL: draftRoot, sleep: {})
        let reopenedQueue = DownloadStore(library: f.library, defaults: f.defaults, rootURL: f.root.appending(path: "Downloads"), transport: TorBoxQueueTransport(), observeSuspension: false)
        let recovered = try XCTUnwrap(reopenedDrafts.drafts.first?.acceptedJob(in: reopenedQueue.jobs))
        XCTAssertEqual(recovered.id, jobID)
        XCTAssertEqual(recovered.torBoxAcquisition?.selected.map(\.id), [2])
        XCTAssertEqual(try reopenedDrafts.enqueue(id: draftID, selectedFileIDs: [2], downloads: reopenedQueue), jobID)
        XCTAssertEqual(reopenedQueue.jobs.count, 1)
        let creates = await api.creates; XCTAssertEqual(creates, 1)
    }
    func testLegacyPublicLedgerAndPublicRedirectPolicyRemainUsable() throws {
        let f = try fixture(); defer { f.cleanup() }; let book = try book(f), root = f.root.appending(path: "Downloads")
        let queue = DownloadStore(library: f.library, defaults: f.defaults, rootURL: root, transport: TorBoxQueueTransport(), observeSuspension: false)
        let id = try queue.enqueue(bookID: book.id, title: book.title, files: [DownloadFile(url: URL(string: "https://cdn.example.org/audio.wav")!, filename: "audio.wav")], allowedHosts: ["cdn.example.org"])
        queue.pause(id: id)
        var json = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(contentsOf: root.appending(path: "jobs.json"))) as? [[String: Any]])
        for key in ["acquisitionProvider", "acquisitionRequestID", "torBoxAcquisition"] { json[0].removeValue(forKey: key) }
        try JSONSerialization.data(withJSONObject: json).write(to: root.appending(path: "jobs.json"))
        let reopened = DownloadStore(library: f.library, defaults: f.defaults, rootURL: root, transport: TorBoxQueueTransport(), observeSuspension: false)
        XCTAssertEqual(reopened.jobs.count, 1); XCTAssertEqual(reopened.jobs.first?.id, id); XCTAssertNil(reopened.errorMessage)
        try DownloadRedirectPolicy.publicHTTPS.validate(URL(string: "https://archive.org/audio.wav")!)
        XCTAssertThrowsError(try DownloadRedirectPolicy.publicHTTPS.validate(URL(string: "http://archive.org/audio.wav")!))
        XCTAssertThrowsError(try DownloadRedirectPolicy.publicHTTPS.validate(URL(string: "https://127.0.0.1/audio.wav")!))
    }
}

private final class TorBoxDraftSecrets: AccountSecretStore, @unchecked Sendable {
    private let lock = NSLock(); private var values: [String: Data] = [:]
    func read(account: String) throws -> Data? { lock.withLock { values[account] } }
    func write(_ data: Data, account: String) throws { lock.withLock { values[account] = data } }
    func remove(account: String) throws { lock.withLock { _ = values.removeValue(forKey: account) } }
}
private actor TorBoxDraftFixtureAPI: TorBoxServing {
    var creates = 0
    var lastMagnet: String?
    func verify(secret: TorBoxSecret) async throws {}
    func create(magnet: String, secret: TorBoxSecret) async throws -> Int64 { creates += 1; lastMagnet = magnet; return 4242 }
    func status(remoteID: Int64, secret: TorBoxSecret) async throws -> TorBoxStatus {
        TorBoxStatus(remoteID: remoteID, name: "Book", files: [TorBoxFileReference(id: 2, sourcePath: "Chapter2.wav", expectedBytes: 100)], ready: false, downloadedBytes: 50, totalBytes: 100)
    }
    func download(remoteID: Int64, fileID: Int64, secret: TorBoxSecret) async throws -> TorBoxDownloadLink {
        TorBoxDownloadLink(url: URL(string: "https://cdn.example.org/audio.wav")!, secret: secret)
    }
}

private actor RoutingTorrentEngine: NativeTorrentEngineProtocol {
    func fetchMetadata(magnet: String, directory: URL, timeoutSeconds: Int) async throws -> NativeTorrentMetadata {
        NativeTorrentMetadata(name: "Book", infoHash: String(repeating: "a", count: 40),
            files: [NativeTorrentFile(index: 0, path: "Audio.wav", bytes: 100)], torrentData: Data([1]))
    }
    func download(metadata: NativeTorrentMetadata, magnet: String, infoHash: String, directory: URL, resumeURL: URL,
                  selected: Set<Int>, generation: UUID, onProgress: @escaping @Sendable (NativeTorrentProgress) -> Void) async throws -> [NativeTorrentFile] {
        throw NativeTorrentError.unavailable
    }
    func cancel() async {}
}
