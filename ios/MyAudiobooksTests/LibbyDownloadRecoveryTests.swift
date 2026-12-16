import AVFoundation
import CryptoKit
import Foundation
import SwiftData
import XCTest
@testable import MyAudiobooks

private final class LibbyTransferSecrets: AccountSecretStore, @unchecked Sendable {
    private let lock = NSLock()
    private var saved: Data?
    init(_ device: LibbyDeviceIdentity) throws { saved = try JSONEncoder().encode(device) }
    func read(account: String) throws -> Data? { lock.withLock { saved } }
    func write(_ data: Data, account: String) throws { lock.withLock { saved = data } }
    func remove(account: String) throws { lock.withLock { saved = nil } }
}

private actor LibbyTransferFixtureAPI: LibbyTransport {
    private(set) var passportCalls = 0
    private(set) var syncCalls = 0
    func send(_ request: URLRequest, allowedHosts: Set<String>) async throws -> (Data, Int) {
        guard let url = request.url, url.host == "sentry.libbyapp.com" else { throw LibbyError.unsafeURL }
        let result: [String: Any]
        switch url.path {
        case "/chip/sync":
            syncCalls += 1
            result = ["cards": [["cardId": "card", "library": ["baseKey": "central", "websiteId": "42"]]],
                      "loans": [["id": "98765", "type": "audiobook", "cardId": "card", "title": "Original",
                                 "reserveId": "12345678-1234-4321-9876-987654321abc"]]]
        case "/open/audiobook/card/card/title/98765":
            passportCalls += 1
            result = ["urls": ["web": "https://123.listen.libbyapp.com/book/"], "message": "passport=fixture-only"]
        default: throw LibbyError.invalidResponse
        }
        return (try JSONSerialization.data(withJSONObject: result), 200)
    }
}

private actor LibbyFixtureMedia {
    private(set) var requests: [String: Int] = [:]
    private(set) var active = 0
    private(set) var peak = 0
    private(set) var finished: [String] = []
    let audio: [Data]
    let retry: Bool
    private let synchronizeRequests: Bool
    private var waiting: CheckedContinuation<Bool, Never>?

    init(_ audio: [Data], retry: Bool, synchronizeRequests: Bool) {
        self.audio = audio
        self.retry = retry
        self.synchronizeRequests = synchronizeRequests
    }

    /// Either index can arrive first. Hold it until its peer enters the transport.
    /// A serialized implementation fails the test instead of waiting forever.
    private func rendezvous() async throws {
        let timeout = Task { [weak self] in
            do { try await Task.sleep(for: .seconds(3)) } catch { return }
            await self?.stopWaiting()
        }
        defer { timeout.cancel() }
        let joined: Bool = await withTaskCancellationHandler {
            await withCheckedContinuation { continuation in
                if let first = waiting {
                    waiting = nil
                    first.resume(returning: true)
                    continuation.resume(returning: true)
                } else {
                    waiting = continuation
                }
            }
        } onCancel: {
            Task { await self.stopWaiting() }
        }
        try Task.checkCancellation()
        guard joined else { throw LibbyError.unavailable }
    }

    private func stopWaiting() {
        waiting?.resume(returning: false)
        waiting = nil
    }

    func send(_ part: LibbyAudioPart, to destination: URL, progress: @Sendable (Int64) -> Void) async throws {
        let name = part.url.lastPathComponent
        guard let index = Int(name), audio.indices.contains(index) else { throw LibbyError.invalidResponse }
        requests[name, default: 0] += 1
        active += 1
        defer { active -= 1 }
        peak = max(peak, active)
        if synchronizeRequests { try await rendezvous() }
        if index == 0 && retry && requests[name] == 1 {
            progress(10)
            throw URLError(.networkConnectionLost)
        }
        try Task.checkCancellation()
        try audio[index].write(to: destination)
        progress(Int64(audio[index].count))
        finished.append(name)
    }
}

@MainActor private final class LibbyTransferFixture {
    let root: URL
    let jobsRoot: URL
    let defaults: UserDefaults
    let suite: String
    let api: LibbyTransferFixtureAPI
    let client: LibbyClient
    let account: LibbyAccountService
    let library: LibraryStore
    let loan: LibbyLoan
    let book: LibraryBook
    let audio: [Data]
    let player: LibbyResolvedPlayer
    let media: LibbyFixtureMedia
    var browserCalls = 0
    var resolverCalls = 0

