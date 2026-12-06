import XCTest
@testable import MyAudiobooks

private actor TorBoxFixtureTransport: TorBoxHTTPTransport {
    var responses: [TorBoxHTTPResponse]
    var requests: [URLRequest] = []
    init(_ strings: [String], status: Int = 200) {
        responses = strings.map { TorBoxHTTPResponse(status: status, retryAfter: nil, body: Data($0.utf8)) }
    }
    func send(_ request: URLRequest) async throws -> TorBoxHTTPResponse {
        requests.append(request)
        guard !responses.isEmpty else { throw TorBoxError.network }
        return responses.removeFirst()
    }
    func count() -> Int { requests.count }
    func first() -> URLRequest? { requests.first }
}
final class TorBoxTests: XCTestCase {
    private let token = try! TorBoxSecret("synthetic-api-key")
    func testFixedHostCreateIsSingleExplicitPOSTAndNeverIncludesKeyInForm() async throws {
        let transport = TorBoxFixtureTransport([#"{"success":true,"data":{"torrent_id":4242}}"#])
        let api = TorBoxAPI(transport: transport)
        let id = try await api.create(magnet: "magnet:?xt=urn:btih:" + String(repeating: "a", count: 40), secret: token)
        XCTAssertEqual(id, 4242)
        let count = await transport.count(); XCTAssertEqual(count, 1)
        let first = await transport.first()
        let request = try XCTUnwrap(first)
        XCTAssertEqual(request.url?.host, "api.torbox.app")
        XCTAssertEqual(request.httpMethod, "POST")
        XCTAssertEqual(request.value(forHTTPHeaderField: "Authorization"), "Bearer " + token.value)
        XCTAssertFalse(String(data: request.httpBody ?? Data(), encoding: .utf8)?.contains(token.value) ?? true)
    }
    func testAmbiguousCreationIsNotAutomaticallyReplayed() async throws {
        let transport = TorBoxFixtureTransport([])
        do {
            _ = try await TorBoxAPI(transport: transport).create(magnet: "magnet:?xt=urn:btih:" + String(repeating: "a", count: 40), secret: token)
            XCTFail("Expected sanitized failure")
        } catch { XCTAssertEqual(error as? TorBoxError, .network) }
        let count = await transport.count(); XCTAssertEqual(count, 1)
    }
    func testStatusMatchesRemoteIdentityAndNaturalChapterOrder() async throws {
        let json = #"{"success":true,"data":[{"id":5,"files":[]},{"id":4242,"name":"Book","size":300,"progress":0.5,"download_finished":true,"download_present":true,"files":[{"id":10,"name":"Disc1/Chapter10.mp3","size":200},{"id":2,"name":"Disc1/Chapter2.mp3","size":100}]}]}"#
        let value = try await TorBoxAPI(transport: TorBoxFixtureTransport([json])).status(remoteID: 4242, secret: token)
        XCTAssertEqual(value.files.map(\.id), [2, 10]); XCTAssertTrue(value.ready)
        XCTAssertEqual(value.downloadedBytes, 150)
    }
    func testWrongRemoteIDAndBooleanFileIDAreRejected() async throws {
        for json in [#"{"success":true,"data":[{"id":5}]}"#,
                     #"{"success":true,"data":{"id":4242,"files":[{"id":true,"name":"a.mp3","size":20}]}}"#] {
            do { _ = try await TorBoxAPI(transport: TorBoxFixtureTransport([json])).status(remoteID: 4242, secret: token); XCTFail("Expected strict identity") }
            catch { XCTAssertEqual(error as? TorBoxError, .malformedResponse) }
        }
    }
    func testServerErrorDetailCannotExposeCredential() async throws {
        let json = "{\"success\":false,\"error\":\"BAD_TOKEN\",\"detail\":\"\(token.value)\"}"
        do { try await TorBoxAPI(transport: TorBoxFixtureTransport([json])).verify(secret: token); XCTFail("Expected auth failure") }
        catch { XCTAssertEqual(error as? TorBoxError, .authentication); XCTAssertFalse(error.localizedDescription.contains(token.value)) }
    }
    func testSecretBearingInitialAndRedirectLinksStayOnOfficialDomains() throws {
        try TorBoxLinkPolicy.validate(URL(string: "https://a.tb-cdn.cx/a?token=" + token.value)!, secret: token)
        XCTAssertThrowsError(try TorBoxLinkPolicy.validate(URL(string: "https://example.org/a?token=" + token.value)!, secret: token))
        XCTAssertThrowsError(try TorBoxLinkPolicy.validate(URL(string: "https://tb-cdn.cx.evil.org/a?token=" + token.value)!, secret: token))
        XCTAssertThrowsError(try TorBoxLinkPolicy.validate(URL(string: "https://127.0.0.1/a")!, secret: token))
        XCTAssertFalse(String(describing: TorBoxDownloadLink(url: URL(string: "https://a.tb-cdn.cx/?token=" + token.value)!, secret: token)).contains(token.value))
    }
}

private final class TorBoxMemorySecrets: AccountSecretStore, @unchecked Sendable {
    private let lock = NSLock()
    private var values: [String: Data] = [:]
    func read(account: String) throws -> Data? { lock.withLock { values[account] } }
    func write(_ data: Data, account: String) throws { lock.withLock { values[account] = data } }
    func remove(account: String) throws { lock.withLock { _ = values.removeValue(forKey: account) } }
}
private actor TorBoxAccountFixture: TorBoxServing {
    var held: CheckedContinuation<TorBoxStatus, Error>?
    var didStart = false
    func verify(secret: TorBoxSecret) async throws {}
    func create(magnet: String, secret: TorBoxSecret) async throws -> Int64 { 4242 }
    func status(remoteID: Int64, secret: TorBoxSecret) async throws -> TorBoxStatus {
        didStart = true
        return try await withCheckedThrowingContinuation { held = $0 }
    }
    func started() -> Bool { didStart }
    func finish() {
        held?.resume(returning: TorBoxStatus(remoteID: 4242, name: "Book", files: [], ready: false, downloadedBytes: 0, totalBytes: 0)); held = nil
    }
    func download(remoteID: Int64, fileID: Int64, secret: TorBoxSecret) async throws -> TorBoxDownloadLink {
        TorBoxDownloadLink(url: URL(string: "https://download.torbox.app/a.mp3")!, secret: secret)
    }
}
@MainActor final class TorBoxAccountTests: XCTestCase {
    func testAccountReplacementRejectsOutstandingOldTransferAndPreservesNewKey() async throws {
        let defaults = UserDefaults(suiteName: "torbox-test-" + UUID().uuidString)!
        let secrets = TorBoxMemorySecrets(), api = TorBoxAccountFixture()
        let service = TorBoxAccountService(secrets: secrets, defaults: defaults, api: api)
        var changes = 0; service.onAccountChanged = { changes += 1 }
        try await service.signIn(apiKey: "synthetic-first-key")
        let oldScope = try XCTUnwrap(service.accountScope)
        let reference = TorBoxRemoteReference(accountScope: oldScope, remoteID: 4242, infoHash: String(repeating: "a", count: 40))
        let pending = Task { try await service.status(reference: reference) }
        for _ in 0..<10_000 {
            if await api.started() { break }; await Task.yield()
        }
        let started = await api.started(); XCTAssertTrue(started)
        try await service.signIn(apiKey: "synthetic-second-key")
        await api.finish()
        do { _ = try await pending.value; XCTFail("Old result must be rejected") }
        catch { XCTAssertEqual(error as? TorBoxError, .staleAccount) }
        XCTAssertNotEqual(service.accountScope, oldScope)
        XCTAssertEqual(changes, 2)
        let stored = try XCTUnwrap(JSONSerialization.jsonObject(with: XCTUnwrap(secrets.read(account: "torbox.api.v1"))) as? [String: Any])
        XCTAssertEqual(stored["apiKey"] as? String, "synthetic-second-key")
        let reconstructed = TorBoxAccountService(secrets: secrets, defaults: defaults, api: api)
        XCTAssertEqual(reconstructed.accountScope, service.accountScope)
        XCTAssertNotEqual(reconstructed.accountScope, oldScope)
    }
    func testSignOutInvalidatesScopeAndDoesNotEraseLibraryOrCallRemoteDelete() async throws {
        let defaults = UserDefaults(suiteName: "torbox-test-" + UUID().uuidString)!
        let secrets = TorBoxMemorySecrets(), api = TorBoxAccountFixture()
        let service = TorBoxAccountService(secrets: secrets, defaults: defaults, api: api)
        try await service.signIn(apiKey: "synthetic-first-key")
        let old = try XCTUnwrap(service.accountScope)
        try service.signOut()
        XCTAssertFalse(service.isSignedIn); XCTAssertNil(service.accountScope)
        XCTAssertNil(try secrets.read(account: "torbox.api.v1"))
        try await service.signIn(apiKey: "synthetic-first-key")
        XCTAssertNotEqual(service.accountScope, old)
        // Service has no LibraryStore dependency or remote deletion protocol method.
    }
    func testReconstructedServiceRetainsMatchingLocalScopeWithoutPersistingRawKeyInDefaults() async throws {
        let name = "torbox-test-" + UUID().uuidString
        let defaults = UserDefaults(suiteName: name)!
        defer { defaults.removePersistentDomain(forName: name) }
        let secrets = TorBoxMemorySecrets(), api = TorBoxAccountFixture()
        let first = TorBoxAccountService(secrets: secrets, defaults: defaults, api: api)
        try await first.signIn(apiKey: "synthetic-first-key")
        let next = TorBoxAccountService(secrets: secrets, defaults: defaults, api: api)
        XCTAssertEqual(next.accountScope, first.accountScope); XCTAssertTrue(next.isSignedIn)
        XCTAssertFalse(String(describing: defaults.persistentDomain(forName: name)).contains("synthetic-first-key"))
    }
}

final class TorBoxAcquisitionTests: XCTestCase {
    private let file = TorBoxFileReference(id: 2, sourcePath: "Disc1/Chapter2.mp3", expectedBytes: 100)
    func testChangedSelectedFileCannotReuseCompletedAudio() throws {
        let ref = TorBoxAcquisitionReference(remote: TorBoxRemoteReference(accountScope: UUID(), remoteID: 4242, infoHash: String(repeating: "a", count: 40)), selected: [file])
        for changed in [TorBoxFileReference(id: 2, sourcePath: file.sourcePath, expectedBytes: 101),
                        TorBoxFileReference(id: 2, sourcePath: "Different.mp3", expectedBytes: 100),
                        TorBoxFileReference(id: 3, sourcePath: file.sourcePath, expectedBytes: 100)] {
            XCTAssertThrowsError(try ref.validate(status: TorBoxStatus(remoteID: 4242, name: "Book", files: [changed], ready: true, downloadedBytes: 100, totalBytes: 100)))
        }
        let decoded = try JSONDecoder().decode(TorBoxAcquisitionReference.self, from: JSONEncoder().encode(ref))
        try decoded.validate(status: TorBoxStatus(remoteID: 4242, name: "Book", files: [file], ready: true, downloadedBytes: 100, totalBytes: 100))
        XCTAssertEqual(try ref.stableIdentity(for: file), try decoded.stableIdentity(for: file))
    }
    func testSelectedOrderAndAccountScopeArePartOfStableAuthority() throws {
        let remote = TorBoxRemoteReference(accountScope: UUID(), remoteID: 4242, infoHash: String(repeating: "a", count: 40))
        let second = TorBoxFileReference(id: 10, sourcePath: "Disc1/Chapter10.mp3", expectedBytes: 200)
        let ref = TorBoxAcquisitionReference(remote: remote, selected: [file, second])
        XCTAssertThrowsError(try ref.validate(status: TorBoxStatus(remoteID: 4242, name: "Book", files: [second, file], ready: true, downloadedBytes: 300, totalBytes: 300)))
        let replacement = TorBoxAcquisitionReference(remote: TorBoxRemoteReference(accountScope: UUID(), remoteID: remote.remoteID, infoHash: remote.infoHash), selected: ref.selected)
        XCTAssertNotEqual(try ref.stableIdentity(for: file), try replacement.stableIdentity(for: file))
    }
    func testEncodedKeyRedirectAndImmutablePolicyCannotLeakAcrossHosts() throws {
        let key = try TorBoxSecret("synthetic-api-key")
        let policy = DownloadRedirectPolicy.torBox(key)
        try policy.validate(URL(string: "https://download.torbox.app/a?token=synthetic-api-key")!)
        XCTAssertThrowsError(try policy.validate(URL(string: "https://example.org/a?token=%73ynthetic-api-key")!))
        XCTAssertFalse(String(describing: policy).contains(key.value))
    }
}
