import Foundation
import SwiftData
import XCTest
@testable import MyAudiobooks

private final class SoulseekMemorySecrets: AccountSecretStore, @unchecked Sendable {
    private let lock = NSLock()
    private var values: [String: Data] = [:]
    var count: Int { lock.withLock { values.count } }
    func read(account: String) throws -> Data? { lock.withLock { values[account] } }
    func write(_ data: Data, account: String) throws { lock.withLock { values[account] = data } }
    func remove(account: String) throws { _ = lock.withLock { values.removeValue(forKey: account) } }
}

private final class SoulseekNoHTTP: DownloadTransferring {
    var onEvent: (@Sendable (DownloadTransferEvent) -> Void)?
    func start(url: URL, token: DownloadToken, resumeData: Data?, policy: DownloadRedirectPolicy) -> Int {
        XCTFail("A peer path must never become an HTTP request")
        return 0
    }
    func cancel(id: Int) {}
    func invalidate() {}
}

@MainActor private final class SoulseekTestWatcher: DownloadNetworkWatching {
    var snapshot = DownloadNetworkSnapshot(satisfied: true, expensive: false, constrained: false)
    var onChange: ((DownloadNetworkSnapshot) -> Void)?
    func setExpensive(_ value: Bool) {
        snapshot.expensive = value
        onChange?(snapshot)
    }
}

private struct SoulseekFixtureStorage: NativeTorrentStorageChecking {
    func check(selectedBytes: Int64, stagingRoot: URL, audioRoot: URL, attachmentOnly: Bool) async throws {
        guard selectedBytes > 0 else { throw NativeTorrentStorageError.invalid }
    }
}

private actor SoulseekFixturePeer: SoulseekClient {
    enum Mode { case normal, failSecond, holdFile, badHeader, badPayload, holdSearch, rejectLogin }
    let audio: Data
    let offer: SoulseekOffer
    private(set) var mode: Mode
    private(set) var offsets: [Int64] = []
    private(set) var requested: [String] = []
    private(set) var queries: [String] = []
    private(set) var logins = 0
    private var gate: CheckedContinuation<Void, Never>?
    var waiting: Bool { gate != nil }
    init(audio: Data, offer: SoulseekOffer, mode: Mode) {
        self.audio = audio
        self.offer = offer
        self.mode = mode
    }
    func verify(_ credentials: SoulseekCredentials) async throws {
        logins += 1
        if mode == .rejectLogin { throw SoulseekError.invalidPassword }
    }
    func search(_ credentials: SoulseekCredentials, query: String, unmetered: Bool) async throws -> [SoulseekResponse] {
        queries.append(query)
        if mode == .holdSearch { await withCheckedContinuation { gate = $0 } }
        return [.init(username: offer.username, files: offer.files, hasSlot: true, speed: 80_000, queue: 0)]
    }
    func download(_ request: SoulseekRequest, queued: @escaping @Sendable (UInt32) async -> Void,
                  consume: @escaping @Sendable (Data) async throws -> Void) async throws {
        offsets.append(request.offset)
        requested.append(request.file.path)
        await queued(3)
        switch mode {
        case .failSecond where requested.count == 2:
            try await consume(audio.prefix(audio.count / 2))
            throw SoulseekError.disconnected
        case .holdFile:
            await withCheckedContinuation { gate = $0 }
        case .badHeader:
            try await consume(Data(repeating: 32, count: audio.count))
            return
        case .badPayload:
            try await consume(Data("RIFF....WAVE".utf8) + Data(repeating: 0, count: audio.count - 12))
            return
        default: break
        }
        try await consume(audio.dropFirst(Int(request.offset)))
    }
    func disconnect() async {}
    func release() { let held = gate; gate = nil; mode = .normal; held?.resume() }
}

