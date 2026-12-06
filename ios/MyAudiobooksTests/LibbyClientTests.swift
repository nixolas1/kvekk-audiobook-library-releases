import Foundation
import XCTest
@testable import MyAudiobooks

private actor LibbyFixtureTransport: LibbyTransport {
    var replies: [(Data, Int)]
    var requests: [URLRequest] = []
    init(_ replies: [(Data, Int)]) { self.replies = replies }
    func send(_ request: URLRequest, allowedHosts: Set<String>) async throws -> (Data, Int) {
        requests.append(request)
        guard let host = request.url?.host, allowedHosts == [host], !replies.isEmpty else { throw LibbyError.unsafeURL }
        return replies.removeFirst()
    }
}
private final class LibbyFixtureSecrets: AccountSecretStore, @unchecked Sendable {
    private let lock = NSLock()
    private var saved: Data?
    func read(account: String) throws -> Data? { lock.withLock { saved } }
    func write(_ data: Data, account: String) throws { lock.withLock { saved = data } }
    func remove(account: String) throws { lock.withLock { saved = nil } }
}
final class LibbyClientTests: XCTestCase {
    private func json(_ root: [String: Any], status: Int = 200) throws -> (Data, Int) { (try JSONSerialization.data(withJSONObject: root), status) }
    func testPairingUsesExactChipCloneRefreshSyncContractAndNeverSendsCodeToMediaHost() async throws {
        let sync: [String: Any] = ["cards": [["cardId": "a"]], "loans": []]
        let transport = LibbyFixtureTransport([ (Data("version:'9.1.2'".utf8), 200), try json(["identity": "initial", "chip": "12345678-ab"]),
            try json([:]), try json(["identity": "refreshed"]), try json(sync)])
        let (identity, loans) = try await LibbyClient(transport: transport).pair(code: "1234 5678")
        XCTAssertEqual(identity, LibbyDeviceIdentity(identity: "refreshed", chip: "12345678-ab")); XCTAssertTrue(loans.isEmpty)
        let requests = await transport.requests
        XCTAssertEqual(requests.map { $0.url!.path }, ["/", "/chip", "/chip/clone/code", "/chip", "/chip/sync"])
        XCTAssertEqual(requests[2].httpMethod, "POST"); XCTAssertEqual(requests[2].httpBody, Data("code=12345678".utf8))
        XCTAssertEqual(requests[4].value(forHTTPHeaderField: "Authorization"), "Bearer refreshed")
        XCTAssertTrue(requests.dropFirst().allSatisfy { $0.url?.host == "sentry.libbyapp.com" })
    }
    func testInvalidPairingCodeDoesNotContactProviderAndDeniedSyncIsDistinct() async throws {
        let transport = LibbyFixtureTransport([try json([:], status: 403)])
        do { _ = try await LibbyClient(transport: transport).pair(code: "12"); XCTFail("Invalid code") } catch LibbyError.invalidCode { }
        let requests = await transport.requests; XCTAssertTrue(requests.isEmpty)
        do { _ = try await LibbyClient(transport: transport).loans(identity: LibbyDeviceIdentity(identity: "secret", chip: "chip")); XCTFail("Denied") } catch LibbyError.denied { }
    }
    @MainActor func testStoredIdentityAndDisconnectKeepSecretsOutOfPreferencesAndInvalidateLoanAuthorization() async throws {
        let secrets = LibbyFixtureSecrets()
        try secrets.write(try JSONEncoder().encode(LibbyDeviceIdentity(identity: "secret", chip: "chip")), account: "libby.device.v1")
        let service = LibbyAccountService(client: LibbyClient(transport: LibbyFixtureTransport([try json(["cards": [], "loans": []])])), secrets: secrets)
        XCTAssertTrue(service.isConnected)
        let old = service.accountGeneration
        await service.refresh(); XCTAssertTrue(service.loans.isEmpty)
        try service.disconnect(); XCTAssertFalse(service.isConnected); XCTAssertNotEqual(old, service.accountGeneration)
        XCTAssertNil(try secrets.read(account: "libby.device.v1"))
    }
}
