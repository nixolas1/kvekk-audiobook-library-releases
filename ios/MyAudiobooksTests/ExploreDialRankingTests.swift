import XCTest
@testable import MyAudiobooks

final class ExploreDialRankingTests: XCTestCase {
    private func book(_ id: String, author: String = "Writer", summary: String = "", tags: [String] = [], rating: Double? = nil, count: Int? = nil) -> SourceBook {
        var book = SourceBook(sourceID: "audio", bookID: id, title: id, author: author, summary: summary, coverURL: nil, series: nil, narrator: nil, releaseDate: nil, durationSeconds: 0, sizeBytes: 0, price: nil, availability: nil, tags: tags)
        book.goodreadsRating = rating; book.goodreadsRatingCount = count
        return book
    }
    func testQualityMatchesAndroidBayesianAndVolumeFormula() throws {
        let large = book("large", rating: 4.5, count: 10000), tiny = book("tiny", rating: 5, count: 1)
        let expected = (4.5 * 10000 + 350) / 10100 / 5
        XCTAssertEqual(try XCTUnwrap(ExploreDialRanking.quality(large)?.score), expected, accuracy: 0.00000001)
        XCTAssertGreaterThan(ExploreDialRanking.quality(large)!.score, ExploreDialRanking.quality(tiny)!.score)
        XCTAssertNil(ExploreDialRanking.quality(book("invalid", rating: 5.5, count: 100)))
    }
    func testStepOutUsesExactBridgeFormulaAndFarNeedsStrongEvidence() throws {
        let seed = book("Liked", author: "Known", summary: "Funny comedy storytelling", tags: ["Fantasy"])
        let candidate = book("Different", author: "New", summary: "Comic humour and funny adventures", tags: ["Romance"], rating: 4.5, count: 10000)
        let step = book("Same genre", author: "Other", summary: "Comic humour and funny adventures", tags: ["Fantasy"], rating: 4.5, count: 10000)
        let result = ExploreDialRanking.rank(candidates: [step, candidate], saved: [], follows: [], taste: [DiscoveryTaste(book: seed, verdict: "liked")], interested: [], distance: .stepOut)
        XCTAssertEqual(result.map(\.book.title), ["Same genre"])
        XCTAssertEqual(result.first?.reason, "Shares wit with Liked")
        let quality = ExploreDialRanking.quality(step)!.score
        let personal = DiscoveryRanking.rank(candidates: [step, candidate], seeds: [seed], owned: [], follows: [], taste: [DiscoveryTaste(book: seed, verdict: "liked")]).first?.score ?? 0
        XCTAssertEqual(try XCTUnwrap(result.first?.score), 3 + quality + personal * 0.15, accuracy: 0.000001)
        let far = ExploreDialRanking.rank(candidates: [candidate, book("Weak", author: "Third", summary: "Funny comedy", rating: 5, count: 1)], saved: [], follows: [], taste: [DiscoveryTaste(book: seed, verdict: "liked")], interested: [], distance: .far)
        XCTAssertEqual(far.map { $0.book.title }, ["Different"])
    }
    func testFreshGenreIgnoresHabitsButNeverDislikes() {
        let liked = book("Liked", author: "Known", tags: ["Romance"])
        let disliked = book("Disliked", tags: ["Fantasy"], rating: 5, count: 10000)
        let fantasy = book("Fantasy", author: "Other", tags: ["Fantasy"], rating: 4, count: 1000)
        let result = ExploreDialRanking.rank(candidates: [disliked, fantasy, liked], saved: [], follows: [], taste: [DiscoveryTaste(book: liked, verdict: "liked"), DiscoveryTaste(book: disliked, verdict: "disliked")], interested: [], distance: .far, freshGenre: "Fantasy")
        XCTAssertEqual(result.map { $0.book.title }, ["Fantasy"])
        XCTAssertTrue(result[0].reason.hasPrefix("Fantasy"))
    }
    func testSessionRetainsPrefixAndExcludedWorkReturnsToItsPlace() {
        let a = book("A"), b = book("B"), c = book("C")
        func pick(_ book: SourceBook) -> ExploreDialPick { ExploreDialPick(book: book, key: book.workKey, score: 1, reason: "Observed") }
        var session = ExploreDialSession()
        XCTAssertEqual(session.visible(ranked: [pick(a), pick(b)], excluded: [], limit: 2).map { $0.book.title }, ["A", "B"])
        XCTAssertEqual(session.visible(ranked: [pick(c), pick(b), pick(a)], excluded: [a.workKey], limit: 2).map { $0.book.title }, ["B", "C"])
        XCTAssertEqual(session.visible(ranked: [pick(c)], excluded: [], limit: 3).map { $0.book.title }, ["A", "B", "C"])
    }
    func testFullRerankRevokesMovedWorksAndRefreshesRecordingWithoutReorderingVisiblePicks() {
        var session = ExploreDialSession()
        let picks = ["A", "B", "C", "D"].map { title -> ExploreDialPick in
            let value = book(title)
            return ExploreDialPick(book: value, key: value.workKey, score: 1, reason: "Initial")
        }
        XCTAssertEqual(session.visible(ranked: picks, excluded: [], limit: 2, reconcile: true).map(\.book.title), ["A", "B"])
        let revised = ExploreDialPick(book: picks[1].book, key: picks[1].key, score: 2, reason: "Updated")
        let reranked = session.visible(ranked: [picks[3], picks[2], revised], excluded: [], limit: 2,
                                       hidden: [picks[3].key], reconcile: true)
        XCTAssertEqual(reranked.map(\.book.title), ["B", "C"])
        XCTAssertEqual(reranked.first?.reason, "Updated")
        let revealed = session.visible(ranked: [picks[3], picks[2], revised], excluded: [], limit: 3, reconcile: true)
        XCTAssertEqual(revealed.map(\.book.title), ["B", "C", "D"])
        XCTAssertEqual(session.visible(ranked: picks, excluded: [], limit: 3, reconcile: true).map(\.book.title), ["A", "B", "C"])
    }
    func testDiversityWithinSixPreservesAllCandidates() {
        let books = (0..<8).map { book("\($0)", author: $0 < 4 ? "Repeated" : "Author \($0)") }
        let ranked = books.map { ExploreDialPick(book: $0, key: $0.workKey, score: 1, reason: "") }
        let result = ExploreDialRanking.diversePages(ranked)
        XCTAssertEqual(Set(result.map(\.id)), Set(ranked.map(\.id)))
        XCTAssertEqual(Set(result.prefix(5).map { $0.book.author }).count, 5)
    }
}
