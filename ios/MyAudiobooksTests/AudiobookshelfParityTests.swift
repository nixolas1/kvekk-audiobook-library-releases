import Foundation
import SwiftData
import XCTest
@testable import MyAudiobooks

/// No URLSession or Keychain. The only audio is synthetic data under the test's own temporary directory.
private actor ParityShelf: AudiobookshelfTransport {
    enum Scenario: Equatable, Sendable {
        case complete, partial, sameSizeWrongBytes, wrongFolder, ambiguous, notIndexed, changedRevision
        case duplicate, lostUploadReply, transientFailure, lostProgressReply, malformedSearch, repeatedPage
    }

    static let files = [Data([0, 1, 2, 3]), Data([4, 5, 6, 7])]
    private var scenario: Scenario = .complete
    private var remote: [String: Any]?
    private var heldPath: String?
    private var hold: CheckedContinuation<Void, Never>?
    private(set) var uploads = 0
    private(set) var patches = 0
    private(set) var itemReads = 0
    private(set) var sessions: [Data] = []
    private(set) var paths: [String] = []
    private(set) var receivedBody = Data()
    var waiting: Bool { hold != nil }

    func set(_ value: Scenario) { scenario = value }
    func pause(_ path: String) { heldPath = path }
    func release() { hold?.resume(); hold = nil }
    func setRemote(_ seconds: Double) { remote = ["currentTime": seconds, "duration": 120, "isFinished": false] }

    static func item(id: String = "recording", changed: Bool = false, folder: String = "folder") -> [String: Any] {
        let tracks: [[String: Any]] = (0..<2).map { index in
            ["index": index + 1, "startOffset": Double(index * 60), "duration": 60.0,
             "title": "000\(index).mp3", "contentUrl": "/abs/audio/\(index)", "ino": changed ? "changed" : String(index)]
        }
        return ["id": id, "libraryId": "lib", "folderId": folder,
                "media": ["metadata": ["title": "A Library Book", "authorName": "A Writer"],
                          "duration": 120.0, "tracks": tracks]]
    }

    func upload(_ request: URLRequest, payload: URL) throws -> Int {
        guard request.url?.path == "/abs/api/upload", request.value(forHTTPHeaderField: "Authorization") == "Bearer fixture-alice" else {
            throw AudiobookshelfError.unsafeURL
        }
        uploads += 1
        receivedBody = try Data(contentsOf: payload)
        if scenario == .lostUploadReply { throw URLError(.networkConnectionLost) }
        return 200
    }

    func send(_ request: URLRequest, policy: AudiobookshelfURLPolicy, maximumBytes: Int) async throws -> (Data, Int) {
        guard let url = request.url else { throw AudiobookshelfError.unsafeURL }
        _ = try policy.check(url)
        let path = url.path
        paths.append(path)
        if path == heldPath {
            heldPath = nil
            await withCheckedContinuation { hold = $0 }
        }
        let json: [String: Any]
        switch path {
        case "/abs/api/me":
            let user = request.value(forHTTPHeaderField: "Authorization") == "Bearer fixture-alice" ? "alice" : "bob"
            json = ["id": user, "username": user, "permissions": ["download": true, "upload": true]]
        case "/abs/api/libraries":
            json = ["libraries": ["lib", "other"].map { id in
                ["id": id, "mediaType": "book", "name": id, "folders": [["id": "folder", "path": "/books"]]]
            }]
        case "/abs/api/libraries/lib/items":
            json = ["total": scenario == .repeatedPage ? 2 : 1, "results": [Self.item()]]
        case "/abs/api/libraries/lib/search":
            if scenario == .malformedSearch { json = ["message": "bad search"] }
            else if (uploads == 0 && scenario != .duplicate) || scenario == .notIndexed { json = ["book": []] }
            else if scenario == .ambiguous { json = ["book": [["libraryItem": Self.item()], ["libraryItem": Self.item(id: "copy")]]] }
            else { json = ["book": [["libraryItem": Self.item()]]] }
        case "/abs/api/items/recording":
            itemReads += 1
            if scenario == .transientFailure { return (Data(), 503) }
            json = Self.item(changed: scenario == .changedRevision && itemReads > 1,
                             folder: scenario == .wrongFolder ? "other-folder" : "folder")
        case "/abs/audio/0": return (Self.files[0], 200)
        case "/abs/audio/1":
            if scenario == .sameSizeWrongBytes { return (Data([4, 5, 6, 99]), 200) }
            if scenario == .partial { return (Data(Self.files[1].prefix(2)), 206) }
            return (Self.files[1], 200)
        case "/abs/api/me/progress/recording":
            if request.httpMethod == "PATCH" {
                patches += 1
                remote = try AudiobookshelfClient.object(request.httpBody ?? Data())
                if scenario == .lostProgressReply { throw URLError(.networkConnectionLost) }
                json = [:]
            } else if let remote { json = remote } else { return (Data(), 404) }
        case "/abs/api/session/local":
            sessions.append(request.httpBody ?? Data())
            json = [:]
        case "/abs/api/items/recording/cover": return (Data(), 404)
        default: throw AudiobookshelfError.invalidResponse
        }
        return (try JSONSerialization.data(withJSONObject: json), 200)
    }
}

