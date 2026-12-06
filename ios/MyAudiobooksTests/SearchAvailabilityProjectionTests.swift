import XCTest
@testable import MyAudiobooks

final class SearchAvailabilityProjectionTests: XCTestCase {
    private func book(_ source: String, _ id: String) -> SourceBook {
        SourceBook(sourceID: source, bookID: id, title: "Book", author: "Author", summary: "Original facts", coverURL: nil,
            series: nil, narrator: "Narrator", releaseDate: nil, durationSeconds: 100, sizeBytes: 0, price: nil, availability: nil, tags: [])
    }
    private func package(_ id: String, downloadable: Bool = false, metadata: Bool = false) throws -> SourcePackage {
        var raw: [String: Any] = ["id": id, "name": id, "version": "1", "protocolVersion": 1, "execution": "declarative-json",
            "capabilities": ["catalog.search"], "domains": ["audio.example.org"], "baseUrl": "https://audio.example.org/",
            "search": ["url": "https://audio.example.org/search?q={query}", "resultsPath": "items", "fields": ["id": "id", "title": "title", "author": "author"]]]
        if downloadable {
            raw["capabilities"] = ["catalog.search", "acquisition.resolve"]
            raw["acquisition"] = ["type": "files", "url": "https://audio.example.org/files/{id}", "filesPath": "files", "fileFields": ["name": "name"], "fileUrl": "https://audio.example.org/download/{id}/{name:path}"]
        }
        return try SourcePackage(data: JSONSerialization.data(withJSONObject: raw), metadataOnly: metadata)
    }
    func testMixedMetadataAndDownloadCapabilityIsNotClaimedPlayable() throws {
        let metadata = book("metadata.source", "metadata"), audio = book("free.source", "audio")
        let providers = try [SearchAvailabilityProvider(package("metadata.source", metadata: true)), SearchAvailabilityProvider(package("free.source", downloadable: true))]
        let result = try SearchAvailabilityProjection.make(groups: [SourceGroup(id: "work", offers: [metadata, audio])], providers: providers, ownedAudibleIDs: [], marketplace: nil)
        XCTAssertEqual(result.first?.bucket, .downloadSources)
        XCTAssertEqual(result.first?.group.book, audio)
        XCTAssertTrue(result.first?.message.contains("Checked on Open") == true)
        XCTAssertEqual(result.first?.group.offers.last, metadata)
    }
    func testOwnedAudibleRequiresEnabledProviderExactIdentityAndMarketplace() throws {
        var owned = book("audible", "ASIN")
        owned.sourceMarketplace = "us"
        let group = SourceGroup(id: "owned", offers: [owned]), provider = SearchAvailabilityProvider(try AudibleCatalog.package())
        XCTAssertEqual(try SearchAvailabilityProjection.make(groups: [group], providers: [provider], ownedAudibleIDs: ["ASIN"], marketplace: "us").first?.bucket, .available)
        XCTAssertEqual(try SearchAvailabilityProjection.make(groups: [group], providers: [provider], ownedAudibleIDs: ["ASIN"], marketplace: "uk").first?.bucket, .withoutSources)
        XCTAssertEqual(try SearchAvailabilityProjection.make(groups: [group], providers: [provider], ownedAudibleIDs: [], marketplace: "us").first?.bucket, .withoutSources)
        XCTAssertEqual(try SearchAvailabilityProjection.make(groups: [group], providers: [], ownedAudibleIDs: ["ASIN"], marketplace: "us").first?.bucket, .withoutSources)
    }
    func testMetadataAndUnverifiedDirectLocatorStayOutOfAvailable() throws {
        var direct = book("free.source", "direct")
        direct.audioURL = "https://audio.example.org/book.mp3"; direct.audioKind = "http"
        let metadata = book("metadata.source", "meta")
        let result = try SearchAvailabilityProjection.make(groups: [SourceGroup(id: "direct", offers: [direct]), SourceGroup(id: "meta", offers: [metadata])], providers: [SearchAvailabilityProvider(package("free.source", downloadable: true)), SearchAvailabilityProvider(package("metadata.source", metadata: true))], ownedAudibleIDs: [], marketplace: nil)
        XCTAssertEqual(result.map(\.bucket), [.downloadSources, .withoutSources])
    }
    func testSavedMetadataDoesNotHideMatchingDownloadSource() throws {
        let saved = CatalogSearchLocalSnapshot(id: "saved", book: book("metadata.source", "meta")), audio = book("free.source", "audio")
        let result = try CatalogSearchDisplayProjection.make(query: "Book", sort: "best", groups: [SourceGroup(id: "audio", offers: [audio])], saved: [saved], suppressLocalIDs: [])
        XCTAssertEqual(result.localIDs, ["saved"])
        XCTAssertEqual(result.groups.map(\.id), ["audio"])
    }
}
