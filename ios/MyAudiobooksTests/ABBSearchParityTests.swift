import XCTest
@testable import MyAudiobooks

private actor ABBSearchFixturePages: HTMLSourcePageProvider {
    let body: Data
    private var held = false
    private var continuation: CheckedContinuation<Void, Never>?
    private(set) var requests: [URL] = []
    init(_ body: Data) { self.body = body }
    func hold() { held = true }
    func release() { held = false; continuation?.resume(); continuation = nil }
    func page(_ url: URL, package: SourcePackage) async throws -> HTMLSourcePage {
        requests.append(url)
        if held { await withCheckedContinuation { continuation = $0 } }
        return HTMLSourcePage(finalURL: url, status: 200, body: body)
    }
}

@MainActor final class ABBSearchParityTests: XCTestCase {
    private func appBundle() throws -> Bundle {
        let bundle = ProcessInfo.processInfo.environment["MYAUDIOBOOKS_TEST_APP_BUNDLE"].flatMap { Bundle(path: $0) } ?? Bundle.main
        XCTAssertEqual(bundle.bundleIdentifier, "app.mybooks.ios", "Fixtures must come from the actual built app")
        return bundle
    }
    private func package() throws -> SourcePackage {
        try SourcePackage(data: Data(contentsOf: XCTUnwrap(appBundle().url(forResource: "audiobookbay.source", withExtension: "json"))))
    }
    private func fixture() throws -> Data {
        let bundle = Bundle(for: Self.self)
        return try Data(contentsOf: XCTUnwrap(bundle.url(forResource: "abb-public-generic-search-20261024", withExtension: "html", subdirectory: "HTMLSources") ?? bundle.url(forResource: "abb-public-generic-search-20261024", withExtension: "html")))
    }
    private func wait(_ condition: @MainActor () -> Bool) async throws {
        let deadline = ContinuousClock.now.advanced(by: .seconds(2))
        while !condition(), ContinuousClock.now < deadline { try await Task.sleep(for: .milliseconds(5)) }
        XCTAssertTrue(condition())
    }
    func testProductionBundledPackageParsesNineGenericPublicSearchResults() async throws {
        let source = try package(), pages = try ABBSearchFixturePages(fixture())
        let books = try await SourceClient(htmlPages: pages).search("  Pride   and Prejudice  ", package: source)
        XCTAssertEqual(books.count, 9)
        XCTAssertEqual(Set(books.map(\.bookID)).count, 9)
        XCTAssertEqual(books.first?.title, "Pride and Prejudice")
        XCTAssertEqual(books.first?.author, "Jane Austen, Lulu Raczka")
        XCTAssertTrue(books.allSatisfy { $0.sourceID == "audiobookbay" && $0.bookID.hasPrefix("/abss/") })
        let requests = await pages.requests
        XCTAssertEqual(requests.map(\.absoluteString), ["https://audiobookbay.lu/?s=pride+and+prejudice"])
        XCTAssertFalse(SourceCatalogProjection.make(books: books, query: "pride and prejudice", metadata: []).isEmpty)
    }
    func testFreshProductionRegistryRequiresCommunityConsentAndKeepsDisabledChoice() throws {
        let defaults = UserDefaults(suiteName: UUID().uuidString)!
        let bundle = try appBundle()
        let catalog = SourceCatalog(bundle: bundle, defaults: defaults)
        XCTAssertNotNil(catalog.package("audiobookbay"))
        XCTAssertFalse(catalog.enabledIDs.contains("audiobookbay"))
        catalog.setEnabled("audiobookbay", true)
        XCTAssertFalse(catalog.enabledIDs.contains("audiobookbay"))
        catalog.acceptTerms("audiobookbay")
        catalog.setEnabled("audiobookbay", true)
        XCTAssertTrue(catalog.enabledIDs.contains("audiobookbay"))
        XCTAssertFalse(catalog.makeSession().needsTerms("audiobookbay"))
        catalog.setEnabled("audiobookbay", false)
        XCTAssertFalse(catalog.makeSession().enabledIDs.contains("audiobookbay"))
        XCTAssertFalse(SourceCatalog(bundle: bundle, defaults: defaults).enabledIDs.contains("audiobookbay"))
    }

