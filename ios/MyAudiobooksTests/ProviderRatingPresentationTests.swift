import Foundation
import XCTest
@testable import MyAudiobooks

final class ProviderRatingPresentationTests: XCTestCase {
    func testRatingsRequireFiniteValidScoreAndPositiveCountAndExactProviderPage() {
        XCTAssertEqual(SourceRecordingFacts.providerRating("4.5", count: "123")?.rating, 4.5)
        for score in ["nan", "inf", "0", "-1", "5.1"] { XCTAssertNil(SourceRecordingFacts.providerRating(score, count: "123")) }
        for count in ["0", "-1", "1.2", "99999999999999"] { XCTAssertNil(SourceRecordingFacts.providerRating("4.5", count: count)) }
        XCTAssertNil(SourceRecordingFacts.providerRatingURL("https://www.goodreads.com/", hosts: ["www.goodreads.com"], provider: "goodreads"))
        XCTAssertNil(SourceRecordingFacts.providerRatingURL("https://other.example/book/show/1", hosts: ["other.example"], provider: "goodreads"))
        XCTAssertEqual(SourceRecordingFacts.providerRatingURL("https://www.goodreads.com/book/show/123", hosts: ["www.goodreads.com"], provider: "goodreads"), "https://www.goodreads.com/book/show/123")
    }
    func testAudibleRatingIsRecordingBoundAndInvalidPairsStayUnknown() throws {
        var record: [String: Any] = ["asin": "B000000001", "title": "Original", "authors": [["name": "Writer"]], "rating": ["overall_distribution": ["average_rating": 4.6, "num_ratings": 100]]]
        let book = try XCTUnwrap(AudibleCatalog.map(record, market: AudibleMarket.all[1]))
        XCTAssertEqual(book.audibleRating, 4.6); XCTAssertEqual(book.audibleRatingCount, 100)
        XCTAssertEqual(book.audibleURL, "https://www.audible.co.uk/pd/B000000001"); XCTAssertNil(book.goodreadsRating)
        record["rating"] = ["overall_distribution": ["average_rating": true, "num_ratings": 100]]
        XCTAssertNil(AudibleCatalog.map(record, market: AudibleMarket.all[1])?.audibleRating)
        record["rating"] = ["overall_distribution": ["average_rating": 4.6, "num_ratings": 0]]
        XCTAssertNil(AudibleCatalog.map(record, market: AudibleMarket.all[1])?.audibleRating)
        let encoded = try JSONEncoder().encode(book)
        let decoded = try JSONDecoder().decode(SourceBook.self, from: encoded)
        XCTAssertEqual(decoded.audibleRating, 4.6)
        var old = try XCTUnwrap(JSONSerialization.jsonObject(with: encoded) as? [String: Any])
        for key in ["goodreadsRating", "goodreadsRatingCount", "goodreadsURL", "audibleRating", "audibleRatingCount", "audibleURL"] { old.removeValue(forKey: key) }
        XCTAssertNil(try JSONDecoder().decode(SourceBook.self, from: JSONSerialization.data(withJSONObject: old)).audibleRating)
    }
    func testDeclarativeGoodreadsKeepsRatingAndExactMappedLinkOnlyOnThatRecording() throws {
        let raw = #"{"protocolVersion":1,"execution":"declarative-json","id":"goodreads","name":"Goodreads","version":"1","domains":["www.goodreads.com"],"baseUrl":"https://www.goodreads.com/","capabilities":["catalog.search"],"search":{"url":"https://www.goodreads.com/search?q={query}","fields":{"id":"id","title":"title","goodreadsRating":"rating","goodreadsRatingCount":"count"},"templates":{"goodreadsUrl":"https://www.goodreads.com/book/show/{id}"}}}"#
        let package = try SourcePackage(data: Data(raw.utf8), metadataOnly: true)
        let record = try JSONDecoder().decode(SourceJSON.self, from: Data(#"{"id":"123","title":"Book","rating":4.2,"count":456}"#.utf8))
        let book = try XCTUnwrap(package.map(record, block: package.raw["search"]))
        XCTAssertEqual(book.goodreadsRating, 4.2); XCTAssertEqual(book.goodreadsRatingCount, 456)
        XCTAssertEqual(book.goodreadsURL, "https://www.goodreads.com/book/show/123"); XCTAssertNil(book.audibleRating)
        let other = try JSONDecoder().decode(SourceJSON.self, from: Data(#"{"id":"456","title":"Other"}"#.utf8))
        XCTAssertNil(try package.map(other, block: package.raw["search"], base: book)?.goodreadsRating)
    }
    func testDisplayAuthorCreditsPreserveSpellingAndExcludeExplicitNonAuthors() {
        let raw = "Jane Doe (Author), Álex Writer & Jane Doe; Someone Else (Narrator); Editor Name - Editor"
        XCTAssertEqual(LibraryPresentation.authorCredits(raw), ["Jane Doe", "Álex Writer"])
        XCTAssertEqual(LibraryPresentation.authors(raw), ["alex writer", "jane doe"])
    }
    func testFutureReleaseUsesValidatedISODayAndUTCBoundary() throws {
        let now = try XCTUnwrap(ISO8601DateFormatter().date(from: "2026-10-24T23:59:00Z"))
        XCTAssertTrue(SourceRecordingFacts.isFutureRelease("2026-10-25", now: now))
        XCTAssertFalse(SourceRecordingFacts.isFutureRelease("2026-10-24", now: now))
        XCTAssertFalse(SourceRecordingFacts.isFutureRelease("2026-02-30", now: now))
        XCTAssertFalse(SourceRecordingFacts.isFutureRelease("not a date", now: now))
    }
}