@MainActor private final class ShelfFixture {
    let root: URL
    let library: LibraryStore
    let service: AudiobookshelfService
    let server: ParityShelf
    let secrets: ABSFixtureSecrets
    let suite: String
    let defaults: UserDefaults

    init() async throws {
        let root = URL.temporaryDirectory.appending(path: UUID().uuidString, directoryHint: .isDirectory)
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let container = try ModelContainer(for: schema, configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        let library = try LibraryStore(container: container, audioRoot: root.appending(path: "Audio"))
        let server = ParityShelf(), secrets = ABSFixtureSecrets()
        self.server = server; self.secrets = secrets; self.library = library; self.root = root
        let name = UUID().uuidString
        suite = name; defaults = try XCTUnwrap(UserDefaults(suiteName: name))
        service = AudiobookshelfService(library: library, secrets: secrets, root: root.appending(path: "Server"), transport: server)
        try await login("alice")
    }
    func login(_ name: String) async throws {
        await service.connect(endpoint: "https://fixture.example/abs/", username: "", password: "", apiKey: "fixture-" + name)
        try service.selectLibrary("lib")
    }
    func restart() -> AudiobookshelfService {
        AudiobookshelfService(library: library, secrets: secrets, root: service.root, transport: server)
    }
    func close() {
        defaults.removePersistentDomain(forName: suite)
        try? FileManager.default.removeItem(at: root)
    }
    func localBook() throws -> LibraryBook {
        let book = try library.createLocalBook(title: "A Library Book", author: "A Writer")
        let dir = library.audioRoot.resolvingSymlinksInPath().appending(path: book.id, directoryHint: .isDirectory)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        book.tracks = try ParityShelf.files.enumerated().map { index, data in
            let filename = "000\(index).mp3"
            try data.write(to: dir.appending(path: filename))
            return AudioTrack(filename: filename, title: "Chapter \(index)", duration: 60, originalFilename: filename, sizeBytes: Int64(data.count))
        }
        book.finished = true; book.trackIndex = 1; book.positionSeconds = 12
        try library.context.save()
        return book
    }
    func remoteBook() throws -> LibraryBook {
        try service.importItem(AudiobookshelfClient.parseItem(ParityShelf.item()))
    }
    func uploader(_ owner: AudiobookshelfService? = nil) -> AudiobookshelfUploader {
        let server = server
        return AudiobookshelfUploader(service: owner ?? service, waitForScan: {}, transfer: { request, payload, _, _ in
            try await server.upload(request, payload: payload)
        })
    }
    func run(_ uploader: AudiobookshelfUploader, book: LibraryBook, removing: Bool,
             owner: AudiobookshelfService? = nil) async throws {
        let plan = try AudiobookshelfArchivePlan(book: book, service: owner ?? service)
        uploader.send(plan: plan, folderID: "folder", removeLocal: removing)
        try await wait { !uploader.busy }
    }
    func wait(_ done: @MainActor () async -> Bool) async throws {
        for _ in 0..<500 {
            if await done() { return }
            try await Task.sleep(for: .milliseconds(5))
        }
        XCTFail("The fixture operation did not settle")
        throw AudiobookshelfError.busy
    }
}

@MainActor final class AudiobookshelfParityTests: XCTestCase {
    func testArchiveVerifiesEveryPartThenKeepsIdentityMetadataHistoryAndRemotePlaybackMapping() async throws {
        let f = try await ShelfFixture(); defer { f.close() }
        let book = try f.localBook()
        let progress = AudiobookshelfProgressOutbox(service: f.service, defaults: f.defaults)
        let trackInfo = book.tracks
        let id = book.id
        let mark = try f.library.addBookmark(bookID: id, trackIndex: 1, positionSeconds: 11)
        let event = PlaybackHistoryEvent(bookID: id, kind: "pause", location: PlaybackLocation(trackIndex: 1, positionSeconds: 12))
        try f.library.recordHistory(event: event)
        let urls = f.library.urls(for: book)
        let uploader = f.uploader()
        try await f.run(uploader, book: book, removing: true)
        XCTAssertEqual(f.service.receipt(bookID: id)?.status, .removed, uploader.result ?? "")
        XCTAssertTrue(urls.allSatisfy { !FileManager.default.fileExists(atPath: $0.path) })
        XCTAssertEqual(book.tracks.map(\.duration), trackInfo.map(\.duration))
        XCTAssertEqual(book.tracks.map(\.originalFilename), trackInfo.map(\.originalFilename))
        XCTAssertTrue(book.tracks.allSatisfy { $0.filename.isEmpty })
        XCTAssertEqual(book.trackIndex, 1); XCTAssertEqual(book.positionSeconds, 12); XCTAssertTrue(book.finished)
        XCTAssertEqual(f.library.bookmarks(for: id).first?.id, mark.id)
        XCTAssertEqual(f.library.history(for: id).first?.id, event.id)
        XCTAssertEqual(progress.activePending.first?.position, 72)
        XCTAssertEqual(progress.activePending.first?.finished, true)
        let loaded = f.restart()
        XCTAssertEqual(loaded.mapping(bookID: id)?.itemID, "recording")
        XCTAssertEqual(loaded.receipt(bookID: id)?.status, .removed)
        XCTAssertEqual(LibraryCloudIDs.connected(loaded), [id])
        XCTAssertEqual(try loaded.importItem(AudiobookshelfClient.parseItem(ParityShelf.item())).id, id)
        XCTAssertEqual(f.library.books.count, 1)
        let paths = await f.server.paths
        XCTAssertEqual(paths.suffix(4).map { $0 }, ["/abs/api/items/recording", "/abs/audio/0", "/abs/audio/1", "/abs/api/items/recording"])
        let body = await f.server.receivedBody
        for data in ParityShelf.files { XCTAssertNotNil(body.range(of: data)) }
    }

