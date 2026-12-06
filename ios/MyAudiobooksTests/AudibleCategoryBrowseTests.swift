import XCTest
@testable import MyAudiobooks

private actor GenreFixtureTransport: SourceTransport {
    var requests: [URL] = []
    let malformed: Bool
    let delayed: Bool
    init(malformed: Bool = false, delayed: Bool = false) { self.malformed = malformed; self.delayed = delayed }
    func fetch(_ url: URL, hosts: Set<String>) async throws -> Data {
        _ = try SourceURLPolicy.validate(url, hosts: hosts); requests.append(url)
        if url.path.hasSuffix("/categories") {
            return malformed ? Data("{\"categories\":false}".utf8) : Data(#"{"categories":[{"id":"sf-home","name":"Science Fiction & Fantasy","children":[{"id":"fantasy-home","name":"Fantasy"},{"id":"science-home","name":"Science Fiction"}]},{"id":"romance","name":"Romance","children":[{"id":"fantasy-romance","name":"Fantasy"}]}]}"#.utf8)
        }
        if delayed { try await Task.sleep(for: .milliseconds(100)) }
        let items = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems ?? []
        let category = items.first { $0.name == "category_id" }?.value
        return try JSONSerialization.data(withJSONObject: ["products": [["asin": "B000000001", "title": category == nil ? "Keyword fallback" : "Genre recording", "authors": [["name": "QA Writer"]], "runtime_length_min": 60, "publisher_summary": "A recording from the selected category"]], "total_results": 1])
    }
}

@MainActor final class AudibleCategoryBrowseTests: XCTestCase {
    func testCategoryMatchingChoosesGenreHomeAndAliases() throws {
        let data = Data(#"{"categories":[{"id":"romance","name":"Romance","children":[{"id":"cross","name":"Fantasy"}]},{"id":"home","name":"Science Fiction & Fantasy","children":[{"id":"fantasy","name":"Fantasy"},{"id":"scifi","name":"Science Fiction"}]}]}"#.utf8)
        let nodes = try AudibleCategories.parse(data)
        XCTAssertEqual(AudibleCategories.match("Fantasy", nodes: nodes)?.id, "fantasy")
        XCTAssertEqual(AudibleCategories.match("sci-fi", nodes: nodes)?.id, "scifi")
        XCTAssertNil(AudibleCategories.match("Unknown", nodes: nodes))
    }
    func testNativeBrowseUsesCategoryIDAndCachesPerMarket() async throws {
        let transport = GenreFixtureTransport(), cache = AudibleCategoryCache()
        let books = try await AudibleCatalog.browse("Fantasy", market: AudibleMarket.all[0], transport: transport, cache: cache)
        XCTAssertEqual(books.first?.title, "Genre recording")
        _ = try await AudibleCatalog.browse("Science fiction", market: AudibleMarket.all[0], transport: transport, cache: cache)
        _ = try await AudibleCatalog.browse("Fantasy", market: AudibleMarket.all[1], transport: transport, cache: cache)
        let requests = await transport.requests
        XCTAssertEqual(requests.filter { $0.path.hasSuffix("/categories") }.count, 2)
        XCTAssertTrue(requests.contains { URLComponents(url: $0, resolvingAgainstBaseURL: false)?.queryItems?.contains(URLQueryItem(name: "category_id", value: "fantasy-home")) == true })
        XCTAssertEqual(books.first?.sourceURL, "https://www.audible.com/pd/B000000001")
        XCTAssertEqual(books.first?.sizeBytes, 0)
    }
    func testMalformedCategoriesFallBackToKeywordsWithoutClaimingGenreOrdering() async throws {
        let books = try await AudibleCatalog.browse("Fantasy", market: AudibleMarket.all[0], transport: GenreFixtureTransport(malformed: true), cache: AudibleCategoryCache())
        XCTAssertEqual(books.first?.title, "Keyword fallback")
    }
    func testDisablingSourceDuringBrowseDropsPendingResults() async throws {
        let suite = "genre-browse." + UUID().uuidString, defaults = UserDefaults(suiteName: suite)!
        defer { defaults.removePersistentDomain(forName: suite) }
        let transport = GenreFixtureTransport(delayed: true)
        let catalog = SourceCatalog(packages: [try AudibleCatalog.package()], client: SourceClient(transport: transport), defaults: defaults)
        catalog.browse("Fantasy")
        for _ in 0..<50 { if await transport.requests.contains(where: { $0.path.contains("/products") }) { break }; try await Task.sleep(for: .milliseconds(10)) }
        catalog.setEnabled("audible", false)
        try await Task.sleep(for: .milliseconds(150))
        XCTAssertTrue(catalog.books.isEmpty); XCTAssertFalse(catalog.isLoading)
    }
}
