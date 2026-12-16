import Foundation
import AVFoundation
import SwiftData
import XCTest
@testable import MyAudiobooks

actor ABSFixtureTransport: AudiobookshelfTransport {
    var responses: [(Data, Int)]
    var requests: [URLRequest] = []
    init(_ values: [[String: Any]], codes: [Int] = []) throws { responses = try values.enumerated().map { (try JSONSerialization.data(withJSONObject: $0.element), codes.indices.contains($0.offset) ? codes[$0.offset] : 200) } }
    func send(_ request: URLRequest, policy: AudiobookshelfURLPolicy, maximumBytes: Int) async throws -> (Data, Int) {
        guard let url = request.url else { throw AudiobookshelfError.unsafeURL }; _ = try policy.check(url); requests.append(request)
        guard !responses.isEmpty else { throw AudiobookshelfError.invalidResponse }; return responses.removeFirst()
    }
}
private actor ABSHeldUpload {
    var waiting = false
    var cancelled = false
    var held: CheckedContinuation<Int, Never>?
    func run() async -> Int {
        await withTaskCancellationHandler {
            waiting = true
            return await withCheckedContinuation { held = $0 }
        } onCancel: { Task { await self.markCancelled() } }
    }
    func markCancelled() { cancelled = true }
    func release() { held?.resume(returning: 200); held = nil }
}
private actor ABSLateRefreshTransport: AudiobookshelfTransport {
    var held: CheckedContinuation<(Data, Int), Never>?
    var waiting = false
    func send(_ request: URLRequest, policy: AudiobookshelfURLPolicy, maximumBytes: Int) async throws -> (Data, Int) {
        let path = request.url!.path
        if path.hasSuffix("/auth/refresh") { waiting = true; return await withCheckedContinuation { held = $0 } }
        let root: [String: Any]
        if path.hasSuffix("/login") { root = ["user": ["id": "reader", "username": "Reader", "accessToken": "old", "refreshToken": "refresh", "permissions": [:]]] }
        else if path.hasSuffix("/api/libraries") { root = ["libraries": []] }
        else { return (Data("{}".utf8), 401) }
        return (try JSONSerialization.data(withJSONObject: root), 200)
    }
    func release() throws { held?.resume(returning: (try JSONSerialization.data(withJSONObject: ["user": ["id": "reader", "accessToken": "new", "refreshToken": "new-refresh"]]), 200)); held = nil }
}
final class ABSFixtureSecrets: AccountSecretStore, @unchecked Sendable {
    private let lock = NSLock(); private var entries: [String: Data] = [:]
    func read(account: String) throws -> Data? { lock.withLock { entries[account] } }
    func write(_ data: Data, account: String) throws { lock.withLock { entries[account] = data } }
    func remove(account: String) throws { _ = lock.withLock { entries.removeValue(forKey: account) } }
}
final class AudiobookshelfTests: XCTestCase {
    private var expandedProgressItem: [String: Any] {
        ["id": "one", "libraryId": "lib", "media": ["metadata": ["title": "Original"], "duration": 100.0,
            "tracks": [["index": 0, "title": "Audio", "contentUrl": "/abs/a.mp3", "duration": 100.0, "startOffset": 0.0, "ino": "1"]]]]
    }
    func testUnreasonableMediaTimesAreRejectedBeforeAdoption() throws {
        func item(total: Double, offset: Double, duration: Double) throws -> AudiobookshelfItem {
            let track: [String: Any] = ["contentUrl": "/track", "duration": duration, "startOffset": offset]
            return try AudiobookshelfClient.parseItem(["id": "item", "libraryId": "library",
                "media": ["metadata": ["title": "Book"], "duration": total, "tracks": [track]]])
        }
        XCTAssertNoThrow(try item(total: 604800, offset: 604799, duration: 1))
        XCTAssertThrowsError(try item(total: 1e300, offset: 0, duration: 1))
        XCTAssertThrowsError(try item(total: 1, offset: 1e300, duration: 1))
        XCTAssertThrowsError(try item(total: 1, offset: 0, duration: 1e300))
        XCTAssertThrowsError(try item(total: 1, offset: 604800, duration: 1))
        let track: [String: Any] = ["contentUrl": "/track", "duration": 400000.0, "startOffset": 0.0]
        XCTAssertThrowsError(try AudiobookshelfClient.parseItem(["id": "item", "libraryId": "library",
            "media": ["metadata": ["title": "Book"], "tracks": [track, track]]]))
    }