    func testPartialAmbiguousChangingAndUnindexedResponsesKeepEveryLocalFile() async throws {
        let scenarios: [ParityShelf.Scenario] = [.partial, .sameSizeWrongBytes, .wrongFolder, .ambiguous,
            .notIndexed, .changedRevision, .duplicate, .lostUploadReply, .malformedSearch]
        for scenario in scenarios {
            let f = try await ShelfFixture(); defer { f.close() }
            let book = try f.localBook()
            await f.server.set(scenario)
            let uploader = f.uploader()
            try await f.run(uploader, book: book, removing: true)
            XCTAssertNil(f.service.mapping(bookID: book.id), "\(scenario)")
            XCTAssertTrue(f.library.hasAudio(book), "\(scenario)")
            XCTAssertEqual(try f.library.urls(for: book).map { try Data(contentsOf: $0) }, ParityShelf.files, "\(scenario)")
            XCTAssertEqual(book.positionSeconds, 12); XCTAssertTrue(book.finished)
            let uploads = await f.server.uploads
            XCTAssertEqual(uploads, [.duplicate, .malformedSearch].contains(scenario) ? 0 : 1)
            if scenario == .lostUploadReply || scenario == .duplicate || scenario == .malformedSearch {
                XCTAssertTrue(LibraryCloudIDs.connected(f.service).isEmpty)
            }
        }
    }

    func testUncertainReceiptRequiresSeparateCheckAndNeverRepeatsMultipart() async throws {
        let f = try await ShelfFixture(); defer { f.close() }
        let book = try f.localBook()
        await f.server.set(.lostUploadReply)
        try await f.run(f.uploader(), book: book, removing: true)
        let restarted = f.restart(), uploader = f.uploader(restarted)
        XCTAssertEqual(uploader.visibleBookID, book.id)
        XCTAssertEqual(restarted.receipt(bookID: book.id)?.status, .uncertain)
        await f.server.set(.complete)
        try await f.run(uploader, book: book, removing: true, owner: restarted)
        XCTAssertTrue(f.library.hasAudio(book))
        XCTAssertEqual(restarted.receipt(bookID: book.id)?.status, .uncertain)
        try await f.run(uploader, book: book, removing: false, owner: restarted)
        XCTAssertEqual(restarted.receipt(bookID: book.id)?.status, .verified)
        XCTAssertTrue(f.library.hasAudio(book))
        try await f.run(uploader, book: book, removing: true, owner: restarted)
        XCTAssertFalse(f.library.hasAudio(book))
        let count = await f.server.uploads
        XCTAssertEqual(count, 1)
    }

