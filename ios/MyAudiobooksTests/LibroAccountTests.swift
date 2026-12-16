import XCTest
@testable import MyAudiobooks

@MainActor final class LibroAccountTests: XCTestCase {
    private typealias F = LibroFixture

    func testPasswordGrantRefreshAndPagedShelfKeepOnlyTokensInSecretStore() async throws {
        let refreshed = LibroReply(#"{"access_token":"new-fixture","token_type":"bearer","expires_in":3600}"#)
        let first = LibroReply(#"{"audiobooks":[\#(F.row)],"next_page":2}"#)
        let second = LibroReply(#"{"audiobooks":[\#(F.row),\#(F.sibling)],"next_page":null}"#)
        let fixture = LibroFixtureSession([
            F.token: [F.login, refreshed], F.library: [LibroReply("", status: 401), first, second]
        ])
        defer { fixture.cleanUp() }
        try await fixture.signIn()
        let books = try await fixture.provider.library()
        XCTAssertEqual(books.map(\.bookID), [F.isbn, F.other])
        let calls = await fixture.http.requests
        XCTAssertEqual(calls.map { $0.url?.path }, [F.token, F.library, F.token, F.library, F.library])
        let login = try XCTUnwrap(calls.first)
        XCTAssertEqual(login.httpMethod, "POST")
        XCTAssertNil(login.value(forHTTPHeaderField: "Authorization"))
        let form = String(decoding: try XCTUnwrap(login.httpBody), as: UTF8.self)
        XCTAssertTrue(form.contains("grant_type=password"))
        XCTAssertTrue(form.contains("username=fixture%2Breader%40example.test"))
        XCTAssertTrue(form.contains("password=not+saved%26%2B%25"))
        let tokenRequests = calls.filter { $0.url?.path == F.token }
        let refresh = try XCTUnwrap(tokenRequests.last)
        XCTAssertNil(refresh.value(forHTTPHeaderField: "Authorization"))
        XCTAssertTrue(String(decoding: try XCTUnwrap(refresh.httpBody), as: UTF8.self).contains("grant_type=refresh_token"))
        XCTAssertEqual(calls.last?.url?.query, "page=2")
        XCTAssertTrue(calls.last?.value(forHTTPHeaderField: "Authorization") == "Bearer new-fixture")
        XCTAssertTrue(calls.allSatisfy { $0.url?.host == "libro.fm" && $0.value(forHTTPHeaderField: "Cookie") == nil })
        let bytes = try XCTUnwrap(fixture.secrets.read(account: LibroProvider.secretKey))
        let stored = try JSONDecoder().decode(LibroCredentials.self, from: bytes)
        XCTAssertTrue(stored.access == "new-fixture" && stored.refresh == "fixture-renew")
        XCTAssertFalse(String(describing: stored).contains("new-fixture"))
        let raw = String(decoding: bytes, as: UTF8.self)
        XCTAssertFalse(raw.contains("saved") || raw.contains("example.test"))
        let defaults = fixture.defaults.persistentDomain(forName: fixture.suite) ?? [:]
        XCTAssertTrue(defaults.isEmpty)
        let restored = LibroProvider(defaults: fixture.defaults, secrets: fixture.secrets, transport: fixture.http)
        XCTAssertTrue(restored.isSignedIn)
        try restored.disconnect()
        XCTAssertNil(try fixture.secrets.read(account: LibroProvider.secretKey))
    }

    func testPaginationCannotSendBearerOutsideTheLibraryOrReportPartialOwnership() async throws {
        for next in ["https://libro.fm.evil.test/api/v10/library?page=2", "/oauth/token?page=2",
                     "/api/v10/library?access_token=secret", "/api/v10/library?page=2#fragment",
                     "/api/v10/library?page=2&page=3", "https://other@libro.fm/api/v10/library?page=2"] {
            let page = LibroReply(#"{"audiobooks":[\#(F.row)],"next_page":"\#(next)"}"#)
            let fixture = LibroFixtureSession([F.token: [F.login], F.library: [page]])
            defer { fixture.cleanUp() }
            try await fixture.signIn()
            do { _ = try await fixture.provider.check(F.book()); XCTFail("Expected rejected pagination") }
            catch { XCTAssertEqual(error as? LibroError, .library) }
            let requests = await fixture.http.requests
            XCTAssertEqual(requests.count, 2)
            XCTAssertTrue(requests.allSatisfy { $0.url?.host == "libro.fm" })
        }
    }

    func testExpiredTokenRenewsBeforeSendingTheLibraryRequest() async throws {
        let expired = LibroReply(#"{"access_token":"stale","refresh_token":"refresh","token_type":"Bearer","expires_in":0}"#)
        let renewed = LibroReply(#"{"access_token":"renewed","refresh_token":"replacement","token_type":"Bearer","expires_in":3600}"#)
        let fixture = LibroFixtureSession([F.token: [expired, renewed], F.library: [F.owned]])
        defer { fixture.cleanUp() }
        try await fixture.signIn()
        let books = try await fixture.provider.library()
        XCTAssertEqual(books.map(\.bookID), [F.isbn])
        let calls = await fixture.http.requests
        XCTAssertEqual(calls.compactMap { $0.url?.path }, [F.token, F.token, F.library])
        XCTAssertTrue(calls.last?.value(forHTTPHeaderField: "Authorization") == "Bearer renewed")
        let data = try XCTUnwrap(fixture.secrets.read(account: LibroProvider.secretKey))
        let stored = try JSONDecoder().decode(LibroCredentials.self, from: data)
        XCTAssertTrue(stored.refresh == "replacement")
    }

    func testConcurrentOffersShareChecksForExactlyTwoMinutesAndRefreshOnReturn() async throws {
        let both = LibroReply(#"{"audiobooks":[\#(F.row),\#(F.sibling)]}"#)
        let fixture = LibroFixtureSession([F.token: [F.login], F.library: [F.owned, both, F.empty, F.owned],
            F.delivery(F.isbn): [F.link("temporary")], F.delivery(F.other): [LibroReply("", status: 404)]])
        defer { fixture.cleanUp() }
        try await fixture.signIn()
        let first = try F.book(), other = try F.book(F.sibling)
        let provider = fixture.provider
        async let a = provider.check(first)
        async let b = provider.check(other)
        async let duplicate = provider.check(first)
        let checks = try await [a, b, duplicate]
        XCTAssertEqual(checks, [.ready, .notOwned, .ready])
        let firstLibraryCalls = await fixture.http.count(F.library)
        let firstDeliveryCalls = await fixture.http.count(F.delivery(F.isbn))
        let unownedRequests = await fixture.http.count(F.delivery(F.other))
        XCTAssertEqual(firstLibraryCalls, 1)
        XCTAssertEqual(firstDeliveryCalls, 1)
        XCTAssertEqual(unownedRequests, 0)
        fixture.advance(119.99)
        let cached = try await provider.check(other)
        XCTAssertEqual(cached, .notOwned)
        fixture.advance(0.01)
        let expired = try await provider.check(other)
        XCTAssertEqual(expired, .files)
        provider.sceneBecameActive()
        let afterStore = try await provider.check(first)
        XCTAssertEqual(afterStore, .notOwned)
        provider.invalidateLibrary()
        let afterManualRefresh = try await provider.check(first)
        XCTAssertEqual(afterManualRefresh, .ready)
        let libraryCalls = await fixture.http.count(F.library)
        XCTAssertEqual(libraryCalls, 4)
        try provider.disconnect()
        let signedOut = try await provider.check(first)
        XCTAssertEqual(signedOut, .signedOut)
    }

    func testConcurrentUnauthorizedPreflightsUseOneRefreshAndRetryEachEditionOnce() async throws {
        let both = LibroReply(#"{"audiobooks":[\#(F.row),\#(F.sibling)]}"#)
        let refreshGate = LibroGate()
        let renewed = LibroReply(#"{"token_type":"Bearer","access_token":"rotated","refresh_token":"rotated-refresh"}"#, gate: refreshGate)
        let denied = LibroReply("", status: 401)
        let fixture = LibroFixtureSession([F.token: [F.login, renewed], F.library: [both],
            F.delivery(F.isbn): [denied, F.link("one")], F.delivery(F.other): [denied, F.link("two")]])
        defer { fixture.cleanUp() }
        try await fixture.signIn()
        let provider = fixture.provider
        let first = try F.book(), second = try F.book(F.sibling)
        async let a = provider.check(first)
        async let b = provider.check(second)
        try await refreshGate.waitForRequest()
        let deadline = ContinuousClock.now.advanced(by: .seconds(3))
        while await fixture.http.requests.count < 5, ContinuousClock.now < deadline { await Task.yield() }
        await refreshGate.release()
        let results = try await [a, b]
        XCTAssertEqual(results, [.ready, .ready])
        let grants = await fixture.http.count(F.token)
        XCTAssertEqual(grants, 2)
        let calls = await fixture.http.requests
        XCTAssertEqual(calls.filter { $0.value(forHTTPHeaderField: "Authorization") == "Bearer rotated" }.count, 2)
    }

    func testUnconfirmedLibraryAndUnsupportedDeliveryHaveDifferentRecovery() async throws {
        let accessOnly = LibroReply(#"{"access_token":"test-only","token_type":"bearer"}"#)
        let fixture = LibroFixtureSession([F.token: [accessOnly],
            F.library: [LibroReply("private provider response", status: 401), F.owned, F.owned],
            F.delivery(F.isbn): [LibroReply(#"{"m4b_url":"https://foreign.test/full.m4b?Signature=private"}"#),
                                 LibroReply("", status: 404)]])
        defer { fixture.cleanUp() }
        try await fixture.signIn()
        let book = try F.book()
        do { _ = try await fixture.provider.check(book); XCTFail("Expired access must not imply non-ownership") }
        catch { XCTAssertEqual(error as? LibroError, .expired) }
        let grants = await fixture.http.count(F.token)
        XCTAssertEqual(grants, 1)
        fixture.provider.invalidateLibrary()
        do { _ = try await fixture.provider.check(book); XCTFail("Unsafe delivery must remain unknown") }
        catch {
            XCTAssertEqual(error as? LibroError, .delivery)
            XCTAssertFalse(error.localizedDescription.contains("private"))
        }
        fixture.provider.invalidateLibrary()
        let unsupported = try await fixture.provider.check(book)
        XCTAssertEqual(unsupported, .files)
    }

    func testDisconnectWhileAuthenticatingCannotRestoreCredentials() async throws {
        let gate = LibroGate()
        let login = LibroReply(#"{"token_type":"Bearer","access_token":"late"}"#, gate: gate)
        let fixture = LibroFixtureSession([F.token: [login]])
        defer { fixture.cleanUp() }
        let work = Task { try await fixture.signIn() }
        try await gate.waitForRequest()
        try fixture.provider.disconnect()
        await gate.release()
        do { try await work.value; XCTFail("The old sign-in must not be accepted") }
        catch { XCTAssertEqual(error as? LibroError, .changed) }
        XCTAssertFalse(fixture.provider.isSignedIn)
        XCTAssertNil(try fixture.secrets.read(account: LibroProvider.secretKey))
    }

    func testSessionChangeRejectsLateOwnershipAndDoesNotReuseThePreviousSnapshot() async throws {
        let gate = LibroGate()
        let late = LibroReply(#"{"audiobooks":[\#(F.row)]}"#, gate: gate)
        let fixture = LibroFixtureSession([F.token: [F.login], F.library: [late, F.empty], F.delivery(F.isbn): [F.link("old")]])
        defer { fixture.cleanUp() }
        try await fixture.signIn()
        let provider = fixture.provider, book = try F.book()
        let work = Task { try await provider.check(book) }
        try await gate.waitForRequest()
        try provider.disconnect()
        try await fixture.signIn()
        await gate.release()
        do { _ = try await work.value; XCTFail("A previous account cannot grant access") }
        catch { XCTAssertTrue(error is CancellationError || (error as? LibroError) == .changed) }
        let next = try await provider.check(book)
        XCTAssertEqual(next, .notOwned)
        let deliveries = await fixture.http.count(F.delivery(F.isbn))
        XCTAssertEqual(deliveries, 0)
    }
}
