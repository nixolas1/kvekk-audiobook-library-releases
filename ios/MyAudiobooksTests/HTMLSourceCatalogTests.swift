import Foundation
import XCTest
@testable import MyAudiobooks

private final class CatalogSessionSecrets: AccountSecretStore, @unchecked Sendable {
    private let lock = NSLock()
    private var values: [String: Data] = [:]
    private var removals = 0
    func read(account: String) throws -> Data? { lock.withLock { values[account] } }
    func write(_ data: Data, account: String) throws { lock.withLock { values[account] = data } }
    func remove(account: String) throws { lock.withLock { _ = values.removeValue(forKey: account); removals += 1 } }
    var removalCount: Int { lock.withLock { removals } }
}
private struct CatalogSessionTransport: HTMLSourceSessionTransport {
    func get(_ url: URL, hosts: Set<String>, cookieHosts: Set<String>, cookies: [HTMLSourceCookie]) async throws -> HTMLSourcePage {
        HTMLSourcePage(finalURL: url, status: 200, body: Data("<a href='/member/logout.php'>Log out</a>".utf8), cookies: cookies)
    }
}
@MainActor final class HTMLSourceCatalogTests: XCTestCase {
    private func data() throws -> Data {
        let bundle = Bundle(for: Self.self)
        return try Data(contentsOf: XCTUnwrap(bundle.url(forResource: "audiobookbay-html.source", withExtension: "json", subdirectory: "HTMLSources")
            ?? bundle.url(forResource: "audiobookbay-html.source", withExtension: "json")))
    }
    func testOptionalRecordingMetadataFieldsRemainCompatible() throws {
        var root = try XCTUnwrap(JSONSerialization.jsonObject(with: data()) as? [String: Any])
        var search = try XCTUnwrap(root["search"] as? [String: Any])
        var fields = try XCTUnwrap(search["fields"] as? [String: Any])
        fields["language"] = ["selector": "[data-language]", "attr": "data-language"]
        fields["uploadDate"] = ["selector": "[data-uploaded]", "attr": "data-uploaded"]
        fields["seeders"] = ["selector": "[data-seeders]", "attr": "data-seeders"]
        search["fields"] = fields
        root["search"] = search
        XCTAssertNoThrow(try SourcePackage(data: JSONSerialization.data(withJSONObject: root)))
    }