    func testReceiptAndCloudIDsRequireSameAuthenticatedUserSelectionAndLiveLibraryRecord() async throws {
        let f = try await ShelfFixture(); defer { f.close() }
        let book = try f.localBook(), id = book.id
        try await f.run(f.uploader(), book: book, removing: false)
        XCTAssertTrue(f.library.hasAudio(book))
        XCTAssertEqual(f.service.receipt(bookID: id)?.status, .accepted)
        XCTAssertEqual(LibraryCloudIDs.connected(f.restart()), [id])
        try f.service.selectLibrary("other")
        XCTAssertTrue(LibraryCloudIDs.connected(f.service).isEmpty)
        try f.service.disconnect()
        try await f.login("bob")
        XCTAssertNil(f.service.receipt(bookID: id)); XCTAssertTrue(LibraryCloudIDs.connected(f.service).isEmpty)
        try await f.login("alice")
        XCTAssertEqual(f.service.receipt(bookID: id)?.status, .accepted)
        XCTAssertEqual(LibraryCloudIDs.connected(f.service), [id])
        try f.library.remove(book, deleteAudio: false)
        XCTAssertNil(f.service.receipt(bookID: id)); XCTAssertTrue(LibraryCloudIDs.connected(f.service).isEmpty)
    }

    func testLibraryOrFileChangeWhileReadingLastTrackInvalidatesEntireArchive() async throws {
        for change in ["account", "library", "finished", "file", "shared", "extra", "cancel"] {
            let f = try await ShelfFixture(); defer { f.close() }
            let book = try f.localBook(), urls = f.library.urls(for: book)
            let uploader = f.uploader()
            await f.server.pause("/abs/audio/1")
            uploader.send(plan: try AudiobookshelfArchivePlan(book: book, service: f.service), folderID: "folder", removeLocal: true)
            try await f.wait { await f.server.waiting }
            switch change {
            case "account": try await f.login("bob")
            case "library": try f.service.selectLibrary("other"); try f.service.selectLibrary("lib")
            case "finished": book.finished = false; try f.library.context.save()
            case "file": try Data([6, 7, 8, 9]).write(to: urls[1], options: .atomic)
            case "shared":
                let another = try f.library.createLocalBook(title: "Another entry")
                another.audioDirectory = book.id; another.tracks = book.tracks; try f.library.context.save()
            case "extra": try Data([8]).write(to: urls[0].deletingLastPathComponent().appending(path: "untouched.bin"))
            default: uploader.cancel()
            }
            await f.server.release()
            try await f.wait { !uploader.busy }
            XCTAssertTrue(urls.allSatisfy { FileManager.default.fileExists(atPath: $0.path) }, change)
            XCTAssertNil(f.service.mapping(bookID: book.id), change)
        }
    }

    func testInterruptedStagingRestoresPrivateDirectoryWithoutReplayingDeletion() async throws {
        let f = try await ShelfFixture(); defer { f.close() }
        let book = try f.localBook()
        try await f.run(f.uploader(), book: book, removing: false)
        try await f.run(f.uploader(), book: book, removing: false)
        var receipt = try XCTUnwrap(f.service.receipt(bookID: book.id))
        XCTAssertEqual(receipt.status, .verified)
        receipt.stagingDirectory = book.id
        try f.service.storeReceipt(receipt, scope: XCTUnwrap(f.service.scope))
        let directory = try XCTUnwrap(f.library.urls(for: book).first?.deletingLastPathComponent())
        let staged = directory.deletingLastPathComponent().appending(path: ".abs-archive-" + receipt.id.uuidString)
        try FileManager.default.moveItem(at: directory, to: staged)
        book.tracks = book.tracks.map { track in var copy = track; copy.filename = ""; return copy }
        try f.library.context.save()
        let loaded = f.restart()
        XCTAssertEqual(loaded.receipt(bookID: book.id)?.status, .verified)
        XCTAssertEqual(try f.library.urls(for: book).map { try Data(contentsOf: $0) }, ParityShelf.files)
        XCTAssertTrue(f.library.hasAudio(book))
    }
}

private actor ShelfDeadlines {
    private var alarms: [UUID: (Duration, CheckedContinuation<Void, Error>)] = [:]
    private(set) var registered: [Duration] = []
    func wait(_ duration: Duration) async throws {
        let id = UUID()
        try await withTaskCancellationHandler {
            try Task.checkCancellation()
            try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, Error>) in
                registered.append(duration)
                alarms[id] = (duration, continuation)
            }
        } onCancel: { Task { await self.cancel(id) } }
    }
    private func cancel(_ id: UUID) { alarms.removeValue(forKey: id)?.1.resume(throwing: CancellationError()) }
    func fire(_ seconds: Int) {
        for id in Array(alarms.keys) where alarms[id]?.0 == .seconds(seconds) {
            alarms.removeValue(forKey: id)?.1.resume()
        }
    }
    func contains(_ seconds: Int) -> Bool { alarms.values.contains { $0.0 == .seconds(seconds) } }
}

