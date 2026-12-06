import Foundation
import XCTest
@testable import MyAudiobooks

private actor AuthorReleaseTransport: SourceTransport {
    private(set) var requests: [URL] = []
    let failSecond: Bool
    init(failSecond: Bool) { self.failSecond = failSecond }
    func fetch(_ url: URL, hosts: Set<String>) async throws -> Data {
        requests.append(url)
        let query = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems ?? []
        let page = query.first { $0.name == "page" }?.value ?? "1"
        if page == "2" && failSecond { throw SourceError.response(503) }
        let count = page == "1" ? 50 : 1
        let products: [[String: Any]] = (0..<count).map { index in
            ["asin": String(format: "B%09d", (page == "1" ? 0 : 50) + index), "title": "Recording \(index)",
             "authors": [["name": index == 1 ? "Other Writer" : "Known Writer"]],
             "narrators": [["name": "Known Writer"]], "release_date": "2027-01-01", "runtime_length_min": 10]
        }
        return try JSONSerialization.data(withJSONObject: ["products": products, "total_results": 51])
    }
}

final class SourceFactsAndAudibleBrowseTests: XCTestCase {
    func testOptionalRecordingFactsDecodeOldSavedSeedAndRemainRecordingSpecific() throws {
        var book = try XCTUnwrap(AudibleCatalog.map(["asin": "B000000001", "title": "Original", "authors": [["name": "Writer"]], "language": "english"], market: AudibleMarket.all[0]))
        book.seeders = 0; book.uploadDate = "2026-10-24"
        let roundtrip = try JSONDecoder().decode(SourceBook.self, from: JSONEncoder().encode(book))
        XCTAssertEqual(roundtrip.seeders, 0); XCTAssertEqual(roundtrip.language, "english")
        XCTAssertEqual(roundtrip.sourceURL, "https://www.audible.com/pd/B000000001")
        var object = try XCTUnwrap(JSONSerialization.jsonObject(with: JSONEncoder().encode(book)) as? [String: Any])
        for key in ["sourceMarketplace", "sourceURL", "language", "uploadDate", "seeders"] { object.removeValue(forKey: key) }
        let old = try JSONDecoder().decode(SourceBook.self, from: JSONSerialization.data(withJSONObject: object))
        XCTAssertNil(old.seeders); XCTAssertNil(old.sourceURL); XCTAssertNil(old.sourceMarketplace)
        XCTAssertEqual(SourceRecordingFacts.seeders("0"), 0)
        XCTAssertNil(SourceRecordingFacts.seeders("-1")); XCTAssertNil(SourceRecordingFacts.seeders("9999999999999999"))
        XCTAssertEqual(SourceRecordingFacts.uploadDate("2024-02-29"), "2024-02-29")
        XCTAssertNil(SourceRecordingFacts.uploadDate("2025-02-29")); XCTAssertNil(SourceRecordingFacts.uploadDate("yesterday"))
    }
    func testAuthorReleasesUseExactAuthorFilterNewestAndTwoBoundedPages() async throws {
        let transport = AuthorReleaseTransport(failSecond: false)
        let books = try await AudibleCatalog.newAudioByAuthor("Known Writer", market: AudibleMarket.all[0], transport: transport)
        XCTAssertEqual(books.count, 50)
        XCTAssertTrue(books.allSatisfy { $0.author == "Known Writer" && $0.sourceMarketplace == "us" })
        let requests = await transport.requests
        XCTAssertEqual(requests.count, 2)
        for url in requests {
            let query = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems ?? []
            XCTAssertEqual(query.first { $0.name == "author" }?.value, "Known Writer")
            XCTAssertEqual(query.first { $0.name == "products_sort_by" }?.value, "-ReleaseDate")
            XCTAssertEqual(query.first { $0.name == "num_results" }?.value, "50")
            XCTAssertNil(query.first { $0.name == "keywords" })
        }
    }
    func testLaterAuthorPageFailurePreservesNewerResults() async throws {
        let books = try await AudibleCatalog.newAudioByAuthor("Known Writer", market: AudibleMarket.all[0], transport: AuthorReleaseTransport(failSecond: true))
        XCTAssertEqual(books.count, 49)
    }
}
