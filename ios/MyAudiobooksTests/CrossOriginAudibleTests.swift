import SwiftData
import XCTest
@testable import MyAudiobooks

private final class CrossOriginSecrets: AccountSecretStore, @unchecked Sendable {
    var data: Data?
    func read(account: String) throws -> Data? { account == "audible.us" ? data : nil }
    func write(_ data: Data, account: String) throws { self.data = data }
    func remove(account: String) throws { data = nil }
}
private actor CrossOriginAudibleTransport: AudibleTransport {
    private(set) var paths: [String] = []
    func send(_ request: URLRequest) async throws -> AudibleHTTPResponse {
        let path = request.url!.path; paths.append(path)
        let json: [String: Any]
        if path == "/1.0/library" {
            json = ["items": [["asin": "B000000001", "title": "Dune", "authors": [["name": "Frank Herbert"]]]]]
        } else if path.hasSuffix("/metadata") { json = ["content_metadata": ["chapter_info": ["chapters": []]]] }
        else if path == "/1.0/content/B000000001/licenserequest" {
            json = ["content_license": ["asin": "B000000001", "status_code": "Granted", "drm_type": "Mpeg",
                "content_metadata": ["content_reference": ["content_format": "MP3"], "content_url": ["offline_url": "https://audio.example.org/original.mp3"]]]]
        } else { throw AudibleError.http(599) }
        return AudibleHTTPResponse(status: 200, data: try JSONSerialization.data(withJSONObject: json))
    }
}

private final class CrossOriginTransfer: DownloadTransferring, @unchecked Sendable {
    var onEvent: (@Sendable (DownloadTransferEvent) -> Void)?
    func start(url: URL, token: DownloadToken, resumeData: Data?, policy: DownloadRedirectPolicy) -> Int { 1 }
    func cancel(id: Int) {}
    func invalidate() {}
}