extension AudiobookshelfParityTests {
    func testNoIdleTimersHotTicksKeepTheirDeadlineAndExplicitIntentFlushesImmediately() async throws {
        let f = try await ShelfFixture(); defer { f.close() }
        let book = try f.remoteBook(), alarms = ShelfDeadlines()
        let outbox = AudiobookshelfProgressOutbox(service: f.service, defaults: f.defaults, uptime: { 5 },
            wait: { try await alarms.wait($0) })
        XCTAssertFalse(outbox.waitingToRetry); XCTAssertFalse(outbox.waitingToSave)
        let file = f.service.root.appending(path: "progress-outbox.json")
        func saved() throws -> AudiobookshelfPendingProgress {
            try XCTUnwrap(JSONDecoder().decode([AudiobookshelfPendingProgress].self, from: Data(contentsOf: file)).first)
        }
        outbox.record(bookID: book.id, trackIndex: 0, positionSeconds: 1, confirmedSeconds: 1)
        XCTAssertEqual(try saved().position, 1)
        for i in 2...12 {
            outbox.record(bookID: book.id, trackIndex: 0, positionSeconds: Double(i), confirmedSeconds: 1)
        }
        try await f.wait { await alarms.registered.count == 2 }
        let scheduled = await alarms.registered
        XCTAssertEqual(scheduled.sorted(), [.seconds(15), .seconds(20)])
        XCTAssertEqual(try saved().position, 1)
        await alarms.fire(20)
        try await f.wait { !outbox.waitingToSave }
        XCTAssertEqual(try saved().position, 12)
        outbox.record(bookID: book.id, trackIndex: 1, positionSeconds: 8, confirmedSeconds: 0)
        XCTAssertEqual(try saved().position, 68); XCTAssertEqual(try saved().listened, 12)
        outbox.record(bookID: book.id, trackIndex: 1, positionSeconds: 9, confirmedSeconds: 1)
        outbox.setActive(false)
        XCTAssertEqual(try saved().position, 69)
        XCTAssertFalse(outbox.waitingToSave); XCTAssertFalse(outbox.waitingToRetry)
        outbox.record(bookID: book.id, trackIndex: 1, positionSeconds: 10, confirmedSeconds: 0, finished: true)
        XCTAssertTrue(try saved().finished)
        let paths = await f.server.paths
        XCTAssertEqual(paths, ["/abs/api/me", "/abs/api/libraries"])
    }

    func testSharedPlayRefreshesDownloadedProgressAndFallsBackOffline() async throws {
        let f = try await ShelfFixture(); defer { f.close() }
        let book = try f.remoteBook()
        let progress = AudiobookshelfProgressOutbox(service: f.service, defaults: f.defaults)
        let player = PlaybackService(defaults: f.defaults); defer { player.stop() }
        let tone = try XCTUnwrap(Bundle(for: Self.self).url(forResource: "tone", withExtension: "m4b", subdirectory: "Playback")
                                 ?? Bundle(for: Self.self).url(forResource: "tone", withExtension: "m4b"))
        let dir = f.library.audioRoot.resolvingSymlinksInPath().appending(path: book.id, directoryHint: .isDirectory)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        book.tracks = try (0..<2).map { index in
            let name = "\(index).m4b"
            try FileManager.default.copyItem(at: tone, to: dir.appending(path: name))
            return AudioTrack(filename: name, title: name, duration: 60)
        }
        try f.library.context.save()
        XCTAssertTrue(f.library.hasAudio(book))
        await f.server.setRemote(60.5)
        try await BookPlaybackCommand.play(book, library: f.library, player: player, server: f.service,
                                           request: player.beginManualPlayRequest())
        XCTAssertEqual(book.trackIndex, 1)
        XCTAssertEqual(book.positionSeconds, 0.5)
        XCTAssertEqual(player.currentTrackIndex, 1)
        XCTAssertTrue(player.matchesLocalAudio(bookID: book.id, files: f.library.urls(for: book)))
        player.stop()
        await f.server.set(.transientFailure)
        try await f.service.play(book: book, player: player, request: player.beginManualPlayRequest())
        XCTAssertNotNil(progress.error)
        XCTAssertEqual(player.currentTrackIndex, 1)
        XCTAssertTrue(player.matchesLocalAudio(bookID: book.id, files: f.library.urls(for: book)))
    }

