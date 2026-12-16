import Foundation
import SwiftData
import UIKit
import XCTest
@testable import MyAudiobooks

private final class KoboFixtureSecrets: AccountSecretStore, @unchecked Sendable {
    private let lock = NSLock()
    private var entries: [String: Data] = [:]
    var isEmpty: Bool { lock.withLock { entries.isEmpty } }
    func read(account: String) throws -> Data? { lock.withLock { entries[account] } }
    func write(_ data: Data, account: String) throws { lock.withLock { entries[account] = data } }
    func remove(account: String) throws { lock.withLock { entries[account] = nil } }
}

private actor KoboFixtureHTTP: KoboTransport {
    enum Mode { case normal, pending, foreignPoll, foreignSync, expired, revoked, protected, deniedRedirect }
    private var mode = Mode.normal
    private var user = "one"
    private var generation = 0
    private var hook: (String, @MainActor @Sendable () -> Void)?
    private(set) var requests: [URLRequest] = []
    private var image = Data()

    func configure(_ mode: Mode, user: String = "one") { self.mode = mode; self.user = user }
    func supplyImage(_ data: Data) { image = data }
    func once(at path: String, _ action: @escaping @MainActor @Sendable () -> Void) { hook = (path, action) }

    func send(_ request: URLRequest, limit: Int) async throws -> KoboResponse {
        guard let url = request.url else { throw KoboError.invalid }
        requests.append(request)
        if let (path, action) = hook, path == url.path {
            hook = nil
            await action()
        }
        func reply(_ text: String, _ status: Int = 200) -> KoboResponse {
            KoboResponse(status: status, data: Data(text.utf8))
        }
        switch url.path {
        case "/ActivateOnWeb":
            let poll = mode == .foreignPoll ? "https://other.test/ActivateOnWeb/Poll" : "/NO/en/ActivateOnWeb/Poll?session=fixture-poll"
            return reply(#"<div data-poll-endpoint="\#(poll)"></div><img src="x?y=%26code%3D123456">"#)
        case "/NO/en/ActivateOnWeb/Poll":
            if mode == .pending { return reply(#"{"Status":"Pending"}"#) }
            return reply(#"{"Status":"Complete","RedirectUrl":"kobo://UserAuthenticated?userKey=fixture-key&userId=\#(user)"}"#)
        case "/v1/auth/device":
            return reply(#"{"TokenType":"Bearer","AccessToken":"fixture-access","RefreshToken":"fixture-refresh"}"#)
        case "/v1/auth/refresh":
            mode = .normal
            return reply(#"{"TokenType":"Bearer","AccessToken":"fresh-access","RefreshToken":"fresh-refresh"}"#)
        case "/v1/initialization":
            if mode == .expired { return reply("{}", 401) }
            let host = mode == .foreignSync ? "other.test" : "storeapi.kobo.com"
            return reply(#"{"Resources":{"library_sync":"https://\#(host)/v1/library/sync"}}"#)
        case "/v1/library/sync":
            if request.value(forHTTPHeaderField: "x-kobo-synctoken") == nil {
                generation += 1
                var page = reply("""
                [{"NewEntitlement":{"AudiobookEntitlement":{"Accessibility":"Full","CrossRevisionId":"work"},
                  "AudiobookMetadata":{"RevisionId":"owned-revision","Title":"The River","CoverImageId":"fixture",
                    "ContributorRoles":[{"Role":"Author","Name":"Eva"},{"Role":"Narrator","Name":"Ray"}],
                    "DownloadUrls":[{"DrmType":"None","Url":"https://storedownloads.kobo.com/manifest?ticket=private-\(generation)"}]}}}]
                """)
                page.more = true
                page.syncToken = "fixture-next"
                return page
            }
            return reply(mode == .revoked ? #"[{"DeletedEntitlement":{"Id":"work"}}]"# : "[]")
        case "/manifest":
            if mode == .protected { return reply(#"{"ContentKeys":[]}"#) }
            let destination = mode == .deniedRedirect ? "https://foreign.test" : "https://bucket.s3.eu-west-1.amazonaws.com"
            return KoboResponse(status: 302, data: Data(), location: destination + "/data?X-Amz-Signature=fixture")
        case "/data":
            return reply("""
            {"Spine":[{"Id":"3","FileExtension":"m4b","Url":"https://storedownloads.kobo.com/audio?ticket=private-\(generation)"}],
             "Navigation":[{"PartId":"3","Offset":0,"Title":"The crossing"}]}
            """)
        case "/search": return reply("Checking your browser")
        case "/book-images/fixture/600/600/False/image.jpg": return KoboResponse(status: 200, data: image)
        default: throw KoboError.invalid
        }
    }
}

private final class KoboFixtureTransfers: DownloadTransferring, @unchecked Sendable {
    var onEvent: (@Sendable (DownloadTransferEvent) -> Void)?
    var starts: [(url: URL, token: DownloadToken, policy: DownloadRedirectPolicy)] = []
    func start(url: URL, token: DownloadToken, resumeData: Data?, policy: DownloadRedirectPolicy) -> Int {
        starts.append((url, token, policy))
        return starts.count
    }
    func cancel(id: Int) {
        guard starts.indices.contains(id - 1) else { return }
        onEvent?(.failed(starts[id - 1].token, cancelled: true, resumeData: nil))
    }
    func invalidate() {}
}

@MainActor private final class KoboFixtureNetwork: DownloadNetworkWatching {
    let snapshot = DownloadNetworkSnapshot(satisfied: true, expensive: false, constrained: false)
    var onChange: ((DownloadNetworkSnapshot) -> Void)?
}

@MainActor private final class KoboFixture {
    let suite = "KoboTests-" + UUID().uuidString
    let root = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString, directoryHint: .isDirectory)
    let secrets = KoboFixtureSecrets()
    let http = KoboFixtureHTTP()
    let transfers = KoboFixtureTransfers()
    let cache: KoboCoverCache
    let defaults: UserDefaults
    let provider: KoboProvider
    let library: LibraryStore
    let downloads: DownloadStore

    init() throws {
        guard let preferences = UserDefaults(suiteName: suite) else { throw KoboError.invalid }
        defaults = preferences
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let container = try ModelContainer(for: schema, migrationPlan: LibraryMigrationPlan.self,
                                          configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        library = try LibraryStore(container: container, audioRoot: root.appending(path: "Audio"))
        cache = KoboCoverCache(root: root.appending(path: "Artwork"))
        provider = KoboProvider(defaults: defaults, secrets: secrets, transport: http, covers: cache)
        downloads = DownloadStore(library: library, defaults: defaults, rootURL: root.appending(path: "Downloads"),
                                  transport: transfers, observeSuspension: false,
                                  networkPolicy: DownloadNetworkPolicy(library: library, watcher: KoboFixtureNetwork()),
                                  directSecrets: secrets)
        provider.connectDownloads(downloads, store: library)
        downloads.resolve = { [provider] job in
            guard let plan = try await provider.refreshDownload(job) else { throw KoboError.noRecording }
            return plan
        }
    }

    func connect(user: String = "one") async throws -> SourceBook {
        await http.configure(.normal, user: user)
        await provider.beginActivation()
        await provider.checkActivation()
        return try XCTUnwrap(provider.books.first)
    }

    func saved(source: String = "other", revision: String = "saved") throws -> LibraryBook {
        try library.saveCatalogBook(sourceID: source, sourceBookID: revision, title: "The River", author: "Eva",
                                    summary: "Keep this description", coverURL: "file:///custom.jpg", series: nil,
                                    narrator: "Original narrator", releaseDate: nil, durationSeconds: 0, sizeBytes: 0)
    }

    func cleanup() {
        provider.disconnect()
        defaults.removePersistentDomain(forName: suite)
        try? FileManager.default.removeItem(at: root)
    }
}

@MainActor final class KoboProviderTests: XCTestCase {
    func testActivationIdentityIsDataOnlyAndRejectsAmbiguousCredentials() throws {
        let identity = try KoboAccount.activationIdentity("kobo://UserAuthenticated?userKey=fixture%20key&userId=test")
        XCTAssertEqual(identity.key, "fixture key")
        XCTAssertEqual(identity.userID, "test")
        for bad in ["/callback?userKey=a&%75serKey=b", "/callback?userKey=", "/callback?userKey=%0A",
                    "/callback?userKey=%ZZ", "/callback?other=a", "/callback?userKey=a&userId=x&userId=y"] {
            XCTAssertThrowsError(try KoboAccount.activationIdentity(bad))
        }
    }

    func testActivationPendingRefreshPagingAndDisconnectLeaveNoPrivateCatalogState() async throws {
        let f = try KoboFixture()
        defer { f.cleanup() }
        await f.http.configure(.pending)
        await f.provider.beginActivation()
        XCTAssertEqual(f.provider.account.code, "123456")
        await f.provider.checkActivation()
        XCTAssertFalse(f.provider.account.connected)
        XCTAssertTrue(f.secrets.isEmpty)
        await f.http.configure(.expired)
        await f.provider.checkActivation()
        XCTAssertTrue(f.provider.account.connected)
        XCTAssertNil(f.provider.account.code)
        let book = try XCTUnwrap(f.provider.books.first)
        XCTAssertEqual(f.provider.ownership(of: book), .exact(book))
        let offlineMatches = try await f.provider.search("the river")
        XCTAssertEqual(offlineMatches.map(\.bookID), ["owned-revision"])
        let requests = await f.http.requests
        XCTAssertEqual(requests.filter { $0.url?.path == "/v1/auth/refresh" }.count, 1)
        let pages = requests.filter { $0.url?.path == "/v1/library/sync" }
        XCTAssertEqual(pages.count, 2)
        XCTAssertEqual(pages.last?.value(forHTTPHeaderField: "x-kobo-synctoken"), "fixture-next")
        XCTAssertEqual(pages.first?.value(forHTTPHeaderField: "Authorization"), "Bearer fresh-access")
        XCTAssertTrue(requests.filter { $0.url?.host != "storeapi.kobo.com" }.allSatisfy { $0.value(forHTTPHeaderField: "Authorization") == nil })
        let preferences = String(describing: f.defaults.persistentDomain(forName: f.suite))
        for value in ["fixture-access", "fresh-access", "fresh-refresh", "fixture-poll", "private-", "fixture-key"] {
            XCTAssertFalse(preferences.contains(value))
        }
        let restored = KoboProvider(defaults: f.defaults, secrets: f.secrets, transport: f.http, covers: f.cache)
        XCTAssertEqual(restored.account.scope, f.provider.account.scope)
        f.provider.disconnect()
        XCTAssertTrue(f.secrets.isEmpty)
        XCTAssertTrue(f.provider.books.isEmpty)
        XCTAssertEqual(f.provider.ownership(of: book), .signedOut)
    }

    func testForeignEndpointsAndLateRefreshCannotExportOrRestoreAuthorization() async throws {
        let f = try KoboFixture()
        defer { f.cleanup() }
        await f.http.configure(.foreignPoll)
        await f.provider.beginActivation()
        XCTAssertNil(f.provider.account.code)
        await f.http.configure(.foreignSync)
        await f.provider.beginActivation()
        await f.provider.checkActivation()
        XCTAssertTrue(f.provider.books.isEmpty)
        XCTAssertNotNil(f.provider.syncError)
        let requests = await f.http.requests
        XCTAssertFalse(requests.contains { $0.url?.host == "other.test" })
        await f.http.configure(.expired)
        await f.http.once(at: "/v1/auth/refresh") { f.provider.disconnect() }
        await f.provider.sync()
        XCTAssertTrue(f.secrets.isEmpty)
        XCTAssertFalse(f.provider.account.connected)
        XCTAssertTrue(f.provider.books.isEmpty)
    }

    func testRetryRevalidatesSameAccountAndPublishesHumanTitlesToOriginalSavedRecord() async throws {
        let f = try KoboFixture()
        defer { f.cleanup() }
        let book = try await f.connect()
        let saved = try f.saved()
        saved.positionSeconds = 0.1
        saved.finished = true
        try f.library.context.save()
        let jobID = try await f.provider.enqueue(book, targetBookID: saved.id)
        let first = try XCTUnwrap(f.transfers.starts.first)
        XCTAssertEqual(first.policy.nativeSourceID, "kobo")
        let job = try XCTUnwrap(f.downloads.jobs.first)
        XCTAssertEqual(job.bookID, saved.id)
        XCTAssertEqual(job.sourceBookID, "owned-revision")
        XCTAssertEqual(job.descriptors.first?.title, "The crossing")
        let ledger = try Data(contentsOf: f.root.appending(path: "Downloads/jobs.json"))
        let serialized = String(decoding: ledger, as: UTF8.self)
        for value in ["https:", "private-", "fixture-key", "fixture-access", "fixture-refresh", "X-Amz-Signature", "fixture-poll"] {
            XCTAssertFalse(serialized.contains(value))
        }
        let requests = await f.http.requests
        XCTAssertEqual(requests.first { $0.url?.path == "/manifest" }?.value(forHTTPHeaderField: "Authorization"), "Bearer fixture-access")
        XCTAssertNil(requests.first { $0.url?.path == "/data" }?.value(forHTTPHeaderField: "Authorization"))
        f.provider.disconnect()
        XCTAssertEqual(f.downloads.jobs.first?.state, .paused)
        _ = try await f.connect(user: "two")
        do { _ = try await f.provider.refreshDownload(job); XCTFail("A different account must not resume this purchase") }
        catch { XCTAssertEqual(error as? KoboError, .accountChanged) }
        f.provider.disconnect()
        _ = try await f.connect()
        await f.downloads.retry(id: jobID)
        let second = try XCTUnwrap(f.transfers.starts.last)
        XCTAssertNotEqual(first.url, second.url)
        let bundle = Bundle(for: Self.self)
        let tone = try XCTUnwrap(bundle.url(forResource: "tone", withExtension: "m4b", subdirectory: "Playback")
                                ?? bundle.url(forResource: "tone", withExtension: "m4b"))
        let inbox = f.downloads.inbox.appending(path: UUID().uuidString + ".m4b")
        try FileManager.default.copyItem(at: tone, to: inbox)
        f.transfers.onEvent?(.finished(second.token, file: inbox))
        let until = ContinuousClock.now.advanced(by: .seconds(5))
        while f.downloads.jobs.first?.state != .ready && ContinuousClock.now < until { try await Task.sleep(for: .milliseconds(10)) }
        XCTAssertEqual(f.downloads.jobs.first?.state, .ready)
        XCTAssertTrue(f.library.hasAudio(saved))
        XCTAssertEqual(saved.tracks.map(\.title), ["The crossing"])
        XCTAssertEqual(saved.coverURL, "file:///custom.jpg")
        XCTAssertEqual(saved.narrator, "Original narrator")
        XCTAssertEqual(saved.summary, "Keep this description")
        XCTAssertEqual(saved.positionSeconds, 0.1, accuracy: 0.001)
        XCTAssertTrue(saved.finished)
        XCTAssertEqual(f.library.books.count, 1)
        f.provider.disconnect()
        XCTAssertTrue(f.library.hasAudio(saved))
    }

    func testLocalFilesCopyRequiresCurrentOwnedUnprotectedReceiptAndStagesOnlyAudio() async throws {
        let f = try KoboFixture()
        defer { f.cleanup() }
        let owned = try await f.connect()
        let saved = try f.saved()
        let jobID = try await f.provider.enqueue(owned, targetBookID: saved.id)
        XCTAssertThrowsError(try f.provider.localCopy(for: owned, savedID: saved.id))
        let transfer = try XCTUnwrap(f.transfers.starts.first)
        let bundle = Bundle(for: Self.self)
        let tone = try XCTUnwrap(bundle.url(forResource: "tone", withExtension: "m4b", subdirectory: "Playback")
                                ?? bundle.url(forResource: "tone", withExtension: "m4b"))
        let inbox = f.downloads.inbox.appending(path: UUID().uuidString + ".m4b")
        try FileManager.default.copyItem(at: tone, to: inbox)
        f.transfers.onEvent?(.finished(transfer.token, file: inbox))
        let deadline = ContinuousClock.now.advanced(by: .seconds(5))
        while f.downloads.jobs.first?.state != .ready && ContinuousClock.now < deadline {
            try await Task.sleep(for: .milliseconds(10))
        }
        var receipt = try XCTUnwrap(f.provider.copyReceipt(for: owned, saved: saved))
        try f.library.reload()
        let reopened = try XCTUnwrap(f.provider.savedBook(revision: owned.bookID, targetBookID: saved.id))
        XCTAssertEqual(f.provider.copyReceipt(for: owned, saved: reopened)?.id, jobID)
        XCTAssertEqual(f.provider.savedBook(revision: owned.bookID)?.id, saved.id)
        XCTAssertNil(f.provider.copyReceipt(for: reopened.sourceSeed, saved: reopened))
        var changed = reopened.tracks
        changed[0].originalFilename = "personal.m4b"
        XCTAssertFalse(KoboLocalCopy.eligibleTracks(changed, descriptors: receipt.descriptors))
        XCTAssertFalse(KoboLocalCopy.eligibleTracks([], descriptors: []))
        let source = try XCTUnwrap(f.library.urls(for: saved).first)
        let custom = source.deletingLastPathComponent().appending(path: "private.jpg")
        try Data("unrelated cover".utf8).write(to: custom)
        let request = try f.provider.localCopy(for: owned, savedID: saved.id)
        let draft = try await request.prepare { index, count in
            XCTAssertEqual(index, 1)
            XCTAssertEqual(count, 1)
        }
        defer { draft.discard() }
        XCTAssertEqual(try FileManager.default.contentsOfDirectory(atPath: draft.folder.path), ["00001.m4b"])
        XCTAssertEqual(try Data(contentsOf: draft.folder.appending(path: "00001.m4b")), try Data(contentsOf: tone))
        draft.discard()
        XCTAssertFalse(FileManager.default.fileExists(atPath: draft.folder.path))
        // Dismissing the originating view releases its draft even if a Files
        // callback never ran. Do not erase a directory moved into its place.
        var abandoned: KoboCopyDraft? = try await request.prepare { _, _ in }
        let abandonedFolder = try XCTUnwrap(abandoned?.folder)
        abandoned = nil
        XCTAssertFalse(FileManager.default.fileExists(atPath: abandonedFolder.path))
        let stale = try await request.prepare { _, _ in }
        let movedDraft = f.root.appending(path: "moved-draft", directoryHint: .isDirectory)
        try FileManager.default.moveItem(at: stale.folder, to: movedDraft)
        try FileManager.default.createDirectory(at: stale.folder, withIntermediateDirectories: false)
        defer { try? FileManager.default.removeItem(at: stale.folder) }
        let other = stale.folder.appending(path: "keep-me")
        try Data("replacement".utf8).write(to: other)
        stale.discard()
        XCTAssertEqual(try Data(contentsOf: other), Data("replacement".utf8))
        XCTAssertTrue(FileManager.default.fileExists(atPath: custom.path))
        XCTAssertEqual(try Data(contentsOf: source), try Data(contentsOf: tone))
        XCTAssertEqual(f.downloads.jobs.map(\.id), [jobID])
        XCTAssertEqual(f.library.books.map(\.id), [saved.id])
        XCTAssertEqual(f.transfers.starts.count, 1)
        receipt.descriptors[0].protectionKind = "aax"
        XCTAssertThrowsError(try KoboLocalCopy(job: receipt, saved: saved, library: f.library,
                                               accountGeneration: f.provider.account.generation))
        f.library.didRemoveLibraryData()
        XCTAssertNotEqual(try f.provider.localCopy(for: owned, savedID: saved.id), request)
        let cancelled = Task {
            withUnsafeCurrentTask { $0?.cancel() }
            return try await request.prepare { _, _ in }
        }
        do {
            let copy = try await cancelled.value
            copy.discard()
            XCTFail("Cancellation cannot produce an exportable folder")
        } catch is CancellationError {}
        // Even a matching size must not permit links to other files.
        let moved = f.root.appending(path: "retained.m4b")
        try FileManager.default.moveItem(at: source, to: moved)
        try FileManager.default.createSymbolicLink(at: source, withDestinationURL: moved)
        XCTAssertThrowsError(try f.provider.localCopy(for: owned, savedID: saved.id))
        do {
            let copy = try await request.prepare { _, _ in }
            copy.discard()
            XCTFail("A changed file must invalidate an in-progress snapshot")
        } catch { XCTAssertEqual(error as? KoboCopyError, .unavailable) }
        try FileManager.default.removeItem(at: source)
        try FileManager.default.moveItem(at: moved, to: source)
        f.provider.disconnect()
        XCTAssertThrowsError(try f.provider.localCopy(for: owned, savedID: saved.id))
        _ = try await f.connect(user: "two")
        XCTAssertThrowsError(try f.provider.localCopy(for: owned, savedID: saved.id))
    }

    func testStaleRemovedProtectedAndRevokedSelectionsCannotEnqueue() async throws {
        let f = try KoboFixture()
        defer { f.cleanup() }
        let book = try await f.connect()
        for mode in [KoboFixtureHTTP.Mode.protected, .deniedRedirect, .revoked] {
            await f.http.configure(mode)
            do { try await f.provider.enqueue(book, targetBookID: nil); XCTFail("Unsupported delivery reached the queue") }
            catch { XCTAssertTrue(error is KoboError) }
        }
        await f.http.configure(.normal)
        await f.http.once(at: "/data") { f.library.didRemoveLibraryData() }
        do { try await f.provider.enqueue(book, targetBookID: nil); XCTFail("Removal must invalidate in-flight acquisition") }
        catch { XCTAssertTrue(error is CancellationError) }
        XCTAssertTrue(f.library.books.isEmpty)
        let saved = try f.saved()
        await f.http.once(at: "/data") { try? f.library.remove(saved, deleteAudio: false) }
        do { try await f.provider.enqueue(book, targetBookID: saved.id); XCTFail("Removed targets must not be recreated") }
        catch { XCTAssertTrue(error is LibraryError) }
        let requests = await f.http.requests
        XCTAssertFalse(requests.contains { $0.url?.host == "foreign.test" })
        XCTAssertTrue(f.library.books.isEmpty)
        XCTAssertTrue(f.downloads.jobs.isEmpty)
    }

    func testRestoredTrackMetadataCanDownloadButPartialAndUnreadableRecordsStayProtected() async throws {
        let f = try KoboFixture()
        defer { f.cleanup() }
        let book = try await f.connect()
        let target = try f.saved()
        let placeholder = AudioTrack(filename: "", title: "Original label", duration: 30)
        target.positionSeconds = 8
        target.tracks = [placeholder, AudioTrack(filename: "remaining.m4b", title: "Second", duration: 60)]
        try f.library.context.save()
        do { try await f.provider.enqueue(book, targetBookID: target.id); XCTFail("Partially attached audio must stay intact") }
        catch { XCTAssertEqual(error as? KoboError, .existingAudio) }
        target.tracksData = Data([0xff])
        try f.library.context.save()
        do { try await f.provider.enqueue(book, targetBookID: target.id); XCTFail("Corrupt tracks are not evidence of empty audio") }
        catch { XCTAssertEqual(error as? KoboError, .existingAudio) }
        XCTAssertTrue(f.downloads.jobs.isEmpty)
        target.tracks = [placeholder]
        try f.library.context.save()
        try await f.provider.enqueue(book, targetBookID: target.id)
        XCTAssertEqual(f.downloads.jobs.first?.bookID, target.id)
        XCTAssertEqual(target.tracks, [placeholder])
        XCTAssertEqual(target.positionSeconds, 8)
    }

    func testRepairUsesMatchingRevisionOnlyAndCachesOfflineImageWithoutMutatingPlayback() async throws {
        let f = try KoboFixture()
        defer { f.cleanup() }
        let exact = try f.saved(source: "kobo", revision: "owned-revision")
        let other = try f.saved()
        let track = AudioTrack(filename: "01.m4a", title: "001 - 00001.m4a", duration: 90, originalFilename: "00001.m4a", sizeBytes: 150)
        exact.coverURL = nil
        exact.tracks = [track]
        exact.positionSeconds = 34
        exact.finished = true
        other.tracks = [track]
        try f.library.context.save()
        let image = UIGraphicsImageRenderer(size: CGSize(width: 16, height: 16)).pngData { context in
            UIColor.red.setFill()
            context.fill(CGRect(x: 0, y: 0, width: 16, height: 16))
        }
        await f.http.supplyImage(image)
        let owned = try await f.connect()
        let cover = try XCTUnwrap(owned.coverURL.flatMap(URL.init(string:)))
        let until = ContinuousClock.now.advanced(by: .seconds(3))
        while exact.tracks.first?.title != "The crossing" && ContinuousClock.now < until { try await Task.sleep(for: .milliseconds(10)) }
        XCTAssertEqual(exact.coverURL, owned.coverURL)
        XCTAssertEqual(f.cache.data(for: cover), image)
        XCTAssertEqual(exact.tracks.first?.title, "The crossing")
        XCTAssertEqual(exact.tracks.first?.filename, track.filename)
        XCTAssertEqual(exact.positionSeconds, 34)
        XCTAssertTrue(exact.finished)
        XCTAssertEqual(other.tracks, [track])
        XCTAssertEqual(other.coverURL, "file:///custom.jpg")
        do { try await f.provider.enqueue(owned, targetBookID: exact.id); XCTFail("Existing tracks cannot be replaced") }
        catch { XCTAssertEqual(error as? KoboError, .existingAudio) }
    }
}
