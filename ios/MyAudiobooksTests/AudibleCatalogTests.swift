import XCTest
@testable import MyAudiobooks

private struct PublicAudibleFixtureTransport: SourceTransport {
    let body: Data
    var expectedHost: String? = nil
    func fetch(_ url: URL, hosts: Set<String>) async throws -> Data {
        _ = try SourceURLPolicy.validate(url, hosts: hosts)
        XCTAssertEqual(url.scheme, "https")
        if let expectedHost { XCTAssertEqual(url.host, expectedHost) }
        XCTAssertTrue(url.path.hasPrefix("/1.0/catalog/products"))
        return body
    }
}

final class AudibleCatalogTests: XCTestCase {
    private var product: [String: Any] {
        ["asin": "B000000001", "title": "Dune", "authors": [["name": "Frank Herbert"]],
         "narrators": [["name": "Reader"]], "runtime_length_min": 120,
         "publisher_summary": "Public description", "is_purchasable": true]
    }
    func testPublicCatalogRecordsPreserveMarketWithoutClaimingOwnershipOrSize() throws {
        let market = AudibleMarket.all[0]
        let record = try XCTUnwrap(AudibleCatalog.map(product, market: market))
        XCTAssertEqual(record.sourceID, "audible"); XCTAssertEqual(record.bookID, "B000000001")
        XCTAssertEqual(record.sourceMarketplace, market.id)
        XCTAssertEqual(record.durationSeconds, 7200); XCTAssertEqual(record.sizeBytes, 0)
        XCTAssertNil(record.price); XCTAssertTrue(record.availability?.contains("ownership not checked") == true)
        XCTAssertEqual(try AudibleCatalog.landingURL(record, market: market).host, "www.audible." + market.domain)
    }
    func testSearchAndDetailFollowSavedStorefrontAfterPickerChanges() async throws {
        let data = try JSONSerialization.data(withJSONObject: ["products": [product], "product": product])
        for market in AudibleMarket.all {
            let transport = PublicAudibleFixtureTransport(body: data, expectedHost: market.apiHost)
            let client = SourceClient(transport: transport, audibleMarket: { market })
            let package = try AudibleCatalog.package()
            let results = try await client.search("Dune", package: package)
            let recording = try XCTUnwrap(results.first)
            XCTAssertEqual(recording.recordingMarketplace, market.id)
            let changed = SourceClient(transport: transport, audibleMarket: { AudibleMarket.all[0] })
            let detail = try await changed.details(recording, package: package)
            XCTAssertEqual(detail.recordingMarketplace, market.id)
            guard case .external(let url, _) = try await changed.resolve(recording, package: package) else {
                return XCTFail("An unowned catalog recording must open its own store.")
            }
            XCTAssertEqual(url.host, "www.audible." + market.domain)
        }
    }
    func testPublicSearchDeduplicatesProductsAndRejectsInvalidIDs() async throws {
        var invalid = product; invalid["asin"] = "../secret"
        let data = try JSONSerialization.data(withJSONObject: ["products": [product, product, invalid]])
        let books = try await AudibleCatalog.search("Dune", market: AudibleMarket.all[0], transport: PublicAudibleFixtureTransport(body: data))
        XCTAssertEqual(books.map(\.bookID), ["B000000001"])
    }
    func testDetailRejectsDifferentRecordingAndPublicPackageCannotDownload() async throws {
        let source = try AudibleCatalog.package()
        XCTAssertEqual(source.id, "audible"); XCTAssertFalse(source.canDownload)
        let record = try XCTUnwrap(AudibleCatalog.map(product, market: AudibleMarket.all[0]))
        var other = product; other["asin"] = "B000000002"
        let body = try JSONSerialization.data(withJSONObject: ["product": other])
        do {
            _ = try await AudibleCatalog.details(record, market: AudibleMarket.all[0], transport: PublicAudibleFixtureTransport(body: body))
            XCTFail("Detail identity must not change")
        } catch {}
    }
}