    func testSharedPlayRejectsLateProgressWhenPausedOrSuperseded() async throws {
        let f = try await ShelfFixture(); defer { f.close() }
        let book = try f.remoteBook()
        let progress = AudiobookshelfProgressOutbox(service: f.service, defaults: f.defaults)
        let player = PlaybackService(defaults: f.defaults); defer { player.stop() }
        await f.server.setRemote(75)
        for pause in [true, false] {
            await f.server.pause("/abs/api/me/progress/recording")
            let request = player.beginManualPlayRequest()
            let opening = Task { try await f.service.play(book: book, player: player, request: request) }
            try await f.wait { await f.server.waiting }
            if pause { player.pause() } else { _ = player.beginManualPlayRequest() }
            await f.server.release()
            do { try await opening.value; XCTFail("A superseded request started playback") }
            catch is CancellationError { }
            XCTAssertNil(player.currentBookID)
            XCTAssertEqual(book.positionSeconds, 0)
            XCTAssertEqual(book.trackIndex, 0)
            XCTAssertNil(f.service.mapping(bookID: book.id)?.baseline)
        }
        XCTAssertTrue(progress.pending.isEmpty)
    }

    func testSharedPlayCancelsWhenLeavingLibraryOrSwitchingServerScope() async throws {
        let f = try await ShelfFixture(); defer { f.close() }
        let book = try f.remoteBook()
        let player = PlaybackService(defaults: f.defaults); defer { player.stop() }
        let command = BookPlaybackCommand()
        var opens = 0
        await f.server.pause("/abs/api/items/recording")
        command.start(book, library: f.library, player: player, server: f.service) { opens += 1 }
        try await f.wait { await f.server.waiting }
        XCTAssertEqual(command.openingID, book.id)
        command.cancel()
        await f.server.release()
        XCTAssertNil(command.openingID)
        await f.server.pause("/abs/api/items/recording")
        command.start(book, library: f.library, player: player, server: f.service) { opens += 1 }
        try await f.wait { await f.server.waiting }
        try f.service.selectLibrary("other")
        await f.server.release()
        try await f.wait { command.openingID == nil }
        XCTAssertEqual(opens, 0)
        XCTAssertNil(player.currentBookID)
        XCTAssertNil(f.library.errorMessage)
    }

    func testOrdinaryLibraryRefreshSyncsMappedProgressWithoutImportOrOverwritingNewPlayback() async throws {
        let f = try await ShelfFixture(); defer { f.close() }
        let book = try f.remoteBook(), scope = try XCTUnwrap(f.service.scope)
        let progress = AudiobookshelfProgressOutbox(service: f.service, defaults: f.defaults)
        await f.server.setRemote(75)
        await f.server.pause("/abs/api/me/progress/recording")
        var playing: String?
        let refresh = Task {
            try await LibraryRefreshCoordinator.syncServer(f.service, scope: scope, importLibrary: false, currentBookID: { playing })
        }
        try await f.wait { await f.server.waiting }
        playing = book.id
        f.library.checkpoint(bookID: book.id, trackIndex: 0, position: 8)
        await f.server.release()
        try await refresh.value
        XCTAssertEqual(book.trackIndex, 0)
        XCTAssertEqual(book.positionSeconds, 8)
        XCTAssertNil(f.service.mapping(bookID: book.id)?.baseline)
        try await LibraryRefreshCoordinator.syncServer(f.service, scope: scope, importLibrary: false, currentBookID: { nil })
        XCTAssertEqual(book.trackIndex, 1)
        XCTAssertEqual(book.positionSeconds, 15)
        XCTAssertTrue(progress.pending.isEmpty)
        let paths = await f.server.paths
        XCTAssertFalse(paths.contains("/abs/api/libraries/lib/items"))
        XCTAssertEqual(f.library.books.count, 1)
    }

