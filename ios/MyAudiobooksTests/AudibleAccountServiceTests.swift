import Foundation
import XCTest
@testable import MyAudiobooks

private final class SyntheticSecretStore: AccountSecretStore, @unchecked Sendable {
    private let lock = NSLock()
    private var values: [String: Data] = [:]
    var failWrites = false // Test setup only, before async operations.
    func read(account: String) throws -> Data? { lock.lock(); defer { lock.unlock() }; return values[account] }
    func write(_ data: Data, account: String) throws {
        lock.lock(); defer { lock.unlock() }
        if failWrites { throw AudibleError.keychain(-1) }
        values[account] = data
    }
    func remove(account: String) throws { lock.lock(); defer { lock.unlock() }; values.removeValue(forKey: account) }
}
private actor SyntheticAudibleTransport: AudibleTransport {
    var responses: [AudibleHTTPResponse]
    var requests: [URLRequest] = []
    init(_ responses: [AudibleHTTPResponse]) { self.responses = responses }
    func send(_ request: URLRequest) async throws -> AudibleHTTPResponse {
        requests.append(request)
        guard !responses.isEmpty else { throw AudibleError.http(599) }
        return responses.removeFirst()
    }
}

private actor GatedAudibleTransport: AudibleTransport {
    let heldPath: String
    let heldReply: AudibleHTTPResponse
    let registrationReply: AudibleHTTPResponse
    var requestedPaths: [String] = []
    private var continuation: CheckedContinuation<AudibleHTTPResponse, Never>?
    var isWaiting: Bool { continuation != nil }
    init(path: String, reply: AudibleHTTPResponse, registration: AudibleHTTPResponse) {
        heldPath = path; heldReply = reply; registrationReply = registration
    }
    func send(_ request: URLRequest) async throws -> AudibleHTTPResponse {
        requestedPaths.append(request.url?.path ?? "")
        if request.url?.path == heldPath { return await withCheckedContinuation { continuation = $0 } }
        return registrationReply
    }
    func release() { continuation?.resume(returning: heldReply); continuation = nil }
}

