import XCTest
@testable import MyAudiobooks

final class FinalDiscoveryProjectionTests: XCTestCase {
    private func book(_ id: String, title: String? = nil, author: String = "Writer", tags: [String] = [], date: String? = nil, source: String = "audible") -> SourceBook {
        SourceBook(sourceID: source, bookID: id, title: title ?? id, author: author, summary: "", coverURL: nil, series: nil, narrator: nil, releaseDate: date, durationSeconds: 0, sizeBytes: 0, price: nil, availability: nil, tags: tags, sourceURL: "https://www.audible.com/pd/Title/" + id)
    }
    func testExplicitPersonalTagsCountOneWorkAndRelatedMeansObservedCooccurrence() {
        let saved = book("one", title: "One", tags: ["Fantasy"])
        let edition = book("edition", title: "One", tags: ["Fantasy"], source: "metadata")
        let other = book("two", title: "Two", author: "Other", tags: ["Fantasy", "Myth"])
        let refs = [SourceTopicReference(sourceID: "abb", value: "/tag/fantasy", label: "Fantasy"), SourceTopicReference(sourceID: "abb", value: "/type/fantasy", label: "Fantasy", kind: "category"), SourceTopicReference(sourceID: "libby", value: "library:1", label: "Myth", count: 100, kind: "subject")]
        let result = ExploreTopicSuggestions.make(taxonomy: refs, saved: [saved], follows: [], metadata: [saved, edition, other])
        XCTAssertEqual(result.first?.personalCount, 1)
        XCTAssertEqual(result.first?.refs.count, 1)
        XCTAssertEqual(result.first?.refs.first?.kind, "tag")
        XCTAssertEqual(result.last?.relatedCount, 1)
        XCTAssertEqual(result.last?.section, "Related Tags")
        XCTAssertTrue(ExploreTopicSuggestions.make(taxonomy: refs, saved: [], follows: [], metadata: [other]).allSatisfy { $0.personalCount == 0 && $0.relatedCount == 0 })
    }
    func testNamedCausalShelfHasNoPopularityFallbackAndNewAudibleUsesExactTwoMonths() {
        let seed = book("B000000001", title: "Known Work", source: "metadata")
        let related = book("B000000002", title: "Another by Writer", date: "2026-11-01")
        let old = book("B000000003", date: "2026-09-09")
        let edge = book("B000000004", date: "2026-09-10")
        let future = book("B000000005", date: "2026-11-11")
        var foreign = book("B000000006", date: "2026-11-01"); foreign.sourceMarketplace = "uk"
        let result = ForYouEvidenceShelves.make(candidates: [related, old, edge, future, foreign], saved: [], finished: [], follows: [LibraryFollow(kind: "author", name: "Writer")], taste: [DiscoveryTaste(book: seed, verdict: "liked")], market: AudibleMarket.all[0], today: ReleaseDay.parse("2026-11-10")!)
        XCTAssertEqual(result.title, "Because You Liked Known Work")
        XCTAssertEqual(Set(result.newAudible.map(\.bookID)), ["B000000002", "B000000004"])
        let unrelated = ForYouEvidenceShelves.make(candidates: [book("B000000007", author: "Other Writer")], saved: [], finished: [], follows: [], taste: [DiscoveryTaste(book: seed, verdict: "liked")], market: AudibleMarket.all[0])
        XCTAssertNil(unrelated.title); XCTAssertTrue(unrelated.causal.isEmpty)
    }
    func testCachedContinuationPagesConsumeAllBooksOnceWithoutRefetching() {
        let books = (0..<41).map { book(String($0), title: "Work \($0)") }
        var next: ExploreFeedContinuation? = ExploreFeedContinuation(books: books, reason: "Observed", offset: 0)
        var ids: [String] = [], sizes: [Int] = []
        while let current = next { let page = current.next(); sizes.append(page.page.count); ids += page.page.map(\.id); next = page.continuation }
        XCTAssertEqual(sizes, [18, 18, 5]); XCTAssertEqual(ids, books.map(\.id)); XCTAssertEqual(Set(ids).count, 41)
    }
}
