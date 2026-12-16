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
    func testChrysalisUsesOneSeriesFallbackAndPreservesSelectedABBRecording() throws {
        let seed = book("Chrysalis: The Antventure Begins: A LitRPG Adventure", author: "RinoZ", series: "Chrysalis #1", source: "audible")
        let abb = book("Chrysalis Book 1 - The Antventure Begins", author: "RinoZ")
        let other = book("Chrysalis Book 2 - The Antventure Begins", author: "RinoZ")
        XCTAssertNil(ExplicitVolumeOfferMatching.alternateQuery(for: seed, checked: false, offers: []))
        XCTAssertEqual(ExplicitVolumeOfferMatching.alternateQuery(for: seed, checked: true, offers: [other]), "Chrysalis 1")
        XCTAssertNil(ExplicitVolumeOfferMatching.alternateQuery(for: seed, checked: true, offers: [abb]))
        XCTAssertTrue(seed.matchesDetailOffer(abb))
        XCTAssertTrue(abb.matchesDetailOffer(seed))
        XCTAssertNotEqual(seed.workKey, abb.workKey)
        for invalid in [
            other, book(abb.title, author: "Another Author"),
            book("Chrysalis Book 1 - The Antventure Continues", author: "RinoZ"),
            book("Chrysalis Books 1-3 - The Antventure Begins", author: "RinoZ"),
            book(abb.title, author: "RinoZ", series: "Other Series #1")
        ] { XCTAssertFalse(seed.matchesDetailOffer(invalid), invalid.title) }

        let bundle = ProcessInfo.processInfo.environment["MYAUDIOBOOKS_TEST_APP_BUNDLE"].flatMap { Bundle(path: $0) } ?? Bundle.main
        let package = try SourcePackage(data: Data(contentsOf: XCTUnwrap(bundle.url(forResource: "audiobookbay.source", withExtension: "json"))))
        let request = BookOfferProjectionRequest(seed: seed, seeds: [], results: [], sources: [BookOfferSource(package)],
            errors: [:], loading: false, completedSourceIDs: [package.id], ownedAudibleIDs: [], marketplace: nil)
        let retry = request.addingABB([seed, abb, abb])
        XCTAssertEqual(retry.results, [abb])
        XCTAssertEqual(try BookOfferProjection.make(retry).offers, [abb])
        XCTAssertTrue(try BookOfferProjection.make(request.addingABB([other])).offers.isEmpty)
        XCTAssertEqual(try BookOfferProjection.make(request.addingABB([other, abb])).offers, [abb])
        XCTAssertTrue(request.results.isEmpty)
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