    init(retry: Bool = false, duplicate: Bool = false, synchronizeRequests: Bool = false) async throws {
        let root = URL.temporaryDirectory.resolvingSymlinksInPath().appending(path: UUID().uuidString, directoryHint: .isDirectory)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        self.root = root
        jobsRoot = root.appending(path: "Jobs", directoryHint: .isDirectory)
        let suite = "tests.libby.offline." + UUID().uuidString
        self.suite = suite
        defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        let api = LibbyTransferFixtureAPI()
        self.api = api
        let client = LibbyClient(transport: api)
        self.client = client
        let device = LibbyDeviceIdentity(identity: "fixture-account", chip: "fixture-chip")
        let account = LibbyAccountService(client: client, secrets: try LibbyTransferSecrets(device))
        self.account = account
        await account.refresh()
        loan = try XCTUnwrap(account.loans.first)
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let container = try ModelContainer(for: schema, configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        let library = try LibraryStore(container: container, audioRoot: root.appending(path: "Audio"))
        self.library = library
        book = try library.createLocalBook(title: "Original")
        let first = try Self.tone(440, url: root.appending(path: "first.m4a"))
        let second = try Self.tone(880, url: root.appending(path: "second.m4a"))
        let data = [first, duplicate ? first : second]
        audio = data
        media = LibbyFixtureMedia(data, retry: retry, synchronizeRequests: synchronizeRequests)
        let web = try XCTUnwrap(URL(string: "https://123.listen.libbyapp.com/book/"))
        let parts = data.enumerated().map { index, bytes in
            LibbyAudioPart(url: web.appending(path: String(index)).appending(queryItems: [URLQueryItem(name: "signed", value: "fixture-only")]),
                           expectedBytes: Int64(bytes.count), durationSeconds: 1)
        }
        player = LibbyResolvedPlayer(plan: LibbyAudioPlan(parts: parts, chapters: [
            ProtectedAudioChapter(title: "One & Two", startSeconds: 0, durationSeconds: 1),
            ProtectedAudioChapter(title: "Last", startSeconds: 1, durationSeconds: 1)
        ]), cookies: [], web: web)
    }

    func clean() {
        defaults.removePersistentDomain(forName: suite)
        try? FileManager.default.removeItem(at: root)
    }

    func make(web: LibbyDownloadCoordinator.WebResolver? = nil, fetch: LibbyPartFetch? = nil) -> LibbyDownloadCoordinator {
        let media = media
        return LibbyDownloadCoordinator(account: account, library: library, root: jobsRoot,
            client: client, continuation: DownloadContinuation(isForeground: { false }),
            resolvePlayer: { [self] _ in resolverCalls += 1; return player },
            defaults: defaults, resolveWeb: web ?? { [self] loan, identity in
                browserCalls += 1
                guard loan == self.loan, identity.fingerprint == loan.accountID else { throw LibbyError.staleOperation }
                return player
            }, fetch: fetch ?? { part, _, url, _, progress in
                try await media.send(part, to: url, progress: progress)
            })
    }

    func choose(_ method: LibbyDownloadMethod, single: Bool) {
        defaults.set(method.rawValue, forKey: LibbyDownloadPreferences.methodKey)
        defaults.set(single, forKey: LibbyDownloadPreferences.singleFileKey)
    }

    func savedJobs() throws -> [LibbyDownloadJob] {
        try JSONDecoder().decode([LibbyDownloadJob].self, from: Data(contentsOf: jobsRoot.appending(path: "jobs.json")))
    }

    func write(_ job: LibbyDownloadJob) throws {
        try FileManager.default.createDirectory(at: jobsRoot, withIntermediateDirectories: true)
        try JSONEncoder().encode([job]).write(to: jobsRoot.appending(path: "jobs.json"))
    }

    func stage(output: LibbyDownloadOutput = .originalParts) async throws -> (LibbyDownloadJob, LibbyDownloadStaging) {
        var job = LibbyDownloadJob(id: UUID(), loanID: loan.id, bookID: book.id, title: loan.title, generation: UUID(),
            state: output == .originalParts ? .saving : .preparing, receivedBytes: Int64(audio[0].count + audio[1].count),
            completedParts: 2, totalParts: 2, accountFingerprint: account.accountFingerprint(for: loan),
            planRevision: player.plan.revision, preferences: .init(method: .web, output: output), confirmedLoan: .init(loan))
        job.targetIdentifier = book.persistentModelID
        job.phase = output == .originalParts ? .publish : .convert
        let stage = try LibbyDownloadStaging(root: jobsRoot, jobID: job.id, revision: player.plan.revision)
        var receipts: [LibbyAudioReceipt] = []
        for (index, bytes) in audio.enumerated() {
            let file = stage.part(index, kind: .m4a)
            try bytes.write(to: file)
            receipts.append(try await LibbyAudioReceipt.inspect(file, kind: .m4a, expectedBytes: Int64(bytes.count), duration: 1))
        }
        try stage.store(LibbyPublication(stage: stage, parts: receipts, chapters: player.plan.chapters))
        try write(job)
        return (job, stage)
    }

    private static func tone(_ frequency: Double, url: URL) throws -> Data {
        let format = try XCTUnwrap(AVAudioFormat(standardFormatWithSampleRate: 48_000, channels: 1))
        let buffer = try XCTUnwrap(AVAudioPCMBuffer(pcmFormat: format, frameCapacity: 48_000))
        buffer.frameLength = 48_000
        let samples = try XCTUnwrap(buffer.floatChannelData)[0]
        for i in 0..<48_000 { samples[i] = Float(sin(Double(i) * frequency * 2 * .pi / 48_000) * 0.2) }
        do {
            let file = try AVAudioFile(forWriting: url, settings: [
                AVFormatIDKey: kAudioFormatMPEG4AAC, AVSampleRateKey: 48_000,
                AVNumberOfChannelsKey: 1, AVEncoderBitRateKey: 128_000
            ], commonFormat: .pcmFormatFloat32, interleaved: false)
            try file.write(from: buffer)
        }
        return try Data(contentsOf: url)
    }
}

@MainActor final class LibbyDownloadRecoveryTests: XCTestCase {
    private func wait(until condition: @MainActor () -> Bool) async throws {
        let deadline = ContinuousClock.now.advanced(by: .seconds(20))
        while !condition() {
            guard ContinuousClock.now < deadline else { XCTFail("Timed out waiting for the Libby fixture"); throw LibbyError.unavailable }
            try await Task.sleep(for: .milliseconds(20))
        }
    }