@MainActor private final class SoulseekFixture {
    let root: URL
    let suite: String
    let defaults: UserDefaults
    let library: LibraryStore
    let files: SoulseekFiles
    let watcher = SoulseekTestWatcher()
    let policy: DownloadNetworkPolicy
    let book: LibraryBook
    let audio: Data
    let peer: SoulseekFixturePeer
    let offer: SoulseekOffer
    let secrets = SoulseekMemorySecrets()
    let account = SoulseekCredentials(username: "FixtureUser", password: "synthetic-password-for-tests")

    init(mode: SoulseekFixturePeer.Mode = .normal) throws {
        let identifier = UUID().uuidString
        suite = identifier
        root = FileManager.default.temporaryDirectory.appending(path: identifier, directoryHint: .isDirectory)
        defaults = try XCTUnwrap(UserDefaults(suiteName: identifier))
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let config = ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)
        let container = try ModelContainer(for: schema, migrationPlan: LibraryMigrationPlan.self, configurations: [config])
        library = try LibraryStore(container: container, audioRoot: root.appending(path: "Audio"))
        policy = DownloadNetworkPolicy(read: { true }, write: { _ in }, watcher: watcher)
        book = try library.saveCatalogBook(sourceID: "audible", sourceBookID: "work-id", title: "North Wind",
                                           author: "A. Reader", summary: "Original work description",
                                           coverURL: "https://example.invalid/art.jpg", series: "A Series #2",
                                           narrator: "Original narrator", releaseDate: "2021-01-01",
                                           durationSeconds: 0, sizeBytes: 0)
        files = try SoulseekFiles(downloadRoot: root.appending(path: "Downloads"))
        let wave = Self.wave()
        audio = wave
        let selected = ["01.wav", "02.wav"].map {
            SoulseekFile(path: "@@share\\Audiobooks\\North Wind\\" + $0, size: Int64(wave.count), bitrate: 128, seconds: 1)
        }
        offer = SoulseekOffer(username: "Peer", folder: "@@share/Audiobooks/North Wind", title: "North Wind",
                              author: "A. Reader", hasSlot: true, speed: 80_000, queue: 0, files: selected)
        peer = SoulseekFixturePeer(audio: wave, offer: offer, mode: mode)
    }
    func queue(account: SoulseekCredentials? = nil) -> SoulseekTransferStore {
        let user = account ?? self.account
        let runner = SoulseekTransferRunner(client: peer, files: files, storage: SoulseekFixtureStorage())
        return SoulseekTransferStore(library: library, policy: policy, runner: runner, credentials: { user })
    }
    func provider() -> SoulseekProvider {
        SoulseekProvider(defaults: defaults, secrets: secrets, client: peer, storage: SoulseekFixtureStorage())
    }
    func downloads() -> DownloadStore {
        DownloadStore(library: library, defaults: defaults, rootURL: root.appending(path: "Downloads"),
                      transport: SoulseekNoHTTP(), observeSuspension: false, networkPolicy: policy, directSecrets: secrets)
    }
    func enable(_ value: Bool) {
        defaults.set(value ? ["soulseek"] : [String](), forKey: "sources.enabled.v1")
        NotificationCenter.default.post(name: UserDefaults.didChangeNotification, object: defaults)
    }
    func signIn(_ provider: SoulseekProvider) async throws {
        defaults.set(true, forKey: "sources.terms.soulseek.v1")
        enable(true)
        try await provider.signIn(username: account.username, password: account.password)
    }
    func cleanup() {
        defaults.removePersistentDomain(forName: suite)
        try? FileManager.default.removeItem(at: root)
    }
    func waitForGate() async throws {
        for _ in 0..<500 {
            let waiting = await peer.waiting
            if waiting { return }
            try await Task.sleep(for: .milliseconds(10))
        }
        XCTFail("Synthetic peer did not reach the requested checkpoint")
    }
    func settle(_ queue: SoulseekTransferStore) async throws {
        for _ in 0..<500 {
            if queue.activeID == nil && !queue.jobs.contains(where: { $0.state == .queued || $0.state.isActive }) { return }
            try await Task.sleep(for: .milliseconds(10))
        }
        XCTFail("Synthetic peer transfer did not settle")
    }
    private static func wave() -> Data {
        var data = Data()
        func text(_ value: String) { data.append(contentsOf: value.utf8) }
        func word<T: FixedWidthInteger>(_ value: T) { withUnsafeBytes(of: value.littleEndian) { data.append(contentsOf: $0) } }
        text("RIFF"); word(UInt32(16_036)); text("WAVEfmt "); word(UInt32(16)); word(UInt16(1)); word(UInt16(1))
        word(UInt32(8000)); word(UInt32(16_000)); word(UInt16(2)); word(UInt16(16)); text("data"); word(UInt32(16_000))
        data.append(Data(repeating: 0, count: 16_000))
        return data
    }
}

