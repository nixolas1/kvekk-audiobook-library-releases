import XCTest
@testable import MyAudiobooks

final class PublicAudibleLiveEvidenceTests: XCTestCase {
    func testProductionPublicCatalogSearchAndSameRecordingDetailsWithoutAccountOrPayload() async throws {
        guard FileManager.default.fileExists(atPath: "/tmp/myaudiobooks-ios-parity-20261024/allow-live-native-check") else {
            throw XCTSkip("Explicit public catalog live check not requested")
        }
        let market = AudibleMarket.all[0], package = try AudibleCatalog.package()
        let client = SourceClient()
        let books = try await client.search("Pride and Prejudice", package: package)
        let book = try XCTUnwrap(books.first)
        XCTAssertEqual(book.sourceID, "audible"); XCTAssertEqual(book.sourceMarketplace, market.id)
        let details = try await client.details(book, package: package)
        XCTAssertEqual(details.bookID, book.bookID)
        guard case .external(let url, _) = try await client.resolve(details, package: package) else {
            return XCTFail("Public catalog must not assert owned-download authorization")
        }
        XCTAssertEqual(url.host, "www.audible.com")
        let summary = try JSONSerialization.data(withJSONObject: ["source": "audible", "searchResults": books.count,
            "sameRecordingDetail": true, "ownershipChecked": false, "payloadRequested": false], options: [.sortedKeys])
        let attachment = XCTAttachment(data: summary, uniformTypeIdentifier: "public.json")
        attachment.name = "public-audible-production-summary"; attachment.lifetime = .keepAlways; add(attachment)
    }
    func testProductionTaxonomyCategoryIDReturnsRecordingsWithoutKeywordFallback() async throws {
        guard FileManager.default.fileExists(atPath: "/tmp/myaudiobooks-ios-parity-20261024/allow-live-native-check") else {
            throw XCTSkip("Explicit public taxonomy live check not requested")
        }
        let market = AudibleMarket.all[0], transport = URLSessionSourceTransport(maximumBytes: 3_000_000)
        let endpoint = URL(string: "https://\(market.apiHost)/1.0/catalog/categories")!
        let body = try await transport.fetch(endpoint, hosts: [market.apiHost])
        let categories = try AudibleCategories.parse(body)
        let category = try XCTUnwrap(AudibleCategories.match("Fantasy", nodes: categories))
        // Call the category endpoint directly: this evidence cannot pass through keyword fallback.
        let page = try await AudibleCatalog.page(category.id, filter: .category, market: market, transport: transport)
        XCTAssertGreaterThan(page.rawCount, 0)
        let recording = try XCTUnwrap(page.books.first)
        XCTAssertEqual(recording.sourceID, AudibleCatalog.sourceID)
        XCTAssertEqual(recording.sourceMarketplace, market.id)
        let details = try await AudibleCatalog.details(recording, market: market, transport: transport)
        XCTAssertEqual(details.bookID, recording.bookID)
        let landing = try AudibleCatalog.landingURL(details, market: market)
        XCTAssertEqual(landing.host, "www.audible.com")
        let summary = try JSONSerialization.data(withJSONObject: ["market": market.id,
            "taxonomyNodes": categories.count, "categoryID": category.id, "categoryName": category.name,
            "categoryRecordings": page.books.count, "rawCategoryProducts": page.rawCount,
            "sameRecordingDetail": true, "keywordFallbackUsed": false,
            "ownershipChecked": false, "payloadRequested": false], options: [.sortedKeys])
        let attachment = XCTAttachment(data: summary, uniformTypeIdentifier: "public.json")
        attachment.name = "public-audible-production-category-summary"; attachment.lifetime = .keepAlways; add(attachment)
    }

}