    func testNativeDefaultsRetryWithoutWebAndPublishOriginalFilesInSpineOrder() async throws {
        let fixture = try await LibbyTransferFixture(retry: true)
        defer { fixture.clean() }
        let jobs = fixture.make()
        let id = try jobs.start(loan: fixture.loan, bookID: fixture.book.id)
        fixture.choose(.web, single: true)
        XCTAssertEqual(try jobs.start(loan: fixture.loan, bookID: fixture.book.id), id)
        try await wait { jobs.jobs.first?.state.isActive == false }
        let job = try XCTUnwrap(jobs.jobs.first)
        XCTAssertEqual(job.state, .ready, job.error ?? "")
        XCTAssertEqual(job.method, .native)
        XCTAssertEqual(job.output, .originalParts)
        XCTAssertEqual(job.savedFileCount, 2)
        XCTAssertEqual(job.receivedBytes, Int64(fixture.audio[0].count + fixture.audio[1].count))
        let urls = fixture.library.urls(for: fixture.book)
        XCTAssertEqual(try urls.map { try Data(contentsOf: $0) }, fixture.audio)
        let requests = await fixture.media.requests
        let order = await fixture.media.finished
        let calls = await fixture.api.passportCalls
        XCTAssertEqual(requests, ["0": 2, "1": 1])
        XCTAssertEqual(order, ["1", "0"])
        XCTAssertEqual(calls, 1)
        XCTAssertEqual(fixture.browserCalls, 0)
        XCTAssertEqual(fixture.resolverCalls, 1)
        XCTAssertEqual(LibbyLoanAcquisition.offlineBook(for: fixture.loan, in: fixture.library)?.id, fixture.book.id)
        jobs.removeFinished(id: id)
        XCTAssertTrue(jobs.jobs.isEmpty)
        XCTAssertTrue(fixture.library.hasAudio(fixture.book))
        XCTAssertThrowsError(try jobs.start(loan: fixture.loan, bookID: fixture.book.id))
    }