@MainActor final class SoulseekTransferTests: XCTestCase {
    func testColdRetrySkipsCompleteTrackResumesPartialAndPreservesMetadataAndProgress() async throws {
        let fixture = try SoulseekFixture(mode: .failSecond)
        defer { fixture.cleanup() }
        let book = fixture.book
        book.tracks = [AudioTrack(filename: "", title: "Removed local audio", duration: 1)]
        book.positionSeconds = 0.25
        try fixture.library.context.save()
        var initial: SoulseekTransferStore? = fixture.queue()
        let jobID = try XCTUnwrap(initial?.enqueue(fixture.offer, for: book))
        try await fixture.settle(XCTUnwrap(initial))
        XCTAssertEqual(initial?.jobs.first?.state, .failed)
        let size = Int64(fixture.audio.count)
        XCTAssertEqual(initial?.jobs.first?.received, size + size / 2)
        XCTAssertTrue(book.canReceiveNewAudio)
        initial = nil
        let other = fixture.queue(account: .init(username: "Other", password: "fixture-other"))
        XCTAssertThrowsError(try other.retry(jobID)) { XCTAssertEqual($0 as? SoulseekError, .differentAccount) }
        let retry = fixture.queue()
        XCTAssertEqual(retry.jobs.first?.received, size + size / 2)
        try retry.retry(jobID)
        try await fixture.settle(retry)
        let offsets = await fixture.peer.offsets
        let requests = await fixture.peer.requested
        XCTAssertEqual(offsets, [0, 0, size / 2])
        XCTAssertEqual(requests, [fixture.offer.files[0].path, fixture.offer.files[1].path, fixture.offer.files[1].path])
        XCTAssertEqual(retry.jobs.first?.state, .ready)
        XCTAssertEqual(retry.jobs.first?.playable(in: fixture.library)?.id, book.id)
        XCTAssertEqual(fixture.library.books.count, 1)
        XCTAssertEqual(fixture.library.acquisitionSourceID(for: book.id), "soulseek")
        XCTAssertEqual(book.sourceID, "audible")
        XCTAssertEqual(book.sourceBookID, "work-id")
        XCTAssertEqual(book.title, "North Wind")
        XCTAssertEqual(book.author, "A. Reader")
        XCTAssertEqual(book.summary, "Original work description")
        XCTAssertEqual(book.narrator, "Original narrator")
        XCTAssertEqual(book.coverURL, "https://example.invalid/art.jpg")
        XCTAssertEqual(book.positionSeconds, 0.25, accuracy: 0.001)
        XCTAssertEqual(book.tracks.map(\.originalFilename), ["01.wav", "02.wav"])
        let libraryURLs = fixture.library.urls(for: book)
        XCTAssertEqual(libraryURLs.count, 2)
        for url in libraryURLs { XCTAssertEqual(try Data(contentsOf: url), fixture.audio) }
        XCTAssertThrowsError(try retry.enqueue(fixture.offer, for: book)) {
            XCTAssertEqual($0 as? SoulseekError, .alreadySaved)
        }
        retry.remove(jobID)
        XCTAssertTrue(fixture.library.hasAudio(book))
    }

