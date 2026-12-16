import AVFoundation
import SwiftData
import XCTest
@testable import MyAudiobooks

private final class FakeDownloadTransport: DownloadTransferring, @unchecked Sendable {
    struct Start { let id: Int; let url: URL; let token: DownloadToken; let resumeData: Data? }
    var onEvent: (@Sendable (DownloadTransferEvent) -> Void)?
    var starts: [Start] = []
    var cancelled: [Int] = []
    var acknowledgesCancellation = true
    func start(url: URL, token: DownloadToken, resumeData: Data?, policy: DownloadRedirectPolicy) -> Int {
        let id = starts.count + 1; starts.append(Start(id: id, url: url, token: token, resumeData: resumeData)); return id
    }
    func cancel(id: Int) {
        cancelled.append(id)
        if acknowledgesCancellation, let start = starts.first(where: { $0.id == id }) { onEvent?(.failed(start.token, cancelled: true, resumeData: nil)) }
    }
    func invalidate() {}
}

@MainActor private final class FakeContinuedTask: ContinuedDownloadTask {
    var onExpiration: (() -> Void)?
    var completions: [Bool] = []
    var progress: [(Int64, Int64)] = []
    func update(title: String, subtitle: String, completed: Int64, total: Int64) { progress.append((completed, total)) }
    func complete(success: Bool) { completions.append(success) }
}
@MainActor private final class FakeContinuedScheduler: ContinuedDownloadScheduling {
    struct Request { let identifier: String; let launched: @MainActor (any ContinuedDownloadTask) -> Void }
    var requests: [Request] = []
    var cancelled: [String] = []
    var denyAdmission = false
    func submit(identifier: String, title: String, launched: @escaping @MainActor (any ContinuedDownloadTask) -> Void) throws {
        if denyAdmission { throw DownloadFailure.invalid("Admission denied") }
        requests.append(Request(identifier: identifier, launched: launched))
    }
    func cancel(identifier: String) { cancelled.append(identifier) }
}