    func testLegacySelectionsAndChangedPreferencesCannotSilentlyOptIn() async throws {
        let name = UUID().uuidString, source = try package()
        let defaults = UserDefaults(suiteName: name)!
        defer { defaults.removePersistentDomain(forName: name) }
        let stale = [source.id, "soulseek", "previous.source", "audible.catalog"]
        defaults.set(stale, forKey: "sources.enabled.v1")
        defaults.set("true", forKey: "sources.terms.audiobookbay.v1")
        let pages = try ABBSearchFixturePages(fixture())
        let catalog = SourceCatalog(packages: [source], client: SourceClient(htmlPages: pages), defaults: defaults)
        let preserved: Set<String> = ["audible", "previous.source"]
        XCTAssertEqual(catalog.enabledIDs, preserved)
        XCTAssertTrue(catalog.needsTerms(source.id))
        let saved = SourceBook(sourceID: source.id, bookID: "/abss/synthetic/", title: "Saved recording",
            author: "Fixture", summary: "", coverURL: nil, series: nil, narrator: nil, releaseDate: nil,
            durationSeconds: 0, sizeBytes: 0, price: nil, availability: nil, tags: [])
        do { _ = try await catalog.details(saved); XCTFail("Unconfirmed source fetched a saved recording.") }
        catch { XCTAssertEqual(error as? SourceError, .unknownSource) }
        do { _ = try await catalog.resolve(saved); XCTFail("Unconfirmed source resolved a saved recording.") }
        catch { XCTAssertEqual(error as? SourceError, .unknownSource) }
        let requests = await pages.requests
        XCTAssertTrue(requests.isEmpty)
        XCTAssertEqual(Set(defaults.stringArray(forKey: "sources.enabled.v1") ?? []), preserved)
        catalog.enabledIDs = Set(stale)
        XCTAssertEqual(catalog.enabledIDs, preserved)
        defaults.set(stale, forKey: "sources.enabled.v1")
        NotificationCenter.default.post(name: UserDefaults.didChangeNotification, object: defaults)
        try await wait { Set(defaults.stringArray(forKey: "sources.enabled.v1") ?? []) == preserved }
        XCTAssertEqual(catalog.enabledIDs, preserved)
        catalog.acceptTerms(source.id)
        XCTAssertFalse(catalog.enabledIDs.contains(source.id), "Consent itself is not an enable action.")
        catalog.setEnabled(source.id, true)
        let session = catalog.makeSession()
        XCTAssertTrue(session.enabledIDs.contains(source.id))
        defaults.removeObject(forKey: "sources.terms.audiobookbay.v1")
        NotificationCenter.default.post(name: UserDefaults.didChangeNotification, object: defaults)
        try await wait { catalog.enabledIDs == preserved && session.enabledIDs == preserved }
    }

    func testMarketplaceKeepsABBOffUntilEnabledAndRespectsExplicitDisabling() throws {
        let name = UUID().uuidString
        let defaults = UserDefaults(suiteName: name)!
        defer { defaults.removePersistentDomain(forName: name) }
        let manifest = try Data(contentsOf: XCTUnwrap(appBundle().url(forResource: "audiobookbay.source", withExtension: "json")))
        let catalog = SourceCatalog(packages: [], defaults: defaults)
        let id = "audiobookbay"
        try catalog.install(catalog.registry.preview(manifest))
        XCTAssertNotNil(catalog.package(id))
        XCTAssertFalse(catalog.enabledIDs.contains(id))
        catalog.acceptTerms(id)
        catalog.setEnabled(id, true)
        try catalog.install(catalog.registry.preview(manifest))
        XCTAssertTrue(catalog.enabledIDs.contains(id))
        catalog.setEnabled(id, false)
        try catalog.install(catalog.registry.preview(manifest))
        XCTAssertFalse(catalog.enabledIDs.contains(id))
        try catalog.remove(id)
        try catalog.install(catalog.registry.preview(manifest))
        XCTAssertFalse(catalog.needsTerms(id))
        XCTAssertFalse(catalog.enabledIDs.contains(id))
        catalog.setEnabled(id, true)
        XCTAssertTrue(catalog.makeSession().enabledIDs.contains(id))
    }
    func testDisablingActiveABBPreventsLateResultAndGroupsFromReappearing() async throws {
        let source = try package(), pages = try ABBSearchFixturePages(fixture())
        await pages.hold()
        let defaults = UserDefaults(suiteName: UUID().uuidString)!
        let catalog = SourceCatalog(packages: [source], client: SourceClient(htmlPages: pages), defaults: defaults, lookupTimeout: 1)
        catalog.acceptTerms(source.id)
        catalog.setEnabled(source.id, true)
        catalog.search("pride and prejudice")
        for _ in 0..<100 { if await !pages.requests.isEmpty { break }; try await Task.sleep(for: .milliseconds(5)) }
        let enteredRequests = await pages.requests
        XCTAssertFalse(enteredRequests.isEmpty)
        catalog.setEnabled(source.id, false)
        await pages.release()
        try await wait { !catalog.isLoading }
        try await Task.sleep(for: .milliseconds(50))
        XCTAssertTrue(catalog.books.isEmpty)
        XCTAssertTrue(catalog.groups.isEmpty)
        XCTAssertTrue(catalog.completedSourceIDs.isEmpty)
        XCTAssertTrue(catalog.errors.isEmpty)
    }
}
