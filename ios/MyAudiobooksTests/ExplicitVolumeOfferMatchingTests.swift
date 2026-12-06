import XCTest
@testable import MyAudiobooks

final class ExplicitVolumeOfferMatchingTests: XCTestCase {
    private func book(_ title: String, author: String = "Matt Dinniman", series: String? = nil, source: String = "audiobookbay") -> SourceBook {
        SourceBook(sourceID: source, bookID: source == "goodreads" ? "metadata" : "recording", title: title, author: author,
            summary: "Original recording facts", coverURL: nil, series: series, narrator: "Jeff Hays", releaseDate: "2020-01-01",
            durationSeconds: 36000, sizeBytes: 12345, price: nil, availability: nil, tags: [])
    }
    func testBareCarlTitleAcceptsExactSameAuthorSingleVolumePrefixWithoutChangingFacts() throws {
        let seed = book("Carl's Doomsday Scenario", source: "goodreads")
        let candidate = book("Dungeon Crawler Carl, Book 2: Carl’s Doomsday Scenario")
        let snapshot = candidate
        XCTAssertTrue(seed.matchesDetailOffer(candidate))
        XCTAssertEqual(candidate, snapshot)
        let bundle = ProcessInfo.processInfo.environment["MYAUDIOBOOKS_TEST_APP_BUNDLE"].flatMap { Bundle(path: $0) } ?? Bundle.main
        XCTAssertEqual(bundle.bundleIdentifier, "app.mybooks.ios", "Fixtures must come from the actual built app")
        let package = try SourcePackage(data: Data(contentsOf: XCTUnwrap(bundle.url(forResource: "audiobookbay.source", withExtension: "json"))))
        let projection = try BookOfferProjection.make(.init(seed: seed, seeds: [], results: [candidate], sources: [BookOfferSource(package)],
            errors: [:], loading: false, completedSourceIDs: [package.id], ownedAudibleIDs: [], marketplace: nil))
        XCTAssertEqual(projection.offers, [candidate], "The actual ABB recording must become a directly actionable offer")
    }
    func testRejectsWrongAuthorBundlesEpisodesLooseTitlesAndConflictingVolume() {
        let seed = book("Carl's Doomsday Scenario", source: "goodreads")
        for candidate in [
            book("Dungeon Crawler Carl, Book 2: Carl’s Doomsday Scenario", author: "Another Author"),
            book("Dungeon Crawler Carl, Books 2-3: Carl’s Doomsday Scenario"),
            book("Dungeon Crawler Carl Collection, Book 2: Carl’s Doomsday Scenario"),
            book("Dungeon Crawler Carl Episodes, Book 2: Carl’s Doomsday Scenario"),
            book("Dungeon Crawler Carl, Book 2: Carl’s Doomsday Scenario Extended"),
            book("Dungeon Crawler Carl: Carl’s Doomsday Scenario"),
            book("Dungeon Crawler Carl, Book 2: Carl’s Doomsday Scenario", series: "Dungeon Crawler Carl #3"),
            book("Dungeon Crawler Carl, Book 2: Carl’s Doomsday Scenario", author: "Unknown author")
        ] { XCTAssertFalse(seed.matchesDetailOffer(candidate), candidate.title + " / " + candidate.author) }
        let prefixed = book("Dungeon Crawler Carl, Book 2: Carl’s Doomsday Scenario")
        XCTAssertFalse(book(seed.title, series: "Dungeon Crawler Carl #3", source: "goodreads").matchesDetailOffer(prefixed))
        XCTAssertFalse(book(seed.title, series: "Different Saga #2", source: "goodreads").matchesDetailOffer(prefixed))
        XCTAssertTrue(book(seed.title, series: "Dungeon Crawler Carl #2", source: "goodreads").matchesDetailOffer(prefixed))
    }
}
