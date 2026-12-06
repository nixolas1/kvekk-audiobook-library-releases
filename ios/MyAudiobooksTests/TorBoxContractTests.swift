import XCTest
@testable import MyAudiobooks

private actor TorBoxContractTransport: TorBoxHTTPTransport {
    var replies: [String]
    var last: URLRequest?
    init(_ replies: [String]) { self.replies = replies }
    func send(_ request: URLRequest) async throws -> TorBoxHTTPResponse {
        last = request
        guard !replies.isEmpty else { throw TorBoxError.network }
        return TorBoxHTTPResponse(status: 200, retryAfter: nil, body: Data(replies.removeFirst().utf8))
    }
    func request() -> URLRequest? { last }
}
private final class TorBoxContractSecrets: AccountSecretStore, @unchecked Sendable {
    private let lock = NSLock(); private var values: [String: Data] = [:]
    func read(account: String) throws -> Data? { lock.withLock { values[account] } }
    func write(_ data: Data, account: String) throws { lock.withLock { values[account] = data } }
    func remove(account: String) throws { lock.withLock { _ = values.removeValue(forKey: account) } }
}
@MainActor final class TorBoxContractTests: XCTestCase {
    func testBase32AndHexMagnetsCanonicalizeThroughCreateAndDurableReference() async throws {
        let transport = TorBoxContractTransport([#"{"success":true,"data":{"id":1}}"#, #"{"success":true,"data":{"torrent_id":4242}}"#])
        let suite = "torbox-contract-" + UUID().uuidString, defaults = UserDefaults(suiteName: suite)!
        defer { defaults.removePersistentDomain(forName: suite) }
        let account = TorBoxAccountService(secrets: TorBoxContractSecrets(), defaults: defaults, api: TorBoxAPI(transport: transport))
        try await account.signIn(apiKey: "synthetic-key")
        let reference = try await account.create(magnet: "magnet:?xt=urn:btih:" + String(repeating: "A", count: 32))
        XCTAssertEqual(reference.infoHash, try TorBoxAccountService.infoHash("magnet:?xt=urn:btih:" + String(repeating: "0", count: 40)))
        let acquisition = TorBoxAcquisitionReference(remote: reference, selected: [TorBoxFileReference(id: 2, sourcePath: "Chapter2.mp3", expectedBytes: 100)])
        let reconstructed = try JSONDecoder().decode(TorBoxAcquisitionReference.self, from: JSONEncoder().encode(acquisition))
        try reconstructed.validateStructure(); XCTAssertEqual(reconstructed, acquisition)
    }
    func testPositiveTorrentIDWinsOverQueuedID() async throws {
        let transport = TorBoxContractTransport([#"{"success":true,"data":{"torrent_id":4242,"queued_id":9}}"#])
        let id = try await TorBoxAPI(transport: transport).create(magnet: "magnet:?xt=urn:btih:" + String(repeating: "a", count: 40), secret: TorBoxSecret("synthetic-key"))
        XCTAssertEqual(id, 4242)
    }
    func testLiteralPlusInTokenIsPercentEncodedInDownloadQuery() async throws {
        let transport = TorBoxContractTransport([#"{"success":true,"data":"https://download.torbox.app/audio.mp3"}"#])
        _ = try await TorBoxAPI(transport: transport).download(remoteID: 4242, fileID: 2, secret: TorBoxSecret("synthetic+key"))
        let request = await transport.request(), url = try XCTUnwrap(request?.url)
        XCTAssertTrue(url.absoluteString.contains("token=synthetic%2Bkey"))
        XCTAssertFalse(url.absoluteString.contains("token=synthetic+key"))
    }
    func testUserVerificationRejectsScalarData() async throws {
        let transport = TorBoxContractTransport([#"{"success":true,"data":"not an account object"}"#])
        do { try await TorBoxAPI(transport: transport).verify(secret: TorBoxSecret("synthetic-key")); XCTFail("Expected strict account shape") }
        catch { XCTAssertEqual(error as? TorBoxError, .malformedResponse) }
    }
}