    func testExpiredWebPreparationSurvivesRestartAndNeverFallsBackToNative() async throws {
        let fixture = try await LibbyTransferFixture()
        defer { fixture.clean() }
        fixture.choose(.web, single: false)
        var webCalls = 0
        let first = fixture.make(web: { _, _ in webCalls += 1; throw LibbyTransferError.browserExpired })
        let id = try first.start(loan: fixture.loan, bookID: fixture.book.id)
        try await wait { first.jobs.first?.state == .waitingForWeb }
        XCTAssertEqual(webCalls, 1)
        fixture.choose(.native, single: true)
        let restored = fixture.make()
        XCTAssertEqual(restored.jobs.first?.state, .waitingForWeb)
        XCTAssertEqual(restored.jobs.first?.output, .originalParts)
        restored.resume(id: id, loan: fixture.loan)
        try await wait { restored.jobs.first?.state.isActive == false }
        XCTAssertEqual(restored.jobs.first?.state, .ready, restored.jobs.first?.error ?? "")
        XCTAssertEqual(fixture.browserCalls, 1)
        let calls = await fixture.api.passportCalls
        XCTAssertEqual(calls, 0)
        let contents = try String(contentsOf: fixture.jobsRoot.appending(path: "jobs.json"), encoding: .utf8)
        for forbidden in ["fixture-only", "fixture-account", "fixture-chip", "https://", "passport="] {
            XCTAssertFalse(contents.contains(forbidden))
        }
    }

    func testRestoredConversionAndPublicationDoNotReopenTheBrowser() async throws {
        for output in [LibbyDownloadOutput.singleM4B, .originalParts] {
            let fixture = try await LibbyTransferFixture()
            defer { fixture.clean() }
            let (saved, _) = try await fixture.stage(output: output)
            let restored = fixture.make()
            XCTAssertEqual(restored.jobs.first?.state, .paused)
            restored.resume(id: saved.id, loan: fixture.loan)
            try await wait { restored.jobs.first?.state.isActive == false }
            XCTAssertEqual(restored.jobs.first?.state, .ready, restored.jobs.first?.error ?? "")
            XCTAssertEqual(fixture.browserCalls, 0)
            XCTAssertEqual(fixture.resolverCalls, 0)
            let requests = await fixture.media.requests
            XCTAssertTrue(requests.isEmpty)
            let files = fixture.library.urls(for: fixture.book)
            if output == .singleM4B {
                XCTAssertEqual(files.map(\.pathExtension), ["m4b"])
                let file = try XCTUnwrap(files.first)
                let chapters = await ChapterLoader.load(url: file, track: 0, duration: 2, preferredLanguages: ["zz-ZZ"])
                XCTAssertEqual(chapters.map(\.title), ["One & Two", "Last"])
                XCTAssertEqual(chapters.map(\.startSeconds), [0, 1])
                let audio = try AVAudioFile(forReading: file)
                XCTAssertEqual(Double(audio.length) / audio.processingFormat.sampleRate, 2, accuracy: 0.1)
            } else {
                XCTAssertEqual(try files.map { try Data(contentsOf: $0) }, fixture.audio)
            }
        }
    }

    func testRepeatedAudioRejectedButTwoDifferentEqualDurationPartsCanTransferTogether() async throws {
        for duplicate in [false, true] {
            let fixture = try await LibbyTransferFixture(duplicate: duplicate, synchronizeRequests: true)
            defer { fixture.clean() }
            let jobs = fixture.make()
            try jobs.start(loan: fixture.loan, bookID: fixture.book.id)
            try await wait { jobs.jobs.first?.state.isActive == false }
            let peak = await fixture.media.peak
            XCTAssertEqual(peak, 2)
            XCTAssertEqual(jobs.jobs.first?.state, duplicate ? .failed : .ready)
            XCTAssertEqual(fixture.library.hasAudio(fixture.book), !duplicate)
            if duplicate { XCTAssertEqual(jobs.jobs.first?.error, LibbyTransferError.duplicate.localizedDescription) }
        }
    }

