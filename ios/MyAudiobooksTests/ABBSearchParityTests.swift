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
    func testFreshProductionRegistryIncludesAndEnablesABBButDisabledChoiceSurvivesSessions() throws {
        let defaults = UserDefaults(suiteName: UUID().uuidString)!
        let bundle = try appBundle()
        let catalog = SourceCatalog(bundle: bundle, defaults: defaults)
        XCTAssertNotNil(catalog.package("audiobookbay"))
        XCTAssertTrue(catalog.enabledIDs.contains("audiobookbay"))
        catalog.setEnabled("audiobookbay", false)
        XCTAssertFalse(catalog.makeSession().enabledIDs.contains("audiobookbay"))
        XCTAssertFalse(SourceCatalog(bundle: bundle, defaults: defaults).enabledIDs.contains("audiobookbay"))
    }
    func testDisablingActiveABBPreventsLateResultAndGroupsFromReappearing() async throws {
        let source = try package(), pages = try ABBSearchFixturePages(fixture())
        await pages.hold()
        let defaults = UserDefaults(suiteName: UUID().uuidString)!
        let catalog = SourceCatalog(packages: [source], client: SourceClient(htmlPages: pages), defaults: defaults, lookupTimeout: 1)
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