@MainActor final class DownloadStoreTests: XCTestCase {
    private struct Setup {
        let root: URL
        let databaseURL: URL
        let database: ModelContainer
        let library: LibraryStore
        let book: LibraryBook
        let defaults: UserDefaults
        let suite: String
        func cleanup() { defaults.removePersistentDomain(forName: suite); try? FileManager.default.removeItem(at: root) }
    }
    private func setup(persistent: Bool = false) throws -> Setup {
        let root = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let databaseURL = TemporaryLibraryDatabase.makeURL()
        let configuration = persistent ? ModelConfiguration(schema: schema, url: databaseURL) : ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)
        let database = try ModelContainer(for: schema, migrationPlan: LibraryMigrationPlan.self, configurations: [configuration])
        let library = try LibraryStore(container: database, audioRoot: root.appending(path: "Audio"))
        let book = try library.saveCatalogBook(sourceID: "fixture", sourceBookID: "recording", title: "Download fixture", author: "Author",
            summary: "", coverURL: nil, series: nil, narrator: nil, releaseDate: nil, durationSeconds: 0, sizeBytes: 0)
        let suite = "download-tests." + UUID().uuidString
        return Setup(root: root, databaseURL: databaseURL, database: database, library: library, book: book, defaults: try XCTUnwrap(UserDefaults(suiteName: suite)), suite: suite)
    }
    private func files() -> [DownloadFile] {
        [DownloadFile(url: URL(string: "https://audio.example.org/first.wav?token=private-signed-url")!, filename: "first.wav", title: "Z comes first"),
         DownloadFile(url: URL(string: "https://audio.example.org/second.wav")!, filename: "second.wav", title: "A comes second")]
    }
    private func audio(_ store: DownloadStore) throws -> URL {
        let url = store.inbox.appending(path: UUID().uuidString + ".wav")
        let format = try XCTUnwrap(AVAudioFormat(standardFormatWithSampleRate: 8_000, channels: 1))
        let buffer = try XCTUnwrap(AVAudioPCMBuffer(pcmFormat: format, frameCapacity: 8_000))
        buffer.frameLength = 8_000
        try XCTUnwrap(buffer.floatChannelData)[0].update(repeating: 0, count: 8_000)
        let writer = try AVAudioFile(forWriting: url, settings: format.settings, commonFormat: .pcmFormatFloat32, interleaved: false)
        try writer.write(from: buffer)
        return url
    }
    private func waitUntil(diagnostic: @autoclosure () -> String = "", _ condition: () -> Bool, file: StaticString = #filePath, line: UInt = #line) async throws {
        let deadline = Date().addingTimeInterval(5)
        while !condition() && Date() < deadline { try await Task.sleep(for: .milliseconds(10)) }
        guard condition() else {
            XCTFail("Timed out: " + diagnostic(), file: file, line: line)
            throw NSError(domain: "DownloadTestTimeout", code: 1)
        }
    }
    private func store(_ setup: Setup, _ transport: FakeDownloadTransport) -> DownloadStore {
        DownloadStore(library: setup.library, defaults: setup.defaults, rootURL: setup.root.appending(path: "Downloads"), transport: transport, observeSuspension: false)
    }

    func testOrderedChaptersAttachOnlyAfterFullSetAndLedgerContainsNoResolvedURLs() async throws {
        let s = try setup(); defer { s.cleanup() }
        let transport = FakeDownloadTransport(), downloads = store(s, transport)
        let id = try downloads.enqueue(bookID: s.book.id, title: s.book.title, files: files(), allowedHosts: ["audio.example.org"])
        XCTAssertEqual(transport.starts.count, 1)
        let ledger = try String(contentsOf: downloads.root.appending(path: "jobs.json"), encoding: .utf8)
        XCTAssertFalse(ledger.contains("private-signed-url")); XCTAssertFalse(ledger.contains("https://"))
        transport.onEvent?(.finished(transport.starts[0].token, file: try audio(downloads)))
        try await waitUntil(diagnostic: "states=\(downloads.jobs.map { $0.state.rawValue }) errors=\(downloads.jobs.compactMap(\.errorMessage)) store=\(downloads.errorMessage ?? "nil")") { transport.starts.count == 2 }
        XCTAssertFalse(s.library.hasAudio(s.book), "A partial chapter set must not become playable")
        XCTAssertEqual(downloads.jobs[0].completedFiles, 1)
        transport.onEvent?(.finished(transport.starts[1].token, file: try audio(downloads)))
        try await waitUntil(diagnostic: "states=\(downloads.jobs.map { $0.state.rawValue }) errors=\(downloads.jobs.compactMap(\.errorMessage)) store=\(downloads.errorMessage ?? "nil")") { downloads.jobs.first?.state == .ready }
        XCTAssertEqual(downloads.jobs.first?.id, id)
        let book = try XCTUnwrap(s.library.books.first)
        XCTAssertTrue(s.library.hasAudio(book)); XCTAssertEqual(book.tracks.map(\.title), ["Z comes first", "A comes second"])
        XCTAssertEqual(book.id, s.book.id)
    }

    func testRestartRetainsCompletedChaptersAndResolvesFreshLinks() async throws {
        let s = try setup(persistent: true); defer { s.cleanup() }
        let firstTransport = FakeDownloadTransport(), original = store(s, firstTransport)
        let id = try original.enqueue(bookID: s.book.id, title: s.book.title, files: files(), allowedHosts: ["audio.example.org"])
        firstTransport.onEvent?(.finished(firstTransport.starts[0].token, file: try audio(original)))
        try await waitUntil(diagnostic: "states=\(original.jobs.map { $0.state.rawValue }) errors=\(original.jobs.compactMap(\.errorMessage))") { firstTransport.starts.count == 2 }
        original.pause(id: id)
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let reopenedDatabase = try ModelContainer(for: schema, migrationPlan: LibraryMigrationPlan.self,
            configurations: [ModelConfiguration(schema: schema, url: s.databaseURL)])
        let reopenedLibrary = try LibraryStore(container: reopenedDatabase, audioRoot: s.library.audioRoot)
        let secondTransport = FakeDownloadTransport()
        let restored = DownloadStore(library: reopenedLibrary, defaults: s.defaults, rootURL: original.root, transport: secondTransport, observeSuspension: false)
        XCTAssertEqual(restored.jobs.first?.state, .paused); XCTAssertEqual(restored.jobs.first?.completedFiles, 1)
        var resolved = false
        restored.resolve = { _ in resolved = true; return DownloadPlan(files: self.files(), allowedHosts: ["audio.example.org"]) }
        await restored.retry(id: id)
        XCTAssertTrue(resolved); XCTAssertEqual(secondTransport.starts.first?.token.fileIndex, 1)
        secondTransport.onEvent?(.finished(try XCTUnwrap(secondTransport.starts.first?.token), file: try audio(restored)))
        try await waitUntil(diagnostic: "states=\(restored.jobs.map { $0.state.rawValue }) errors=\(restored.jobs.compactMap(\.errorMessage))") { restored.jobs.first?.state == .ready }
        XCTAssertTrue(reopenedLibrary.hasAudio(try XCTUnwrap(reopenedLibrary.books.first)))
    }

    func testCrossOriginHTTPRestartRetainsSelectedRecordingAndAttachesToOriginalBook() async throws {
        let s = try setup(persistent: true); defer { s.cleanup() }
        s.book.sourceID = "audible"; s.book.sourceBookID = "owned-asin"; s.book.positionSeconds = 17
        try s.library.context.save()
        let selected = SourceBook(sourceID: "org.archive.librivox", bookID: "public-recording", title: s.book.title, author: s.book.author,
            summary: "Selected recording", coverURL: nil, series: nil, narrator: "Selected narrator", releaseDate: nil,
            durationSeconds: 20, sizeBytes: 0, price: nil, availability: nil, tags: [])
        let firstTransport = FakeDownloadTransport(), original = store(s, firstTransport)
        let id = try original.enqueue(bookID: s.book.id, title: s.book.title, files: [files()[0]],
            allowedHosts: ["audio.example.org"], acquisitionBook: selected)
        original.pause(id: id)
        let secondTransport = FakeDownloadTransport(), restored = store(s, secondTransport)
        let job = try XCTUnwrap(restored.jobs.first)
        XCTAssertEqual(job.bookID, s.book.id); XCTAssertEqual(job.sourceID, selected.sourceID)
        XCTAssertEqual(job.sourceBookID, selected.bookID); XCTAssertEqual(job.acquisitionBook, selected)
        restored.resolve = { request in
            XCTAssertEqual(request.sourceID, "org.archive.librivox", "Retry must not use the saved Audible origin")
            XCTAssertEqual(request.acquisitionBook?.narrator, "Selected narrator")
            return DownloadPlan(files: [self.files()[0]], allowedHosts: ["audio.example.org"])
        }
        await restored.retry(id: id)
        secondTransport.onEvent?(.finished(try XCTUnwrap(secondTransport.starts.first?.token), file: try audio(restored)))
        try await waitUntil { restored.jobs.first?.state == .ready }
        XCTAssertEqual(s.library.books.count, 1); XCTAssertTrue(s.library.hasAudio(s.book))
        XCTAssertEqual(s.book.sourceID, "audible"); XCTAssertEqual(s.book.sourceBookID, "owned-asin")
    }

    func testCancelAndRemovedRecreatedBookCannotAcceptStaleCompletion() async throws {
        let s = try setup(); defer { s.cleanup() }
        let transport = FakeDownloadTransport(), downloads = store(s, transport)
        _ = try downloads.enqueue(bookID: s.book.id, title: s.book.title, files: [files()[0]], allowedHosts: ["audio.example.org"])
        let token = try XCTUnwrap(transport.starts.first?.token), oldRecord = s.book.persistentModelID
        let publicID = s.book.id
        // Deliberately omit the UI cancellation hook: the persisted record identity must still protect the new book.
        try s.library.remove(s.book, deleteAudio: false)
        let context = ModelContext(s.database), replacement = LibraryBook(id: publicID, title: "New restored record")
        context.insert(replacement); try context.save(); try s.library.reload()
        XCTAssertNotEqual(replacement.persistentModelID, oldRecord)
        transport.onEvent?(.finished(token, file: try audio(downloads)))
        try await waitUntil { downloads.jobs.first?.state == .cancelled }
        await Task.yield()
        let book = try XCTUnwrap(s.library.books.first)
        XCTAssertEqual(book.title, "New restored record"); XCTAssertFalse(s.library.hasAudio(book))
    }

    func testCancelInvalidatesQueuedCompletionBeforeProbeAndAttachment() async throws {
        let s = try setup(); defer { s.cleanup() }
        let transport = FakeDownloadTransport(), downloads = store(s, transport)
        let id = try downloads.enqueue(bookID: s.book.id, title: s.book.title, files: [files()[0]], allowedHosts: ["audio.example.org"])
        let file = try audio(downloads)
        transport.onEvent?(.finished(try XCTUnwrap(transport.starts.first?.token), file: file))
        downloads.cancel(id: id)
        try await waitUntil { !FileManager.default.fileExists(atPath: file.path) }
        XCTAssertEqual(downloads.jobs.first?.state, .cancelled)
        XCTAssertFalse(s.library.hasAudio(s.book)); XCTAssertTrue(s.book.tracks.isEmpty)
    }

    func testThrowingAttachmentChecksGenerationAgainAfterAsynchronousAudioProbe() async throws {
        let s = try setup(); defer { s.cleanup() }
        let downloads = store(s, FakeDownloadTransport()), file = try audio(downloads)
        var checks = 0
        do {
            try await s.library.attachDownloadedAudio([DownloadedAudioFile(url: file, title: "Validated chapter", filename: "chapter.wav")], to: s.book.id) {
                checks += 1; return checks == 1
            }
            XCTFail("A stale post-probe generation must not attach audio")
        } catch {
            guard case LibraryError.staleAttachment = error else { return XCTFail("Unexpected attachment error: \(error)") }
        }
        XCTAssertEqual(checks, 2)
        XCTAssertTrue(s.book.tracks.isEmpty); XCTAssertFalse(s.library.hasAudio(s.book))
        XCTAssertTrue(FileManager.default.fileExists(atPath: file.path), "The input belongs to the caller")
    }

    func testFailedReplacementNeverReportsReadyFromPreexistingAudio() async throws {
        let s = try setup(); defer { s.cleanup() }
        let directory = s.library.audioRoot.appending(path: s.book.id)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let old = directory.appending(path: "old.wav"), originalBytes = Data("existing recording".utf8)
        try originalBytes.write(to: old)
        s.book.tracks = [AudioTrack(filename: "old.wav", title: "Old audio", duration: 100)]
        s.library.checkpoint(bookID: s.book.id, trackIndex: 0, position: 35)
        let transport = FakeDownloadTransport(), downloads = store(s, transport)
        _ = try downloads.enqueue(bookID: s.book.id, title: s.book.title, files: [files()[0]], allowedHosts: ["audio.example.org"])
        let invalid = downloads.inbox.appending(path: "invalid.part"); try Data("not decoded audio".utf8).write(to: invalid)
        transport.onEvent?(.finished(try XCTUnwrap(transport.starts.first?.token), file: invalid))
        try await waitUntil { downloads.jobs.first?.state == .failed }
        XCTAssertTrue(s.library.hasAudio(s.book)); XCTAssertEqual(s.book.positionSeconds, 35)
        XCTAssertEqual(try Data(contentsOf: old), originalBytes); XCTAssertNotEqual(downloads.jobs.first?.state, .ready)
    }

    func testChangedDescriptorsDiscardStagingAndDeclaredSizeMismatchCannotAttach() async throws {
        let s = try setup(); defer { s.cleanup() }
        let transport = FakeDownloadTransport(), downloads = store(s, transport)
        let id = try downloads.enqueue(bookID: s.book.id, title: s.book.title, files: files(), allowedHosts: ["audio.example.org"])
        transport.onEvent?(.finished(transport.starts[0].token, file: try audio(downloads)))
        try await waitUntil(diagnostic: "states=\(downloads.jobs.map { $0.state.rawValue }) errors=\(downloads.jobs.compactMap(\.errorMessage)) store=\(downloads.errorMessage ?? "nil")") { transport.starts.count == 2 }
        transport.onEvent?(.failed(transport.starts[1].token, cancelled: false, resumeData: nil))
        try await waitUntil { downloads.jobs.first?.state == .failed }
        downloads.resolve = { _ in DownloadPlan(files: [DownloadFile(url: URL(string: "https://audio.example.org/new.wav")!, filename: "replacement.wav", expectedBytes: 1)], allowedHosts: ["audio.example.org"]) }
        await downloads.retry(id: id)
        XCTAssertEqual(downloads.jobs.first?.completedFiles, 0); XCTAssertEqual(transport.starts.last?.token.fileIndex, 0)
        transport.onEvent?(.finished(try XCTUnwrap(transport.starts.last?.token), file: try audio(downloads)))
        try await waitUntil { downloads.jobs.first?.state == .failed }
        XCTAssertFalse(s.library.hasAudio(s.book))
    }

    func testUnsafeCompletionDoesNotDeleteExternalFileAndSuspensionPauses() async throws {
        let s = try setup(); defer { s.cleanup() }
        let transport = FakeDownloadTransport(), downloads = store(s, transport)
        let id = try downloads.enqueue(bookID: s.book.id, title: s.book.title, files: files(), allowedHosts: ["audio.example.org"])
        downloads.pauseForSuspension()
        XCTAssertEqual(downloads.jobs.first?.state, .paused); XCTAssertFalse(transport.cancelled.isEmpty)
        XCTAssertTrue(downloads.jobs.first?.errorMessage?.contains("background") == true)
        XCTAssertNoThrow(try downloads.delete(id: id)); XCTAssertTrue(downloads.jobs.isEmpty)
        _ = try downloads.enqueue(bookID: s.book.id, title: s.book.title, files: [files()[0]], allowedHosts: ["audio.example.org"])
        let external = s.root.appending(path: "external.wav"), bytes = Data("keep outside staging".utf8)
        try bytes.write(to: external)
        transport.onEvent?(.finished(try XCTUnwrap(transport.starts.last?.token), file: external))
        try await waitUntil { downloads.jobs.first?.state == .failed }
        XCTAssertEqual(try Data(contentsOf: external), bytes)
    }

    func testPublicRedirectPolicyRejectsUnsafeHopsAndStripsCredentials() throws {
        for raw in ["http://example.org/audio", "https://127.0.0.1/audio", "https://localhost/audio", "https://a.local/audio", "https://user:password@example.org/audio"] {
            XCTAssertThrowsError(try DownloadURLPolicy.publicHTTPS(URL(string: raw)!))
        }
        var request = URLRequest(url: URL(string: "https://cdn.example.net/audio")!)
        request.setValue("secret", forHTTPHeaderField: "Authorization"); request.setValue("cookie", forHTTPHeaderField: "Cookie")
        let redirected = try DownloadURLPolicy.redirected(request, count: 1)
        XCTAssertNil(redirected.value(forHTTPHeaderField: "Authorization")); XCTAssertNil(redirected.value(forHTTPHeaderField: "Cookie"))
        XCTAssertThrowsError(try DownloadURLPolicy.redirected(request, count: 9))
        XCTAssertThrowsError(try DownloadURLPolicy.initial(URL(string: "https://other.example.org/audio")!, allowedHosts: ["audio.example.org"]))
    }
    func testRestartChangedResolvedIdentityDiscardsFinishedChaptersAndResumeBytes() async throws {
        let s = try setup(persistent: true); defer { s.cleanup() }
        let transport = FakeDownloadTransport(), downloads = store(s, transport)
        let id = try downloads.enqueue(bookID: s.book.id, title: s.book.title, files: files(), allowedHosts: ["audio.example.org"])
        transport.onEvent?(.finished(try XCTUnwrap(transport.starts.first?.token), file: try audio(downloads)))
        try await waitUntil(diagnostic: "\(downloads.jobs.compactMap(\.errorMessage))") { transport.starts.count == 2 }
        downloads.pause(id: id)
        let restoredTransport = FakeDownloadTransport()
        let restored = store(s, restoredTransport)
        XCTAssertEqual(restored.jobs.first?.completedFiles, 1)
        restored.resolve = { _ in
            var refreshed = self.files()
            refreshed[0] = DownloadFile(url: URL(string: "https://audio.example.org/first.wav?token=new-signature")!, filename: refreshed[0].filename, title: refreshed[0].title)
            return DownloadPlan(files: refreshed, allowedHosts: ["audio.example.org"])
        }
        await restored.retry(id: id)
        XCTAssertEqual(restored.jobs.first?.completedFiles, 0)
        XCTAssertEqual(restoredTransport.starts.first?.token.fileIndex, 0)
        XCTAssertNil(restoredTransport.starts.first?.resumeData)
        restored.cancel(id: id)
    }

    func testRapidResumeWaitsForCheckpointAndKeepsExactPausedProviderPlan() async throws {
        let s = try setup(); defer { s.cleanup() }
        let transport = FakeDownloadTransport(), downloads = store(s, transport)
        transport.acknowledgesCancellation = false
        let id = try downloads.enqueue(bookID: s.book.id, title: s.book.title, files: [files()[0]], allowedHosts: ["audio.example.org"])
        let token = try XCTUnwrap(transport.starts.first?.token)
        transport.onEvent?(.progress(token, received: 42, expected: 100))
        try await Task.sleep(for: .milliseconds(10))
        downloads.pause(id: id)
        var resolved = false
        downloads.resolve = { _ in resolved = true; return DownloadPlan(files: [self.files()[0]], allowedHosts: ["audio.example.org"]) }
        let retry = Task { await downloads.retry(id: id) }
        await Task.yield()
        XCTAssertEqual(transport.starts.count, 1, "Resume must wait for cancel checkpoint acknowledgement")
        transport.onEvent?(.failed(token, cancelled: true, resumeData: Data("checkpoint".utf8)))
        await retry.value
        XCTAssertFalse(resolved, "An explicit pause retains the exact validated session plan")
        XCTAssertEqual(transport.starts.last?.resumeData, Data("checkpoint".utf8))
        XCTAssertEqual(downloads.jobs.first?.receivedBytes, 42)
        downloads.cancel(id: id)
    }

    func testCheckpointTimeoutKeepsPausedAndAcceptsLateCheckpoint() async throws {
        let s = try setup(); defer { s.cleanup() }
        let transport = FakeDownloadTransport(), downloads = store(s, transport)
        transport.acknowledgesCancellation = false
        let id = try downloads.enqueue(bookID: s.book.id, title: s.book.title, files: [files()[0]], allowedHosts: ["audio.example.org"])
        let token = try XCTUnwrap(transport.starts.first?.token)
        downloads.pause(id: id)
        await downloads.retry(id: id)
        XCTAssertEqual(downloads.jobs.first?.state, .paused)
        XCTAssertEqual(transport.starts.count, 1)
        XCTAssertTrue(downloads.jobs.first?.errorMessage?.contains("checkpoint") == true)
        transport.onEvent?(.failed(token, cancelled: true, resumeData: Data("late-checkpoint".utf8)))
        await downloads.retry(id: id)
        XCTAssertEqual(transport.starts.last?.resumeData, Data("late-checkpoint".utf8))
        downloads.cancel(id: id)
    }

    func testFailedResumedLocatorRefreshDiscardsOpaqueCheckpoint() async throws {
        let s = try setup(); defer { s.cleanup() }
        let transport = FakeDownloadTransport(), downloads = store(s, transport)
        transport.acknowledgesCancellation = false
        let id = try downloads.enqueue(bookID: s.book.id, title: s.book.title, files: [files()[0]], allowedHosts: ["audio.example.org"])
        let original = try XCTUnwrap(transport.starts.first?.token)
        downloads.pause(id: id)
        transport.onEvent?(.failed(original, cancelled: true, resumeData: Data("checkpoint".utf8)))
        await downloads.retry(id: id)
        let resumed = try XCTUnwrap(transport.starts.last?.token)
        transport.onEvent?(.failed(resumed, cancelled: false, resumeData: nil))
        try await waitUntil { downloads.jobs.first?.state == .failed }
        downloads.resolve = { _ in
            var fresh = self.files()[0]
            fresh = DownloadFile(url: URL(string: "https://audio.example.org/fresh.wav?token=new")!, filename: fresh.filename, title: fresh.title)
            return DownloadPlan(files: [fresh], allowedHosts: ["audio.example.org"])
        }
        await downloads.retry(id: id)
        XCTAssertEqual(transport.starts.last?.url.path, "/fresh.wav")
        XCTAssertNil(transport.starts.last?.resumeData)
        downloads.cancel(id: id)
    }

    func testValidatorDecodesCompleteWAVWithoutReadingPastEOF() async throws {
        let s = try setup(); defer { s.cleanup() }
        let downloads = store(s, FakeDownloadTransport())
        let fixture = try audio(downloads)
        let bytes = try Data(contentsOf: fixture).count
        do {
            let validated = try await DownloadAudioValidator.shared.validate(fixture, expectedBytes: Int64(bytes))
            XCTAssertEqual(validated, Int64(bytes))
        } catch {
            let probe = try AVAudioFile(forReading: fixture)
            XCTFail("Fixture frames=\(probe.length), sampleRate=\(probe.processingFormat.sampleRate); validator error=\(error)")
            throw error
        }
    }

    func testContinuationDenialKeepsForegroundTransferAndSuspensionPausesDurably() async throws {
        let s = try setup(); defer { s.cleanup() }
        let scheduler = FakeContinuedScheduler(); scheduler.denyAdmission = true
        var foreground = true
        let continuation = DownloadContinuation(scheduler: scheduler, isForeground: { foreground })
        let transport = FakeDownloadTransport()
        let downloads = DownloadStore(library: s.library, defaults: s.defaults, rootURL: s.root.appending(path: "Downloads"), transport: transport, observeSuspension: false, continuation: continuation)
        let id = try downloads.enqueue(bookID: s.book.id, title: s.book.title, files: files(), allowedHosts: ["audio.example.org"])
        XCTAssertEqual(downloads.continuationStatus(id: id), .foregroundOnly)
        XCTAssertEqual(downloads.jobs.first?.state, .downloading)
        foreground = false
        downloads.pauseForSuspension()
        try await waitUntil { downloads.jobs.first?.state == .paused }
        XCTAssertEqual(downloads.jobs.first?.state, .paused)
        XCTAssertEqual(transport.cancelled.count, 1)
        let restored = store(s, FakeDownloadTransport())
        XCTAssertEqual(restored.jobs.first?.state, .paused)
        XCTAssertNil(restored.continuationStatus(id: id), "Relaunch must require explicit Resume intent")
    }

    func testAdmittedContinuationReportsRealBytesAndExpirationInvalidatesBeforeAttachment() async throws {
        let s = try setup(); defer { s.cleanup() }
        let scheduler = FakeContinuedScheduler()
        let admitted = DownloadContinuation(scheduler: scheduler, isForeground: { true })
        let transport = FakeDownloadTransport()
        let downloads = DownloadStore(library: s.library, defaults: s.defaults, rootURL: s.root.appending(path: "Downloads"), transport: transport, observeSuspension: false, continuation: admitted)
        let id = try downloads.enqueue(bookID: s.book.id, title: s.book.title, files: files(), allowedHosts: ["audio.example.org"])
        let task = FakeContinuedTask()
        try XCTUnwrap(scheduler.requests.first).launched(task)
        XCTAssertEqual(downloads.continuationStatus(id: id), .admitted)
        let token = try XCTUnwrap(transport.starts.first?.token)
        transport.onEvent?(.progress(token, received: 128, expected: nil))
        try await waitUntil { downloads.jobs.first?.receivedBytes == 128 }
        // Progress persistence is throttled; explicit admission refresh exercises the same snapshot.
        admitted.update(try XCTUnwrap(downloads.jobs.first))
        XCTAssertEqual(task.progress.last?.0, 128); XCTAssertEqual(task.progress.last?.1, -1)
        downloads.pauseForSuspension()
        XCTAssertEqual(downloads.jobs.first?.state, .downloading)
        task.onExpiration?()
        XCTAssertEqual(downloads.jobs.first?.state, .paused)
        XCTAssertNotEqual(downloads.jobs.first?.generation, token.generation)
        XCTAssertEqual(task.completions, [false])
        transport.onEvent?(.finished(token, file: try audio(downloads)))
        try await Task.sleep(for: .milliseconds(30))
        XCTAssertFalse(s.library.hasAudio(s.book))
        XCTAssertEqual(task.completions, [false])
        let recoveryScheduler = FakeContinuedScheduler()
        let recoveryContinuation = DownloadContinuation(scheduler: recoveryScheduler, isForeground: { true })
        let recoveryTransport = FakeDownloadTransport()
        let restored = DownloadStore(library: s.library, defaults: s.defaults, rootURL: downloads.root,
            transport: recoveryTransport, observeSuspension: false, continuation: recoveryContinuation)
        XCTAssertEqual(restored.jobs.first?.state, .paused)
        XCTAssertTrue(recoveryScheduler.requests.isEmpty, "Relaunch cannot manufacture user intent")
        restored.resolve = { _ in DownloadPlan(files: self.files(), allowedHosts: ["audio.example.org"]) }
        await restored.retry(id: id)
        XCTAssertEqual(recoveryScheduler.requests.count, 1, "Explicit Resume requests a new admission")
        XCTAssertEqual(recoveryTransport.starts.count, 1)
        restored.cancel(id: id)
    }

    func testLateContinuationAdmissionAfterCancellationCannotReviveWork() throws {
        let scheduler = FakeContinuedScheduler()
        let continuation = DownloadContinuation(scheduler: scheduler, isForeground: { true })
        continuation.begin(id: "job", title: "Book")
        let request = try XCTUnwrap(scheduler.requests.first)
        continuation.finish(id: "job", success: false)
        let late = FakeContinuedTask(); request.launched(late)
        XCTAssertEqual(late.completions, [false]); XCTAssertFalse(continuation.isAdmitted(id: "job"))
        let background = DownloadContinuation(scheduler: scheduler, isForeground: { false })
        background.begin(id: "background", title: "Book")
        XCTAssertEqual(scheduler.requests.count, 1, "No automatic/background submission")
        XCTAssertEqual(background.statuses["background"], .foregroundOnly)
    }

    func testContinuationCompletesSuccessfullyOnlyAfterVerifiedLibraryAttachment() async throws {
        let s = try setup(); defer { s.cleanup() }
        let scheduler = FakeContinuedScheduler()
        let continuation = DownloadContinuation(scheduler: scheduler, isForeground: { true })
        let transport = FakeDownloadTransport()
        let downloads = DownloadStore(library: s.library, defaults: s.defaults, rootURL: s.root.appending(path: "Downloads"), transport: transport, observeSuspension: false, continuation: continuation)
        _ = try downloads.enqueue(bookID: s.book.id, title: s.book.title, files: [files()[0]], allowedHosts: ["audio.example.org"])
        let task = FakeContinuedTask(); try XCTUnwrap(scheduler.requests.first).launched(task)
        XCTAssertTrue(task.completions.isEmpty)
        transport.onEvent?(.finished(try XCTUnwrap(transport.starts.first?.token), file: try audio(downloads)))
        try await waitUntil(diagnostic: "\(downloads.jobs.compactMap(\.errorMessage))") { downloads.jobs.first?.state == .ready }
        XCTAssertTrue(s.library.hasAudio(s.book))
        XCTAssertEqual(task.completions, [true])
    }

    func testOversizedSavedByteCountsCannotOverflowOrOverwriteInvalidLedger() throws {
        let s = try setup(); defer { s.cleanup() }
        let downloads = store(s, FakeDownloadTransport())
        _ = try downloads.enqueue(bookID: s.book.id, title: s.book.title, files: files(), allowedHosts: ["audio.example.org"])
        downloads.pauseForSuspension()
        var malformed = try XCTUnwrap(downloads.jobs.first)
        malformed.descriptors = [DownloadDescriptor(filename: "a.wav", title: "A", expectedBytes: Int64.max, completedBytes: Int64.max),
                                 DownloadDescriptor(filename: "b.wav", title: "B", expectedBytes: Int64.max, completedBytes: Int64.max)]
        XCTAssertEqual(malformed.downloadedBytes, Int64.max)
        XCTAssertEqual(DownloadJob.safeByteTotal([Int64.max, Int64.max]), Int64.max)
        let bytes = try JSONEncoder().encode([malformed])
        let ledger = downloads.root.appending(path: "jobs.json")
        try bytes.write(to: ledger)
        let restored = store(s, FakeDownloadTransport())
        XCTAssertTrue(restored.jobs.isEmpty); XCTAssertNotNil(restored.errorMessage)
        XCTAssertEqual(try Data(contentsOf: ledger), bytes, "Invalid saved state must stay recoverable")
    }

}