@MainActor final class CrossOriginAudibleTests: XCTestCase {
    private func account(_ transport: CrossOriginAudibleTransport) throws -> AudibleAccountService {
        let url = try XCTUnwrap(Bundle(for: Self.self).url(forResource: "audible-balanced-signing", withExtension: "json"))
        let value = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(contentsOf: url)) as? [String: Any])
        let credentials = AudibleCredentials(marketID: "us", adpToken: value["adp_token"] as! String,
            privateKeyPEM: value["device_private_key"] as! String, accessToken: "synthetic", refreshToken: "synthetic", expiresAt: .distantFuture,
            deviceSerial: "0123456789ABCDEF", deviceType: AudibleProtocol.deviceType, customerID: "synthetic")
        let secrets = CrossOriginSecrets(); secrets.data = try JSONEncoder().encode(credentials)
        let suite = "cross-origin-audible." + UUID().uuidString, defaults = UserDefaults(suiteName: suite)!
        addTeardownBlock { defaults.removePersistentDomain(forName: suite) }
        return AudibleAccountService(defaults: defaults, secretStore: secrets, transport: transport)
    }
    private func offer(id: String = "B000000001", market: String = "us") -> SourceBook {
        var book = SourceBook(sourceID: "audible", bookID: id, title: "Dune", author: "Frank Herbert", summary: "Audible description", coverURL: nil,
            series: nil, narrator: "Audible reader", releaseDate: nil, durationSeconds: 900, sizeBytes: 0, price: nil, availability: nil, tags: [])
        book.sourceMarketplace = market; return book
    }
    func testOwnedAudibleOfferCanResolveForABBTargetWithoutChangingSavedIdentity() async throws {
        let transport = CrossOriginAudibleTransport(), account = try account(transport)
        try await account.refreshLibrary()
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let container = try ModelContainer(for: schema, migrationPlan: LibraryMigrationPlan.self,
            configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        let root = URL.temporaryDirectory.appending(path: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let store = try LibraryStore(container: container, audioRoot: root)
        let saved = try store.saveCatalogBook(sourceID: "audiobookbay", sourceBookID: "/abss/dune/", title: "Dune", author: "Frank Herbert",
            summary: "Saved description", coverURL: nil, series: nil, narrator: "Saved reader", releaseDate: nil, durationSeconds: 50, sizeBytes: 0)
        saved.positionSeconds = 12
        let target = try store.acquisitionTarget(for: offer(), targetBookID: saved.id)
        let plan = try await AudibleDownloadAdapter.plan(offer: offer(), account: account)
        XCTAssertEqual(plan.files.first?.filename, "B000000001.mp3")
        XCTAssertEqual(target.id, saved.id); XCTAssertEqual(store.books.count, 1)
        XCTAssertEqual(saved.sourceID, "audiobookbay"); XCTAssertEqual(saved.sourceBookID, "/abss/dune/")
        XCTAssertEqual(saved.positionSeconds, 12); XCTAssertEqual(saved.narrator, "Saved reader")
        let paths = await transport.paths
        XCTAssertTrue(paths.contains("/1.0/content/B000000001/licenserequest"))
    }
    func testPersistedAudibleSelectionRetriesSelectedASINInsteadOfABBOrigin() async throws {
        let transport = CrossOriginAudibleTransport(), account = try account(transport)
        try await account.refreshLibrary()
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let container = try ModelContainer(for: schema, migrationPlan: LibraryMigrationPlan.self,
            configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        let root = URL.temporaryDirectory.appending(path: UUID().uuidString), suite = "audible-retry." + UUID().uuidString
        let defaults = UserDefaults(suiteName: suite)!
        defer { defaults.removePersistentDomain(forName: suite); try? FileManager.default.removeItem(at: root) }
        let library = try LibraryStore(container: container, audioRoot: root.appending(path: "Audio"))
        let saved = try library.saveCatalogBook(sourceID: "audiobookbay", sourceBookID: "/abss/dune/", title: "Dune", author: "Frank Herbert",
            summary: "", coverURL: nil, series: nil, narrator: nil, releaseDate: nil, durationSeconds: 0, sizeBytes: 0)
        let selected = offer(), plan = try await AudibleDownloadAdapter.plan(offer: selected, account: account)
        let original = DownloadStore(library: library, defaults: defaults, rootURL: root.appending(path: "Downloads"), transport: CrossOriginTransfer(), observeSuspension: false)
        let id = try original.enqueue(bookID: saved.id, title: saved.title, files: plan.files, allowedHosts: plan.allowedHosts, acquisitionBook: selected)
        original.pause(id: id)
        let restored = DownloadStore(library: library, defaults: defaults, rootURL: original.root, transport: CrossOriginTransfer(), observeSuspension: false)
        restored.resolve = { job in
            XCTAssertEqual(job.sourceID, "audible"); XCTAssertEqual(job.sourceBookID, "B000000001")
            let recording = try XCTUnwrap(job.acquisitionBook)
            XCTAssertEqual(recording.sourceMarketplace, "us")
            return try await AudibleDownloadAdapter.plan(offer: recording, account: account)
        }
        await restored.retry(id: id)
        XCTAssertEqual(restored.jobs.first?.state, .downloading)
        XCTAssertEqual(restored.jobs.first?.bookID, saved.id)
        XCTAssertEqual(saved.sourceID, "audiobookbay")
        let paths = await transport.paths
        XCTAssertEqual(paths.filter { $0 == "/1.0/content/B000000001/licenserequest" }.count, 2)
        restored.cancel(id: id)
    }
    func testUnownedOrOtherMarketplaceOfferRejectsBeforeLicenseRequests() async throws {
        let transport = CrossOriginAudibleTransport(), account = try account(transport)
        try await account.refreshLibrary()
        for book in [offer(id: "B000000002"), offer(market: "uk")] {
            do { _ = try await AudibleDownloadAdapter.plan(offer: book, account: account); XCTFail("Unconfirmed recording must reject") } catch {}
        }
        let paths = await transport.paths
        XCTAssertEqual(paths, ["/1.0/library"])
    }
}
