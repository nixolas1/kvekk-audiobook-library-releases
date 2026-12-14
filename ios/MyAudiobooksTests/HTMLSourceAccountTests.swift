import Foundation
import XCTest
@testable import MyAudiobooks

private final class HTMLMemorySecrets: AccountSecretStore, @unchecked Sendable {
    private let lock = NSLock()
    private var values: [String: Data] = [:]
    private var failRemoval = false
    func failRemovals() { lock.withLock { failRemoval = true } }
    func read(account: String) throws -> Data? { lock.withLock { values[account] } }
    func write(_ data: Data, account: String) throws { lock.withLock { values[account] = data } }
    func remove(account: String) throws { try lock.withLock { if failRemoval { throw HTMLSourceSessionError.storage }; _ = values.removeValue(forKey: account) } }
}
private actor HTMLAccountTransport: HTMLSourceSessionTransport {
    var body = "<a href='/member/logout.php'>Log out</a>"
    var requests: [(URL, [HTMLSourceCookie])] = []
    var hold = false
    var clearCookies = false
    func clearResponseCookies() { clearCookies = true }
    var held: CheckedContinuation<Void, Never>?
    func setBody(_ value: String) { body = value }
    func setHold() { hold = true }
    func release() { held?.resume(); held = nil; hold = false }
    func get(_ url: URL, hosts: Set<String>, cookieHosts: Set<String>, cookies: [HTMLSourceCookie]) async throws -> HTMLSourcePage {
        requests.append((url, cookies))
        if hold { await withCheckedContinuation { held = $0 } }
        return HTMLSourcePage(finalURL: url, status: 200, body: Data(body.utf8), cookies: clearCookies ? [] : cookies)
    }
}
@MainActor final class HTMLSourceAccountTests: XCTestCase {
    private func package() throws -> SourcePackage {
        let bundle = Bundle(for: Self.self)
        return try SourcePackage(data: Data(contentsOf: XCTUnwrap(bundle.url(forResource: "audiobookbay-html.source", withExtension: "json", subdirectory: "HTMLSources")
            ?? bundle.url(forResource: "audiobookbay-html.source", withExtension: "json"))))
    }
    private func cookie(host: String = "audiobookbay.lu", path: String = "/", expiry: Date? = nil) throws -> HTTPCookie {
        var properties: [HTTPCookiePropertyKey: Any] = [.name: "synthetic_session", .value: "synthetic-cookie-not-a-password", .domain: host, .path: path, .secure: "TRUE"]
        if let expiry { properties[.expires] = expiry }
        return try XCTUnwrap(HTTPCookie(properties: properties))
    }
    private func wait(_ condition: @escaping () async -> Bool) async throws {
        for _ in 0..<500 { if await condition() { return }; try await Task.sleep(for: .milliseconds(10)) }
        XCTFail("Timed out waiting for controlled session request")
    }
    func testIndependentVerificationPersistsOnlyApprovedExactHostCookies() async throws {
        let package = try package(), secrets = HTMLMemorySecrets(), transport = HTMLAccountTransport()
        let service = HTMLSourceAccountService(secrets: secrets, transport: transport)
        let attempt = try service.beginLogin(package: package)
        XCTAssertEqual(service.status(sourceID: package.id), .signedOut)
        try await service.verifyLogin(package: package, cookies: [cookie(), cookie(host: "www.audiobookbay.lu"), cookie(host: "unrelated.example"), cookie(expiry: .distantPast)], attempt: attempt)
        let requests = await transport.requests
        XCTAssertEqual(requests.count, 1); XCTAssertEqual(requests.first?.0, try HTMLSourceAccountConfiguration(package: package).verifyURL)
        XCTAssertEqual(requests.first?.1.count, 1); XCTAssertEqual(requests.first?.1.first?.host, "audiobookbay.lu")
        XCTAssertEqual(service.status(sourceID: package.id), .signedIn)
        XCTAssertNotNil(try secrets.read(account: "html.audiobookbay.session.v1"))
        let restored = HTMLSourceAccountService(secrets: secrets, transport: transport)
        try await restored.revalidate(package: package)
        XCTAssertEqual(restored.status(sourceID: package.id), .signedIn)
    }
    func testSignedInSearchThatClearsCookiesStillBlocksExternalCovers() async throws {
        let package = try package(), transport = HTMLAccountTransport()
        let service = HTMLSourceAccountService(secrets: HTMLMemorySecrets(), transport: transport)
        let attempt = try service.beginLogin(package: package)
        try await service.verifyLogin(package: package, cookies: [cookie()], attempt: attempt)
        await transport.clearResponseCookies()
        await transport.setBody("""
            <h1 class="archiveTitle">Search</h1>
            <div class="post"><div class="postTitle"><h2><a href="/abss/book/">Book - Author</a></h2></div>
            <p class="center"><img src="https://images.example.org/book.jpg"></p></div>
            """)
        let client = SourceClient(htmlPages: service)
        let signedIn = try await client.search("book", package: package)
        XCTAssertNil(try XCTUnwrap(signedIn.first).coverURL)
        XCTAssertEqual(service.status(sourceID: package.id), .signedOut)
        let anonymous = try await client.search("book", package: package)
        XCTAssertEqual(anonymous.first?.coverURL, "https://images.example.org/book.jpg")
    }
    func testLoginChallengeAndUnknownPageCannotPublishAuthenticatedStatus() async throws {
        for body in ["<a href='/member/logout'>Log out</a><form><input type=password name=password></form>",
                     "<a href='/member/logout'>Log out</a><div class='g-recaptcha'></div>", "<p>Welcome</p>"] {
            let package = try package(), secrets = HTMLMemorySecrets(), transport = HTMLAccountTransport()
            await transport.setBody(body)
            let service = HTMLSourceAccountService(secrets: secrets, transport: transport)
            let attempt = try service.beginLogin(package: package)
            do { try await service.verifyLogin(package: package, cookies: [cookie()], attempt: attempt); XCTFail("No independently positive session") } catch {}
            XCTAssertNotEqual(service.status(sourceID: package.id), .signedIn)
            XCTAssertNil(try secrets.read(account: "html.audiobookbay.session.v1"))
        }
    }
    func testCancelledAndFailedReplacementPreservePriorVerifiedEnvelope() async throws {
        let package = try package(), secrets = HTMLMemorySecrets(), transport = HTMLAccountTransport()
        let service = HTMLSourceAccountService(secrets: secrets, transport: transport)
        let first = try service.beginLogin(package: package)
        try await service.verifyLogin(package: package, cookies: [cookie()], attempt: first)
        let prior = try secrets.read(account: "html.audiobookbay.session.v1")
        let cancelled = try service.beginLogin(package: package); service.cancelLogin(sourceID: package.id, attempt: cancelled)
        XCTAssertEqual(try secrets.read(account: "html.audiobookbay.session.v1"), prior)
        let rejected = try service.beginLogin(package: package); await transport.setBody("<p>Not independently verified</p>")
        do { try await service.verifyLogin(package: package, cookies: [cookie()], attempt: rejected); XCTFail("Must reject") } catch {}
        XCTAssertEqual(try secrets.read(account: "html.audiobookbay.session.v1"), prior)
        XCTAssertEqual(service.status(sourceID: package.id), .signedIn)
    }
    func testLogoutRevokesLatePositiveVerificationWithoutRecreatingSession() async throws {
        let package = try package(), secrets = HTMLMemorySecrets(), transport = HTMLAccountTransport()
        await transport.setHold()
        let service = HTMLSourceAccountService(secrets: secrets, transport: transport)
        let attempt = try service.beginLogin(package: package), candidate = try cookie()
        let task = Task { try await service.verifyLogin(package: package, cookies: [candidate], attempt: attempt) }
        try await wait { await transport.requests.count == 1 }
        try service.logout(package: package); await transport.release()
        do { try await task.value; XCTFail("Late result must be rejected") } catch {}
        XCTAssertEqual(service.status(sourceID: package.id), .signedOut)
        XCTAssertNil(try secrets.read(account: "html.audiobookbay.session.v1"))
    }
    func testAnonymousRecheckAndChangedAuthorityInvalidateSavedSession() async throws {
        let package = try package(), secrets = HTMLMemorySecrets(), transport = HTMLAccountTransport()
        let service = HTMLSourceAccountService(secrets: secrets, transport: transport)
        let attempt = try service.beginLogin(package: package)
        try await service.verifyLogin(package: package, cookies: [cookie()], attempt: attempt)
        let retained = try secrets.read(account: "html.audiobookbay.session.v1")
        await transport.setBody("<form><input type=password name=password></form>")
        do { try await service.revalidate(package: package); XCTFail("Ambiguous password form must remain inconclusive") } catch {}
        XCTAssertEqual(service.status(sourceID: package.id), .saved)
        XCTAssertEqual(try secrets.read(account: "html.audiobookbay.session.v1"), retained)
        await transport.setBody("<form action='/member/login.php'><input name=username><input type=password name=password></form>")
        try await service.revalidate(package: package)
        XCTAssertEqual(service.status(sourceID: package.id), .signedOut)
        XCTAssertNil(try secrets.read(account: "html.audiobookbay.session.v1"))
        await transport.setBody("<a href='/member/logout'>Log out</a>")
        let second = try service.beginLogin(package: package)
        try await service.verifyLogin(package: package, cookies: [cookie()], attempt: second)
        let old = try HTMLSourceAccountConfiguration(package: package)
        // Test an authority-changing package update using the same source identity.
        let bundle = Bundle(for: Self.self)
        let original = try Data(contentsOf: XCTUnwrap(bundle.url(forResource: "audiobookbay-html.source", withExtension: "json", subdirectory: "HTMLSources") ?? bundle.url(forResource: "audiobookbay-html.source", withExtension: "json")))
        var root = try XCTUnwrap(JSONSerialization.jsonObject(with: original) as? [String: Any])
        var auth = try XCTUnwrap(root["authentication"] as? [String: Any]); auth["loginUrl"] = "https://audiobookbay.lu/member/new-login.php"; root["authentication"] = auth
        let changed = try SourcePackage(data: JSONSerialization.data(withJSONObject: root))
        XCTAssertNotEqual(old.fingerprint, try HTMLSourceAccountConfiguration(package: changed).fingerprint)
        try await service.revalidate(package: changed)
        XCTAssertEqual(service.status(sourceID: package.id), .signedOut)
        XCTAssertNil(try secrets.read(account: "html.audiobookbay.session.v1"))
    }
    func testAnonymousEvidenceRevokesCookiesEvenIfKeychainRemovalFails() async throws {
        let package = try package(), secrets = HTMLMemorySecrets(), transport = HTMLAccountTransport()
        let service = HTMLSourceAccountService(secrets: secrets, transport: transport)
        let attempt = try service.beginLogin(package: package)
        try await service.verifyLogin(package: package, cookies: [cookie()], attempt: attempt)
        secrets.failRemovals(); await transport.setBody("<form action='/member/login'><input name=username><input type=password name=password></form>")
        do { try await service.revalidate(package: package); XCTFail("Deletion failure must be surfaced") } catch {}
        XCTAssertEqual(service.status(sourceID: package.id), .signedOut)
        XCTAssertNotNil(service.errorMessage)
        _ = try await service.page(URL(string: "https://audiobookbay.lu/?s=public")!, package: package)
        let last = await transport.requests.last
        XCTAssertTrue(last?.1.isEmpty == true, "Revoked persisted cookies must not be reloaded or reused")
        XCTAssertEqual(service.status(sourceID: package.id), .signedOut)
    }
    func testCookieScopePathExpiryAndRedaction() throws {
        let accepted = try XCTUnwrap(HTMLSourceCookie(cookie(host: ".audiobookbay.lu", path: "/member"), allowedHosts: ["audiobookbay.lu"]))
        XCTAssertTrue(accepted.matches(URL(string: "https://audiobookbay.lu/member/users/")!))
        XCTAssertFalse(accepted.matches(URL(string: "https://audiobookbay.lu/membership")!))
        XCTAssertFalse(accepted.matches(URL(string: "https://www.audiobookbay.lu/member/users/")!))
        XCTAssertFalse(accepted.matches(URL(string: "http://audiobookbay.lu/member/users/")!))
        // HTTPCookie canonicalizes Domain on construction, so test the actual raw
        // persisted boundary instead of assuming the original spelling survives.
        let trailing = Data(#"{"name":"test","value":"synthetic","host":"audiobookbay.lu.","path":"/","secure":true}"#.utf8)
        let stored = try JSONDecoder().decode(HTMLSourceCookie.self, from: trailing)
        XCTAssertFalse(stored.isValid(hosts: ["audiobookbay.lu"], now: Date()))
        XCTAssertThrowsError(try SourceURLPolicy.validate(URL(string: "https://audiobookbay.lu./member/users/")!, hosts: ["audiobookbay.lu"]))
        XCTAssertNil(HTMLSourceCookie(try cookie(expiry: .distantPast), allowedHosts: ["audiobookbay.lu"]))
        XCTAssertFalse(accepted.description.contains(accepted.value))
    }
    func testCoverPolicyAndPackageBytesBoundTheSessionFingerprint() throws {
        let bundle = Bundle(for: Self.self)
        let data = try Data(contentsOf: XCTUnwrap(bundle.url(forResource: "audiobookbay-html.source", withExtension: "json", subdirectory: "HTMLSources")
            ?? bundle.url(forResource: "audiobookbay-html.source", withExtension: "json")))
        func fingerprint(_ mutate: (inout [String: Any]) -> Void = { _ in }) throws -> String {
            var root = try XCTUnwrap(JSONSerialization.jsonObject(with: data) as? [String: Any]); mutate(&root)
            return try HTMLSourceAccountConfiguration(package: SourcePackage(data: JSONSerialization.data(withJSONObject: root))).fingerprint
        }
        XCTAssertEqual(try fingerprint(), try fingerprint(), "Identical package bytes keep one fingerprint")
        XCTAssertNotEqual(try fingerprint(), try fingerprint { $0["coverPolicy"] = "declared" }, "The cover policy is a session boundary")
        XCTAssertNotEqual(try fingerprint(), try fingerprint { $0["version"] = "1.0.1" }, "Different package bytes are a different origin even with identical boundary fields")
    }
}