    func testLateBrowserAnswerCannotResumeAfterCancelRemovalOrAccountChange() async throws {
        enum Stop { case pause, cancel, remove, disconnect }
        for stop in [Stop.pause, .cancel, .remove, .disconnect] {
            let fixture = try await LibbyTransferFixture()
            defer { fixture.clean() }
            fixture.choose(.web, single: false)
            var response: CheckedContinuation<LibbyResolvedPlayer, Never>?
            var returned = false
            let jobs = fixture.make(web: { _, _ in
                defer { returned = true }
                return await withCheckedContinuation { response = $0 }
            })
            let id = try jobs.start(loan: fixture.loan, bookID: fixture.book.id)
            try await wait { response != nil }
            switch stop {
            case .pause: jobs.pause(id: id)
            case .cancel: jobs.pause(id: id, cancel: true)
            case .remove: fixture.library.didRemoveLibraryData()
            case .disconnect: try fixture.account.disconnect(); jobs.accountChanged()
            }
            response?.resume(returning: fixture.player)
            try await wait { returned && jobs.jobs.first?.state.isActive == false }
            let state = try XCTUnwrap(fixture.savedJobs().first?.state)
            switch stop {
            case .pause, .disconnect: XCTAssertEqual(state, .waitingForWeb)
            case .cancel:
                XCTAssertEqual(state, .cancelled)
                jobs.resume(id: id, loan: fixture.loan)
                XCTAssertEqual(jobs.jobs.first?.state, .cancelled)
            case .remove: XCTAssertEqual(state, .failed)
            }
            let requests = await fixture.media.requests
            XCTAssertTrue(requests.isEmpty)
            XCTAssertTrue(fixture.book.tracks.isEmpty)
        }
    }

    func testPartialFilesAndInvalidTrackDataAreProtectedButDeletedPlaceholdersAcceptAudioAndKeepPosition() async throws {
        let fixture = try await LibbyTransferFixture()
        defer { fixture.clean() }
        let jobs = fixture.make()
        let book = fixture.book
        book.tracks = [AudioTrack(filename: "missing.mp3", title: "One", duration: 1),
                       AudioTrack(filename: "", title: "Two", duration: 1)]
        let before = book.tracksData
        XCTAssertFalse(fixture.library.hasAudio(book))
        XCTAssertThrowsError(try jobs.start(loan: fixture.loan, bookID: book.id))
        XCTAssertEqual(book.tracksData, before)
        book.tracksData = Data("not a track list".utf8)
        XCTAssertThrowsError(try jobs.start(loan: fixture.loan, bookID: book.id))
        XCTAssertTrue(jobs.jobs.isEmpty)
        book.tracks = [AudioTrack(filename: "", title: "One", duration: 1),
                       AudioTrack(filename: "", title: "Two", duration: 1)]
        book.trackIndex = 1
        book.positionSeconds = 0.65
        try fixture.library.context.save()
        XCTAssertTrue(book.canReceiveNewAudio)
        try jobs.start(loan: fixture.loan, bookID: book.id)
        try await wait { jobs.jobs.first?.state.isActive == false }
        XCTAssertEqual(jobs.jobs.first?.state, .ready, jobs.jobs.first?.error ?? "")
        XCTAssertEqual(book.trackIndex, 1)
        XCTAssertEqual(book.positionSeconds, 0.65, accuracy: 0.01)
    }

    func testInterruptedLibraryCommitIsRecognizedByBytesAndNeverReplacesOtherAudio() async throws {
        for same in [true, false] {
            let fixture = try await LibbyTransferFixture()
            defer { fixture.clean() }
            let (job, stage) = try await fixture.stage()
            let files = try stage.load().files(stage: stage, output: .originalParts, title: job.title)
            try await fixture.library.attachDownloadedAudio(same ? files : Array(files.reversed()), to: fixture.book.id) { true }
            let oldDirectory = fixture.book.audioDirectory
            fixture.book.positionSeconds = 0.5
            try fixture.library.context.save()
            let jobs = fixture.make()
            jobs.resume(id: job.id, loan: fixture.loan)
            try await wait { jobs.jobs.first?.state.isActive == false }
            XCTAssertEqual(jobs.jobs.first?.state, same ? .ready : .failed)
            XCTAssertEqual(fixture.book.audioDirectory, oldDirectory)
            XCTAssertEqual(fixture.book.positionSeconds, 0.5)
            XCTAssertEqual(fixture.browserCalls, 0)
            XCTAssertTrue(fixture.library.hasAudio(fixture.book))
            if !same { XCTAssertEqual(jobs.jobs.first?.error, LibbyTransferError.changedAudio.localizedDescription) }
        }
    }

