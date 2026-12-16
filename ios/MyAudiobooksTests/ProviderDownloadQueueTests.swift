import AVFoundation
import SwiftData
import XCTest
@testable import MyAudiobooks

private final class ProviderQueueTransport: DownloadTransferring, @unchecked Sendable {
    struct Request {
        let url: URL
        let token: DownloadToken
        let resumeData: Data?
        let policy: DownloadRedirectPolicy
    }
    var onEvent: (@Sendable (DownloadTransferEvent) -> Void)?
    var requests: [Request] = []
    func start(url: URL, token: DownloadToken, resumeData: Data?, policy: DownloadRedirectPolicy) -> Int {
        requests.append(Request(url: url, token: token, resumeData: resumeData, policy: policy))
        return requests.count
    }
    func cancel(id: Int) {
        // Even a misbehaving transport cannot inject a reusable native-provider checkpoint.
        onEvent?(.failed(requests[id - 1].token, cancelled: true, resumeData: Data("expired".utf8)))
    }
    func invalidate() {}
}

@MainActor private final class ProviderQueueNetwork: DownloadNetworkWatching {
    var snapshot = DownloadNetworkSnapshot(satisfied: true, expensive: false, constrained: false)
    var onChange: ((DownloadNetworkSnapshot) -> Void)?
    func setExpensive(_ value: Bool) {
        snapshot.expensive = value
        onChange?(snapshot)
    }
}

@MainActor final class ProviderDownloadQueueTests: XCTestCase {
    private struct Setup {
        let root: URL
        let library: LibraryStore
        let target: LibraryBook
        let defaults: UserDefaults
        let network: ProviderQueueNetwork
        let transport: ProviderQueueTransport
        let queue: DownloadStore
    }

