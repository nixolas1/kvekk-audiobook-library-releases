import Foundation
import XCTest
@testable import MyAudiobooks

private actor HooplaFixtureTransport: HooplaTransport {
    private var replies: [(String, Int)]
    private var intercept: (@Sendable () async throws -> Void)?
    private(set) var requests = [URLRequest]()

    init(_ replies: [String] = []) { self.replies = replies.map { ($0, 200) } }

    func add(_ reply: String, status: Int = 200) { replies.append((reply, status)) }

    func beforeNextResponse(_ operation: @escaping @Sendable () async throws -> Void) {
        intercept = operation
    }

    func send(_ request: URLRequest) async throws -> (Data, Int) {
        requests.append(request)
        guard request.url?.scheme == "https", request.url?.host == HooplaID.gateway,
              !replies.isEmpty else { throw HooplaError.network }
        let reply = replies.removeFirst()
        let operation = intercept
        intercept = nil
        try await operation?()
        return (Data(reply.0.utf8), reply.1)
    }
}

private final class HooplaFixtureSecrets: AccountSecretStore, @unchecked Sendable {
    private let lock = NSLock()
    private var values = [String: Data]()
    private var failWrites = false
    func read(account: String) throws -> Data? { lock.withLock { values[account] } }
    func write(_ data: Data, account: String) throws {
        try lock.withLock {
            guard !failWrites else { throw HooplaError.storage }
            values[account] = data
        }
    }
    func remove(account: String) throws { lock.withLock { values[account] = nil } }
    func rejectWrites() { lock.withLock { failWrites = true } }
}

private enum HooplaFixture {
    static let profile = """
        {"user":{"id":12,"patrons":[
            {"id":"a","library":{"id":"north","name":"City Library"}},
            {"id":"b","libraryId":"south","libraryName":"City Library"}
        ]}}
        """
    static let loan = """
        {"id":"loan-1","patron":{"id":"a"},"dueDate":"2098-02-01T00:00:00.000Z","isRenewable":true}
        """
    static let renewed = loan.replacingOccurrences(of: "2098-02-01", with: "2098-02-15")
    static let foreign = loan.replacingOccurrences(of: #""id":"a""#, with: #""id":"b""#)

    static func item(_ circulation: String = "null", titleID: String = "42", license: String = "PPU") -> String {
        """
        {"id":"\(titleID)","kind":{"id":8,"name":"AUDIOBOOK"},"title":"Example",
         "authors":[{"name":"Author"}],"readers":[{"name":"First"},{"name":"Second"}],
         "series":{"name":"Series"},"status":"LIVE","licenseType":"\(license)","circulation":\(circulation),
         "artKey":"cover_1","seconds":"1234","releaseDate":"2024-05-03T00:00:00.000Z","isbn":"0123456789",
         "synopsis":"<p>Text &amp; more</p>","publisher":{"name":"Print"},"abridged":true}
        """
    }

    static func detail(_ circulation: String = "null", titleID: String = "42", license: String = "PPU") -> String {
        "{\"data\":{\"title\":\(item(circulation, titleID: titleID, license: license))}}"
    }

    static func shelf(_ circulation: String? = nil, remaining: Int = 3) -> String {
        let rows = circulation.map { item($0) } ?? ""
        return """
        {"data":{"currentlyBorrowed":[\(rows)],"remainingBorrows":{"instantBorrowsRemaining":\(remaining),"flexBorrowsRemaining":2}}}
        """
    }

    static func graph(_ value: String) throws -> SourceJSON {
        try HooplaProtocol.graphData(Data(value.utf8))
    }

    static func book() throws -> SourceBook {
        try HooplaProtocol.detail(graph(detail()), expectedID: "42")
    }

    static func signedInSecrets() throws -> HooplaFixtureSecrets {
        let secrets = HooplaFixtureSecrets()
        let session = try HooplaProtocol.profile(Data(profile.utf8), token: "fixture-session")
        try secrets.write(try JSONEncoder().encode(session), account: "hoopla.account.v1")
        return secrets
    }
}

@MainActor final class HooplaProviderTests: XCTestCase {
    private typealias Fixture = HooplaFixture

    private func provider(_ transport: HooplaFixtureTransport, secrets: HooplaFixtureSecrets = HooplaFixtureSecrets(),
                          defaults: UserDefaults? = nil) -> HooplaProvider {
        HooplaProvider(defaults: defaults ?? UserDefaults(suiteName: UUID().uuidString)!, secrets: secrets,
                       client: HooplaClient(transport: transport))
    }