    func testInterruptedRecoveryReadsPartSizeAndNeverStartsPeerWithoutResume() async throws {
        let fixture = try SoulseekFixture()
        defer { fixture.cleanup() }
        let id = UUID()
        var job = SoulseekJob(id: id, bookID: fixture.book.id, recordID: fixture.book.persistentModelID,
                              targetIdentity: AcquisitionStatusIndex.identity(fixture.book.sourceSeed),
                              accountID: fixture.account.accountID, title: fixture.book.title, offer: fixture.offer)
        job.state = .downloading
        let part = try fixture.files.track(id, index: 0, file: fixture.offer.files[0], partial: true)
        try fixture.audio.prefix(175).write(to: part)
        try JSONEncoder().encode([job]).write(to: fixture.files.ledger)
        let restored = fixture.queue()
        XCTAssertEqual(restored.jobs.first?.state, .paused)
        XCTAssertEqual(restored.jobs.first?.received, 175)
        let initial = await fixture.peer.offsets
        XCTAssertTrue(initial.isEmpty)
        try restored.retry(id)
        try await fixture.settle(restored)
        XCTAssertEqual(restored.jobs.first?.state, .ready)
        let offsets = await fixture.peer.offsets
        XCTAssertEqual(offsets, [175, 0])
    }

    func testInvalidAudioAndSpoofedHeadersNeverAttach() async throws {
        for mode: SoulseekFixturePeer.Mode in [.badHeader, .badPayload] {
            let fixture = try SoulseekFixture(mode: mode)
            defer { fixture.cleanup() }
            let queue = fixture.queue()
            try queue.enqueue(fixture.offer, for: fixture.book)
            try await fixture.settle(queue)
            XCTAssertEqual(queue.jobs.first?.state, .failed)
            XCTAssertEqual(queue.jobs.first?.received, 0)
            XCTAssertTrue(fixture.book.canReceiveNewAudio)
            XCTAssertFalse(fixture.library.hasAudio(fixture.book))
        }
    }

    func testSymlinkAndHardlinkStagesCannotChangeOutsideFile() async throws {
        for symbolic in [true, false] {
            let fixture = try SoulseekFixture()
            defer { fixture.cleanup() }
            fixture.watcher.setExpensive(true)
            let queue = fixture.queue()
            let id = try queue.enqueue(fixture.offer, for: fixture.book)
            XCTAssertEqual(queue.jobs.first?.state, .paused)
            let part = try fixture.files.track(id, index: 0, file: fixture.offer.files[0], partial: true)
            let outside = fixture.root.appending(path: "must-stay")
            let marker = Data("unrelated data".utf8)
            try marker.write(to: outside)
            if symbolic { try FileManager.default.createSymbolicLink(at: part, withDestinationURL: outside) }
            else { try FileManager.default.linkItem(at: outside, to: part) }
            XCTAssertThrowsError(try SoulseekFiles.size(part))
            fixture.watcher.setExpensive(false)
            try queue.retry(id)
            try await fixture.settle(queue)
            XCTAssertEqual(queue.jobs.first?.state, .failed)
            queue.remove(id)
            XCTAssertEqual(try Data(contentsOf: outside), marker)
            let requests = await fixture.peer.requested
            XCTAssertTrue(requests.isEmpty)
        }
    }

    func testCorruptLedgerAndExistingTrackDataArePreserved() throws {
        let fixture = try SoulseekFixture()
        defer { fixture.cleanup() }
        let corrupt = Data("broken records".utf8)
        try corrupt.write(to: fixture.files.ledger)
        let queue = fixture.queue()
        XCTAssertNotNil(queue.errorMessage)
        XCTAssertThrowsError(try queue.enqueue(fixture.offer, for: fixture.book))
        XCTAssertEqual(try Data(contentsOf: fixture.files.ledger), corrupt)
        try FileManager.default.removeItem(at: fixture.files.ledger)
        let clean = fixture.queue()
        fixture.book.tracksData = corrupt
        XCTAssertThrowsError(try clean.enqueue(fixture.offer, for: fixture.book))
        fixture.book.tracks = [.init(filename: "existing.mp3", title: "Unreachable", duration: 123)]
        XCTAssertThrowsError(try clean.enqueue(fixture.offer, for: fixture.book))
    }