    private func setup() throws -> Setup {
        let root = URL.temporaryDirectory.appending(path: UUID().uuidString)
        let name = "provider-queue." + UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: name))
        addTeardownBlock {
            defaults.removePersistentDomain(forName: name)
            try? FileManager.default.removeItem(at: root)
        }
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let database = try ModelContainer(for: schema, migrationPlan: LibraryMigrationPlan.self,
            configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        let library = try LibraryStore(container: database, audioRoot: root.appending(path: "Audio"))
        let target = try library.saveCatalogBook(sourceID: "fixture", sourceBookID: "original", title: "Dune",
            author: "Frank Herbert", summary: "Original metadata", coverURL: nil, series: nil, narrator: "Saved narrator",
            releaseDate: nil, durationSeconds: 0, sizeBytes: 0)
        let transport = ProviderQueueTransport(), network = ProviderQueueNetwork()
        let queue = DownloadStore(library: library, defaults: defaults, rootURL: root.appending(path: "Downloads"),
            transport: transport, observeSuspension: false, networkPolicy: DownloadNetworkPolicy(library: library, watcher: network),
            directSecrets: LibroMemorySecrets())
        return Setup(root: root, library: library, target: target, defaults: defaults, network: network, transport: transport, queue: queue)
    }

    private func offer(_ source: String) -> SourceBook {
        let recording = source == "librofm" ? "9781234567890" : source == "downpour" ? "book-dune" : "revision-1"
        return SourceBook(sourceID: source, bookID: recording, title: "Dune", author: "Frank Herbert", summary: "",
            coverURL: nil, series: nil, narrator: "Other narrator", releaseDate: nil, durationSeconds: 0, sizeBytes: 0,
            price: nil, availability: nil, tags: [])
    }

    private func file(_ source: String, ticket: String) throws -> DownloadFile {
        let host = source == "kobo" ? "storedownloads.kobo.com" : source == "librofm" ? "cdn.libro.fm" : "my.downpour.com"
        let url = try XCTUnwrap(URL(string: "https://\(host)/full/recording.m4b?ticket=\(ticket)"))
        let policy: DownloadRedirectPolicy
        switch source {
        case "kobo": policy = .kobo(try KoboDownloadAuthorization(url: url, accessToken: "fixture-bearer"))
        case "librofm": policy = .libroFM
        default: policy = .downpour
        }
        return DownloadFile(url: url, filename: "recording.m4b", title: "Full recording", redirectPolicy: policy)
    }

    private func enqueue(_ source: String, in fixture: Setup) throws -> String {
        let input = try file(source, ticket: "old-private-link")
        var selected = offer(source)
        selected.audioURL = input.url.absoluteString
        selected.sourceURL = input.url.absoluteString
        var plain = input
        plain.redirectPolicy = .publicHTTPS
        return try fixture.queue.enqueue(bookID: fixture.target.id, title: fixture.target.title, files: [plain],
            allowedHosts: [try XCTUnwrap(input.url.host)], acquisitionBook: selected, redirectPolicy: input.redirectPolicy)
    }

    private func recording(_ name: String) throws -> URL {
        let bundle = Bundle(for: Self.self)
        return try XCTUnwrap(bundle.url(forResource: name, withExtension: "m4b", subdirectory: "Playback")
            ?? bundle.url(forResource: name, withExtension: "m4b"))
    }

    private func deliver(_ fixture: Setup, token: DownloadToken) throws {
        let inbox = fixture.queue.inbox.appending(path: UUID().uuidString + ".m4b")
        try FileManager.default.copyItem(at: recording("tone"), to: inbox)
        fixture.transport.onEvent?(.finished(token, file: inbox))
    }

    private func waitUntil(_ test: () -> Bool, file: StaticString = #filePath, line: UInt = #line) async throws {
        let deadline = ContinuousClock.now.advanced(by: .seconds(5))
        while !test() && ContinuousClock.now < deadline { try await Task.sleep(for: .milliseconds(10)) }
        guard test() else {
            XCTFail("The download did not reach its expected state.", file: file, line: line)
            throw CancellationError()
        }
    }

    func testKoboRetryKeepsStagedChaptersOnlyForTheSameSpine() async throws {
        func plan(ticket: String, secondID: Int) throws -> DownloadPlan {
            let parts = try [1, secondID].enumerated().map { index, id in
                let url = try XCTUnwrap(URL(string: "https://storedownloads.kobo.com/full/\(index).m4b?ticket=\(ticket)"))
                return KoboChapter(id: id, title: "Part \(index + 1)", url: url, fileExtension: "m4b")
            }
            return try KoboChapter.plan(parts, revision: "revision-1", accessToken: "fixture-bearer")
        }
        for changed in [false, true] {
            let f = try setup(), initial = try plan(ticket: "expired", secondID: 2)
            let id = try f.queue.enqueue(bookID: f.target.id, title: f.target.title, files: initial.files,
                allowedHosts: initial.allowedHosts, acquisitionBook: offer("kobo"))
            try deliver(f, token: XCTUnwrap(f.transport.requests.first?.token))
            try await waitUntil { f.transport.requests.count == 2 && f.queue.jobs.first?.completedFiles == 1 }
            let name = try XCTUnwrap(f.queue.jobs.first?.descriptors.first?.stagedName)
            let staged = f.queue.root.appending(path: id).appending(path: name)
            let firstBytes = try Data(contentsOf: staged)
            f.queue.pause(id: id)
            let fresh = try plan(ticket: "renewed", secondID: changed ? 3 : 2)
            f.queue.resolve = { _ in fresh }
            await f.queue.retry(id: id)
            let resumed = try XCTUnwrap(f.transport.requests.last)
            XCTAssertEqual(f.transport.requests.count, 3)
            XCTAssertEqual(resumed.token.fileIndex, changed ? 0 : 1)
            XCTAssertEqual(resumed.url, fresh.files[changed ? 0 : 1].url)
            XCTAssertEqual(f.queue.jobs.first?.completedFiles, changed ? 0 : 1)
            if changed {
                XCTAssertFalse(FileManager.default.fileExists(atPath: staged.path))
                try deliver(f, token: resumed.token)
                try await waitUntil { f.transport.requests.count == 4 }
            } else {
                XCTAssertEqual(try Data(contentsOf: staged), firstBytes)
            }
            let final = try XCTUnwrap(f.transport.requests.last)
            XCTAssertEqual(final.url, fresh.files[1].url)
            try deliver(f, token: final.token)
            try await waitUntil { f.queue.jobs.first?.state == .ready }
            XCTAssertEqual(f.target.tracks.count, 2)
        }
    }

    func testRestoredProviderReferencesAreSanitizedBeforeRetryAndPublication() async throws {
        let f = try setup()
        f.target.sourceID = "librofm"
        f.target.sourceBookID = offer("librofm").bookID
        try f.library.context.save()
        let id = try enqueue("librofm", in: f)
        f.queue.pause(id: id)
        let ledger = f.queue.root.appending(path: "jobs.json")
        var jobs = try JSONDecoder().decode([DownloadJob].self, from: Data(contentsOf: ledger))
        let secret = "https://cdn.libro.fm/full.m4b?Signature=private-fixture"
        jobs[0].acquisitionBook?.audioURL = secret
        jobs[0].acquisitionBook?.sampleURL = secret
        jobs[0].acquisitionBook?.sourceURL = "https://libro.fm/audiobooks/9781234567890?Signature=private-fixture"
        try JSONEncoder().encode(jobs).write(to: ledger, options: .atomic)
        let transport = ProviderQueueTransport()
        let restored = DownloadStore(library: f.library, defaults: f.defaults, rootURL: f.queue.root,
            transport: transport, observeSuspension: false,
            networkPolicy: DownloadNetworkPolicy(library: f.library, watcher: ProviderQueueNetwork()))
        let reference = try XCTUnwrap(restored.jobs.first?.acquisitionBook)
        XCTAssertNil(reference.audioURL)
        XCTAssertNil(reference.sampleURL)
        XCTAssertNil(reference.sourceURL)
        XCTAssertFalse(try String(contentsOf: ledger, encoding: .utf8).contains("private-fixture"))
        let delivery = try file("librofm", ticket: "fresh")
        restored.resolve = { job in
            XCTAssertNil(job.acquisitionBook?.sourceURL)
            return DownloadPlan(files: [delivery], allowedHosts: ["cdn.libro.fm"])
        }
        await restored.retry(id: id)
        let token = try XCTUnwrap(transport.requests.first?.token)
        let output = restored.inbox.appending(path: "full.m4b")
        try FileManager.default.copyItem(at: recording("tone"), to: output)
        transport.onEvent?(.finished(token, file: output))
        try await waitUntil { restored.jobs.first?.state == .ready }
        XCTAssertNil(f.target.portableFields["sourceUrl"])
    }

    func testNativeRecordingIsRequiredBeforeAJobIsSavedOrResumed() async throws {
        for source in ["kobo", "downpour", "librofm"] {
            let f = try setup()
            f.target.sourceID = source
            f.target.sourceBookID = offer(source).bookID
            try f.library.context.save()
            let url = try XCTUnwrap(URL(string: "https://books.example.org/recording.m4b"))
            let file = DownloadFile(url: url, filename: "recording.m4b")
            XCTAssertThrowsError(try f.queue.enqueue(bookID: f.target.id, title: f.target.title,
                files: [file], allowedHosts: ["books.example.org"]))
            XCTAssertTrue(f.queue.jobs.isEmpty)
            XCTAssertTrue(f.transport.requests.isEmpty)
            let ledger = f.queue.root.appending(path: "jobs.json")
            XCTAssertFalse(FileManager.default.fileExists(atPath: ledger.path))
            let id = try enqueue(source, in: f)
            f.queue.pause(id: id)
            var jobs = try JSONDecoder().decode([DownloadJob].self, from: Data(contentsOf: ledger))
            jobs[0].acquisitionBook = nil
            try JSONEncoder().encode(jobs).write(to: ledger, options: .atomic)
            let transport = ProviderQueueTransport()
            let restored = DownloadStore(library: f.library, defaults: f.defaults, rootURL: f.queue.root,
                transport: transport, observeSuspension: false,
                networkPolicy: DownloadNetworkPolicy(library: f.library, watcher: ProviderQueueNetwork()))
            let item = try XCTUnwrap(restored.jobs.first)
            XCTAssertEqual(item.state, .paused)
            XCTAssertTrue(item.errorMessage?.contains("Remove this transfer") == true)
            XCTAssertEqual(restored.retryBlockReason(for: item), item.errorMessage)
            restored.resolve = { _ in XCTFail("A missing offer cannot authorize a resolution."); throw CancellationError() }
            await restored.retry(id: id)
            XCTAssertTrue(transport.requests.isEmpty)
            XCTAssertTrue(f.target.tracks.isEmpty)
        }
    }

    func testExplicitDirectLinksRemainIndependentOfTheSavedBooksNativeSource() throws {
        let f = try setup()
        f.target.sourceID = "kobo"
        f.target.sourceBookID = offer("kobo").bookID
        try f.library.context.save()
        try f.queue.networkPolicy.setMode(.unmetered)
        f.network.setExpensive(true)
        for ext in ["m4b", "m3u8"] {
            let url = try XCTUnwrap(URL(string: "https://books.example.org/file.\(ext)?ticket=private-fixture"))
            let id = try f.queue.enqueueDirect(bookID: f.target.id, title: f.target.title, locator: url)
            let job = try XCTUnwrap(f.queue.jobs.first { $0.id == id })
            XCTAssertEqual(job.acquisitionProvider, "direct")
            XCTAssertFalse(job.requiresProviderRefresh)
            XCTAssertEqual(job.state, .paused)
            XCTAssertNil(f.queue.retryBlockReason(for: job))
        }
        XCTAssertTrue(f.transport.requests.isEmpty)
        let ledger = f.queue.root.appending(path: "jobs.json")
        XCTAssertFalse(try String(contentsOf: ledger, encoding: .utf8).contains("private-fixture"))
    }

    func testEveryNativeRetryRefreshesAuthorizationWithoutPersistingLinksOrReplayingCheckpoints() async throws {
        for source in ["kobo", "librofm", "downpour"] {
            let f = try setup()
            try f.queue.networkPolicy.setMode(.unmetered)
            let id = try enqueue(source, in: f)
            let original = try XCTUnwrap(f.transport.requests.first)
            XCTAssertEqual(original.policy.nativeSourceID, source)
            XCTAssertFalse(original.policy.allowsResumeData)
            var resolutions = 0
            let fresh = try file(source, ticket: "new-private-link")
            f.queue.resolve = { job in
                resolutions += 1
                XCTAssertEqual(job.sourceID, source)
                XCTAssertEqual(job.bookID, f.target.id)
                XCTAssertEqual(job.libraryRecordID, f.target.persistentModelID)
                XCTAssertNil(job.acquisitionBook?.audioURL)
                XCTAssertNil(job.acquisitionBook?.sourceURL)
                return DownloadPlan(files: [fresh], allowedHosts: [try XCTUnwrap(fresh.url.host)])
            }
            f.network.setExpensive(true)
            await f.queue.retry(id: id)
            XCTAssertEqual(resolutions, 0)
            XCTAssertEqual(f.queue.jobs.first?.state, .paused)
            f.network.setExpensive(false)
            await f.queue.retry(id: id)
            XCTAssertEqual(resolutions, 1)
            XCTAssertEqual(f.transport.requests.count, 2)
            let retried = try XCTUnwrap(f.transport.requests.last)
            XCTAssertNil(retried.resumeData)
            XCTAssertEqual(retried.url, fresh.url)
            XCTAssertEqual(retried.policy, fresh.redirectPolicy)
            XCTAssertNotEqual(retried.token.generation, original.token.generation)
            try deliver(f, token: original.token)
            try deliver(f, token: retried.token)
            try await waitUntil { f.queue.jobs.first?.state == .ready }
            let ledger = try String(contentsOf: f.queue.root.appending(path: "jobs.json"), encoding: .utf8)
            XCTAssertFalse(ledger.contains("private-link"))
            XCTAssertFalse(ledger.contains("fixture-bearer"))
            XCTAssertTrue(f.library.hasAudio(f.target))
            XCTAssertEqual(f.library.books.count, 1)
            XCTAssertEqual(f.target.sourceBookID, "original")
            XCTAssertEqual(f.target.narrator, "Saved narrator")
            XCTAssertEqual(f.target.summary, "Original metadata")
            XCTAssertEqual(f.library.acquisitionSourceID(for: f.target.id), source)
            XCTAssertTrue(try XCTUnwrap(f.queue.jobs.first).isVisible(in: f.library))
            let saved = try XCTUnwrap(f.library.urls(for: f.target).first)
            XCTAssertGreaterThan(try AVAudioFile(forReading: saved).length, 0)
            f.queue.resolve = nil
        }
    }

    func testVerifiedDeletionAllowsRedownloadButAnInaccessibleFileDoesNot() async throws {
        let f = try setup()
        let id = try enqueue("kobo", in: f)
        try deliver(f, token: XCTUnwrap(f.transport.requests.first?.token))
        try await waitUntil { f.queue.jobs.first?.state == .ready }
        let previous = try XCTUnwrap(f.queue.jobs.first)
        f.target.positionSeconds = 0.5
        try f.library.context.save()
        let original = try XCTUnwrap(f.library.urls(for: f.target).first)
        try FileManager.default.removeItem(at: original)
        XCTAssertFalse(f.target.canReceiveNewAudio)
        XCTAssertTrue(previous.isVisible(in: f.library))
        XCTAssertThrowsError(try enqueue("kobo", in: f))
        XCTAssertEqual(f.transport.requests.count, 1)
        XCTAssertThrowsError(try f.library.remove(f.target, deleteAudio: true))
        try FileManager.default.copyItem(at: recording("tone"), to: original)
        try f.library.remove(f.target, deleteAudio: true)
        XCTAssertTrue(f.target.canReceiveNewAudio)
        XCTAssertFalse(previous.isVisible(in: f.library))
        let next = try enqueue("kobo", in: f)
        XCTAssertNotEqual(id, next)
        try deliver(f, token: XCTUnwrap(f.transport.requests.last?.token))
        try await waitUntil { f.queue.jobs.first?.state == .ready }
        XCTAssertEqual(f.library.books.count, 1)
        XCTAssertTrue(f.library.hasAudio(f.target))
        XCTAssertEqual(f.target.positionSeconds, 0.5, accuracy: 0.01)

        let completed = try XCTUnwrap(f.queue.jobs.first)
        let replacement = DownloadedAudioFile(url: try recording("chapters"), title: "Different edition", filename: "other.m4b")
        try await f.library.attachDownloadedAudio([replacement], to: f.target.id, acquisitionSourceID: "other", stillCurrent: { true })
        XCTAssertFalse(completed.isVisible(in: f.library))
        XCTAssertTrue(f.library.hasAudio(f.target))
    }

    func testRestoredTrackMetadataIsEligibleButPartialAndCorruptReferencesStayProtected() throws {
        let f = try setup()
        let empty = AudioTrack(filename: "", title: "Preserved chapter", duration: 3)
        f.target.tracks = [empty, AudioTrack(filename: "keep.m4b", title: "Another chapter", duration: 3)]
        XCTAssertThrowsError(try enqueue("librofm", in: f))
        f.target.tracksData = Data("invalid track references".utf8)
        XCTAssertThrowsError(try enqueue("librofm", in: f))
        f.target.tracks = [empty]
        f.target.audioDirectory = UUID().uuidString
        XCTAssertThrowsError(try enqueue("librofm", in: f))
        XCTAssertTrue(f.transport.requests.isEmpty)
        f.target.audioDirectory = nil
        _ = try enqueue("librofm", in: f)
        XCTAssertEqual(f.transport.requests.count, 1)
        XCTAssertEqual(f.target.tracks, [empty])
    }

    func testNativeProviderCannotOverwriteAudioImportedDuringTransfer() async throws {
        for source in ["kobo", "librofm", "downpour"] {
            let f = try setup(), id = try enqueue(source, in: f)
            let token = try XCTUnwrap(f.transport.requests.first?.token)
            let existing = try recording("chapters")
            try await f.library.attachDownloadedAudio([DownloadedAudioFile(url: existing, title: "Keep me", filename: "existing.m4b")],
                to: f.target.id, stillCurrent: { true })
            let savedURLs = f.library.urls(for: f.target)
            f.target.positionSeconds = 0.75
            try f.library.context.save()
            try deliver(f, token: token)
            try await waitUntil { f.queue.jobs.first?.state == .failed }
            f.queue.resolve = { _ in XCTFail("Retry must stop before requesting another recording."); throw LibraryError.staleAttachment }
            await f.queue.retry(id: id)
            XCTAssertEqual(f.transport.requests.count, 1)
            XCTAssertEqual(f.library.urls(for: f.target), savedURLs)
            XCTAssertEqual(f.target.positionSeconds, 0.75)
            XCTAssertEqual(f.target.tracks.map(\.title), ["Keep me"])
            XCTAssertEqual(try Data(contentsOf: XCTUnwrap(savedURLs.first)), try Data(contentsOf: existing))
        }
    }

    func testColdRetryAndDirectPlayUseOnlyTheRefreshedAndAttachedFile() async throws {
        let f = try setup(), id = try enqueue("librofm", in: f)
        f.queue.pause(id: id)
        let transport = ProviderQueueTransport()
        let restored = DownloadStore(library: f.library, defaults: f.defaults, rootURL: f.root.appending(path: "Downloads"),
            transport: transport, observeSuspension: false,
            networkPolicy: DownloadNetworkPolicy(library: f.library, watcher: ProviderQueueNetwork()))
        await restored.retry(id: id)
        XCTAssertTrue(transport.requests.isEmpty)
        XCTAssertEqual(restored.jobs.first?.state, .failed)
        XCTAssertNotNil(restored.jobs.first?.errorMessage)
        let delivery = try file("librofm", ticket: "fresh")
        restored.resolve = { request in
            XCTAssertEqual(request.sourceBookID, "9781234567890")
            return DownloadPlan(files: [delivery], allowedHosts: ["cdn.libro.fm"])
        }
        await restored.retry(id: id)
        let token = try XCTUnwrap(transport.requests.first?.token)
        let output = restored.inbox.appending(path: "full.m4b")
        try FileManager.default.copyItem(at: recording("tone"), to: output)
        let player = PlaybackService(defaults: f.defaults)
        defer { player.stop() }
        XCTAssertThrowsError(try BookTransferPresentation.play(f.target, store: f.library, player: player))
        transport.onEvent?(.finished(token, file: output))
        try await waitUntil { restored.jobs.first?.state == .ready }
        try BookTransferPresentation.play(f.target, store: f.library, player: player)
        try await waitUntil {
            player.checkpointProgress()
            return player.isPlaying && player.positionSeconds > 0.1
        }
        XCTAssertTrue(player.matchesLocalAudio(bookID: f.target.id, files: f.library.urls(for: f.target)))
        XCTAssertNil(player.errorMessage)
        player.stop()
        try FileManager.default.removeItem(at: XCTUnwrap(f.library.urls(for: f.target).first))
        XCTAssertThrowsError(try BookTransferPresentation.play(f.target, store: f.library, player: player))
    }

    func testExpiredPolicyCannotDowngradeOnRetryAndReplacedEditionCannotPublish() async throws {
        let f = try setup(), id = try enqueue("kobo", in: f)
        f.queue.pause(id: id)
        var unsigned = try file("kobo", ticket: "stale")
        unsigned.redirectPolicy = .publicHTTPS
        f.queue.resolve = { _ in DownloadPlan(files: [unsigned], allowedHosts: ["storedownloads.kobo.com"]) }
        await f.queue.retry(id: id)
        XCTAssertEqual(f.queue.jobs.first?.state, .failed)
        XCTAssertEqual(f.transport.requests.count, 1)
        f.queue.resolve = { _ in throw DownloadFailure.invalid("https://example.org/?signature=private-failure") }
        await f.queue.retry(id: id)
        let ledger = try String(contentsOf: f.queue.root.appending(path: "jobs.json"), encoding: .utf8)
        XCTAssertFalse(ledger.contains("private-failure"))
        XCTAssertFalse(f.queue.jobs.first?.errorMessage?.contains("private-failure") == true)

        let next = try setup()
        _ = try enqueue("downpour", in: next)
        next.target.sourceBookID = "a-new-edition"
        try next.library.context.save()
        try deliver(next, token: XCTUnwrap(next.transport.requests.first?.token))
        try await waitUntil { next.queue.jobs.first?.state == .failed }
        XCTAssertTrue(next.target.tracks.isEmpty)
        XCTAssertFalse(next.library.hasAudio(next.target))
    }

    func testKoboAuthorizationIsRebuiltAtEachHopAndOtherProvidersKeepTheirOwnBoundary() throws {
        let chapter = try file("kobo", ticket: "ephemeral")
        let policy = chapter.redirectPolicy
        let first = try DownloadURLPolicy.request(chapter.url, policy: policy)
        XCTAssertEqual(first.httpMethod, "GET")
        XCTAssertEqual(first.value(forHTTPHeaderField: "Authorization"), "Bearer fixture-bearer")
        XCTAssertFalse(first.httpShouldHandleCookies)
        XCTAssertFalse(String(reflecting: policy).contains("fixture-bearer"))
        XCTAssertFalse(String(describing: policy).contains("ephemeral"))
        XCTAssertFalse(String(reflecting: chapter).contains("ephemeral"))
        let destination = try XCTUnwrap(URL(string: "https://books.s3.amazonaws.com/chapter.m4b?X-Amz-Signature=synthetic"))
        var proposed = URLRequest(url: destination)
        proposed.httpMethod = "POST"
        proposed.setValue("discard", forHTTPHeaderField: "Authorization")
        proposed.setValue("discard", forHTTPHeaderField: "Cookie")
        let clean = try DownloadURLPolicy.redirected(proposed, count: 1, policy: policy)
        let constrained = GuardedDownloadTransport.restricted(clean, unmeteredOnly: true)
        XCTAssertEqual(constrained.httpMethod, "GET")
        XCTAssertFalse(constrained.allowsExpensiveNetworkAccess)
        XCTAssertFalse(constrained.allowsCellularAccess)
        XCTAssertNil(constrained.value(forHTTPHeaderField: "Authorization"))
        XCTAssertNil(constrained.value(forHTTPHeaderField: "Cookie"))
        XCTAssertEqual(constrained.value(forHTTPHeaderField: "x-amz-request-payer"), "requester")
        XCTAssertThrowsError(try DownloadURLPolicy.request(destination, policy: policy))
        XCTAssertThrowsError(try DownloadURLPolicy.redirected(proposed, count: 6, policy: policy))
        XCTAssertThrowsError(try DownloadURLPolicy.redirected(proposed, count: 1, policy: .downpour))
        XCTAssertThrowsError(try DownloadURLPolicy.request(chapter.url, policy: .libroFM))
        let unrelated = URLRequest(url: try XCTUnwrap(URL(string: "https://cdn.example.org/recording.m4b")))
        for boundary in [policy, .downpour, .libroFM] {
            XCTAssertThrowsError(try DownloadURLPolicy.redirected(unrelated, count: 1, policy: boundary))
        }
    }
}