    func testAutomaticRetryStartsFromDiskBacksOffAndResetsAcrossLibraryChanges() async throws {
        let f = try await ShelfFixture(); defer { f.close() }
        let book = try f.remoteBook()
        let writer = AudiobookshelfProgressOutbox(service: f.service, defaults: f.defaults)
        writer.setActive(false)
        writer.record(bookID: book.id, trackIndex: 0, positionSeconds: 7, confirmedSeconds: 0)
        let loaded = f.restart(), alarms = ShelfDeadlines()
        // A restart restores the selected connection, not a cached list of libraries the
        // account may access. The account screen refreshes that list before offering a switch.
        XCTAssertThrowsError(try loaded.selectLibrary("other"))
        XCTAssertEqual(loaded.connection?.libraryID, "lib")
        await loaded.refreshLibraries()
        XCTAssertNil(loaded.error)
        XCTAssertEqual(Set(loaded.libraries.map(\.id)), ["lib", "other"])
        let outbox = AudiobookshelfProgressOutbox(service: loaded, defaults: f.defaults, wait: { try await alarms.wait($0) })
        await f.server.set(.transientFailure)
        for delay in [15, 30, 60, 120, 240, 300] {
            try await f.wait { await alarms.contains(delay) }
            let before = await f.server.itemReads
            await alarms.fire(delay)
            try await f.wait { await f.server.itemReads > before && !outbox.syncing }
            XCTAssertEqual(outbox.retrySeconds, min(delay * 2, 300))
        }
        outbox.record(bookID: book.id, trackIndex: 0, positionSeconds: 11, confirmedSeconds: 0)
        XCTAssertEqual(outbox.retrySeconds, 300)
        try loaded.selectLibrary("other")
        XCTAssertFalse(outbox.waitingToRetry)
        XCTAssertTrue(outbox.activePending.isEmpty)
        try loaded.selectLibrary("lib")
        XCTAssertEqual(outbox.retrySeconds, 15)
        await f.server.set(.complete)
        try await f.wait { await alarms.contains(15) }
        await alarms.fire(15)
        try await f.wait { outbox.pending.isEmpty && !outbox.syncing }
        XCTAssertFalse(outbox.waitingToRetry); XCTAssertFalse(outbox.waitingToSave)
        let patches = await f.server.patches
        XCTAssertEqual(patches, 1)
    }

    func testLostProgressReplyAndNewTicksRecoverDistinctObservedSessionsWithoutDuplicatePatch() async throws {
        let f = try await ShelfFixture(); defer { f.close() }
        let book = try f.remoteBook()
        let outbox = AudiobookshelfProgressOutbox(service: f.service, defaults: f.defaults)
        let start = Date(timeIntervalSince1970: 1_700_000_000)
        outbox.record(bookID: book.id, trackIndex: 0, positionSeconds: 15, confirmedSeconds: 2,
                      now: start.addingTimeInterval(2), startPositionSeconds: 11, startedAt: start)
        await f.server.set(.lostProgressReply)
        await outbox.sync()
        XCTAssertTrue(outbox.pending.first?.uncertain == true)
        outbox.record(bookID: book.id, trackIndex: 1, positionSeconds: 20, confirmedSeconds: 0, now: start.addingTimeInterval(3))
        outbox.record(bookID: book.id, trackIndex: 1, positionSeconds: 23, confirmedSeconds: 2,
                      now: start.addingTimeInterval(5), startPositionSeconds: 20, startedAt: start.addingTimeInterval(3))
        outbox.setActive(false)
        let restarted = f.restart(), recovered = AudiobookshelfProgressOutbox(service: restarted, defaults: f.defaults)
        await f.server.set(.complete)
        await recovered.sync()
        XCTAssertEqual(recovered.pending.first?.position, 83)
        XCTAssertEqual(recovered.pending.first?.listened, 2)
        XCTAssertEqual(recovered.pending.first?.startPosition, 80)
        await recovered.sync()
        XCTAssertTrue(recovered.pending.isEmpty)
        let patches = await f.server.patches, sessions = await f.server.sessions
        XCTAssertEqual(patches, 2)
        let objects = try sessions.map(AudiobookshelfClient.object)
        XCTAssertEqual(objects.compactMap { $0["startTime"] as? Double }, [11, 80])
        XCTAssertEqual(objects.compactMap { $0["timeListening"] as? Double }, [2, 2])
        XCTAssertEqual(objects.compactMap { $0["startedAt"] as? Int64 }, [1_700_000_000_000, 1_700_000_003_000])
        XCTAssertEqual(objects.compactMap { $0["updatedAt"] as? Int64 }, [1_700_000_002_000, 1_700_000_005_000])
        XCTAssertEqual(Set(objects.compactMap { $0["id"] as? String }).count, 2)
        XCTAssertEqual(Set(objects.compactMap { ($0["deviceInfo"] as? [String: Any])?["deviceId"] as? String }).count, 1)
    }

    func testChangedServerPositionWaitsForExplicitChoiceAndDoesNotScheduleConflicts() async throws {
        let f = try await ShelfFixture(); defer { f.close() }
        let book = try f.remoteBook()
        let outbox = AudiobookshelfProgressOutbox(service: f.service, defaults: f.defaults)
        outbox.record(bookID: book.id, trackIndex: 0, positionSeconds: 14, confirmedSeconds: 0)
        await f.server.setRemote(91)
        await outbox.sync()
        let entry = try XCTUnwrap(outbox.activePending.first)
        XCTAssertEqual(entry.conflict?.position, 91)
        XCTAssertFalse(outbox.waitingToRetry)
        try f.service.selectLibrary("other")
        XCTAssertThrowsError(try outbox.resolve(id: entry.id, usePhone: false))
        XCTAssertEqual(book.positionSeconds, 0)
        try f.service.selectLibrary("lib")
        try outbox.resolve(id: entry.id, usePhone: false)
        XCTAssertEqual(book.trackIndex, 1); XCTAssertEqual(book.positionSeconds, 31)
        XCTAssertTrue(outbox.pending.isEmpty)
        outbox.record(bookID: book.id, trackIndex: 1, positionSeconds: 20, confirmedSeconds: 0)
        await f.server.setRemote(96)
        await outbox.sync()
        let second = try XCTUnwrap(outbox.activePending.first)
        try outbox.resolve(id: second.id, usePhone: true)
        XCTAssertTrue(outbox.waitingToRetry)
        await outbox.sync()
        let patches = await f.server.patches
        XCTAssertEqual(patches, 1); XCTAssertTrue(outbox.pending.isEmpty)
    }

