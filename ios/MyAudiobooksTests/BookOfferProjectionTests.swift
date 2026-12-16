import XCTest
@testable import MyAudiobooks

private struct BrowseAudioFixtureTransport: SourceTransport {
    func fetch(_ url: URL, hosts: Set<String>) async throws -> Data {
        _ = try SourceURLPolicy.validate(url, hosts: hosts)
        if url.path == "/search" { return Data(#"{"items":[{"id":"free-one","title":"Pride and Prejudice","author":"Jane Austen"}]}"#.utf8) }
        return Data(#"{"files":[{"name":"chapter01.mp3","title":"Chapter 1","size":"100"},{"name":"chapter02.mp3","title":"Chapter 2","size":"200"}]}"#.utf8)
    }
}
@MainActor final class BookOfferProjectionTests: XCTestCase {
    private func package(_ id: String = "free.source", metadata: Bool = false) throws -> SourcePackage {
        var raw: [String: Any] = ["id": id, "name": id, "version": "1", "protocolVersion": 1, "execution": "declarative-json",
            "capabilities": ["catalog.search"], "domains": ["audio.example.org"], "baseUrl": "https://audio.example.org/",
            "search": ["url": "https://audio.example.org/search?q={query}", "resultsPath": "items", "fields": ["id": "id", "title": "title", "author": "author"]]]
        if !metadata {
            raw["capabilities"] = ["catalog.search", "acquisition.resolve"]
            raw["acquisition"] = ["type": "files", "url": "https://audio.example.org/files/{id}", "filesPath": "files",
                "fileFields": ["name": "name", "title": "title", "size": "size"], "fileUrl": "https://audio.example.org/audio/{id}/{name:path}"]
        }
        return try SourcePackage(data: JSONSerialization.data(withJSONObject: raw), metadataOnly: metadata)
    }
    private func book(_ source: String, _ id: String, author: String = "Jane Austen") -> SourceBook {
        SourceBook(sourceID: source, bookID: id, title: "Pride and Prejudice", author: author, summary: "", coverURL: nil,
            series: nil, narrator: nil, releaseDate: nil, durationSeconds: 100, sizeBytes: 0, price: nil, availability: nil, tags: [])
    }
    func testUnmatchedFreeResultRemainsBrowsableAndResolvesItsOwnFiles() async throws {
        let source = try package()
        let suite = "source-browse." + UUID().uuidString, defaults = UserDefaults(suiteName: suite)!
        defer { defaults.removePersistentDomain(forName: suite) }
        let catalog = SourceCatalog(packages: [source], client: SourceClient(transport: BrowseAudioFixtureTransport()), defaults: defaults)
        let seed = book("audible", "paid", author: "Another Author")
        let results = try await catalog.searchBooks(seed.title, sourceID: source.id)
        let projection = try BookOfferProjection.make(.init(seed: seed, seeds: [], results: results,
            sources: [BookOfferSource(source)], errors: [:], loading: false, completedSourceIDs: [source.id], ownedAudibleIDs: [], marketplace: nil))
        XCTAssertTrue(projection.offers.isEmpty, "A different author cannot become an offer for the selected book")
        let browsable = try XCTUnwrap(projection.statuses.first)
        XCTAssertEqual(browsable.matches, 0)
        XCTAssertEqual(browsable.results.map(\.bookID), ["free-one"])
        let candidate = try XCTUnwrap(browsable.results.first)
        guard case .files(let files) = try await catalog.resolve(candidate) else { return XCTFail("Candidate should resolve its own original files") }
        XCTAssertEqual(candidate.sourceID, "free.source"); XCTAssertEqual(candidate.author, "Jane Austen")
        XCTAssertEqual(files.map(\.title), ["Chapter 1", "Chapter 2"])
        XCTAssertEqual(catalog.searchedQuery, "", "Scoped lookup must preserve the parent search")
    }
    func testMatchingPrecedesDeduplicationAndAudibleEditionsRemainMarketplaceScoped() throws {
        let audible = try AudibleCatalog.package()
        let seed = book("goodreads", "metadata")
        var us = book(audible.id, "B012345678"), uk = us
        us.sourceMarketplace = "us"
        uk.sourceMarketplace = "uk"
        var wrongAuthor = book(audible.id, us.bookID, author: "Not Jane Austen")
        wrongAuthor.sourceMarketplace = "us"
        let projection = try BookOfferProjection.make(.init(seed: seed, seeds: [wrongAuthor],
            results: [uk, us, uk, us], sources: [BookOfferSource(audible)], errors: [:], loading: false,
            completedSourceIDs: [audible.id], ownedAudibleIDs: [us.bookID], marketplace: "us"))
        XCTAssertEqual(projection.offers, [us, uk], "Reject mismatched hits before claiming the recording identity")
        XCTAssertEqual(projection.statuses.first?.matches, 2)
        let marketScoped = try BookOfferProjection.make(.init(seed: us, seeds: [], results: [uk, us],
            sources: [BookOfferSource(audible)], errors: [:], loading: false,
            completedSourceIDs: [audible.id], ownedAudibleIDs: [us.bookID], marketplace: "uk"))
        XCTAssertEqual(marketScoped.offers, [us])
    }

    func testStableOwnedFreePublicOrderingAndTruthfulPartialStatuses() throws {
        let free = try package(), metadata = try package("metadata.source", metadata: true)
        let audible = try AudibleCatalog.package()
        var paid = book("audible", "paid"), owned = book("audible", "owned")
        paid.sourceMarketplace = "us"; owned.sourceMarketplace = "us"
        let one = book(free.id, "one"), two = book(free.id, "two"), info = book(metadata.id, "info")
        let result = try BookOfferProjection.make(.init(seed: paid, seeds: [], results: [paid, one, info, two, owned],
            sources: [BookOfferSource(audible), BookOfferSource(free), BookOfferSource(metadata)],
            errors: [metadata.id: "Timed out"], loading: true, completedSourceIDs: [free.id, metadata.id], ownedAudibleIDs: ["owned"], marketplace: "us"))
        XCTAssertEqual(result.offers.map(\.bookID), ["owned", "one", "two", "paid", "info"])
        XCTAssertTrue(result.statuses[0].loading)
        XCTAssertFalse(result.statuses[1].loading)
        XCTAssertEqual(result.statuses[1].matches, 2)
        XCTAssertTrue(result.statuses[2].message.contains("Timed out"))
        XCTAssertTrue(result.statuses[2].source.metadataOnly)
        XCTAssertFalse(result.statuses[2].source.canDownload)
    }
}
