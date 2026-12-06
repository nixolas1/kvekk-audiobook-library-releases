import XCTest
@testable import MyAudiobooks

private actor CountingSourceTransport: SourceTransport {
    private(set) var active = 0
    private(set) var peak = 0
    private(set) var requested: Set<String> = []
    func fetch(_ url: URL, hosts: Set<String>) async throws -> Data {
        active += 1; peak = max(peak, active); requested.insert(url.host ?? "")
        defer { active -= 1 }
        try await Task.sleep(for: .milliseconds(15))
        return Data("{\"items\":[{\"id\":\"one\",\"title\":\"Book\",\"author\":\"Author\"}]}".utf8)
    }
}
@MainActor final class SourceMarketplaceTests: XCTestCase {
    private func defaults() -> UserDefaults {
        let name = "marketplace.tests." + UUID().uuidString
        let defaults = UserDefaults(suiteName: name)!
        addTeardownBlock { defaults.removePersistentDomain(forName: name) }
        return defaults
    }
    private func manifest(id: String = "org.test.market", host: String = "books.example.com", version: String = "1") throws -> Data {
        try JSONSerialization.data(withJSONObject: ["id": id, "name": "Books", "description": "Public catalog", "version": version,
            "protocolVersion": 1, "execution": "declarative-json", "capabilities": ["catalog.search"], "domains": [host], "baseUrl": "https://\(host)/",
            "search": ["url": "https://\(host)/?q={query}", "resultsPath": "items", "fields": ["id": "id", "title": "title", "author": "author"]]])
    }
    func testAudibleBuiltInCannotBeShadowedOrRemovedAndIntroductionPreservesUserChoices() throws {
        let defaults = defaults()
        defaults.set(["org.archive.librivox"], forKey: "sources.enabled.v1")
        let catalog = SourceCatalog(defaults: defaults)
        XCTAssertFalse(catalog.enabledIDs.contains("audible"), "Explicit source choices survive introduction of a native catalog")
        XCTAssertTrue(catalog.enabledIDs.contains("org.archive.librivox"))
        XCTAssertFalse(catalog.enabledIDs.contains("audiobookbay"), "Introducing Audible must not re-enable unrelated sources")
        XCTAssertThrowsError(try SourceRegistry.parse(manifest(id: "audible")))
        XCTAssertThrowsError(try catalog.remove("audible"))
        catalog.setEnabled("audible", false)
        let reopened = SourceCatalog(defaults: defaults)
        XCTAssertFalse(reopened.enabledIDs.contains("audible"), "Explicit disable must survive later launches")
        XCTAssertTrue(reopened.packages.contains { $0.id == "audible" })
    }
    func testExplicitAllOffRemainsEmptyAndRetiredGuildCannotReturn() throws {
        let defaults = defaults()
        defaults.set([String](), forKey: "sources.enabled.v1")
        let obsolete = try manifest(id: "com.audiobookguild.store")
        let retained = try manifest(id: "org.test.retained")
        defaults.set(["com.audiobookguild.store": obsolete, "org.test.retained": retained], forKey: "sources.installed.v1")
        let catalog = SourceCatalog(defaults: defaults)
        XCTAssertTrue(catalog.enabledIDs.isEmpty)
        XCTAssertTrue(catalog.enabledPackages.isEmpty)
        XCTAssertFalse(catalog.packages.contains { $0.id == "com.audiobookguild.store" })
        XCTAssertTrue(catalog.packages.contains { $0.id == "org.test.retained" })
        XCTAssertThrowsError(try catalog.registry.preview(obsolete))
        let stored = defaults.dictionary(forKey: "sources.installed.v1")
        XCTAssertNil(stored?["com.audiobookguild.store"])
        XCTAssertNotNil(stored?["org.test.retained"])
        catalog.setEnabled("com.audiobookguild.store", true)
        XCTAssertTrue(catalog.enabledIDs.isEmpty)
    }
    func testCatalogGitHubAndPagesURLsAndUnsafeOrigins() throws {
        XCTAssertEqual(try SourceMarketplace.catalogURL("https://github.com/owner/repo").absoluteString, "https://raw.githubusercontent.com/owner/repo/main/marketplace.json")
        XCTAssertEqual(try SourceMarketplace.catalogURL("https://github.com/owner/repo/blob/dev/sources/marketplace.json").absoluteString, "https://raw.githubusercontent.com/owner/repo/dev/sources/marketplace.json")
        XCTAssertEqual(try SourceMarketplace.catalogURL("https://owner.github.io/books").absoluteString, "https://owner.github.io/books/marketplace.json")
        XCTAssertThrowsError(try SourceMarketplace.catalogURL("http://example.com/marketplace.json"))
        XCTAssertThrowsError(try SourceMarketplace.catalogURL("https://127.0.0.1/marketplace.json"))
    }
    func testCatalogRejectsCrossHostPackagesDuplicatesAndChecksumMutation() throws {
        let data = try manifest()
        let row: [String: Any] = ["id": "org.test.market", "name": "Books", "version": "1", "package": "plugins/books.source.json", "sha256": SourceMarketplace.hash(data)]
        let base = URL(string: "https://catalog.example.com/marketplace.json")!
        func catalog(_ rows: [[String: Any]]) throws -> Data { try JSONSerialization.data(withJSONObject: ["catalogVersion": 1, "plugins": rows]) }
        let listing = try XCTUnwrap(SourceMarketplace.parse(catalog([row]), baseURL: base).first)
        XCTAssertEqual(listing.packageURL.absoluteString, "https://catalog.example.com/plugins/books.source.json")
        XCTAssertNoThrow(try SourceMarketplace.verify(data, listing: listing))
        XCTAssertThrowsError(try SourceMarketplace.verify(data + Data(" ".utf8), listing: listing))
        XCTAssertThrowsError(try SourceMarketplace.parse(catalog([row, row]), baseURL: base))
        var escaped = row; escaped["package"] = "https://evil.example.com/source.json"
        XCTAssertThrowsError(try SourceMarketplace.parse(catalog([escaped]), baseURL: base))
    }
    func testReviewBindsBytesShowsNewPermissionsAndRemovalPersists() throws {
        let defaults = defaults(), registry = SourceRegistry(defaults: defaults)
        let original = try registry.preview(manifest())
        try registry.install(original)
        let update = try registry.preview(manifest(host: "new.example.com", version: "2"))
        XCTAssertEqual(update.addedHosts, ["new.example.com"])
        XCTAssertTrue(update.addedCapabilities.isEmpty)
        let tampered = SourceInstallPreview(data: try manifest(version: "3"), package: update.package, sha256: update.sha256,
            previousHosts: update.previousHosts, previousCapabilities: update.previousCapabilities)
        XCTAssertThrowsError(try registry.install(tampered))
        XCTAssertEqual(registry.packages.first(where: { $0.id == original.package.id })?.version, "1")
        try registry.install(update)
        XCTAssertEqual(SourceRegistry(defaults: defaults).packages.first(where: { $0.id == original.package.id })?.version, "2")
        registry.remove(original.package.id)
        XCTAssertFalse(SourceRegistry(defaults: defaults).packages.contains(where: { $0.id == original.package.id }))
    }
    func testFanoutVisitsAllSourcesWithFourConcurrentRequests() async throws {
        let packages = try (1...7).map { try SourcePackage(data: manifest(id: "org.test.source\($0)", host: "books\($0).example.com")) }
        let transport = CountingSourceTransport()
        let catalog = SourceCatalog(packages: packages, client: SourceClient(transport: transport), defaults: defaults())
        catalog.search("Book")
        for _ in 0..<100 where catalog.isLoading { try await Task.sleep(for: .milliseconds(10)) }
        XCTAssertFalse(catalog.isLoading)
        XCTAssertEqual(catalog.books.count, 7)
        let count = await transport.requested.count, peak = await transport.peak
        XCTAssertEqual(count, 7); XCTAssertLessThanOrEqual(peak, 4)
    }
}