    private func payload(_ request: URLRequest) throws -> SourceJSON {
        try HooplaProtocol.decode(XCTUnwrap(request.httpBody))
    }

    func testAnonymousCatalogUsesGenreIDsAndOnlyPublicRecordingFacts() async throws {
        let hit = Fixture.item(Fixture.loan)
        let other = #"{"id":"43","kind":{"id":10,"name":"COMIC"},"title":"Other"}"#
        let search = "{\"data\":{\"search\":{\"hits\":[\(hit),\(other),\(hit)]}}}"
        let genres = #"{"data":{"genres":[{"id":11,"name":"Mystery"},{"id":"../x","name":"Bad"}]}}"#
        let transport = HooplaFixtureTransport([search, Fixture.detail(Fixture.loan), genres, search, search])
        let source: any NativeSourceProvider = provider(transport)
        let hits = try await source.search("  Example ")
        XCTAssertEqual(hits.count, 1)
        let book = try XCTUnwrap(hits.first)
        XCTAssertEqual(book.bookID, "42")
        XCTAssertEqual(book.durationSeconds, 1234)
        XCTAssertEqual(book.narrator, "First, Second")
        XCTAssertEqual(book.series, "Series")
        XCTAssertEqual(book.releaseDate, "2024-05-03")
        XCTAssertEqual(book.tags, ["Abridged", "Print"])
        XCTAssertEqual(book.isbn, "0123456789")
        XCTAssertEqual(book.summary, "Text & more")
        XCTAssertEqual(book.coverURL, "https://marvel-b1-cdn.bc0a.com/f00000000280066/cover.hoopladigital.com/cover_1_540.jpeg")
        XCTAssertNil(book.price)
        XCTAssertNil(book.availability)
        XCTAssertNil(book.sampleURL)
        XCTAssertNil(book.audioURL)
        let detailed = try await source.details(book)
        XCTAssertNil(detailed.availability)
        let topics = try await source.topics(force: false)
        XCTAssertEqual(topics.map(\.value), ["11"])
        XCTAssertEqual(topics.first?.kind, "genre")
        _ = try await source.books(topic: XCTUnwrap(topics.first))
        _ = try await source.browse("mystery")
        let requests = await transport.requests
        XCTAssertEqual(requests.count, 5)
        for request in requests {
            XCTAssertEqual(request.url?.absoluteString, "https://patron-api-gateway.hoopladigital.com/graphql")
            XCTAssertEqual(request.httpMethod, "POST")
            XCTAssertFalse(request.httpShouldHandleCookies)
            XCTAssertNil(request.value(forHTTPHeaderField: "Authorization"))
            XCTAssertNil(request.value(forHTTPHeaderField: "patron-id"))
            XCTAssertEqual(request.value(forHTTPHeaderField: "Origin"), "https://www.hoopladigital.com")
            XCTAssertEqual(request.value(forHTTPHeaderField: "traditional-manga-enabled"), "true")
            XCTAssertFalse(try payload(request)["query"].text?.contains("circulation") == true)
        }
        let criteria = try payload(requests[0])["variables"]["criteria"]
        XCTAssertEqual(criteria["kindId"].text, "8")
        XCTAssertEqual(criteria["q"].text, "Example")
        XCTAssertEqual(criteria["pagination"]["pageSize"].text, "24")
        XCTAssertEqual(try payload(requests[1])["variables"]["id"].text, "42")
        XCTAssertTrue(try payload(requests[2])["query"].text?.contains("GetAudioGenres") == true)
        for request in requests.suffix(2) {
            let genre = try payload(request)["variables"]["criteria"]
            XCTAssertEqual(genre["genreId"].text, "11")
            XCTAssertNil(genre["q"].text)
        }
    }