    func testLateBytesCannotReplaceExistingAudioOrRecreateDeletedRecords() async throws {
        for remove in [false, true] {
            let fixture = try SoulseekFixture(mode: .holdFile)
            defer { fixture.cleanup() }
            let queue = fixture.queue()
            try queue.enqueue(fixture.offer, for: fixture.book)
            try await fixture.waitForGate()
            let replacement = AudioTrack(filename: "other.mp3", title: "Competing import", duration: 123)
            if remove { try fixture.library.removeLibraryData() }
            else { fixture.book.tracks = [replacement]; try fixture.library.context.save() }
            await fixture.peer.release()
            try await fixture.settle(queue)
            if remove { XCTAssertTrue(fixture.library.books.isEmpty) }
            else {
                XCTAssertEqual(queue.jobs.first?.state, .failed)
                XCTAssertEqual(fixture.book.tracks, [replacement])
                XCTAssertNil(fixture.book.audioDirectory)
            }
        }
    }

    func testCancellationSettlesWriterBeforeDeletingStaging() async throws {
        let fixture = try SoulseekFixture(mode: .holdFile)
        defer { fixture.cleanup() }
        let queue = fixture.queue()
        let id = try queue.enqueue(fixture.offer, for: fixture.book)
        try await fixture.waitForGate()
        let directory = try fixture.files.directory(id)
        queue.cancelForBook(fixture.book.id)
        XCTAssertTrue(FileManager.default.fileExists(atPath: directory.path))
        await fixture.peer.release()
        try await fixture.settle(queue)
        XCTAssertFalse(FileManager.default.fileExists(atPath: directory.path))
        XCTAssertTrue(queue.jobs.isEmpty)
        XCTAssertTrue(fixture.book.canReceiveNewAudio)
    }

    func testAccountRequiresOptInAndVerifiedCredentialsAndNeverUsesBrowse() async throws {
        let fixture = try SoulseekFixture()
        defer { fixture.cleanup() }
        let provider = fixture.provider()
        XCTAssertFalse(provider.isSignedIn)
        fixture.enable(true)
        fixture.defaults.set("true", forKey: "sources.terms.soulseek.v1")
        XCTAssertFalse(provider.enabled)
        do {
            try await provider.signIn(username: fixture.account.username, password: fixture.account.password)
            XCTFail("Enabling without terms must not contact the server")
        } catch { XCTAssertEqual(error as? SoulseekError, .disabled) }
        let before = await fixture.peer.logins
        XCTAssertEqual(before, 0)
        try await fixture.signIn(provider)
        let browsing = try await provider.browse("North Wind")
        XCTAssertTrue(browsing.isEmpty)
        let queries = await fixture.peer.queries
        XCTAssertTrue(queries.isEmpty)
        XCTAssertEqual(fixture.secrets.count, 1)
        XCTAssertNil(fixture.defaults.string(forKey: "soulseek.account.v1"))
        let results = try await provider.search("North Wind")
        XCTAssertEqual(results.count, 1)
        let id = try XCTUnwrap(results.first?.bookID)
        XCTAssertNotNil(provider.cachedOffer(id))
        fixture.enable(false)
        fixture.enable(true)
        XCTAssertNil(provider.cachedOffer(id))
        XCTAssertTrue(provider.isSignedIn)
        try provider.signOut()
        XCTAssertEqual(fixture.secrets.count, 0)
        do { _ = try await provider.search("North Wind"); XCTFail("Signed out") }
        catch { XCTAssertEqual(error as? SoulseekError, .signedOut) }
        let all = await fixture.peer.queries
        XCTAssertEqual(all, ["North Wind"])
    }

