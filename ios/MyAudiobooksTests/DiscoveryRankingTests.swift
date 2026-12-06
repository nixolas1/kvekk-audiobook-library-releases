import XCTest
@testable import MyAudiobooks

final class DiscoveryRankingTests: XCTestCase {
    private func book(_ id: String, title: String? = nil, author: String = "Writer", summary: String = "", series: String? = nil, source: String = "fixture", tags: [String] = []) -> SourceBook {
        SourceBook(sourceID: source, bookID: id, title: title ?? id, author: author, summary: summary, coverURL: nil, series: series, narrator: nil, releaseDate: nil, durationSeconds: 0, sizeBytes: 0, price: nil, availability: nil, tags: tags)
    }
    func testDescriptionSimilarityHasEvidenceAndNoUnrelatedClaim() {
        let seed = book("seed", author: "One", summary: "A botanist rescues a stranded spaceship beyond an alien planet.")
        let related = book("related", author: "Two", summary: "A stranded botanist repairs a spaceship near an alien planet.")
        let unrelated = book("unrelated", author: "Three", summary: "Cooking delicious pastries with butter and berries.")
        let rows = DiscoveryRanking.rank(candidates: [unrelated, related], seeds: [seed], owned: [], follows: [], taste: [], relatedTo: seed)
        XCTAssertEqual(rows.map { $0.book.bookID }, ["related"])
        XCTAssertTrue(rows[0].reasons.contains("Related to seed"))
        XCTAssertEqual(DiscoveryRanking.topics([seed]), ["Science fiction"])
    }
    func testOwnedHiddenVariantsAndDislikesAreNotRecommended() {
        let liked = book("liked", title: "A favourite", tags: ["space"])
        let candidate = book("candidate", author: "Writer", tags: ["space"])
        let hidden = book("hidden", title: "Already rejected", source: "one")
        let variant = book("variant", title: "Already rejected", source: "two")
        let owned = book("owned", title: "Already saved", source: "one")
        let ownedVariant = book("owned2", title: "Already saved", source: "two")
        let rows = DiscoveryRanking.rank(candidates: [candidate, variant, ownedVariant], seeds: [], owned: [owned], follows: [], taste: [DiscoveryTaste(book: liked, verdict: "liked"), DiscoveryTaste(book: hidden, verdict: "hidden")])
        XCTAssertEqual(rows.map { $0.book.bookID }, ["candidate"])
        let negative = DiscoveryRanking.rank(candidates: [candidate], seeds: [], owned: [], follows: [], taste: [DiscoveryTaste(book: liked, verdict: "disliked")])
        XCTAssertTrue(negative.isEmpty)
    }
    func testPortableFeedbackDecoderUsesAndroidCatalogFieldsAndIgnoresUnknownVerdicts() throws {
        let json = #"{"sourceId":"fixture","id":"one","title":"Liked book","author":"Writer","description":"An alien spaceship","tags":["space"]}"#
        let taste = DiscoveryTaste.decode([["verdict": .string("liked"), "bookJson": .string(json)], ["verdict": .string("finished"), "bookJson": .string(json)]])
        XCTAssertEqual(taste.count, 1); XCTAssertEqual(taste.first?.book.bookID, "one"); XCTAssertEqual(taste.first?.book.summary, "An alien spaceship")
        XCTAssertEqual(taste.first?.book.tags, ["space"])
    }
    func testNoFeedbackOrFollowDoesNotInventPositiveTaste() {
        let candidate = book("unrelated", author: "Other", summary: "Butter and berry pastries")
        let completedSeed = book("completed", author: "Original", summary: "An alien spaceship")
        XCTAssertTrue(DiscoveryRanking.rank(candidates: [candidate], seeds: [completedSeed], owned: [completedSeed], follows: [], taste: []).isEmpty)
    }
    func testPlannerInterleavesPoolsWithoutSeriesStarvation() {
        let queries = DiscoveryQueryPlanner.queries(authors: ["A Writer", "B Writer"], series: ["Series A", "Series B", "Series C", "Series D"], topics: ["Science fiction", "Fantasy"])
        XCTAssertEqual(Array(queries.prefix(3)).map(\.kind), [.series, .author, .topic])
        XCTAssertEqual(Set(queries.map(\.value)).count, queries.count)
        XCTAssertTrue(queries.dropFirst(4).contains { $0.kind == .topic })
    }
    func testDiversityLimitsRepeatedAuthorAndSeries() {
        let seed = book("liked")
        let rows = (1...5).map { book("book\($0)") }
        let result = DiscoveryRanking.rank(candidates: rows, seeds: [], owned: [], follows: [], taste: [DiscoveryTaste(book: seed, verdict: "liked")])
        XCTAssertEqual(result.count, 2)
    }
}