    func testLibrarySwitchDuringProgressReadNeverPatchesAnotherAccount() async throws {
        let f = try await ShelfFixture(); defer { f.close() }
        let book = try f.remoteBook()
        let outbox = AudiobookshelfProgressOutbox(service: f.service, defaults: f.defaults)
        outbox.record(bookID: book.id, trackIndex: 0, positionSeconds: 18, confirmedSeconds: 2)
        await f.server.pause("/abs/api/me/progress/recording")
        let sync = Task { await outbox.sync() }
        try await f.wait { await f.server.waiting }
        try await f.login("bob")
        await f.server.release(); await sync.value
        XCTAssertTrue(outbox.activePending.isEmpty)
        XCTAssertFalse(outbox.waitingToRetry)
        let patches = await f.server.patches
        XCTAssertEqual(patches, 0)
        try await f.login("alice")
        XCTAssertEqual(outbox.activePending.first?.listened, 2)
        XCTAssertTrue(outbox.waitingToRetry)
    }

    func testStorageFailureBlocksNetworkAndRetainsLatestDirtyCheckpointForRecovery() async throws {
        let f = try await ShelfFixture(); defer { f.close() }
        let book = try f.remoteBook()
        let outbox = AudiobookshelfProgressOutbox(service: f.service, defaults: f.defaults)
        let path = f.service.root.appending(path: "progress-outbox.json")
        try FileManager.default.createDirectory(at: path, withIntermediateDirectories: true)
        outbox.record(bookID: book.id, trackIndex: 0, positionSeconds: 20, confirmedSeconds: 0)
        await outbox.sync()
        XCTAssertNotNil(outbox.error); XCTAssertTrue(outbox.waitingToSave)
        let attempts = await f.server.itemReads
        XCTAssertEqual(attempts, 0)
        try FileManager.default.removeItem(at: path)
        XCTAssertTrue(outbox.flush())
        let restored = try JSONDecoder().decode([AudiobookshelfPendingProgress].self, from: Data(contentsOf: path))
        XCTAssertEqual(restored.first?.position, 20)
        await outbox.sync()
        XCTAssertTrue(outbox.pending.isEmpty)
    }

    func testLibrarySyncRejectsInterruptedSelectionRemovalAndRepeatedPages() async throws {
        for reason in ["library", "removal", "repeat"] {
            let f = try await ShelfFixture(); defer { f.close() }
            if reason == "repeat" {
                await f.server.set(.repeatedPage)
                await f.service.syncLibrary()
                XCTAssertNotNil(f.service.error)
                XCTAssertEqual(f.library.books.count, 1)
                continue
            }
            await f.server.pause("/abs/api/libraries/lib/items")
            let sync = Task { await f.service.syncLibrary() }
            try await f.wait { await f.server.waiting }
            if reason == "removal" { try f.library.removeLibraryData() }
            else { try f.service.selectLibrary("other"); try f.service.selectLibrary("lib") }
            await f.server.release(); await sync.value
            XCTAssertTrue(f.library.books.isEmpty)
            XCTAssertTrue(LibraryCloudIDs.connected(f.service).isEmpty)
        }
    }

    func testResponseRequiresExplicitItemReferenceAndRejectsFalseSuccess() throws {
        XCTAssertNil(try AudiobookshelfUploadResponse(status: 200, body: Data(#"{"id":"batch"}"#.utf8)).itemID)
        XCTAssertEqual(try AudiobookshelfUploadResponse(status: 201, body: Data(#"{"libraryItemId":"recording"}"#.utf8)).itemID, "recording")
        XCTAssertEqual(try AudiobookshelfUploadResponse(status: 200, body: Data(#"{"libraryItem":{"id":"recording"}}"#.utf8)).itemID, "recording")
        XCTAssertThrowsError(try AudiobookshelfUploadResponse(status: 200, body: Data(#"{"success":false}"#.utf8)))
    }
}