    func testRejectedLoginWritesNothing() async throws {
        let fixture = try SoulseekFixture(mode: .rejectLogin)
        defer { fixture.cleanup() }
        let provider = fixture.provider()
        do { try await fixture.signIn(provider); XCTFail("Synthetic peer rejected credentials") }
        catch { XCTAssertEqual(error as? SoulseekError, .invalidPassword) }
        XCTAssertFalse(provider.isSignedIn)
        XCTAssertEqual(fixture.secrets.count, 0)
    }

    func testExplicitCatalogSearchQueuesTheChosenFolderAndKeepsOfflineAudioAfterSignOut() async throws {
        let fixture = try SoulseekFixture()
        defer { fixture.cleanup() }
        let provider = fixture.provider(), downloads = fixture.downloads()
        let catalog = SourceCatalog(packages: [], defaults: fixture.defaults, nativeProviders: [provider])
        catalog.connectDownloads(downloads, store: fixture.library)
        XCTAssertTrue(catalog.needsTerms(provider.id))
        XCTAssertFalse(catalog.enabledIDs.contains(provider.id))
        catalog.acceptTerms(provider.id)
        catalog.setEnabled(provider.id, true)
        XCTAssertFalse(catalog.enabledPackages.contains(where: { $0.id == provider.id }))
        try await provider.signIn(username: fixture.account.username, password: fixture.account.password)
        let results = try await catalog.searchBooks("North Wind", sourceID: provider.id)
        let result = try XCTUnwrap(results.first)
        let selected = try XCTUnwrap(provider.cachedOffer(result.bookID))
        XCTAssertEqual(selected.files, fixture.offer.files)
        try provider.enqueue(selected, seed: fixture.book.sourceSeed, targetBookID: fixture.book.id, store: fixture.library)
        let queue = try XCTUnwrap(provider.transfers)
        try await fixture.settle(queue)
        XCTAssertEqual(queue.jobs.first?.state, .ready)
        XCTAssertTrue(downloads.jobs.isEmpty)
        let record = try String(contentsOf: fixture.files.ledger, encoding: .utf8)
        XCTAssertFalse(record.contains(fixture.account.username))
        XCTAssertFalse(record.contains(fixture.account.password))
        catalog.setEnabled(provider.id, false)
        try provider.signOut()
        XCTAssertNil(provider.cachedOffer(result.bookID))
        XCTAssertTrue(provider.representedBookIDs.contains(fixture.book.id))
        XCTAssertTrue(fixture.library.hasAudio(fixture.book))
        XCTAssertEqual(fixture.library.books.count, 1)
    }

    func testNetworkChangePausesActivePeerAndRequiresExplicitResume() async throws {
        let fixture = try SoulseekFixture(mode: .holdFile)
        defer { fixture.cleanup() }
        let queue = fixture.queue()
        let id = try queue.enqueue(fixture.offer, for: fixture.book)
        try await fixture.waitForGate()
        fixture.watcher.setExpensive(true)
        XCTAssertEqual(queue.jobs.first?.state, .paused)
        await fixture.peer.release()
        try await fixture.settle(queue)
        XCTAssertThrowsError(try queue.retry(id))
        XCTAssertTrue(fixture.book.canReceiveNewAudio)
        fixture.watcher.setExpensive(false)
        XCTAssertEqual(queue.jobs.first?.state, .paused)
        try queue.retry(id)
        try await fixture.settle(queue)
        XCTAssertEqual(queue.jobs.first?.state, .ready)
        XCTAssertTrue(fixture.library.hasAudio(fixture.book))
    }