    func testTamperedPublicationFailsClosedAndRequiresNewWebPreparation() async throws {
        let fixture = try await LibbyTransferFixture()
        defer { fixture.clean() }
        let (job, stage) = try await fixture.stage()
        try FileManager.default.removeItem(at: stage.part(0, kind: .m4a))
        let jobs = fixture.make()
        jobs.resume(id: job.id, loan: fixture.loan)
        try await wait { jobs.jobs.first?.state.isActive == false }
        XCTAssertEqual(jobs.jobs.first?.state, .failed)
        XCTAssertEqual(jobs.jobs.first?.phase, .transfer)
        XCTAssertEqual(fixture.browserCalls, 0)
        XCTAssertFalse(fixture.library.hasAudio(fixture.book))
        jobs.resume(id: job.id, loan: fixture.loan)
        try await wait { jobs.jobs.first?.state.isActive == false }
        XCTAssertEqual(jobs.jobs.first?.state, .ready, jobs.jobs.first?.error ?? "")
        XCTAssertEqual(fixture.browserCalls, 1)
        let requests = await fixture.media.requests
        XCTAssertEqual(requests, ["0": 1])
        XCTAssertEqual(try fixture.library.urls(for: fixture.book).map { try Data(contentsOf: $0) }, fixture.audio)
    }

    func testLocalReceiptWrittenBeforeItsPhaseCheckpointSkipsWebAndStillVerifiesConversion() async throws {
        for output in [LibbyDownloadOutput.originalParts, .singleM4B] {
            let fixture = try await LibbyTransferFixture()
            defer { fixture.clean() }
            let (staged, stage) = try await fixture.stage(output: output)
            var job = staged
            if output == .originalParts {
                job.phase = .transfer
                job.state = .downloading
            } else {
                var publication = try stage.load()
                try fixture.audio[0].write(to: stage.book)
                publication.converted = try await LibbyAudioReceipt.inspect(stage.book, kind: .m4b, expectedBytes: nil, duration: 1)
                try stage.store(publication)
                try Data("altered output".utf8).write(to: stage.book)
            }
            try fixture.write(job)
            let jobs = fixture.make()
            XCTAssertEqual(jobs.jobs.first?.state, .paused)
            jobs.resume(id: job.id, loan: fixture.loan)
            try await wait { jobs.jobs.first?.state.isActive == false }
            XCTAssertEqual(jobs.jobs.first?.state, .ready, jobs.jobs.first?.error ?? "")
            XCTAssertEqual(fixture.browserCalls, 0)
            XCTAssertEqual(fixture.book.tracks.count, output == .originalParts ? 2 : 1)
            XCTAssertEqual(fixture.book.durationSeconds, 2, accuracy: 0.1)
        }
    }

    func testLegacySavingJobKeepsItsSingleFileAndMigratesItsAccountBinding() async throws {
        let fixture = try await LibbyTransferFixture()
        defer { fixture.clean() }
        fixture.choose(.web, single: false)
        let bytes = Data("fixture-account\u{0}fixture-chip".utf8)
        let previous = SHA256.hash(data: bytes).map { String(format: "%02x", $0) }.joined()
        let job = LibbyDownloadJob(id: UUID(), loanID: fixture.loan.id, bookID: fixture.book.id, title: "Original",
            generation: UUID(), state: .saving, receivedBytes: Int64(fixture.audio[0].count), completedParts: 1,
            totalParts: 1, accountFingerprint: previous, planRevision: fixture.player.plan.revision)
        let stage = try LibbyDownloadStaging(root: fixture.jobsRoot, jobID: job.id, revision: fixture.player.plan.revision)
        try fixture.audio[0].write(to: stage.book)
        try fixture.write(job)
        let restored = fixture.make()
        XCTAssertEqual(restored.jobs.first?.output, .singleM4B)
        XCTAssertEqual(restored.jobs.first?.phase, .publish)
        restored.resume(id: job.id, loan: fixture.loan)
        try await wait { restored.jobs.first?.state.isActive == false }
        XCTAssertEqual(restored.jobs.first?.state, .ready, restored.jobs.first?.error ?? "")
        XCTAssertEqual(restored.jobs.first?.accountFingerprint, fixture.loan.accountID)
        XCTAssertEqual(fixture.browserCalls, 0)
        XCTAssertEqual(fixture.resolverCalls, 0)
        let files = fixture.library.urls(for: fixture.book)
        XCTAssertEqual(files.map(\.pathExtension), ["m4b"])
        XCTAssertEqual(try Data(contentsOf: XCTUnwrap(files.first)), fixture.audio[0])
        let reopened = fixture.make()
        XCTAssertTrue(reopened.isPlayable(try XCTUnwrap(reopened.jobs.first)))
    }