@MainActor final class AudibleAccountServiceTests: XCTestCase {
    private func defaults() -> UserDefaults {
        let suite = "AudibleAccountTests." + UUID().uuidString
        let result = UserDefaults(suiteName: suite)!
        addTeardownBlock { result.removePersistentDomain(forName: suite) }
        return result
    }
    private func fixture() throws -> [String: Any] {
        let url = try XCTUnwrap(Bundle(for: Self.self).url(forResource: "audible-balanced-signing", withExtension: "json"))
        return try XCTUnwrap(JSONSerialization.jsonObject(with: Data(contentsOf: url)) as? [String: Any])
    }
    private func credential(expires: Date = .distantFuture) throws -> AudibleCredentials {
        let fixture = try fixture()
        return AudibleCredentials(marketID: "us", adpToken: fixture["adp_token"] as! String, privateKeyPEM: fixture["device_private_key"] as! String,
            accessToken: "synthetic-old", refreshToken: "synthetic-refresh", expiresAt: expires,
            deviceSerial: "0123456789ABCDEF", deviceType: AudibleProtocol.deviceType, customerID: "synthetic-customer")
    }
    private func response(_ json: [String: Any], status: Int = 200) throws -> AudibleHTTPResponse {
        AudibleHTTPResponse(status: status, data: try JSONSerialization.data(withJSONObject: json))
    }
    private func registration() throws -> AudibleHTTPResponse {
        let fixture = try fixture()
        return try response(["response": ["success": ["tokens": ["mac_dms": ["adp_token": fixture["adp_token"]!, "device_private_key": fixture["device_private_key"]!],
            "bearer": ["access_token": "synthetic-new", "refresh_token": "synthetic-refresh", "expires_in": 3600]],
            "extensions": ["customer_info": ["user_id": "synthetic-customer"]]]]])
    }
    private func callback() -> URL { URL(string: "https://www.amazon.com/ap/maplanding?openid.oa2.authorization_code=synthetic")! }
    func testEveryStoreRestoresTheSameIdentityAndUsesItsOwnAccountAndCatalogHosts() async throws {
        let expected: [(String, String, String)] = [
            ("us", "com", "AF2M0KC94RCEA"), ("uk", "co.uk", "A2I9A3Q2GNFNGQ"),
            ("de", "de", "AN7V1F1VY261K"), ("ca", "ca", "A2CQZ5RBY40XE"),
            ("br", "com.br", "A10J1VAYUDTYRN"), ("fr", "fr", "A2728XDNODOQ8T"),
            ("it", "it", "A2N7FU2W2BU2ZC"), ("es", "es", "ALMIKO4SZCSAR"),
            ("au", "com.au", "AN7EY7DTAW63G"), ("in", "in", "AJO3FBRUE6J4S"),
            ("jp", "co.jp", "A1QAP3MOU4173J")
        ]
        let package = try AudibleCatalog.package()
        XCTAssertEqual(AudibleMarket.all.map(\.id), expected.map { $0.0 })
        XCTAssertEqual(package.hosts.count, expected.count * 2)
        let secrets = SyntheticSecretStore(), settings = defaults()
        for (id, domain, marketplaceID) in expected {
            let market = try XCTUnwrap(AudibleMarket.all.first { $0.id == id })
            let apiHost = "api.audible." + domain, registrationHost = "api.amazon." + domain
            XCTAssertTrue(package.hosts.isSuperset(of: [apiHost, "www.audible." + domain]))
            let transport = SyntheticAudibleTransport([
                try registration(),
                try response(["access_token": "synthetic-refreshed", "expires_in": 3600]),
                try response(["items": []]), try metadata(),
                try response(["error_code": "000307"], status: 400),
                try response([:])
            ])
            let login = AudibleAccountService(defaults: settings, secretStore: secrets, transport: transport,
                now: { Date(timeIntervalSince1970: 1000) })
            try login.selectMarket(market)
            let attempt = try login.beginLogin()
            let query = URLComponents(url: attempt.url, resolvingAgainstBaseURL: false)?.queryItems
            XCTAssertEqual(query?.first(where: { $0.name == "marketPlaceId" })?.value, marketplaceID)
            XCTAssertEqual(attempt.url.host, "www.amazon." + domain)
            let wrongDomain = id == "us" ? "co.uk" : "com"
            let wrong = try XCTUnwrap(URL(string: "https://www.amazon.\(wrongDomain)/ap/maplanding?openid.oa2.authorization_code=synthetic"))
            XCTAssertThrowsError(try AudibleProtocol.callbackCode(wrong, attempt: attempt))
            let url = try XCTUnwrap(URL(string: "https://www.amazon.\(domain)/ap/maplanding?openid.oa2.authorization_code=synthetic"))
            try await login.completeLogin(callbackURL: url, attemptID: attempt.id)
            XCTAssertNotNil(try secrets.read(account: "audible." + id))
            let restored = AudibleAccountService(defaults: settings, secretStore: secrets, transport: transport,
                now: { Date(timeIntervalSince1970: 5000) })
            XCTAssertTrue(restored.isSignedIn)
            XCTAssertEqual(restored.market, market)
            try await restored.refreshLibrary()
            let info = try await restored.downloadInfo(asin: "B012345678", marketID: id)
            XCTAssertEqual(info.estimatedSourceBytes, 123)
            guard case .unsupported = try await restored.downloadLicense(asin: "B012345678", marketID: id) else {
                return XCTFail("Unexpected license response")
            }
            try await restored.signOut()
            XCTAssertNil(try secrets.read(account: "audible." + id))
            let requests = await transport.requests
            XCTAssertEqual(requests.compactMap { $0.url?.host },
                           [registrationHost, registrationHost, apiHost, apiHost, apiHost, registrationHost])
            XCTAssertEqual(requests.compactMap { $0.url?.path }, ["/auth/register", "/auth/token", "/1.0/library",
                "/1.0/content/B012345678/metadata", "/1.0/content/B012345678/licenserequest", "/auth/deregister"])
        }
    }
    func testLegacyAAXRequestSequenceAndActivationByteOrder() async throws {
        let current = try credential()
        var activation = Data(repeating: 0, count: 0x240)
        activation.replaceSubrange(8..<12, with: [0x78, 0x56, 0x34, 0x12])
        let prefix = Data([0,0,0,24,102,116,121,112,97,97,120,32])
        let transport = SyntheticAudibleTransport([
            try response(["item": ["asin": "B012345678", "available_codecs": [["enhanced_codec": "aax"], ["enhanced_codec": "lc_128_44100_STEREO"]]]]),
            AudibleHTTPResponse(status: 302, data: Data(), headers: ["Location": "https://cds.audible.com/audio?signature=a%2Bb%2Fc%3D&literal=cds.audible.com"]),
            AudibleHTTPResponse(status: 307, data: Data(), headers: ["Location": "https://media.example.com/audio?signature=synthetic"]),
            AudibleHTTPResponse(status: 200, data: prefix, headers: ["cOnTeNt-TyPe": "  AuDiO/AaX ; charset=binary"]),
            AudibleHTTPResponse(status: 200, data: activation, headers: ["Content-Type": "application/audible-activation"])
        ])
        let outcome = try await AudibleAPI(transport: transport).legacyAAX(asin: "B012345678", credentials: current, market: AudibleMarket.all[0], validate: {})
        guard case .ready(let license) = outcome, case .aax(let bytes) = license.protection else { return XCTFail("Expected legacy AAX") }
        XCTAssertEqual(bytes, Data([0x12,0x34,0x56,0x78]))
        XCTAssertEqual(license.fileExtension, "aax")
        let requests = await transport.requests
        XCTAssertEqual(requests.count, 5)
        XCTAssertEqual(URLComponents(url: requests[2].url!, resolvingAgainstBaseURL: false)?.percentEncodedQuery, "signature=a%2Bb%2Fc%3D&literal=cds.audible.com")
        XCTAssertEqual(requests[1].url?.host, "cde-ta-g7g.amazon.com")
        XCTAssertTrue(requests[1].url!.absoluteString.contains("LC_128_44100_stereo"))
        for index in [0,1,4] {
            XCTAssertNotNil(requests[index].value(forHTTPHeaderField: "x-adp-token"))
            XCTAssertNil(requests[index].value(forHTTPHeaderField: "User-Agent"))
        }
        for index in [2,3] {
            XCTAssertNil(requests[index].value(forHTTPHeaderField: "x-adp-token"))
            XCTAssertNil(requests[index].value(forHTTPHeaderField: "Range"))
            XCTAssertEqual(requests[index].value(forHTTPHeaderField: "User-Agent"), "com.audible.playersdk.player/3.96.1")
        }
        XCTAssertThrowsError(try AudibleAPI.activationBytes(Data(repeating: 0, count: 0x237)))
        XCTAssertThrowsError(try AudibleAPI.activationBytes(Data(repeating: 0, count: 65537)))
    }
    func testThrottledFallbackPersistsCooldownAndNeverRepeatsDeniedModernRequest() async throws {
        let store = SyntheticSecretStore()
        let current = try credential()
        try store.write(JSONEncoder().encode(current), account: "audible.us")
        let denied = try response(["content_license": ["status_code": "Denied", "license_denial_reasons": [["rejectionReason": "RequesterEligibility"], ["rejectionReason": "CustomerThrottled"]]]])
        let noLegacy = try response(["item": ["asin": "B012345678", "available_codecs": []]])
        let transport = SyntheticAudibleTransport([denied, noLegacy, noLegacy])
        let instant = Date(timeIntervalSince1970: 1700000000)
        let service = AudibleAccountService(defaults: defaults(), secretStore: store, transport: transport, now: { instant })
        _ = try await service.downloadLicense(asin: "B012345678", marketID: "us")
        _ = try await service.downloadLicense(asin: "B012345678", marketID: "us")
        let requests = await transport.requests
        XCTAssertEqual(requests.filter { $0.url!.path.contains("licenserequest") }.count, 1)
        let saved = try JSONDecoder().decode(AudibleAAXCooldown.self, from: XCTUnwrap(store.read(account: "audible.aax-cooldown.v1.us")))
        XCTAssertEqual(saved.until, instant.addingTimeInterval(3600))
        XCTAssertEqual(saved.deniedASINs, ["B012345678"])
        XCTAssertTrue(service.isSignedIn)
        XCTAssertFalse(saved.applies(serial: "replacement", now: instant))
        XCTAssertFalse(saved.applies(serial: current.deviceSerial, now: saved.until))
    }
    func testExplicitAlternateNeverIssuesModernLicenseAndDoesNotExtendCooldown() async throws {
        let store = SyntheticSecretStore(), current = try credential()
        try store.write(JSONEncoder().encode(current), account: "audible.us")
        let instant = Date(timeIntervalSince1970: 1700000000)
        let previous = AudibleAAXCooldown(serial: current.deviceSerial, until: instant.addingTimeInterval(1200), deniedASINs: ["B000000001"])
        try store.write(JSONEncoder().encode(previous), account: "audible.aax-cooldown.v1.us")
        let transport = SyntheticAudibleTransport([try response(["item": ["asin": "B012345678", "available_codecs": []]])])
        let service = AudibleAccountService(defaults: defaults(), secretStore: store, transport: transport, now: { instant })
        _ = try await service.downloadAlternateAAX(asin: "B012345678", marketID: "us")
        let requests = await transport.requests
        XCTAssertEqual(requests.count, 1)
        XCTAssertEqual(requests.first?.url?.path, "/1.0/library/B012345678")
        let saved = try JSONDecoder().decode(AudibleAAXCooldown.self, from: XCTUnwrap(store.read(account: "audible.aax-cooldown.v1.us")))
        XCTAssertEqual(saved.until, previous.until)
        XCTAssertEqual(saved.deniedASINs, ["B000000001", "B012345678"])
    }
    func testLegacyRejectsUntrustedInitialRedirectBeforeSendingCredentials() async throws {
        let transport = SyntheticAudibleTransport([
            try response(["item": ["asin": "B012345678", "available_codecs": [["enhanced_codec": "aax"]]]]),
            AudibleHTTPResponse(status: 302, data: Data(), headers: ["Location": "https://untrusted.example.com/audio"])
        ])
        do {
            _ = try await AudibleAPI(transport: transport).legacyAAX(asin: "B012345678", credentials: credential(), market: AudibleMarket.all[0], validate: {})
            XCTFail("Untrusted initial redirect accepted")
        } catch { XCTAssertEqual(error as? AudibleError, .invalidDownloadURL) }
        let count = await transport.requests.count
        XCTAssertEqual(count, 2)
    }
    func testLegacy429StopsBeforeModernAndRetainsRetryAfter() async throws {
        let store = SyntheticSecretStore(), current = try credential()
        try store.write(JSONEncoder().encode(current), account: "audible.us")
        let instant = Date(timeIntervalSince1970: 1700000000)
        let cooldown = AudibleAAXCooldown(serial: current.deviceSerial, until: instant.addingTimeInterval(3600), deniedASINs: [])
        try store.write(JSONEncoder().encode(cooldown), account: "audible.aax-cooldown.v1.us")
        let transport = SyntheticAudibleTransport([AudibleHTTPResponse(status: 429, data: Data(), headers: ["Retry-After": "120"])])
        let service = AudibleAccountService(defaults: defaults(), secretStore: store, transport: transport, now: { instant })
        do { _ = try await service.downloadLicense(asin: "B012345678", marketID: "us"); XCTFail("Rate limit ignored") }
        catch { XCTAssertEqual(error as? AudibleError, .rateLimited(120)) }
        let requests = await transport.requests
        XCTAssertEqual(requests.count, 1)
        XCTAssertFalse(requests[0].url!.path.contains("licenserequest"))
    }
    func testCooldownUnavailableThenModernThrottleDoesNotRepeatLegacyAndKeepsNewest256() async throws {
        let store = SyntheticSecretStore(), current = try credential()
        try store.write(JSONEncoder().encode(current), account: "audible.us")
        let instant = Date(timeIntervalSince1970: 1700000000)
        let titles = (0..<256).map { String(format: "B%09d", $0) }
        let cooldown = AudibleAAXCooldown(serial: current.deviceSerial, until: instant.addingTimeInterval(1200), deniedASINs: titles)
        try store.write(JSONEncoder().encode(cooldown), account: "audible.aax-cooldown.v1.us")
        let transport = SyntheticAudibleTransport([
            try response(["item": ["asin": "B012345678", "available_codecs": []]]),
            try response(["content_license": ["status_code": "Denied", "license_denial_reasons": [["rejectionReason": "CustomerThrottled"]]]])
        ])
        let service = AudibleAccountService(defaults: defaults(), secretStore: store, transport: transport, now: { instant })
        _ = try await service.downloadLicense(asin: "B012345678", marketID: "us")
        let requests = await transport.requests
        XCTAssertEqual(requests.count, 2)
        XCTAssertEqual(requests.filter { $0.url!.path == "/1.0/library/B012345678" }.count, 1)
        let saved = try JSONDecoder().decode(AudibleAAXCooldown.self, from: XCTUnwrap(store.read(account: "audible.aax-cooldown.v1.us")))
        XCTAssertEqual(saved.deniedASINs.count, 256)
        XCTAssertEqual(saved.deniedASINs.last, "B012345678")
        XCTAssertFalse(saved.deniedASINs.contains(titles[0]))
        XCTAssertEqual(saved.until, cooldown.until)
    }
    func testLegacyDiagnosticsSeparateEveryUnavailableBoundaryWithoutProviderText() async throws {
        let item = try response(["item": ["asin": "B012345678", "available_codecs": [["enhanced_codec": "aax"]]]])
        let redirect = AudibleHTTPResponse(status: 302, data: Data(), headers: ["Location": "https://cds.audible.com/audio?secret=synthetic"])
        let audio = AudibleHTTPResponse(status: 200, data: Data([0,0,0,24,102,116,121,112,97,97,120,32]), headers: ["Content-Type": "audio/aax"])
        let cases: [([AudibleHTTPResponse], AudibleLegacyDiagnostic.Stage, AudibleLegacyDiagnostic.Reason, Int?)] = [
            ([AudibleHTTPResponse(status: 403, data: Data("secret provider text".utf8))], .libraryMetadata, .httpStatus, 403),
            ([try response(["item": ["asin": "B012345678", "available_codecs": []]])], .codecSelection, .noSupportedCodec, 200),
            ([item, AudibleHTTPResponse(status: 200, data: Data())], .downloadRedirect, .httpStatus, 200),
            ([item, AudibleHTTPResponse(status: 302, data: Data())], .downloadRedirect, .missingLocation, 302),
            ([item, redirect, AudibleHTTPResponse(status: 200, data: Data("secret HTML".utf8), headers: ["Content-Type": "text/html"])], .contentProbe, .unexpectedContentType, 200),
            ([item, redirect, AudibleHTTPResponse(status: 200, data: audio.data, headers: ["Content-Type": "text/html"])], .contentProbe, .unexpectedContentType, 200),
            ([item, redirect, AudibleHTTPResponse(status: 200, data: Data(repeating: 0, count: 12), headers: ["Content-Type": "audio/aax"])], .contentProbe, .missingFileSignature, 200),
            ([item, redirect, audio, AudibleHTTPResponse(status: 200, data: Data(), headers: ["Content-Type": "text/html"])], .activationRegister, .unexpectedContentType, 200),
            ([item, redirect, audio, AudibleHTTPResponse(status: 200, data: Data(), headers: ["Content-Type": "application/audible-activation"])], .activationDecode, .invalidActivationLength, 200),
            ([AudibleHTTPResponse(status: 429, data: Data())], .libraryMetadata, .throttled, 429)
        ]
        for (responses, stage, reason, status) in cases {
            var diagnostic: AudibleLegacyDiagnostic?
            do {
                _ = try await AudibleAPI(transport: SyntheticAudibleTransport(responses)).legacyAAX(asin: "B012345678", credentials: credential(), market: AudibleMarket.all[0], validate: {}, onDiagnostic: { diagnostic = $0 })
            } catch { /* Invalid activation and throttles remain typed errors, not unsupported. */ }
            XCTAssertEqual(diagnostic?.stage, stage)
            XCTAssertEqual(diagnostic?.reason, reason)
            XCTAssertEqual(diagnostic?.httpStatus, status)
            XCTAssertFalse(diagnostic!.summary.contains("secret"))
            XCTAssertFalse(diagnostic!.summary.contains("https"))
            XCTAssertFalse(diagnostic!.summary.contains("B012345678"))
        }
    }
    func testSuccessfulLibraryPersistencePublishesSnapshotAndSyncNotice() async throws {
        let store = SyntheticSecretStore()
        try store.write(JSONEncoder().encode(credential()), account: "audible.us")
        let transport = SyntheticAudibleTransport([try response(["items": [["asin": "B012345678", "title": "Synthetic"]]])])
        let service = AudibleAccountService(defaults: defaults(), secretStore: store, transport: transport)
        var persisted = false
        service.onLibrarySnapshot = { snapshot in
            XCTAssertTrue(service.library.isEmpty)
            XCTAssertNil(service.notice)
            XCTAssertEqual(snapshot.items.count, 1)
            persisted = true
        }
        try await service.refreshLibrary()
        XCTAssertTrue(persisted)
        XCTAssertEqual(service.library.count, 1)
        XCTAssertEqual(service.notice, "Audible books synced to your Library.")
        XCTAssertNil(service.errorMessage)
    }
    func testLibraryPersistenceFailureDoesNotPublishSuccessfulSnapshot() async throws {
        let store = SyntheticSecretStore()
        try store.write(JSONEncoder().encode(credential()), account: "audible.us")
        let transport = SyntheticAudibleTransport([try response(["items": [["asin": "B012345678", "title": "Synthetic", "series": [["title": "Series", "sequence": "2"]]]]])])
        let service = AudibleAccountService(defaults: defaults(), secretStore: store, transport: transport)
        service.onLibrarySnapshot = { snapshot in
            XCTAssertEqual(snapshot.items.first?.series, "Series #2")
            throw AudibleError.keychain(-1)
        }
        do { try await service.refreshLibrary(); XCTFail("Persistence failure swallowed") }
        catch { XCTAssertEqual(error as? AudibleError, .keychain(-1)) }
        XCTAssertTrue(service.library.isEmpty)
        XCTAssertNotNil(service.errorMessage)
    }
    func testProbeDiagnosticUsesOnlyCoarseMIMEAndSignatureBooleans() {
        let prefix = Data([0,0,0,24,102,116,121,112,97,97,120,32])
        for (raw, expected) in [(" audio/mp4 ; charset=binary", AudibleLegacyDiagnostic.MIME.mp4),
                                ("TEXT/HTML;secret=hidden", .html), ("application/json", .json),
                                ("text/xml", .xml), ("application/octet-stream", .octetStream),
                                ("audio/unknown-provider-format", .otherAudio), ("private/secret-value", .other), ("", .missing)] {
            let diagnostic = AudibleLegacyDiagnostic.probe(AudibleHTTPResponse(status: 200, data: prefix, headers: ["CONTENT-TYPE": raw]), reason: .unexpectedContentType)
            XCTAssertEqual(diagnostic.mime, expected)
            XCTAssertEqual(diagnostic.has12Bytes, true)
            XCTAssertEqual(diagnostic.hasFileSignature, true)
            XCTAssertFalse(diagnostic.summary.contains("secret"))
            XCTAssertFalse(diagnostic.summary.contains("hidden"))
        }
        let html = AudibleLegacyDiagnostic.probe(AudibleHTTPResponse(status: 200, data: Data("<!doctype html>".utf8), headers: ["Content-Type": "text/html"]), reason: .unexpectedContentType)
        XCTAssertEqual(html.mime, .html); XCTAssertEqual(html.hasFileSignature, false)
        let short = AudibleLegacyDiagnostic.probe(AudibleHTTPResponse(status: 200, data: prefix.prefix(8)), reason: .missingFileSignature)
        XCTAssertEqual(short.has12Bytes, false); XCTAssertEqual(short.hasFileSignature, false)
    }
    func testNonThrottledDenialDoesNotRequestLegacyAAX() async throws {
        let store = SyntheticSecretStore()
        try store.write(JSONEncoder().encode(credential()), account: "audible.us")
        let transport = SyntheticAudibleTransport([try response(["content_license": ["status_code": "Denied", "license_denial_reasons": [["rejectionReason": "RequesterEligibility"]]]])])
        let service = AudibleAccountService(defaults: defaults(), secretStore: store, transport: transport)
        guard case .denied(.denied) = try await service.downloadLicense(asin: "B012345678", marketID: "us") else { return XCTFail("Expected denial") }
        let count = await transport.requests.count
        XCTAssertEqual(count, 1)
        XCTAssertNil(try store.read(account: "audible.aax-cooldown.v1.us"))
    }
    func testLoginIsSingleUseAndStartupDoesNotContactAccount() async throws {
        let store = SyntheticSecretStore(), transport = SyntheticAudibleTransport([try registration()])
        let service = AudibleAccountService(defaults: defaults(), secretStore: store, transport: transport)
        XCTAssertFalse(service.isSignedIn)
        let initial = await transport.requests
        XCTAssertTrue(initial.isEmpty)
        let attempt = try service.beginLogin()
        try await service.completeLogin(callbackURL: callback(), attemptID: attempt.id)
        XCTAssertTrue(service.isSignedIn)
        XCTAssertNil(service.loginAttempt)
        XCTAssertNotNil(try store.read(account: "audible.us"))
        do { try await service.completeLogin(callbackURL: callback(), attemptID: attempt.id); XCTFail("Replay accepted") }
        catch { XCTAssertEqual(error as? AudibleError, .noPendingLogin) }
        let requests = await transport.requests
        XCTAssertEqual(requests.count, 1)
        XCTAssertEqual(requests.first?.url?.host, "api.amazon.com")
    }
    func testInvalidAndExpiredCallbacksConsumeAttemptWithoutRequests() async throws {
        let transport = SyntheticAudibleTransport([])
        var time = Date(timeIntervalSince1970: 1000)
        let service = AudibleAccountService(defaults: defaults(), secretStore: SyntheticSecretStore(), transport: transport, now: { time })
        let invalid = try service.beginLogin()
        do { try await service.completeLogin(callbackURL: URL(string: "https://attacker.test/ap/maplanding?openid.oa2.authorization_code=x")!, attemptID: invalid.id); XCTFail() }
        catch { XCTAssertEqual(error as? AudibleError, .invalidCallback) }
        XCTAssertNil(service.loginAttempt)
        let expired = try service.beginLogin(); time.addTimeInterval(601)
        do { try await service.completeLogin(callbackURL: callback(), attemptID: expired.id); XCTFail() }
        catch { XCTAssertEqual(error as? AudibleError, .loginExpired) }
        let requests = await transport.requests; XCTAssertTrue(requests.isEmpty)
    }
    func testFailedReplacementWritePreservesOriginalCredentials() async throws {
        let store = SyntheticSecretStore()
        let old = try JSONEncoder().encode(credential())
        try store.write(old, account: "audible.us")
        store.failWrites = true
        let service = AudibleAccountService(defaults: defaults(), secretStore: store, transport: SyntheticAudibleTransport([try registration()]))
        let attempt = try service.beginLogin()
        do { try await service.completeLogin(callbackURL: callback(), attemptID: attempt.id); XCTFail() } catch { }
        XCTAssertTrue(service.isSignedIn)
        XCTAssertEqual(try store.read(account: "audible.us"), old)
    }
    func testLibraryPaginationDeduplicatesAndCommitsOnlyCompleteSnapshot() async throws {
        let creds = try credential()
        let first: [[String: Any]] = (0..<200).map { ["asin": String(format: "B%09d", $0), "title": "Synthetic \($0)"] }
        let last: [[String: Any]] = [["asin": "B000000199", "title": "Duplicate"], ["asin": "B000000200", "title": "Last"]]
        let transport = SyntheticAudibleTransport([try response(["items": first]), try response(["items": last])])
        let api = AudibleAPI(transport: transport)
        let snapshot = try await api.library(creds, market: AudibleMarket.all[0])
        XCTAssertEqual(snapshot.items.count, 201)
        XCTAssertEqual(snapshot.items.last?.title, "Last")
        let requests = await transport.requests
        XCTAssertEqual(requests.count, 2)
        XCTAssertTrue(requests[0].allHTTPHeaderFields?.keys.contains(where: { $0.lowercased() == "x-adp-signature" }) == true)
        let repeated = SyntheticAudibleTransport([try response(["items": first]), try response(["items": first])])
        do { _ = try await AudibleAPI(transport: repeated).library(creds, market: AudibleMarket.all[0]); XCTFail("Repeated page accepted") }
        catch { XCTAssertEqual(error as? AudibleError, .paginationLimit) }
    }
    func testExpiredAccessTokenRefreshesBeforeLibraryAndPersistsSafely() async throws {
        let store = SyntheticSecretStore()
        try store.write(try JSONEncoder().encode(credential(expires: Date(timeIntervalSince1970: 900))), account: "audible.us")
        let transport = SyntheticAudibleTransport([try response(["access_token": "synthetic-refreshed", "expires_in": 3600]), try response(["items": []])])
        let service = AudibleAccountService(defaults: defaults(), secretStore: store, transport: transport, now: { Date(timeIntervalSince1970: 1000) })
        try await service.refreshLibrary()
        let saved = try JSONDecoder().decode(AudibleCredentials.self, from: XCTUnwrap(store.read(account: "audible.us")))
        XCTAssertEqual(saved.accessToken, "synthetic-refreshed")
        let requests = await transport.requests
        XCTAssertEqual(requests[0].url?.path, "/auth/token")
        XCTAssertEqual(requests[1].url?.path, "/1.0/library")
    }
    func testLicenseCannotSilentlyUseAnotherMarketplace() async throws {
        let store = SyntheticSecretStore()
        try store.write(try JSONEncoder().encode(credential()), account: "audible.us")
        let transport = SyntheticAudibleTransport([])
        let service = AudibleAccountService(defaults: defaults(), secretStore: store, transport: transport)
        do { _ = try await service.downloadLicense(asin: "B000000001", marketID: "uk"); XCTFail() }
        catch { XCTAssertEqual(error as? AudibleError, .unsupportedMarket) }
        let requests = await transport.requests
        XCTAssertTrue(requests.isEmpty)
    }
    func testReplacementInvalidatesOldLicenseAndRefreshCompletions() async throws {
        for path in ["/1.0/content/B000000001/licenserequest", "/auth/token"] {
            let store = SyntheticSecretStore()
            let expired = path == "/auth/token"
            try store.write(try JSONEncoder().encode(credential(expires: expired ? Date(timeIntervalSince1970: 900) : .distantFuture)), account: "audible.us")
            let reply: AudibleHTTPResponse
            if expired { reply = try response(["access_token": "synthetic-obsolete-refresh", "expires_in": 3600]) }
            else { reply = try response(["content_license": ["status_code": "Denied"]]) }
            let transport = GatedAudibleTransport(path: path, reply: reply, registration: try registration())
            let service = AudibleAccountService(defaults: defaults(), secretStore: store, transport: transport, now: { Date(timeIntervalSince1970: 1000) })
            var changes = 0
            service.onAccountChanged = { changes += 1 }
            let oldOperation = Task { try await service.downloadLicense(asin: "B000000001", marketID: "us") }
            for _ in 0..<1000 { if await transport.isWaiting { break }; await Task.yield() }
            let waiting = await transport.isWaiting
            XCTAssertTrue(waiting)
            let attempt = try service.beginLogin()
            try await service.completeLogin(callbackURL: callback(), attemptID: attempt.id)
            await transport.release()
            do { _ = try await oldOperation.value; XCTFail("Old account operation escaped replacement generation") }
            catch { XCTAssertTrue(error is CancellationError || error as? AudibleError == .staleOperation) }
            let data = try XCTUnwrap(store.read(account: "audible.us"))
            let current = try JSONDecoder().decode(AudibleCredentials.self, from: data)
            XCTAssertEqual(current.accessToken, "synthetic-new")
            XCTAssertEqual(changes, 1)
            XCTAssertFalse(service.isWorking)
        }
    }
    func testSuspendedRefreshMarketplaceSwitchPreventsOutboundLicenseWithOldCredentials() async throws {
        let store = SyntheticSecretStore()
        try store.write(try JSONEncoder().encode(credential(expires: Date(timeIntervalSince1970: 900))), account: "audible.us")
        let transport = GatedAudibleTransport(path: "/auth/token", reply: try response(["access_token": "synthetic-obsolete", "expires_in": 3600]), registration: try registration())
        let service = AudibleAccountService(defaults: defaults(), secretStore: store, transport: transport, now: { Date(timeIntervalSince1970: 1000) })
        let oldOperation = Task { try await service.downloadLicense(asin: "B000000001", marketID: "us") }
        for _ in 0..<1000 { if await transport.isWaiting { break }; await Task.yield() }
        let waiting = await transport.isWaiting
        XCTAssertTrue(waiting)
        try service.selectMarket(AudibleMarket.all[1])
        await transport.release()
        do { _ = try await oldOperation.value; XCTFail("Old account operation escaped marketplace switch") }
        catch { XCTAssertTrue(error is CancellationError || error as? AudibleError == .staleOperation) }
        XCTAssertEqual(service.market.id, "uk")
        XCTAssertFalse(service.isSignedIn)
        let paths = await transport.requestedPaths
        XCTAssertEqual(paths, ["/auth/token"])
        let saved = try JSONDecoder().decode(AudibleCredentials.self, from: XCTUnwrap(store.read(account: "audible.us")))
        XCTAssertEqual(saved.accessToken, "synthetic-old")
        XCTAssertNil(try store.read(account: "audible.uk"))
    }
    func testExplicitCancellationDuringRegistrationPreservesOldAccountAndSuccessfulDismissalIsNoop() async throws {
        let store = SyntheticSecretStore()
        let original = try JSONEncoder().encode(credential())
        try store.write(original, account: "audible.us")
        let transport = GatedAudibleTransport(path: "/auth/register", reply: try registration(), registration: try registration())
        let service = AudibleAccountService(defaults: defaults(), secretStore: store, transport: transport)
        var changes = 0
        service.onAccountChanged = { changes += 1 }
        let attempt = try service.beginLogin()
        let pending = Task { try await service.completeLogin(callbackURL: callback(), attemptID: attempt.id) }
        for _ in 0..<1000 { if await transport.isWaiting { break }; await Task.yield() }
        let waiting = await transport.isWaiting
        XCTAssertTrue(waiting)
        service.cancelLogin()
        await transport.release()
        do { try await pending.value; XCTFail("Cancelled registration was adopted") }
        catch { XCTAssertTrue(error is CancellationError || error as? AudibleError == .staleOperation) }
        XCTAssertEqual(try store.read(account: "audible.us"), original)
        XCTAssertTrue(service.isSignedIn); XCTAssertFalse(service.isWorking); XCTAssertEqual(changes, 0)
        let completedTransport = SyntheticAudibleTransport([try registration()])
        let completed = AudibleAccountService(defaults: defaults(), secretStore: store, transport: completedTransport)
        let next = try completed.beginLogin()
        try await completed.completeLogin(callbackURL: callback(), attemptID: next.id)
        completed.cancelLogin() // Normal sheet dismissal after success must not undo adoption.
        XCTAssertTrue(completed.isSignedIn)
        let saved = try JSONDecoder().decode(AudibleCredentials.self, from: XCTUnwrap(store.read(account: "audible.us")))
        XCTAssertEqual(saved.accessToken, "synthetic-new")
    }
    func testUnsupportedNativeSigningReplacementKeepsPreviousAccount() async throws {
        let store = SyntheticSecretStore()
        let original = try JSONEncoder().encode(credential())
        try store.write(original, account: "audible.us")
        let url = try XCTUnwrap(Bundle(for: Self.self).url(forResource: "audible-signing", withExtension: "json"))
        let unsupported = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(contentsOf: url)) as? [String: Any])
        let bad = try response(["response": ["success": ["tokens": ["mac_dms": ["adp_token": unsupported["adp_token"]!, "device_private_key": unsupported["device_private_key"]!],
            "bearer": ["access_token": "synthetic-rejected", "refresh_token": "synthetic-refresh", "expires_in": 3600]],
            "extensions": ["customer_info": ["user_id": "synthetic-customer"]]]]])
        let service = AudibleAccountService(defaults: defaults(), secretStore: store, transport: SyntheticAudibleTransport([bad]))
        var changes = 0
        service.onAccountChanged = { changes += 1 }
        let attempt = try service.beginLogin()
        do { try await service.completeLogin(callbackURL: callback(), attemptID: attempt.id); XCTFail("Unsupported key replaced account") }
        catch { XCTAssertEqual(error as? AudibleError, .unsupportedSigningKey) }
        XCTAssertEqual(try store.read(account: "audible.us"), original)
        XCTAssertTrue(service.isSignedIn); XCTAssertEqual(changes, 0)
    }
    func testIPhoneLicenseRequestMatchesBaselineHeadersAndBody() async throws {
        let transport = SyntheticAudibleTransport([try response(["content_license": ["status_code": "Denied"]])])
        let id = String(repeating: "A", count: 40)
        let api = AudibleAPI(transport: transport, now: { Date(timeIntervalSince1970: 1000) }, requestID: { id })
        let result = try await api.license(asin: "B000000001", credentials: credential(), market: AudibleMarket.all[0])
        if case .denied(.denied) = result.outcome {} else { XCTFail("Expected provider denial") }
        let requests = await transport.requests
        let request = try XCTUnwrap(requests.first)
        XCTAssertEqual(request.value(forHTTPHeaderField: "X-Amzn-RequestId"), id)
        XCTAssertEqual(request.value(forHTTPHeaderField: "X-ADP-SW"), "37801821")
        XCTAssertEqual(request.value(forHTTPHeaderField: "X-ADP-Transport"), "WIFI")
        XCTAssertEqual(request.value(forHTTPHeaderField: "X-ADP-LTO"), "120")
        XCTAssertEqual(request.value(forHTTPHeaderField: "X-Device-Type-Id"), AudibleProtocol.deviceType)
        XCTAssertEqual(request.value(forHTTPHeaderField: "device_idiom"), "phone")
        XCTAssertEqual(request.value(forHTTPHeaderField: "User-Agent"), AudibleProtocol.userAgent)
        let body = try XCTUnwrap(JSONSerialization.jsonObject(with: XCTUnwrap(request.httpBody)) as? [String: Any])
        XCTAssertEqual(body["supported_drm_types"] as? [String], ["Mpeg", "Adrm"])
        XCTAssertEqual(body["quality"] as? String, "High")
        XCTAssertEqual(body["consumption_type"] as? String, "Download")
        XCTAssertEqual(body["response_groups"] as? String, "last_position_heard,pdf_url,content_reference")
        XCTAssertNil(body["supported_media_features"])
        let invalid = SyntheticAudibleTransport([])
        do {
            _ = try await AudibleAPI(transport: invalid, requestID: { "invalid" }).license(asin: "B000000001", credentials: credential(), market: AudibleMarket.all[0])
            XCTFail("Invalid request identifier accepted")
        } catch { XCTAssertEqual(error as? AudibleError, .malformedResponse) }
        let invalidRequests = await invalid.requests
        XCTAssertTrue(invalidRequests.isEmpty)
    }

    func testSignoutRemovesOnlySelectedAccountAndPreservesOtherMarket() async throws {
        let store = SyntheticSecretStore()
        try store.write(try JSONEncoder().encode(credential()), account: "audible.us")
        try store.write(Data("synthetic-other-market".utf8), account: "audible.uk")
        let transport = SyntheticAudibleTransport([try response([:])])
        let service = AudibleAccountService(defaults: defaults(), secretStore: store, transport: transport)
        try await service.signOut()
        XCTAssertFalse(service.isSignedIn); XCTAssertTrue(service.library.isEmpty)
        XCTAssertNil(try store.read(account: "audible.us")); XCTAssertNotNil(try store.read(account: "audible.uk"))
        let requests = await transport.requests
        XCTAssertEqual(requests.first?.value(forHTTPHeaderField: "x-amz-access-token"), "synthetic-old")
        XCTAssertEqual(requests.first?.url?.path, "/auth/deregister")
    }
    private func metadata(bytes: Int = 123, asin: String = "B012345678") throws -> AudibleHTTPResponse {
        try response(["content_metadata": ["content_reference": ["asin": asin, "codec": "aaxc", "content_size_in_bytes": bytes]]])
    }
    func testDownloadEstimateUsesOnlySignedHighAdrmMetadataGET() async throws {
        let transport = SyntheticAudibleTransport([try metadata()])
        let result = try await AudibleAPI(transport: transport).downloadInfo(asin: "B012345678", credentials: credential(), market: AudibleMarket.all[0])
        XCTAssertEqual(result.estimatedSourceBytes, 123)
        let requests = await transport.requests
        XCTAssertEqual(requests.count, 1)
        let request = try XCTUnwrap(requests.first)
        XCTAssertEqual(request.httpMethod, "GET"); XCTAssertNil(request.httpBody)
        XCTAssertEqual(request.url?.host, "api.audible.com")
        XCTAssertEqual(request.url?.path, "/1.0/content/B012345678/metadata")
        let query = URLComponents(url: try XCTUnwrap(request.url), resolvingAgainstBaseURL: false)?.queryItems ?? []
        XCTAssertEqual(Dictionary(uniqueKeysWithValues: query.map { ($0.name, $0.value ?? "") }), ["drm_type": "Adrm", "quality": "High", "response_groups": "content_reference"])
        XCTAssertNotNil(request.value(forHTTPHeaderField: "x-adp-token"))
        XCTAssertNotNil(request.value(forHTTPHeaderField: "x-adp-signature"))
    }
    func testDownloadEstimateCacheIsRecordingScopedExpiresAndExplicitRetryRefreshes() async throws {
        let store = SyntheticSecretStore(); try store.write(JSONEncoder().encode(credential()), account: "audible.us")
        var time = Date(timeIntervalSince1970: 1000)
        let transport = SyntheticAudibleTransport([try metadata(bytes: 123), try metadata(bytes: 456, asin: "B000000001"), try metadata(bytes: 789), try metadata(bytes: 900)])
        let service = AudibleAccountService(defaults: defaults(), secretStore: store, transport: transport, now: { time })
        let first = try await service.downloadInfo(asin: "B012345678", marketID: "us")
        let cached = try await service.downloadInfo(asin: "B012345678", marketID: "us")
        XCTAssertEqual(first, cached)
        let other = try await service.downloadInfo(asin: "B000000001", marketID: "us")
        XCTAssertEqual(other.estimatedSourceBytes, 456)
        let retried = try await service.downloadInfo(asin: "B012345678", marketID: "us", refresh: true)
        XCTAssertEqual(retried.estimatedSourceBytes, 789)
        time.addTimeInterval(601)
        let expired = try await service.downloadInfo(asin: "B012345678", marketID: "us")
        XCTAssertEqual(expired.estimatedSourceBytes, 900)
        let requests = await transport.requests
        XCTAssertEqual(requests.count, 4)
        XCTAssertTrue(requests.allSatisfy { $0.url?.path.hasSuffix("/metadata") == true })
    }
    func testUnknownDownloadEstimateHasShortTTLAndErrorsAreNotCached() async throws {
        let store = SyntheticSecretStore(); try store.write(JSONEncoder().encode(credential()), account: "audible.us")
        var time = Date(timeIntervalSince1970: 1000)
        let transport = SyntheticAudibleTransport([try response([:]), try response([:], status: 503), try metadata()])
        let service = AudibleAccountService(defaults: defaults(), secretStore: store, transport: transport, now: { time })
        let unknown = try await service.downloadInfo(asin: "B012345678", marketID: "us")
        XCTAssertEqual(unknown, .unknown)
        _ = try await service.downloadInfo(asin: "B012345678", marketID: "us")
        time.addTimeInterval(61)
        do { _ = try await service.downloadInfo(asin: "B012345678", marketID: "us"); XCTFail("HTTP error hidden") } catch { XCTAssertEqual(error as? AudibleError, .http(503)) }
        let result = try await service.downloadInfo(asin: "B012345678", marketID: "us")
        XCTAssertEqual(result.estimatedSourceBytes, 123)
        let count = await transport.requests.count; XCTAssertEqual(count, 3)
    }
    func testDownloadEstimateRejectsMarketMismatchWithoutNetwork() async throws {
        let store = SyntheticSecretStore(); try store.write(JSONEncoder().encode(credential()), account: "audible.us")
        let transport = SyntheticAudibleTransport([])
        let service = AudibleAccountService(defaults: defaults(), secretStore: store, transport: transport)
        do { _ = try await service.downloadInfo(asin: "B012345678", marketID: "uk"); XCTFail("Cross-market estimate accepted") } catch { XCTAssertEqual(error as? AudibleError, .unsupportedMarket) }
        let requests = await transport.requests; XCTAssertTrue(requests.isEmpty)
    }
    func testSuspendedDownloadEstimateCannotEscapeAccountChange() async throws {
        let store = SyntheticSecretStore(); try store.write(JSONEncoder().encode(credential()), account: "audible.us")
        let transport = GatedAudibleTransport(path: "/1.0/content/B012345678/metadata", reply: try metadata(), registration: try response([:]))
        let service = AudibleAccountService(defaults: defaults(), secretStore: store, transport: transport)
        let scope = service.downloadInfoScope
        let operation = Task { try await service.downloadInfo(asin: "B012345678", marketID: "us") }
        for _ in 0..<1000 { if await transport.isWaiting { break }; await Task.yield() }
        let waiting = await transport.isWaiting; XCTAssertTrue(waiting)
        try service.selectMarket(AudibleMarket.all[1])
        XCTAssertNotEqual(service.downloadInfoScope, scope)
        await transport.release()
        do { _ = try await operation.value; XCTFail("Stale metadata accepted") } catch { XCTAssertEqual(error as? AudibleError, .staleOperation) }
        try service.selectMarket(AudibleMarket.all[0])
        let fresh = Task { try await service.downloadInfo(asin: "B012345678", marketID: "us") }
        for _ in 0..<1000 { if await transport.isWaiting { break }; await Task.yield() }
        await transport.release(); _ = try await fresh.value
        let paths = await transport.requestedPaths; XCTAssertEqual(paths.count, 2)
    }
    func testCancelledMetadataRequestNeverPublishesOrCachesItsResult() async throws {
        let store = SyntheticSecretStore(); try store.write(JSONEncoder().encode(credential()), account: "audible.us")
        let transport = GatedAudibleTransport(path: "/1.0/content/B012345678/metadata", reply: try metadata(), registration: try response([:]))
        let service = AudibleAccountService(defaults: defaults(), secretStore: store, transport: transport)
        let operation = Task { try await service.downloadInfo(asin: "B012345678", marketID: "us") }
        for _ in 0..<1000 { if await transport.isWaiting { break }; await Task.yield() }
        let waiting = await transport.isWaiting; XCTAssertTrue(waiting)
        operation.cancel(); await transport.release()
        do { _ = try await operation.value; XCTFail("Cancelled metadata accepted") } catch { XCTAssertTrue(error is CancellationError) }
        let fresh = Task { try await service.downloadInfo(asin: "B012345678", marketID: "us") }
        for _ in 0..<1000 { if await transport.isWaiting { break }; await Task.yield() }
        await transport.release(); _ = try await fresh.value
        let paths = await transport.requestedPaths; XCTAssertEqual(paths.count, 2)
    }

    func testSignoutInvalidatesSuspendedDownloadEstimateWithoutRequestingLicense() async throws {
        let store = SyntheticSecretStore(); try store.write(JSONEncoder().encode(credential()), account: "audible.us")
        let transport = GatedAudibleTransport(path: "/1.0/content/B012345678/metadata", reply: try metadata(), registration: try response([:]))
        let service = AudibleAccountService(defaults: defaults(), secretStore: store, transport: transport)
        let scope = service.downloadInfoScope
        let operation = Task { try await service.downloadInfo(asin: "B012345678", marketID: "us") }
        for _ in 0..<1000 { if await transport.isWaiting { break }; await Task.yield() }
        let waiting = await transport.isWaiting; XCTAssertTrue(waiting)
        try await service.signOut()
        XCTAssertNotEqual(service.downloadInfoScope, scope)
        XCTAssertFalse(service.isSignedIn)
        await transport.release()
        do { _ = try await operation.value; XCTFail("Signed-out metadata accepted") } catch { XCTAssertEqual(error as? AudibleError, .staleOperation) }
        let paths = await transport.requestedPaths
        XCTAssertEqual(paths, ["/1.0/content/B012345678/metadata", "/auth/deregister"])
    }

}