    func testCanonicalExternalHandoffIgnoresSpoofedLinksAndRefusesNonAudiobooks() async throws {
        var book = try Fixture.book()
        book.sourceURL = "https://untrusted.invalid/42"
        book.audioURL = "https://untrusted.invalid/audio"
        let transport = HooplaFixtureTransport([Fixture.detail(titleID: "77"),
            Fixture.detail().replacingOccurrences(of: #""id":8"#, with: #""id":10"#)])
        let source = provider(transport)
        let result = try await source.resolve(book)
        XCTAssertEqual(result, .external(try XCTUnwrap(URL(string: "https://www.hoopladigital.com/audiobook/-/42")), label: "Open in Hoopla"))
        for _ in 0..<2 {
            do { _ = try await source.details(book); XCTFail("Accepted another recording") }
            catch HooplaError.invalidTitle { }
        }
        let bad = SourceTopicReference(sourceID: "libby", value: "1", label: "Foreign")
        do { _ = try await source.books(topic: bad); XCTFail("Foreign topic") }
        catch HooplaError.response { }
        for id in [".", "..", "a/b", "%2f", "a?extra=1", "a\r\n", String(repeating: "a", count: 65)] {
            XCTAssertNil(HooplaID.product(id))
        }
        XCTAssertNil(HooplaID.cover("../image"))
        let requests = await transport.requests
        XCTAssertEqual(requests.count, 2)
    }

    func testSignInScopesSecretsAndLoansToSelectedCardAndSurvivesRelaunch() async throws {
        let mixed = "{\"data\":{\"currentlyBorrowed\":[\(Fixture.item(Fixture.loan)),\(Fixture.item(Fixture.foreign, titleID: "88"))]}}"
        let transport = HooplaFixtureTransport([#"{"access_token":"fixture-session"}"#, Fixture.profile, mixed, mixed])
        let suite = UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let secrets = HooplaFixtureSecrets()
        let source = provider(transport, secrets: secrets, defaults: defaults)
        try await source.signIn(email: " reader+1@example.test ", password: "fixture p+&=")
        let stored = try XCTUnwrap(secrets.read(account: "hoopla.account.v1"))
        let serialized = String(decoding: stored, as: UTF8.self)
        XCTAssertTrue(serialized.contains("fixture-session"))
        XCTAssertFalse(serialized.contains("fixture p"))
        XCTAssertFalse(serialized.contains("reader+1"))
        XCTAssertTrue((defaults.persistentDomain(forName: suite) ?? [:]).isEmpty)
        XCTAssertEqual(source.patron?.id, "a")
        XCTAssertEqual(source.patrons.map { source.cardName($0) }, ["City Library · Card 1", "City Library · Card 2"])
        try await source.refresh()
        XCTAssertEqual(source.shelf?.loans.map(\.id), ["42"])
        XCTAssertThrowsError(try source.selectPatron("../bad"))
        XCTAssertEqual(source.patron?.id, "a")
        try source.selectPatron("b")
        XCTAssertNil(source.shelf)
        let restored = provider(transport, secrets: secrets, defaults: defaults)
        XCTAssertEqual(restored.patron?.id, "b")
        try await restored.refresh()
        XCTAssertEqual(restored.shelf?.loans.map(\.id), ["88"])
        let requests = await transport.requests
        XCTAssertEqual(requests.map { $0.url?.path }, ["/core/tokens", "/core/users", "/graphql", "/graphql"])
        XCTAssertEqual(requests[0].httpMethod, "POST")
        XCTAssertEqual(requests[0].value(forHTTPHeaderField: "app"), "WWW")
        XCTAssertEqual(requests[0].value(forHTTPHeaderField: "ws-api"), "2.1")
        XCTAssertEqual(requests[0].value(forHTTPHeaderField: "hoopla-version"), "5.13.4")
        XCTAssertNil(requests[0].value(forHTTPHeaderField: "Authorization"))
        XCTAssertEqual(String(decoding: try XCTUnwrap(requests[0].httpBody), as: UTF8.self),
                       "username=reader%2B1%40example.test&password=fixture%20p%2B%26%3D")
        XCTAssertEqual(requests[1].value(forHTTPHeaderField: "Authorization"), "Bearer fixture-session")
        XCTAssertNil(requests[1].value(forHTTPHeaderField: "patron-id"))
        XCTAssertEqual(requests[2].value(forHTTPHeaderField: "patron-id"), "a")
        XCTAssertEqual(requests[3].value(forHTTPHeaderField: "patron-id"), "b")
        XCTAssertTrue(try payload(requests[3])["query"].text?.contains("CurrentlyBorrowed") == true)
        try restored.disconnect()
        XCTAssertNil(restored.patron)
        XCTAssertNil(restored.shelf)
        XCTAssertNil(try secrets.read(account: "hoopla.account.v1"))
    }

    func testInvalidTokensProfilesAndFailedKeychainWriteDoNotReplaceConnection() async throws {
        for invalid in ["", "null", "<html>", "{\"token\":\"bad\\nheader\"}", "a b", String(repeating: "x", count: 16_385)] {
            XCTAssertThrowsError(try HooplaProtocol.token(Data(invalid.utf8)))
        }
        for valid in ["fixture-token", #""fixture-token""#, #"{"accessToken":"fixture-token"}"#] {
            XCTAssertEqual(try HooplaProtocol.token(Data(valid.utf8)), "fixture-token")
        }
        for invalid in [#"{"id":"fake","patrons":[]}"#, #"{"id":"../bad","patrons":[{"id":3}]}"#,
                        #"{"id":"fake","patrons":[{"id":3},{"id":3}]}"#] {
            XCTAssertThrowsError(try HooplaProtocol.profile(Data(invalid.utf8), token: "fixture"))
        }
        let secrets = try Fixture.signedInSecrets()
        let transport = HooplaFixtureTransport()
        let source = provider(transport, secrets: secrets)
        secrets.rejectWrites()
        XCTAssertThrowsError(try source.selectPatron("b"))
        XCTAssertEqual(source.patron?.id, "a")
        await transport.add("fixture response must not escape", status: 401)
        do { try await source.signIn(email: "reader@example.test", password: "fixture"); XCTFail("Denied sign-in") }
        catch HooplaError.signIn { }
        XCTAssertEqual(source.patron?.id, "a")
    }
}

extension HooplaProviderTests {
    func testBorrowRenewReturnNeedSeparateConfirmationAndFreshCardProof() async throws {
        let transport = HooplaFixtureTransport([Fixture.detail()])
        let source = provider(transport, secrets: try Fixture.signedInSecrets())
        let offer = try await source.offer(for: Fixture.book())
        let borrow = try source.confirmation(for: .borrow, offer: offer)
        XCTAssertEqual(borrow.cardName, "City Library · Card 1")
        XCTAssertThrowsError(try source.confirmation(for: .returnLoan, offer: offer))
        let staged = await transport.requests
        XCTAssertEqual(staged.count, 1, "Presenting the dialog must not write or consume quota")
        XCTAssertEqual(staged.first?.url?.path, "/graphql")

        for action in [HooplaAction.borrow, .renew, .returnLoan] {
            let old = action == .borrow ? nil : (action == .renew ? Fixture.loan : Fixture.renewed)
            let new = action == .returnLoan ? nil : (action == .borrow ? Fixture.loan : Fixture.renewed)
            let choice: HooplaConfirmation
            if action == .borrow { choice = borrow }
            else { choice = try source.confirmation(for: action, offer: XCTUnwrap(source.shelf?.loans.first)) }
            await transport.add(Fixture.profile)
            await transport.add(Fixture.shelf(old))
            await transport.add(Fixture.detail(old ?? "null"))
            await transport.add("", status: action == .returnLoan ? 204 : 200)
            await transport.add(Fixture.shelf(new))
            await transport.add(Fixture.detail(new ?? "null"))
            try await source.confirm(choice)
            XCTAssertEqual(source.shelf?.loans.count, new == nil ? 0 : 1)
            do { try await source.confirm(choice); XCTFail("Replayed a confirmation") }
            catch HooplaError.changed { }
        }
        let requests = await transport.requests
        let writes = requests.filter { $0.url?.path.contains("borrowed-titles") == true }
        XCTAssertEqual(writes.map { $0.httpMethod }, ["POST", "POST", "DELETE"])
        XCTAssertEqual(writes.map { $0.url?.path }, [
            "/core/v2/users/12/patrons/a/borrowed-titles/42",
            "/core/v2/users/12/patrons/a/borrowed-titles/42/renew",
            "/core/users/12/patrons/a/borrowed-titles/42"
        ])
        XCTAssertEqual(writes.first?.url?.query, "returnBorrowedTitles=true")
        XCTAssertEqual(requests.filter { $0.url?.path == "/core/users" }.count, 3)
        XCTAssertTrue(requests.allSatisfy { $0.value(forHTTPHeaderField: "Authorization") == "Bearer fixture-session" })
        XCTAssertTrue(requests.filter { $0.url?.path != "/core/users" }.allSatisfy { $0.value(forHTTPHeaderField: "patron-id") == "a" })
    }

    func testNoWriteAfterChangedUserCardLicenseQuotaOrCirculation() async throws {
        let wrongUser = Fixture.profile.replacingOccurrences(of: #""id":12"#, with: #""id":13"#)
        let newLoan = Fixture.loan.replacingOccurrences(of: "loan-1", with: "loan-2")
        let attempts: [(HooplaAction, String, [String])] = [
            (.borrow, Fixture.detail(), [wrongUser]),
            (.borrow, Fixture.detail(), [Fixture.profile, Fixture.shelf(remaining: 0), Fixture.detail()]),
            (.borrow, Fixture.detail(), [Fixture.profile, Fixture.shelf(), Fixture.detail(license: "FLEX")]),
            (.borrow, Fixture.detail(), [Fixture.profile, Fixture.shelf(Fixture.loan), Fixture.detail()]),
            (.borrow, Fixture.detail(), [Fixture.profile, Fixture.shelf(), Fixture.detail(Fixture.foreign)]),
            (.renew, Fixture.detail(Fixture.loan), [Fixture.profile, Fixture.shelf(newLoan), Fixture.detail(newLoan)]),
            (.returnLoan, Fixture.detail(Fixture.loan), [Fixture.profile, Fixture.shelf(), Fixture.detail(Fixture.loan)]),
            (.returnLoan, Fixture.detail(Fixture.loan), [Fixture.profile, Fixture.shelf(Fixture.loan), Fixture.detail(newLoan)])
        ]
        for (action, initial, responses) in attempts {
            let transport = HooplaFixtureTransport([initial] + responses)
            let source = provider(transport, secrets: try Fixture.signedInSecrets())
            let offer = try await source.offer(for: Fixture.book())
            let pending = try source.confirmation(for: action, offer: offer)
            do { try await source.confirm(pending); XCTFail("Accepted changed loan state") }
            catch HooplaError.changed { }
            let requests = await transport.requests
            XCTAssertFalse(requests.contains { $0.url?.path.contains("borrowed-titles") == true })
        }
    }

    func testMalformedPartialAndExpiredCirculationsNeverBecomeBorrowable() async throws {
        let inactive = Fixture.loan.replacingOccurrences(of: "2098", with: "2001")
        let noRenewal = Fixture.loan.replacingOccurrences(of: "true", with: "false")
        let missing = Fixture.detail().replacingOccurrences(of: #""circulation":null,"#, with: "")
        let partial = Fixture.detail().replacingOccurrences(of: #""data":"#, with: #""errors":[{"message":"failed"}],"data":"#)
        let transport = HooplaFixtureTransport([Fixture.detail(inactive), Fixture.detail(noRenewal),
             Fixture.detail(license: "UNKNOWN"), missing, partial, Fixture.detail(Fixture.foreign)])
        let source = provider(transport, secrets: try Fixture.signedInSecrets())
        let expired = try await source.offer(for: Fixture.book())
        for action in [HooplaAction.renew, .returnLoan, .borrow] {
            XCTAssertThrowsError(try source.confirmation(for: action, offer: expired))
        }
        let blocked = try await source.offer(for: Fixture.book())
        XCTAssertThrowsError(try source.confirmation(for: .renew, offer: blocked))
        let unavailable = try await source.offer(for: Fixture.book())
        XCTAssertThrowsError(try source.confirmation(for: .borrow, offer: unavailable))
        for failure in [HooplaError.response, .response, .changed] {
            do { _ = try await source.offer(for: Fixture.book()); XCTFail("Missing card or circulation data") }
            catch { XCTAssertEqual(error as? HooplaError, failure) }
        }
    }

    func testAccountChangeMidRequestAndSwitchBackInvalidateShelfAndConfirmation() async throws {
        let transport = HooplaFixtureTransport([Fixture.detail(), Fixture.shelf(Fixture.loan), Fixture.detail(), Fixture.profile])
        let source = provider(transport, secrets: try Fixture.signedInSecrets())
        let original = try await source.offer(for: Fixture.book())
        let pending = try source.confirmation(for: .borrow, offer: original)
        await transport.beforeNextResponse {
            try await source.selectPatron("b")
            try await source.selectPatron("a")
        }
        do { try await source.refresh(); XCTFail("Published stale shelf") }
        catch HooplaError.changed { }
        XCTAssertNil(source.shelf)
        do { try await source.confirm(pending); XCTFail("Replayed old card confirmation") }
        catch HooplaError.changed { }
        let fresh = try await source.offer(for: Fixture.book())
        let choice = try source.confirmation(for: .borrow, offer: fresh)
        await transport.beforeNextResponse { try await source.disconnect() }
        do { try await source.confirm(choice); XCTFail("A disconnected card authorized a write") }
        catch HooplaError.changed { }
        XCTAssertNil(source.patron)
        let requests = await transport.requests
        XCTAssertEqual(requests.count, 4)
        XCTAssertFalse(requests.contains { $0.url?.path.contains("borrowed-titles") == true })
    }

    func testAcceptedHTTPStatusAloneDoesNotConfirmLoanAndDoesNotRetry() async throws {
        let transport = HooplaFixtureTransport([Fixture.detail(), Fixture.profile, Fixture.shelf(), Fixture.detail(),
                                                #"{"id":"claimed-success"}"#, Fixture.shelf(), Fixture.detail()])
        let source = provider(transport, secrets: try Fixture.signedInSecrets())
        let offer = try await source.offer(for: Fixture.book())
        let choice = try source.confirmation(for: .borrow, offer: offer)
        do { try await source.confirm(choice); XCTFail("Unverified borrow") }
        catch HooplaError.unconfirmed { }
        do { try await source.confirm(choice); XCTFail("Repeated an uncertain request") }
        catch HooplaError.changed { }
        XCTAssertNil(source.shelf)
        let requests = await transport.requests
        XCTAssertEqual(requests.filter { $0.url?.path.contains("borrowed-titles") == true }.count, 1)
    }
}

extension HooplaProviderTests {
    func testCardListRefreshNeverSilentlyChangesTheActiveLibrary() async throws {
        let reordered = """
            [{"userId":12,"patrons":[
               {"id":"new","libraryName":"New Library"},
               {"id":"b","libraryId":"south","libraryName":"City Library"},
               {"id":"a","libraryId":"north","libraryName":"City Library"}
            ]}]
            """
        let removed = #"{"userId":12,"patrons":[{"id":"new","libraryName":"New Library"}]}"#
        let transport = HooplaFixtureTransport([reordered, Fixture.shelf(Fixture.loan), removed])
        let secrets = try Fixture.signedInSecrets()
        let source = provider(transport, secrets: secrets)
        let originalScope = source.scope
        try await source.refresh(reloadCards: true)
        XCTAssertEqual(source.patrons.map(\.id), ["new", "b", "a"])
        XCTAssertEqual(source.patron?.id, "a")
        XCTAssertNotEqual(source.scope, originalScope)
        XCTAssertEqual(source.shelf?.loans.first?.scope, source.scope)
        XCTAssertEqual(provider(transport, secrets: secrets).patron?.id, "a")
        do { try await source.refresh(reloadCards: true); XCTFail("Automatically switched cards") }
        catch HooplaError.changed { }
        XCTAssertNil(source.shelf)
        XCTAssertEqual(source.patron?.id, "a")
        let requests = await transport.requests
        XCTAssertEqual(requests.count, 3)
        XCTAssertEqual(requests[1].value(forHTTPHeaderField: "patron-id"), "a")
    }

    func testNewestRefreshWinsAndDeniedRefreshHidesOldLoanControls() async throws {
        let transport = HooplaFixtureTransport([Fixture.shelf(Fixture.loan), Fixture.shelf(Fixture.renewed)])
        let source = provider(transport, secrets: try Fixture.signedInSecrets())
        await transport.beforeNextResponse { try await source.refresh() }
        do { try await source.refresh(); XCTFail("Stale response overwrote newer shelf") }
        catch is CancellationError { }
        let offer = try XCTUnwrap(source.shelf?.loans.first)
        guard case .borrowed(let loan) = offer.access else { return XCTFail("Expected a verified loan") }
        XCTAssertEqual(loan.dueAt, HooplaProtocol.dueDate("2098-02-15T00:00:00Z"))
        await transport.add(#"{"data":{"currentlyBorrowed":[]},"errors":[{"extensions":{"code":"UNAUTHENTICATED"}}]}"#)
        do { try await source.refresh(); XCTFail("Denied request published stale loans") }
        catch HooplaError.signIn { }
        XCTAssertNil(source.shelf)
        XCTAssertFalse(source.isBusy)
    }

    func testDisconnectBeforeTokenReturnPreventsProfileLookupAndResurrection() async throws {
        let transport = HooplaFixtureTransport(["fixture-session", Fixture.profile])
        let secrets = HooplaFixtureSecrets()
        let source = provider(transport, secrets: secrets)
        await transport.beforeNextResponse { try await source.disconnect() }
        do { try await source.signIn(email: "reader@example.test", password: "fixture"); XCTFail("Resurrected sign-in") }
        catch HooplaError.changed { }
        XCTAssertNil(source.patron)
        XCTAssertNil(try secrets.read(account: "hoopla.account.v1"))
        let requests = await transport.requests
        XCTAssertEqual(requests.count, 1)
    }
}