    func testChangedAccountCannotConsumeSavedPublicationAndStagingRefusesSymlinks() async throws {
        let fixture = try await LibbyTransferFixture()
        defer { fixture.clean() }
        var (job, stage) = try await fixture.stage()
        job.accountFingerprint = String(repeating: "a", count: 64)
        try fixture.write(job)
        let jobs = fixture.make()
        jobs.resume(id: job.id, loan: fixture.loan)
        XCTAssertEqual(jobs.jobs.first?.state, .failed)
        XCTAssertFalse(fixture.library.hasAudio(fixture.book))
        XCTAssertEqual(fixture.browserCalls, 0)
        let outside = fixture.root.appending(path: "outside.m4a")
        try fixture.audio[0].write(to: outside)
        let first = stage.part(0, kind: .m4a)
        try FileManager.default.removeItem(at: first)
        try FileManager.default.createSymbolicLink(at: first, withDestinationURL: outside)
        XCTAssertThrowsError(try stage.removeOwned(first))
        XCTAssertThrowsError(try LibbyDownloadStaging(root: fixture.jobsRoot, jobID: job.id, revision: "../outside"))
        XCTAssertEqual(try Data(contentsOf: outside), fixture.audio[0])
    }

    func testCancellingConversionBeforeEntryCannotLeaveAPublishedFile() async throws {
        let fixture = try await LibbyTransferFixture()
        defer { fixture.clean() }
        let (_, stage) = try await fixture.stage(output: .singleM4B)
        let record = try stage.load()
        let task = Task { @MainActor in
            try await LibbyDownloadConversion.convert(record, stage: stage, checking: {})
        }
        task.cancel()
        do { _ = try await task.value; XCTFail("Cancelled conversion succeeded") }
        catch is CancellationError {}
        XCTAssertFalse(FileManager.default.fileExists(atPath: stage.book.path))
        XCTAssertTrue(FileManager.default.fileExists(atPath: stage.part(0, kind: .m4a).path))
        XCTAssertTrue(FileManager.default.fileExists(atPath: stage.part(1, kind: .m4a).path))
    }