    func testEditionChangeRejectsAnAlreadyQueuedRecording() async throws {
        let fixture = try SoulseekFixture(mode: .holdFile)
        defer { fixture.cleanup() }
        let queue = fixture.queue()
        try queue.enqueue(fixture.offer, for: fixture.book)
        try await fixture.waitForGate()
        fixture.book.sourceBookID = "different-edition"
        try fixture.library.context.save()
        await fixture.peer.release()
        try await fixture.settle(queue)
        XCTAssertEqual(queue.jobs.first?.state, .failed)
        XCTAssertTrue(fixture.book.canReceiveNewAudio)
        XCTAssertEqual(fixture.book.sourceBookID, "different-edition")
    }

    func testRemovingTheSavedTargetWhileSearchingCannotCreateAnotherBook() async throws {
        let fixture = try SoulseekFixture(mode: .holdSearch)
        defer { fixture.cleanup() }
        let provider = fixture.provider(), downloads = fixture.downloads()
        provider.connectDownloads(downloads, store: fixture.library)
        try await fixture.signIn(provider)
        let target = fixture.book.id
        let pending = Task { try await provider.searchOffers("North Wind", targetBookID: target) }
        try await fixture.waitForGate()
        try fixture.library.remove(fixture.book, deleteAudio: false)
        await fixture.peer.release()
        do { _ = try await pending.value; XCTFail("A removed target must invalidate this search") }
        catch { XCTAssertEqual(error as? SoulseekError, .missingTarget) }
        XCTAssertNil(provider.cachedOffer(fixture.offer.id))
        XCTAssertTrue(fixture.library.books.isEmpty)
    }

    func testRepeatedSearchCannotReviveAnOldSelectionOrChangeTheSavedEdition() async throws {
        let fixture = try SoulseekFixture()
        defer { fixture.cleanup() }
        let provider = fixture.provider(), downloads = fixture.downloads()
        provider.connectDownloads(downloads, store: fixture.library)
        try await fixture.signIn(provider)
        let target = fixture.book.id, seed = fixture.book.sourceSeed
        let previous = try await provider.searchOffers("North Wind", targetBookID: target)
        let old = try XCTUnwrap(previous.first)
        fixture.enable(false)
        fixture.enable(true)
        let fresh = try await provider.searchOffers("North Wind", targetBookID: target)
        let current = try XCTUnwrap(fresh.first)
        XCTAssertEqual(current.id, old.id)
        XCTAssertNotEqual(current.searchID, old.searchID)
        XCTAssertThrowsError(try provider.enqueue(old, seed: seed, targetBookID: target, store: fixture.library)) {
            XCTAssertEqual($0 as? SoulseekError, .expired)
        }
        fixture.book.sourceBookID = "new-edition-of-the-same-work"
        try fixture.library.context.save()
        XCTAssertThrowsError(try provider.enqueue(current, seed: seed, targetBookID: target, store: fixture.library)) {
            XCTAssertEqual($0 as? SoulseekError, .missingTarget)
        }
        XCTAssertTrue(provider.jobs.isEmpty)
        XCTAssertTrue(fixture.book.canReceiveNewAudio)
    }

    func testSearchDiscardedAfterSourceToggleOrLibraryReset() async throws {
        for clear in [false, true] {
            let fixture = try SoulseekFixture(mode: .holdSearch)
            defer { fixture.cleanup() }
            let provider = fixture.provider(), downloads = fixture.downloads()
            provider.connectDownloads(downloads, store: fixture.library)
            try await fixture.signIn(provider)
            let pending = Task { try await provider.search("North Wind") }
            try await fixture.waitForGate()
            if clear { try fixture.library.removeLibraryData() }
            else { fixture.enable(false); fixture.enable(true) }
            await fixture.peer.release()
            do { _ = try await pending.value; XCTFail("A stale response cannot become a recording") }
            catch is CancellationError {}
            XCTAssertNil(provider.cachedOffer(fixture.offer.id))
            if clear { XCTAssertTrue(fixture.library.books.isEmpty) }
        }
    }
}