    func testProgressRejectsExcessiveTimes() async throws {
        let transport = try ABSFixtureTransport([["currentTime": 1e300, "duration": 30], ["currentTime": 1, "duration": 1e300]])
        let client = AudiobookshelfClient(policy: try AudiobookshelfURLPolicy("https://books.example/"),
            credentials: AudiobookshelfCredentials(accessToken: "fixture", refreshToken: nil, userID: "one"), transport: transport)
        for _ in 0..<2 {
            do { _ = try await client.progress(itemID: "item"); XCTFail("Invalid progress accepted") }
            catch AudiobookshelfError.invalidResponse { }
        }
    }

    @MainActor func testLegacyExtremeTimeLabels() {
        for value in [Double.greatestFiniteMagnitude, -Double.greatestFiniteMagnitude, .infinity, -.infinity, .nan] {
            XCTAssertEqual(durationLabel(value), "Duration unknown")
            XCTAssertEqual(clockLabel(value), "0:00")
            XCTAssertEqual(displaySeconds(value), 0)
        }
    }
    @MainActor func testLogoutWhileRefreshIsInFlightCannotResurrectKeychainCredentials() async throws {
        let root = URL.temporaryDirectory.appending(path: UUID().uuidString); defer { try? FileManager.default.removeItem(at: root) }
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let container = try ModelContainer(for: schema, configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        let library = try LibraryStore(container: container, audioRoot: root.appending(path: "Audio"))
        let transport = ABSLateRefreshTransport(), secrets = ABSFixtureSecrets()
        let service = AudiobookshelfService(library: library, secrets: secrets, root: root.appending(path: "ABS"), transport: transport)
        await service.connect(endpoint: "https://books.example/abs/", username: "Reader", password: "fixture", apiKey: "")
        let connection = try XCTUnwrap(service.connection), client = try XCTUnwrap(service.client)
        let pending = Task { try await client.me() }
        for _ in 0..<100 { if await transport.waiting { break }; await Task.yield() }
        let waiting = await transport.waiting; XCTAssertTrue(waiting)
        try service.disconnect(); try await transport.release()
        do { _ = try await pending.value; XCTFail("An old account refresh cannot commit") } catch AudiobookshelfError.staleAccount { }
        XCTAssertNil(try secrets.read(account: "abs." + connection.id.uuidString))
        XCTAssertNil(service.connection)
    }
    @MainActor func testOpaqueStreamingSourceRevokesImmediatelyWhenAccountGenerationChanges() throws {
        let transport = try ABSFixtureTransport([])
        let policy = try AudiobookshelfURLPolicy("https://books.example/abs/")
        let client = AudiobookshelfClient(policy: policy, credentials: AudiobookshelfCredentials(accessToken: "secret", refreshToken: nil, userID: "one"), transport: transport)
        @MainActor final class Session { var isCurrent = true }
        let session = Session()
        let source = AuthenticatedRemoteAudioSource(identity: "opaque-mapping", durationSeconds: 10, reference: try policy.url("api", "file", "one"), client: client) { session.isCurrent }
        XCTAssertTrue(source.isValid)
        XCTAssertEqual(source.asset.url.scheme, "kvekk-abs")
        XCTAssertFalse(source.asset.url.absoluteString.contains("secret"))
        XCTAssertFalse(source.asset.url.absoluteString.contains("books.example"))
        session.isCurrent = false; XCTAssertFalse(source.isValid)
        source.invalidate(); session.isCurrent = true; XCTAssertFalse(source.isValid, "A retired source cannot reactivate with another account")
    }
    func testBasePrefixAndCredentialsBoundaryRejectLookalikeAndEscapingMedia() throws {
        let policy = try AudiobookshelfURLPolicy("https://books.example/audiobookshelf/")
        XCTAssertEqual(try policy.url("api", "libraries").path, "/audiobookshelf/api/libraries")
        for value in ["https://evil.example/audiobookshelf/api/me", "https://books.example/audiobookshelf-evil/api/me", "https://books.example/api/me", "http://books.example/audiobookshelf/api/me", "https://user:secret@books.example/audiobookshelf/api/me"] {
            XCTAssertThrowsError(try policy.check(URL(string: value)!))
        }
        XCTAssertThrowsError(try AudiobookshelfURLPolicy("http://192.168.1.2/"))
        XCTAssertThrowsError(try policy.resolve("../private"))
    }
    func testRefreshPreservesAccountAndUsesFreshBearerOnSingleRetry() async throws {
        let transport = try ABSFixtureTransport([[:], ["user": ["id": "one", "accessToken": "new", "refreshToken": "refresh2"]], ["id": "one", "username": "Reader", "permissions": [:]]], codes: [401, 200, 200])
        let client = AudiobookshelfClient(policy: try AudiobookshelfURLPolicy("https://books.example/abs/"), credentials: AudiobookshelfCredentials(accessToken: "old", refreshToken: "refresh", userID: "one"), transport: transport)
        let user = try await client.me(); XCTAssertEqual(user.id, "one")
        let requests = await transport.requests
        XCTAssertEqual(requests.map { $0.url!.path }, ["/abs/api/me", "/abs/auth/refresh", "/abs/api/me"])
        XCTAssertEqual(requests.last?.value(forHTTPHeaderField: "Authorization"), "Bearer new")
        XCTAssertNil(requests[1].value(forHTTPHeaderField: "Authorization"))
    }
    func testRefreshRejectsDifferentUserAndNeverReplaysMediaCredentials() async throws {
        let transport = try ABSFixtureTransport([[:], ["user": ["id": "other", "accessToken": "new", "refreshToken": "r"]]], codes: [401, 200])
        let client = AudiobookshelfClient(policy: try AudiobookshelfURLPolicy("https://books.example/"), credentials: AudiobookshelfCredentials(accessToken: "old", refreshToken: "r", userID: "one"), transport: transport)
        do { _ = try await client.me(); XCTFail("Account changed") } catch AudiobookshelfError.staleAccount { }
        let count = await transport.requests.count; XCTAssertEqual(count, 2)
    }
    func testMediaRevisionChangesForOrderedTracksAndAuthenticatedURLsAreNotStableIdentity() throws {
        let row: [String: Any] = ["id": "item", "libraryId": "lib", "media": ["metadata": ["title": "Original"], "tracks": [["contentUrl": "/abs/one.mp3", "duration": 10.0, "startOffset": 0.0]]]]
        let first = try AudiobookshelfClient.parseItem(row)
        XCTAssertEqual(Set((0..<100).map { _ in first.mediaRevision }).count, 1, "A stable representation must select the same staging folder every time")
        XCTAssertEqual(first.mediaRevision, try AudiobookshelfClient.parseItem(row).mediaRevision)
        var root = row; var media = root["media"] as! [String: Any]; media["tracks"] = [["contentUrl": "/abs/replacement.mp3", "duration": 10.0, "startOffset": 0.0]]; root["media"] = media
        XCTAssertNotEqual(first.mediaRevision, try AudiobookshelfClient.parseItem(root).mediaRevision)
    }
    @MainActor func testPartialSecondTrackNeverAttachesFirstTrackAsCompletedBook() async throws {
        let root = URL.temporaryDirectory.appending(path: UUID().uuidString); defer { try? FileManager.default.removeItem(at: root) }
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let container = try ModelContainer(for: schema, configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        let library = try LibraryStore(container: container, audioRoot: root.appending(path: "Audio"))
        let format = try XCTUnwrap(AVAudioFormat(standardFormatWithSampleRate: 8000, channels: 1))
        let buffer = try XCTUnwrap(AVAudioPCMBuffer(pcmFormat: format, frameCapacity: 8000)); buffer.frameLength = 8000
        let samples = try XCTUnwrap(buffer.floatChannelData)[0]; samples.update(repeating: 0, count: 8000)
        let original = root.appending(path: "original.wav")
        do { let file = try AVAudioFile(forWriting: original, settings: format.settings); try file.write(from: buffer) }
        let audio = try Data(contentsOf: original)
        let item: [String: Any] = ["id": "item", "libraryId": "lib", "media": ["metadata": ["title": "Original"], "tracks": [
            ["contentUrl": "/abs/file/one", "mimeType": "audio/wav", "duration": 1.0, "startOffset": 0.0],
            ["contentUrl": "/abs/file/two", "mimeType": "audio/wav", "duration": 1.0, "startOffset": 1.0]]]]
        let transport = try ABSFixtureTransport([["id": "reader", "permissions": ["download": true]], ["libraries": [["id": "lib", "name": "Books", "mediaType": "book"]]], item])
        let service = AudiobookshelfService(library: library, secrets: ABSFixtureSecrets(), root: root.appending(path: "ABS"), transport: transport)
        await service.connect(endpoint: "https://books.example/abs/", username: "", password: "", apiKey: "fixture"); try service.selectLibrary("lib")
        let store = AudiobookshelfDownloads(service: service, library: library, root: service.root.appending(path: "Downloads"), mediaFetch: { request, destination in
            guard request.value(forHTTPHeaderField: "Authorization") == "Bearer fixture" else { throw AudiobookshelfError.notConnected }
            if request.url?.path.hasSuffix("two") == true { try Data(audio.prefix(20)).write(to: destination); throw AudiobookshelfError.uncertainWrite }
            try audio.write(to: destination)
        })
        let id = try store.start(item: AudiobookshelfClient.parseItem(item))
        for _ in 0..<200 { if store.jobs.first?.state == .failed { break }; try await Task.sleep(for: .milliseconds(10)) }
        XCTAssertEqual(store.jobs.first?.state, .failed); XCTAssertEqual(store.jobs.first?.completedTracks, 1)
        let book = try XCTUnwrap(library.books.first); XCTAssertFalse(library.hasAudio(book))
        XCTAssertTrue(book.tracks.allSatisfy { $0.filename.isEmpty }, "Metadata is not playable partial audio")
        let revision = try XCTUnwrap(store.jobs.first?.revision)
        XCTAssertTrue(FileManager.default.fileExists(atPath: service.root.appending(path: "Downloads/" + id.uuidString + "/" + revision + "/0000.wav").path))
    }
    @MainActor func testExpandedMediaSeedsMissingTrackMetadataAndRejectsChangedRecordingOffsets() async throws {
        let root = URL.temporaryDirectory.appending(path: UUID().uuidString); defer { try? FileManager.default.removeItem(at: root) }
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let container = try ModelContainer(for: schema, configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        let library = try LibraryStore(container: container, audioRoot: root.appending(path: "Audio"))
        let transport = try ABSFixtureTransport([["id": "reader", "permissions": [:]], ["libraries": [["id": "lib", "name": "Books", "mediaType": "book"]]]])
        let service = AudiobookshelfService(library: library, secrets: ABSFixtureSecrets(), root: root.appending(path: "ABS"), transport: transport)
        await service.connect(endpoint: "https://books.example/abs/", username: "", password: "", apiKey: "fixture"); try service.selectLibrary("lib")
        func item(_ tracks: [AudiobookshelfTrack]) -> AudiobookshelfItem { AudiobookshelfItem(id: "item", libraryID: "lib", title: "Original", author: "Author", narrator: "", summary: "", series: nil, duration: 30, bytes: 1000, tracks: tracks) }
        let book = try service.importItem(item([]))
        let tracks = [AudiobookshelfTrack(index: 0, title: "First", reference: "/abs/file/1", duration: 10, offset: 0, inode: "1"), AudiobookshelfTrack(index: 1, title: "Second", reference: "/abs/file/2", duration: 20, offset: 10, inode: "2")]
        try service.adoptExpandedMedia(item(tracks), bookID: book.id)
        XCTAssertEqual(service.mapping(itemID: "item")?.tracks, tracks)
        XCTAssertEqual(book.tracks.map(\.duration), [10, 20]); XCTAssertFalse(library.hasAudio(book))
        library.checkpoint(bookID: book.id, trackIndex: 1, position: 7)
        XCTAssertEqual(book.trackIndex, 1); XCTAssertEqual(book.positionSeconds, 7)
        let changed = [AudiobookshelfTrack(index: 0, title: "Changed", reference: "/abs/file/new", duration: 30, offset: 0, inode: "new")]
        XCTAssertThrowsError(try service.adoptExpandedMedia(item(changed), bookID: book.id))
        XCTAssertEqual(service.mapping(itemID: "item")?.tracks, tracks)
        XCTAssertEqual(book.trackIndex, 1); XCTAssertEqual(book.positionSeconds, 7)
    }
    @MainActor func testImportIdentitySeparatesSameNamedItemsAndOutboxCountsConfirmedTimeNotSeeks() async throws {
        let root = URL.temporaryDirectory.appending(path: UUID().uuidString); defer { try? FileManager.default.removeItem(at: root) }
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let container = try ModelContainer(for: schema, configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        let library = try LibraryStore(container: container, audioRoot: root.appending(path: "Audio"))
        let user: [String: Any] = ["id": "reader", "permissions": ["download": true]], lists: [String: Any] = ["libraries": [["id": "lib", "name": "Library", "mediaType": "book", "folders": []]]]
        let transport = try ABSFixtureTransport([user, lists])
        let service = AudiobookshelfService(library: library, secrets: ABSFixtureSecrets(), root: root.appending(path: "ABS"), transport: transport)
        await service.connect(endpoint: "https://books.example/abs/", username: "", password: "", apiKey: "fixture")
        try service.selectLibrary("lib")
        func item(_ id: String) -> AudiobookshelfItem { AudiobookshelfItem(id: id, libraryID: "lib", title: "Same title", author: "Same author", narrator: "", summary: "", series: nil, duration: 100, bytes: 1000, tracks: [AudiobookshelfTrack(index: 0, title: "Audio", reference: "/abs/a.mp3", duration: 100, offset: 0, inode: "1")]) }
        let first = try service.importItem(item("one")), second = try service.importItem(item("two"))
        XCTAssertNotEqual(first.id, second.id); XCTAssertEqual(try service.importItem(item("one")).id, first.id)
        let defaults = UserDefaults(suiteName: UUID().uuidString)!
        let outbox = AudiobookshelfProgressOutbox(service: service, defaults: defaults)
        outbox.record(bookID: first.id, trackIndex: 0, positionSeconds: 5, confirmedSeconds: 2)
        outbox.record(bookID: first.id, trackIndex: 0, positionSeconds: 90, confirmedSeconds: 0)
        XCTAssertEqual(outbox.pending.first?.listened, 2); XCTAssertEqual(outbox.pending.first?.position, 90)
        let persisted = AudiobookshelfProgressOutbox(service: service, defaults: defaults)
        XCTAssertEqual(persisted.pending.first?.listened, 2)
        try service.disconnect(); persisted.record(bookID: first.id, trackIndex: 0, positionSeconds: 99, confirmedSeconds: 3)
        XCTAssertEqual(persisted.pending.first?.listened, 2, "Disconnected account must not acquire new queued writes")
    }
    @MainActor func testIdlePullAppliesServerPositionButNeverOverwritesDirtySeekOrCountsItAsListening() async throws {
        let root = URL.temporaryDirectory.appending(path: UUID().uuidString); defer { try? FileManager.default.removeItem(at: root) }
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let container = try ModelContainer(for: schema, configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        let library = try LibraryStore(container: container, audioRoot: root.appending(path: "Audio"))
        let transport = try ABSFixtureTransport([["id": "reader", "permissions": [:]], ["libraries": [["id": "lib", "name": "Books", "mediaType": "book"]]], expandedProgressItem, ["currentTime": 70.0, "duration": 100.0, "isFinished": false]])
        let service = AudiobookshelfService(library: library, secrets: ABSFixtureSecrets(), root: root.appending(path: "ABS"), transport: transport)
        await service.connect(endpoint: "https://books.example/abs/", username: "", password: "", apiKey: "fixture"); try service.selectLibrary("lib")
        let item = AudiobookshelfItem(id: "one", libraryID: "lib", title: "Original", author: "Author", narrator: "", summary: "", series: nil, duration: 100, bytes: 1000, tracks: [AudiobookshelfTrack(index: 0, title: "Audio", reference: "/abs/a.mp3", duration: 100, offset: 0, inode: "1")])
        let book = try service.importItem(item); try service.adoptExpandedMedia(item, bookID: book.id)
        let outbox = AudiobookshelfProgressOutbox(service: service, defaults: UserDefaults(suiteName: UUID().uuidString)!)
        await outbox.refreshIdle(activeBookID: book.id)
        XCTAssertEqual(book.positionSeconds, 0)
        await outbox.refreshBeforePlayback(bookID: book.id)
        XCTAssertEqual(book.positionSeconds, 70)
        outbox.record(bookID: book.id, trackIndex: 0, positionSeconds: 20, confirmedSeconds: 0, finished: false)
        await outbox.refreshBeforePlayback(bookID: book.id)
        XCTAssertEqual(outbox.pending.first?.position, 20); XCTAssertEqual(outbox.pending.first?.listened, 0)
        outbox.record(bookID: book.id, trackIndex: 0, positionSeconds: 100, confirmedSeconds: 0, finished: true)
        XCTAssertEqual(outbox.pending.first?.finished, true)
        let requests = await transport.requests
        XCTAssertEqual(requests.filter { $0.url?.path != "/abs/api/items/one" }.count, 3, "Dirty seek and active-book exclusion must not issue another pull")
        XCTAssertEqual(requests.map { $0.url?.path }, ["/abs/api/me", "/abs/api/libraries", "/abs/api/items/one", "/abs/api/me/progress/one"])
    }
    @MainActor func testUncertainWriteRereadsAcceptedPositionWithoutReplayingOlderPatch() async throws {
        let root = URL.temporaryDirectory.appending(path: UUID().uuidString); defer { try? FileManager.default.removeItem(at: root) }
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let container = try ModelContainer(for: schema, configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        let library = try LibraryStore(container: container, audioRoot: root.appending(path: "Audio"))
        let user: [String: Any] = ["id": "reader", "permissions": [:]]
        let lists: [String: Any] = ["libraries": [["id": "lib", "name": "Library", "mediaType": "book", "folders": []]]]
        let accepted: [String: Any] = ["currentTime": 90.0, "duration": 100.0, "isFinished": false, "lastUpdate": 2]
        let transport = try ABSFixtureTransport([user, lists, expandedProgressItem, [:], [:], expandedProgressItem, accepted, accepted],
            codes: [200, 200, 200, 404, 500, 200, 200, 200])
        let service = AudiobookshelfService(library: library, secrets: ABSFixtureSecrets(), root: root.appending(path: "ABS"), transport: transport)
        await service.connect(endpoint: "https://books.example/abs/", username: "", password: "", apiKey: "fixture"); try service.selectLibrary("lib")
        let item = AudiobookshelfItem(id: "one", libraryID: "lib", title: "Original", author: "Author", narrator: "", summary: "", series: nil, duration: 100, bytes: 1000,
            tracks: [AudiobookshelfTrack(index: 0, title: "Audio", reference: "/abs/a.mp3", duration: 100, offset: 0, inode: "1")])
        let book = try service.importItem(item), defaults = UserDefaults(suiteName: UUID().uuidString)!
        let outbox = AudiobookshelfProgressOutbox(service: service, defaults: defaults)
        outbox.record(bookID: book.id, trackIndex: 0, positionSeconds: 90, confirmedSeconds: 0)
        await outbox.sync(); XCTAssertEqual(outbox.pending.count, 1); XCTAssertEqual(outbox.pending.first?.uncertain, true)
        await outbox.sync(); XCTAssertTrue(outbox.pending.isEmpty)
        let requests = await transport.requests
        XCTAssertEqual(requests.filter { $0.httpMethod == "PATCH" }.count, 1, "A recheck of an accepted uncertain write must not replay it")
    }
    @MainActor func testUploadCancellationReachesNetworkAndLateAcceptedResponseIsNotSuccess() async throws {
        let root = URL.temporaryDirectory.appending(path: UUID().uuidString); defer { try? FileManager.default.removeItem(at: root) }
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let container = try ModelContainer(for: schema, configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        let library = try LibraryStore(container: container, audioRoot: root.appending(path: "Audio"))
        let user: [String: Any] = ["id": "reader", "permissions": ["upload": true]]
        let libraries: [String: Any] = ["libraries": [["id": "lib", "name": "Library", "mediaType": "book", "folders": [["id": "folder", "path": "/books"]]]]]
        let transport = try ABSFixtureTransport([user, libraries, user, libraries, ["book": []]])
        let service = AudiobookshelfService(library: library, secrets: ABSFixtureSecrets(), root: root.appending(path: "ABS"), transport: transport)
        await service.connect(endpoint: "https://books.example/abs/", username: "", password: "", apiKey: "fixture"); try service.selectLibrary("lib")
        let book = try library.createLocalBook(title: "Original")
        let directory = library.audioRoot.resolvingSymlinksInPath().appending(path: book.id, directoryHint: .isDirectory)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let input = directory.appending(path: "original.mp3"); try Data([1, 2, 3]).write(to: input)
        book.tracks = [AudioTrack(filename: "original.mp3", title: "Original", duration: 1, sizeBytes: 3)]
        try library.context.save()
        let network = ABSHeldUpload()
        let uploader = AudiobookshelfUploader(service: service, transfer: { _, _, _, _ in await network.run() })
        uploader.send(book: book, files: [AudiobookshelfUploadInput(url: input, filename: "original.mp3", mimeType: "audio/mpeg")], folderID: "folder")
        for _ in 0..<100 { if await network.waiting { break }; try await Task.sleep(for: .milliseconds(10)) }
        let waiting = await network.waiting; XCTAssertTrue(waiting)
        uploader.cancel()
        for _ in 0..<100 { if await network.cancelled { break }; await Task.yield() }
        let cancelled = await network.cancelled; XCTAssertTrue(cancelled)
        await network.release()
        for _ in 0..<100 { if !uploader.busy { break }; await Task.yield() }
        XCTAssertFalse(uploader.busy); XCTAssertTrue(uploader.result?.contains("cancelled") == true)
        XCTAssertEqual(service.receipt(bookID: book.id)?.status, .uncertain)
        XCTAssertTrue(LibraryCloudIDs.connected(service).isEmpty)
        XCTAssertEqual(try Data(contentsOf: input), Data([1, 2, 3]))
    }
    func testMultipartUploadRejectsDuplicateNamesBeforeCreatingPayloadAndStreamsExactOriginalBytes() throws {
        let root = URL.temporaryDirectory.appending(path: UUID().uuidString); try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: root) }
        let input = root.appending(path: "original.mp3"), bytes = Data([1, 2, 3, 4, 5]); try bytes.write(to: input)
        let file = AudiobookshelfUploadInput(url: input, filename: "Original.mp3", mimeType: "audio/mpeg"), payload = root.appending(path: "upload")
        XCTAssertThrowsError(try AudiobookshelfMultipartUpload.write(files: [file, file], libraryID: "lib", folderID: "folder", title: "Original", output: payload, boundary: "Fixture"))
        XCTAssertFalse(FileManager.default.fileExists(atPath: payload.path))
        let size = try AudiobookshelfMultipartUpload.write(files: [file], libraryID: "lib", folderID: "folder", title: "Original", output: payload, boundary: "Fixture")
        let body = try Data(contentsOf: payload)
        XCTAssertEqual(size, Int64(body.count)); XCTAssertNotNil(body.range(of: bytes)); XCTAssertEqual(try Data(contentsOf: input), bytes)
        XCTAssertTrue(String(decoding: body, as: UTF8.self).contains("name=\"file0\"; filename=\"Original.mp3\""))
    }

}