    func testCompatibleMP3PacketCopyAndNativeChapteredPlaybackWithAACRecovery() async throws {
        let fixture = try await LibbyTransferFixture()
        defer { fixture.clean() }
        let bundle = Bundle(for: Self.self)
        let source = try XCTUnwrap(bundle.url(forResource: "tone", withExtension: "mp3", subdirectory: "Playback")
                                  ?? bundle.url(forResource: "tone", withExtension: "mp3"))
        let stage = try LibbyDownloadStaging(root: fixture.jobsRoot, jobID: UUID(), revision: fixture.player.plan.revision)
        let input = stage.part(0, kind: .mp3)
        try FileManager.default.copyItem(at: source, to: input)
        let original = try Data(contentsOf: input)
        let receipt = try await LibbyAudioReceipt.inspect(input, kind: .mp3, expectedBytes: nil, duration: 3)
        let chapters = [ProtectedAudioChapter(title: "Opening", startSeconds: 0, durationSeconds: 1.5),
                        ProtectedAudioChapter(title: "Finale", startSeconds: 1.5, durationSeconds: 1.5)]
        let candidate = stage.directory.appending(path: "packet-copy.m4b")
        _ = try await OfflineAudioPreparer.prepareParts(inputs: [input], output: candidate, maximumBytes: 64 * 1_024 * 1_024,
                                                       chapters: chapters, mode: .libbyMP3Copy)
        let muxed = try Data(contentsOf: candidate)
        XCTAssertNotNil(muxed.range(of: original.subdata(in: 4_096..<5_120)), "Compressed MP3 packets must survive the copy pass")

        let publication = LibbyPublication(stage: stage, parts: [receipt], chapters: chapters)
        _ = try await LibbyDownloadConversion.convert(publication, stage: stage, checking: {})
        let file = try AVAudioFile(forReading: stage.book)
        let codec = file.fileFormat.streamDescription.pointee.mFormatID
        XCTAssertTrue([kAudioFormatMPEGLayer3, kAudioFormatMPEG4AAC].contains(codec))
        XCTAssertEqual(try Data(contentsOf: input), original)
        let loaded = await ChapterLoader.load(url: stage.book, track: 0, duration: 3, preferredLanguages: ["zz-ZZ"])
        XCTAssertEqual(loaded.map(\.title), ["Opening", "Finale"])
        try await assertNativePlayback(stage.book, defaults: fixture.defaults)
    }

    func testIncompatibleMP3ProfilesFallBackToFullyDecodableAAC() async throws {
        let fixture = try await LibbyTransferFixture()
        defer { fixture.clean() }
        let bundle = Bundle(for: Self.self)
        let first = try XCTUnwrap(bundle.url(forResource: "tone", withExtension: "mp3", subdirectory: "Playback")
                                 ?? bundle.url(forResource: "tone", withExtension: "mp3"))
        let second = try XCTUnwrap(bundle.url(forResource: "stream", withExtension: "mp3"))
        let stage = try LibbyDownloadStaging(root: fixture.jobsRoot, jobID: UUID(), revision: fixture.player.plan.revision)
        var parts: [LibbyAudioReceipt] = []
        for (index, file) in [first, second].enumerated() {
            let local = stage.part(index, kind: .mp3)
            try FileManager.default.copyItem(at: file, to: local)
            parts.append(try await LibbyAudioReceipt.inspect(local, kind: .mp3, expectedBytes: nil, duration: nil))
        }
        let publication = LibbyPublication(stage: stage, parts: parts, chapters: [])
        let output = try await LibbyDownloadConversion.convert(publication, stage: stage, checking: {})
        let file = try AVAudioFile(forReading: stage.book)
        XCTAssertEqual(file.fileFormat.streamDescription.pointee.mFormatID, kAudioFormatMPEG4AAC)
        XCTAssertEqual(output.duration, parts.reduce(0) { $0 + $1.duration }, accuracy: 0.25)
        let loaded = await ChapterLoader.load(url: stage.book, track: 0, duration: output.duration, preferredLanguages: ["zz-ZZ"])
        XCTAssertEqual(loaded.map(\.title), ["Part 1", "Part 2"])
        try await assertNativePlayback(stage.book, defaults: fixture.defaults)
    }

    private func assertNativePlayback(_ url: URL, defaults: UserDefaults) async throws {
        let audio = try AVAudioFile(forReading: url)
        let buffer = try XCTUnwrap(AVAudioPCMBuffer(pcmFormat: audio.processingFormat, frameCapacity: 4_096))
        try audio.read(into: buffer)
        let samples = try XCTUnwrap(buffer.floatChannelData)[0]
        XCTAssertTrue((0..<Int(buffer.frameLength)).contains { abs(samples[$0]) > 0.001 })
        let player = PlaybackService(defaults: defaults)
        defer { player.stop() }
        player.setSceneActive(true)
        try player.load(bookID: UUID().uuidString, title: "Libby local audio", urls: [url])
        player.play()
        try await wait { player.errorMessage != nil || player.positionSeconds > 0.10 }
        XCTAssertNil(player.errorMessage)
        XCTAssertTrue(player.isPlaying)
        let middle = player.durationSeconds / 2
        player.seek(to: middle)
        try await wait { player.errorMessage != nil || player.positionSeconds > middle + 0.10 }
        XCTAssertNil(player.errorMessage)
        XCTAssertGreaterThan(player.positionSeconds, middle)
    }
}
