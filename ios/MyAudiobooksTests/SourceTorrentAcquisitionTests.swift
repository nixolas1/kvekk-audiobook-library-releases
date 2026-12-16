import Foundation
import SwiftData
import XCTest
@testable import MyAudiobooks

private actor SourceMetadataTorrentEngine: NativeTorrentEngineProtocol {
    var metadataCalls = 0, payloadCalls = 0
    let hash: String
    let holdMetadata: Bool
    private var metadataGate: CheckedContinuation<Void, Never>?
    var isWaiting: Bool { metadataGate != nil }
    init(hash: String, holdMetadata: Bool = false) { self.hash = hash; self.holdMetadata = holdMetadata }
    func release() { metadataGate?.resume(); metadataGate = nil }
    func fetchMetadata(magnet: String, directory: URL, timeoutSeconds: Int) async throws -> NativeTorrentMetadata {
        metadataCalls += 1
        if holdMetadata { await withCheckedContinuation { metadataGate = $0 } }
        return NativeTorrentMetadata(name: "Source recording", infoHash: hash,
            files: [NativeTorrentFile(index: 0, path: "Chapter.mp3", bytes: 10)], torrentData: Data("fixture metadata".utf8))
    }
    func download(metadata: NativeTorrentMetadata, magnet: String, infoHash: String, directory: URL, resumeURL: URL,
                  selected: Set<Int>, generation: UUID, onProgress: @escaping @Sendable (NativeTorrentProgress) -> Void) async throws -> [NativeTorrentFile] {
        payloadCalls += 1; throw NativeTorrentError.failed
    }
    func cancel() async {}
}
@MainActor final class SourceTorrentAcquisitionTests: XCTestCase {
    private func setup() throws -> (LibraryStore, URL, UserDefaults, String) {
        let root = URL.temporaryDirectory.appending(path: UUID().uuidString)
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let container = try ModelContainer(for: schema, migrationPlan: LibraryMigrationPlan.self,
            configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        let suite = "source-torrent-" + UUID().uuidString
        return (try LibraryStore(container: container, audioRoot: root.appending(path: "Audio")), root, try XCTUnwrap(UserDefaults(suiteName: suite)), suite)
    }
    private func wait(_ condition: @MainActor () -> Bool) async throws {
        let deadline = ContinuousClock.now.advanced(by: .seconds(2))
        while !condition(), ContinuousClock.now < deadline { try await Task.sleep(for: .milliseconds(5)) }
        XCTAssertTrue(condition())
    }
    private func waitForMetadata(_ engine: SourceMetadataTorrentEngine) async throws {
        let deadline = ContinuousClock.now.advanced(by: .seconds(2))
        while !(await engine.isWaiting), ContinuousClock.now < deadline { try await Task.sleep(for: .milliseconds(5)) }
        let waiting = await engine.isWaiting; XCTAssertTrue(waiting)
    }
    private func book() -> SourceBook {
        SourceBook(sourceID: "audiobookbay", bookID: "/abss/original-recording/", title: "Original recording", author: "Original author",
            summary: "Source description", coverURL: nil, series: nil, narrator: "Source narrator", releaseDate: nil,
            durationSeconds: 60, sizeBytes: 10, price: nil, availability: nil, tags: [])
    }
    func testSourceAcquisitionPreservesCanonicalBookAndStripsMaliciousMagnetExtrasBeforeMetadata() async throws {
        let (library, root, defaults, suite) = try setup(); defer { defaults.removePersistentDomain(forName: suite); try? FileManager.default.removeItem(at: root) }
        let source = book(), hash = String(repeating: "a", count: 40)
        let existing = try library.saveCatalogBook(sourceID: source.sourceID, sourceBookID: source.bookID, title: source.title, author: source.author,
            summary: "Existing summary", coverURL: nil, series: nil, narrator: "Existing narrator", releaseDate: nil, durationSeconds: 60, sizeBytes: 10)
        existing.positionSeconds = 37; existing.tracks = [AudioTrack(filename: "kept.mp3", title: "Existing chapter", duration: 60)]
        existing.audioDirectory = existing.id
        let audio = library.audioRoot.appending(path: existing.id); try FileManager.default.createDirectory(at: audio, withIntermediateDirectories: true)
        try Data("existing managed audio".utf8).write(to: audio.appending(path: "kept.mp3")); try library.context.save()
        let engine = SourceMetadataTorrentEngine(hash: hash)
        let torrents = NativeTorrentStore(library: library, defaults: defaults, rootURL: root.appending(path: "Torrents"), observeSuspension: false, engineFactory: { engine })
        let raw = URL(string: "magnet:?xt=urn:btih:" + hash + "&tr=http%3A%2F%2F127.0.0.1%2Fleak&xs=https%3A%2F%2Funtrusted.example%2Fsecret&ws=file%3A%2F%2F%2Ftmp%2Fbad&x.pe=127.0.0.1%3A22")!
        let id = try await SourceTorrentAcquisitionAdapter.start(acquisition: .init(magnet: raw, infoHash: hash, trackers: [URL(string: "https://tracker.example/announce")!]),
            book: source, store: library, torrents: torrents)
        try await wait { torrents.jobs.first(where: { $0.id == id })?.state == .choosing }
        let job = try XCTUnwrap(torrents.jobs.first(where: { $0.id == id }))
        XCTAssertEqual(job.bookID, existing.id); XCTAssertEqual(job.state, .choosing)
        let query = try XCTUnwrap(URLComponents(string: job.magnet)?.queryItems)
        XCTAssertEqual(query.map(\.name), ["xt", "tr"])
        XCTAssertEqual(query.last?.value, "https://tracker.example/announce")
        let metadataCalls = await engine.metadataCalls, payloadCalls = await engine.payloadCalls
        XCTAssertEqual(metadataCalls, 1); XCTAssertEqual(payloadCalls, 0, "Source routing must wait for manual file selection")
        XCTAssertEqual(library.books.count, 1); XCTAssertEqual(existing.positionSeconds, 37)
        XCTAssertEqual(existing.narrator, "Existing narrator"); XCTAssertEqual(existing.tracks.first?.filename, "kept.mp3")
        XCTAssertEqual(try Data(contentsOf: audio.appending(path: "kept.mp3")), Data("existing managed audio".utf8))
    }
    func testCrossOriginTorrentTargetsExistingMetadataBookAndDeletedTargetCannotReappear() async throws {
        let (library, root, defaults, suite) = try setup()
        defer { defaults.removePersistentDomain(forName: suite); try? FileManager.default.removeItem(at: root) }
        let source = book(), hash = String(repeating: "a", count: 40)
        let saved = try library.saveCatalogBook(sourceID: "goodreads", sourceBookID: "shelf-entry", title: source.title, author: source.author,
            summary: "Saved metadata", coverURL: nil, series: nil, narrator: "Saved narrator", releaseDate: nil, durationSeconds: 90, sizeBytes: 0)
        saved.positionSeconds = 23
        let engine = SourceMetadataTorrentEngine(hash: hash)
        let torrents = NativeTorrentStore(library: library, defaults: defaults, rootURL: root.appending(path: "Torrents"), observeSuspension: false, engineFactory: { engine })
        let acquisition = TorrentAcquisition(magnet: URL(string: "magnet:?xt=urn:btih:" + hash)!, infoHash: hash, trackers: [])
        let id = try await SourceTorrentAcquisitionAdapter.start(acquisition: acquisition, book: source, store: library, torrents: torrents, targetBookID: saved.id)
        XCTAssertEqual(torrents.jobs.first(where: { $0.id == id })?.bookID, saved.id)
        XCTAssertEqual(library.books.count, 1); XCTAssertEqual(saved.sourceID, "goodreads")
        XCTAssertEqual(saved.positionSeconds, 23); XCTAssertEqual(saved.narrator, "Saved narrator")
        // Handoff intentionally precedes peer metadata. Establish the first successful
        // request before checking that a deleted target cannot admit a second one.
        try await wait { torrents.jobs.first(where: { $0.id == id })?.state == .choosing }
        let initialCalls = await engine.metadataCalls
        XCTAssertEqual(initialCalls, 1)
        let targetID = saved.id
        try library.remove(saved, deleteAudio: false)
        do {
            _ = try await SourceTorrentAcquisitionAdapter.start(acquisition: acquisition, book: source, store: library, torrents: torrents, targetBookID: targetID)
            XCTFail("Deleted destination must fail rather than create an ABB duplicate")
        } catch {}
        XCTAssertTrue(library.books.isEmpty)
        let calls = await engine.metadataCalls
        XCTAssertEqual(calls, 1, "Deleted destination must fail before a second metadata request")
    }
    func testSameHashRequiresExactSourceRecordingAndDestinationAndSkipsCancelledTransfers() async throws {
        let (library, root, defaults, suite) = try setup()
        defer { defaults.removePersistentDomain(forName: suite); try? FileManager.default.removeItem(at: root) }
        let source = book(), hash = String(repeating: "a", count: 40)
        let engine = SourceMetadataTorrentEngine(hash: hash)
        let torrents = NativeTorrentStore(library: library, defaults: defaults, rootURL: root.appending(path: "Torrents"),
            observeSuspension: false, engineFactory: { engine })
        let acquisition = TorrentAcquisition(magnet: URL(string: "magnet:?xt=urn:btih:" + hash)!, infoHash: hash, trackers: [])
        let id = try await SourceTorrentAcquisitionAdapter.start(acquisition: acquisition, book: source, store: library, torrents: torrents)
        try await wait { torrents.jobs.first?.state == .choosing }
        let saved = try XCTUnwrap(library.books.first)
        let duplicate = try await SourceTorrentAcquisitionAdapter.start(acquisition: acquisition, book: source, store: library, torrents: torrents, targetBookID: saved.id)
        XCTAssertEqual(duplicate, id)
        let other = try library.saveCatalogBook(sourceID: "goodreads", sourceBookID: "another-record", title: source.title, author: source.author,
            summary: "", coverURL: nil, series: nil, narrator: nil, releaseDate: nil, durationSeconds: 0, sizeBytes: 0)
        do {
            _ = try await SourceTorrentAcquisitionAdapter.start(acquisition: acquisition, book: source, store: library, torrents: torrents, targetBookID: other.id)
            XCTFail("Even a matching work cannot silently redirect to a different target")
        } catch NativeTorrentError.conflictingDestination {}
        let alternate = SourceBook(sourceID: source.sourceID, bookID: "/abss/different-recording/", title: source.title,
            author: source.author, summary: "", coverURL: nil, series: nil, narrator: "Different narrator", releaseDate: nil,
            durationSeconds: 80, sizeBytes: 20, price: nil, availability: nil, tags: [])
        do {
            _ = try await SourceTorrentAcquisitionAdapter.start(acquisition: acquisition, book: alternate, store: library, torrents: torrents)
            XCTFail("A different source edition cannot take over the existing hash")
        } catch NativeTorrentError.conflictingDestination {}
        XCTAssertEqual(library.books.count, 2)
        XCTAssertEqual(torrents.jobs.count, 1)
        XCTAssertEqual(torrents.jobs.first?.state, .choosing)
        XCTAssertEqual(torrents.jobs.first?.bookID, saved.id)
        torrents.cancel(id: id)
        XCTAssertNil(torrents.existingJob(infoHash: hash))
        let fresh = try await SourceTorrentAcquisitionAdapter.start(acquisition: acquisition, book: source, store: library, torrents: torrents)
        try await wait { torrents.jobs.first?.state == .choosing }
        XCTAssertNotEqual(fresh, id)
        XCTAssertEqual(torrents.jobs.first?.bookID, saved.id)
        await torrents.resume(id: id)
        XCTAssertEqual(torrents.jobs.first(where: { $0.id == id })?.state, .cancelled)
        XCTAssertEqual(torrents.existingJob(infoHash: hash)?.id, fresh)
        saved.sourceBookID = "changed-edition"
        try library.context.save()
        XCTAssertNil(torrents.existingJob(infoHash: hash))
        do {
            _ = try await SourceTorrentAcquisitionAdapter.start(acquisition: acquisition, book: source, store: library, torrents: torrents, targetBookID: saved.id)
            XCTFail("A matching persistent identifier alone cannot authorize a changed edition")
        } catch NativeTorrentError.conflictingDestination {}
        XCTAssertEqual(torrents.jobs.first?.state, .choosing)
        let calls = await engine.metadataCalls
        XCTAssertEqual(calls, 2)
    }
    func testDeletedTargetAfterImmediateHandoffCannotAttachLateMetadata() async throws {
        let (library, root, defaults, suite) = try setup()
        defer { defaults.removePersistentDomain(forName: suite); try? FileManager.default.removeItem(at: root) }
        let source = book(), hash = String(repeating: "a", count: 40)
        let saved = try library.saveCatalogBook(sourceID: "goodreads", sourceBookID: "metadata", title: source.title, author: source.author,
            summary: "", coverURL: nil, series: nil, narrator: nil, releaseDate: nil, durationSeconds: 0, sizeBytes: 0)
        let targetID = saved.id, engine = SourceMetadataTorrentEngine(hash: hash, holdMetadata: true)
        let torrents = NativeTorrentStore(library: library, defaults: defaults, rootURL: root.appending(path: "Torrents"), observeSuspension: false, engineFactory: { engine })
        let acquisition = TorrentAcquisition(magnet: URL(string: "magnet:?xt=urn:btih:" + hash)!, infoHash: hash, trackers: [])
        var returned = false
        let handoff = Task {
            defer { returned = true }
            return try await SourceTorrentAcquisitionAdapter.start(acquisition: acquisition, book: source, store: library, torrents: torrents, targetBookID: targetID)
        }
        try await wait { returned }
        if !returned { await engine.release() }
        let id = try await handoff.value
        XCTAssertEqual(torrents.jobs.first(where: { $0.id == id })?.state, .metadata)
        try await waitForMetadata(engine)
        try library.remove(saved, deleteAudio: false)
        await engine.release()
        try await Task.sleep(for: .milliseconds(30))
        XCTAssertTrue(library.books.isEmpty)
        XCTAssertFalse(torrents.jobs.contains { $0.state == .choosing || $0.state == .downloading || $0.state == .ready })
    }
    func testSourceReturnsPersistedJobBeforeMetadataAndDetailCancelRejectsLateResponse() async throws {
        let (library, root, defaults, suite) = try setup()
        defer { defaults.removePersistentDomain(forName: suite); try? FileManager.default.removeItem(at: root) }
        let hash = String(repeating: "a", count: 40), engine = SourceMetadataTorrentEngine(hash: String(repeating: "a", count: 40), holdMetadata: true)
        let torrents = NativeTorrentStore(library: library, defaults: defaults, rootURL: root.appending(path: "Torrents"), observeSuspension: false, engineFactory: { engine })
        let acquisition = TorrentAcquisition(magnet: URL(string: "magnet:?xt=urn:btih:" + hash)!, infoHash: hash, trackers: [])
        var returned = false
        let handoff = Task {
            defer { returned = true }
            return try await SourceTorrentAcquisitionAdapter.start(acquisition: acquisition, book: book(), store: library, torrents: torrents)
        }
        try await wait { returned }
        // Bound test cleanup even if a future regression accidentally awaits peer metadata.
        if !returned { await engine.release() }
        let id = try await handoff.value
        XCTAssertEqual(torrents.jobs.first(where: { $0.id == id })?.state, .metadata)
        let ledger = try JSONDecoder().decode([NativeTorrentJob].self, from: Data(contentsOf: torrents.root.appending(path: "jobs.json")))
        XCTAssertEqual(ledger.first(where: { $0.id == id })?.state, .metadata)
        try await waitForMetadata(engine)
        // Leaving the source screen after successful handoff must not cancel store work.
        handoff.cancel()
        XCTAssertEqual(torrents.jobs.first(where: { $0.id == id })?.state, .metadata)
        torrents.cancel(id: id)
        await engine.release()
        try await Task.sleep(for: .milliseconds(30))
        XCTAssertEqual(torrents.jobs.first(where: { $0.id == id })?.state, .cancelled)
        XCTAssertNil(torrents.jobs.first(where: { $0.id == id })?.metadata)
        let payloadCalls = await engine.payloadCalls; XCTAssertEqual(payloadCalls, 0)
    }
    func testAlreadyCancelledSourceDoesNotCreateBookOrAdmitMetadata() async throws {
        let (library, root, defaults, suite) = try setup()
        defer { defaults.removePersistentDomain(forName: suite); try? FileManager.default.removeItem(at: root) }
        let hash = String(repeating: "a", count: 40), engine = SourceMetadataTorrentEngine(hash: String(repeating: "a", count: 40))
        let torrents = NativeTorrentStore(library: library, defaults: defaults, rootURL: root.appending(path: "Torrents"), observeSuspension: false, engineFactory: { engine })
        let acquisition = TorrentAcquisition(magnet: URL(string: "magnet:?xt=urn:btih:" + hash)!, infoHash: hash, trackers: [])
        let task = Task { () async throws -> String in
            withUnsafeCurrentTask { $0?.cancel() }
            return try await SourceTorrentAcquisitionAdapter.start(acquisition: acquisition, book: book(), store: library, torrents: torrents)
        }
        do { _ = try await task.value; XCTFail("Cancelled source must not create a job") } catch is CancellationError {} catch { XCTFail("Unexpected error: \(error)") }
        XCTAssertTrue(library.books.isEmpty); XCTAssertTrue(torrents.jobs.isEmpty)
        let calls = await engine.metadataCalls; XCTAssertEqual(calls, 0)
    }
    func testMismatchedIdentityAndUnsafeTrackerFailBeforeCreatingLibraryRecordOrJob() async throws {
        let (library, root, defaults, suite) = try setup(); defer { defaults.removePersistentDomain(forName: suite); try? FileManager.default.removeItem(at: root) }
        let hash = String(repeating: "a", count: 40), engine = SourceMetadataTorrentEngine(hash: String(repeating: "a", count: 40))
        let torrents = NativeTorrentStore(library: library, defaults: defaults, rootURL: root.appending(path: "Torrents"), observeSuspension: false, engineFactory: { engine })
        for acquisition in [TorrentAcquisition(magnet: URL(string: "magnet:?xt=urn:btih:" + hash)!, infoHash: String(repeating: "b", count: 40), trackers: []),
                            .init(magnet: URL(string: "magnet:?xt=urn:btih:" + hash)!, infoHash: hash, trackers: [URL(string: "http://127.0.0.1/announce")!])] {
            do { _ = try await SourceTorrentAcquisitionAdapter.start(acquisition: acquisition, book: book(), store: library, torrents: torrents); XCTFail("Must reject") } catch {}
        }
        XCTAssertTrue(library.books.isEmpty); XCTAssertTrue(torrents.jobs.isEmpty)
        let calls = await engine.metadataCalls; XCTAssertEqual(calls, 0)
    }
}