    private func changed(_ data: Data, id: String? = nil, login: String? = nil) throws -> Data {
        var root = try XCTUnwrap(JSONSerialization.jsonObject(with: data) as? [String: Any])
        if let id { root["id"] = id }
        if let login {
            var auth = try XCTUnwrap(root["authentication"] as? [String: Any]); auth["loginUrl"] = login; root["authentication"] = auth
        }
        return try JSONSerialization.data(withJSONObject: root)
    }
    private func verify(_ package: SourcePackage, secrets: CatalogSessionSecrets) async throws -> HTMLSourceAccountService {
        let service = HTMLSourceAccountService(secrets: secrets, transport: CatalogSessionTransport())
        let attempt = try service.beginLogin(package: package)
        let cookie = try XCTUnwrap(HTTPCookie(properties: [.name: "synthetic_session", .value: "synthetic_catalog_fixture", .domain: "audiobookbay.lu", .path: "/", .secure: "TRUE"]))
        try await service.verifyLogin(package: package, cookies: [cookie], attempt: attempt)
        return service
    }
    func testPreviewAuthorityComesFromCheckedBytesAndInvalidHashCannotClearSession() async throws {
        let original = try data(), package = try SourcePackage(data: original), secrets = CatalogSessionSecrets()
        let service = try await verify(package, secrets: secrets)
        let suite = "html-catalog-" + UUID().uuidString
        let isolated = try XCTUnwrap(UserDefaults(suiteName: suite)); defer { isolated.removePersistentDomain(forName: suite) }
        let registry = SourceRegistry(defaults: isolated, packages: [package])
        let catalog = SourceCatalog(defaults: isolated, registry: registry, accountService: service)
        let modified = try SourcePackage(data: changed(original, login: "https://audiobookbay.lu/member/different-login.php"))
        let forged = SourceInstallPreview(data: original, package: modified, sha256: SourceMarketplace.hash(original), previousHosts: [], previousCapabilities: [])
        let before = try secrets.read(account: "html.audiobookbay.session.v1")
        // The preview metadata and checked bytes must describe the same package.
        XCTAssertThrowsError(try catalog.install(forged))
        XCTAssertEqual(try HTMLSourceAccountConfiguration(package: XCTUnwrap(catalog.package(package.id))).fingerprint,
            try HTMLSourceAccountConfiguration(package: package).fingerprint)
        XCTAssertEqual(service.status(sourceID: package.id), .signedIn)
        XCTAssertEqual(try secrets.read(account: "html.audiobookbay.session.v1"), before); XCTAssertEqual(secrets.removalCount, 0)
        let invalid = SourceInstallPreview(data: original, package: modified, sha256: String(repeating: "0", count: 64), previousHosts: [], previousCapabilities: [])
        XCTAssertThrowsError(try catalog.install(invalid))
        XCTAssertEqual(service.status(sourceID: package.id), .signedIn); XCTAssertEqual(secrets.removalCount, 0)
    }
    func testColdLaunchReplacementWaitsForPersistedPermissionsAndRevokesChangedAccount() async throws {
        var root = try XCTUnwrap(JSONSerialization.jsonObject(with: data()) as? [String: Any])
        root["domains"] = try XCTUnwrap(root["domains"] as? [String]) + ["prior.example.org"]
        let original = try JSONSerialization.data(withJSONObject: root)
        let oldPackage = try SourceRegistry.parse(original)
        let secrets = CatalogSessionSecrets()
        let service = try await verify(oldPackage, secrets: secrets)
        let suite = "html-startup-" + UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        defaults.set([oldPackage.id: original], forKey: "sources.installed.v1")
        let registry = SourceRegistry(defaults: defaults)
        let catalog = SourceCatalog(defaults: defaults, registry: registry, accountService: service)
        XCTAssertTrue(registry.isLoading)
        let replacement = try changed(original, login: "https://audiobookbay.lu/member/different-login.php")
        let parsed = try SourceRegistry.parse(replacement)
        let premature = SourceInstallPreview(data: replacement, package: parsed, sha256: SourceMarketplace.hash(replacement), previousHosts: [], previousCapabilities: [])
        XCTAssertThrowsError(try registry.preview(replacement, parsedPackage: parsed))
        XCTAssertThrowsError(try catalog.install(premature))
        XCTAssertEqual(service.status(sourceID: oldPackage.id), .signedIn)
        XCTAssertEqual(secrets.removalCount, 0)

        await registry.ready()
        XCTAssertEqual(catalog.package(oldPackage.id)?.declarationHash, SourceMarketplace.hash(original))
        let preview = try registry.preview(replacement, parsedPackage: parsed)
        XCTAssertTrue(preview.previousHosts.contains("prior.example.org"))
        XCTAssertEqual(preview.previousCapabilities, Set(oldPackage.raw["capabilities"].strings))
        try catalog.install(preview)
        XCTAssertEqual(service.status(sourceID: oldPackage.id), .signedOut)
        XCTAssertEqual(secrets.removalCount, 1)
        let reopened = SourceRegistry(defaults: defaults)
        await reopened.ready()
        let persisted = try XCTUnwrap(reopened.packages.first { $0.id == oldPackage.id })
        XCTAssertEqual(persisted.declarationHash, SourceMarketplace.hash(replacement))
        XCTAssertEqual(try HTMLSourceAccountConfiguration(package: persisted).fingerprint,
            try HTMLSourceAccountConfiguration(package: parsed).fingerprint)
        XCTAssertNotEqual(try HTMLSourceAccountConfiguration(package: persisted).fingerprint,
            try HTMLSourceAccountConfiguration(package: oldPackage).fingerprint)
    }
    func testInstalledLimitFailureDoesNotRevokeBundledSourceSession() async throws {
        let original = try data(), package = try SourcePackage(data: original), secrets = CatalogSessionSecrets()
        let service = try await verify(package, secrets: secrets)
        let suite = "html-capacity-" + UUID().uuidString
        let isolated = try XCTUnwrap(UserDefaults(suiteName: suite)); defer { isolated.removePersistentDomain(forName: suite) }
        var installed: [String: Data] = [:]
        for index in 0..<50 { let id = "synthetic-source-\(index)"; installed[id] = try changed(original, id: id) }
        isolated.set(installed, forKey: "sources.installed.v1")
        let registry = SourceRegistry(defaults: isolated, packages: [package])
        let catalog = SourceCatalog(defaults: isolated, registry: registry, accountService: service)
        let replacement = try changed(original, login: "https://audiobookbay.lu/member/different-login.php")
        let preview = try registry.preview(replacement), before = try secrets.read(account: "html.audiobookbay.session.v1")
        XCTAssertThrowsError(try catalog.install(preview))
        XCTAssertEqual(service.status(sourceID: package.id), .signedIn); XCTAssertEqual(secrets.removalCount, 0)
        XCTAssertEqual(try secrets.read(account: "html.audiobookbay.session.v1"), before)
        XCTAssertEqual(try HTMLSourceAccountConfiguration(package: XCTUnwrap(catalog.package(package.id))).fingerprint,
            try HTMLSourceAccountConfiguration(package: package).fingerprint)
    }
    func testReplacingSignedInSourceLogsOutWhenCoverPolicyOrPackageBytesChange() async throws {
        let original = try data()
        for (key, value) in [("coverPolicy", "declared" as Any), ("version", "2.0.0" as Any)] {
            let package = try SourcePackage(data: original), secrets = CatalogSessionSecrets()
            let service = try await verify(package, secrets: secrets)
            let suite = "html-cover-policy-" + UUID().uuidString
            let isolated = try XCTUnwrap(UserDefaults(suiteName: suite)); defer { isolated.removePersistentDomain(forName: suite) }
            let catalog = SourceCatalog(defaults: isolated, registry: SourceRegistry(defaults: isolated, packages: [package]), accountService: service)
            // Reinstalling identical bytes keeps the session; a changed cover policy or package is a new origin for page data.
            try catalog.install(SourceInstallPreview(data: original, package: package, sha256: SourceMarketplace.hash(original), previousHosts: [], previousCapabilities: []))
            XCTAssertEqual(service.status(sourceID: package.id), .signedIn, key)
            var root = try XCTUnwrap(JSONSerialization.jsonObject(with: original) as? [String: Any]); root[key] = value
            let replacement = try JSONSerialization.data(withJSONObject: root), parsed = try SourceRegistry.parse(replacement)
            try catalog.install(SourceInstallPreview(data: replacement, package: parsed, sha256: SourceMarketplace.hash(replacement), previousHosts: [], previousCapabilities: []))
            XCTAssertEqual(service.status(sourceID: package.id), .signedOut, key)
            XCTAssertEqual(secrets.removalCount, 1, key)
        }
    }
}
