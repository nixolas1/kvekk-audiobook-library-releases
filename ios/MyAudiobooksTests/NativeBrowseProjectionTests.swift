import XCTest
@testable import MyAudiobooks

final class NativeBrowseProjectionTests: XCTestCase {
    private func book(_ source: String, _ id: String, title: String = "Dune", author: String = "Frank Herbert", series: String? = nil) -> SourceBook {
        SourceBook(sourceID: source, bookID: id, title: title, author: author, summary: "", coverURL: nil, series: series,
            narrator: nil, releaseDate: nil, durationSeconds: 100, sizeBytes: 0, price: nil, availability: nil, tags: [])
    }
    func testSearchProjectionRemovesOnlyTheMatchingSavedWorkAndPreservesOtherAuthor() throws {
        let saved = book("local", "saved")
        let matching = book("free", "same")
        let different = book("free", "different", author: "Another Author")
        let result = try CatalogSearchDisplayProjection.make(query: "Dune", sort: "best",
            groups: [SourceGroup(id: "matching", offers: [matching]), SourceGroup(id: "different", offers: [different])],
            saved: [CatalogSearchLocalSnapshot(id: "library-id", book: saved)])
        XCTAssertEqual(result.localIDs, ["library-id"])
        XCTAssertEqual(result.groups.map(\.id), ["different"])
        XCTAssertEqual(result.groups.first?.book.author, "Another Author")
    }
    func testSavedRecordingProjectionNeverChoosesAnAmbiguousCopy() throws {
        let seed = book("metadata", "seed")
        let copies = [CatalogSearchLocalSnapshot(id: "a", book: book("free", "a")), CatalogSearchLocalSnapshot(id: "b", book: book("free", "b"))]
        XCTAssertNil(try SavedRecordingMatchProjection.uniqueID(for: seed, in: copies))
        XCTAssertEqual(try SavedRecordingMatchProjection.uniqueID(for: seed, in: [copies[0]]), "a")
    }
    func testDiscoverProjectionKeepsOwnedUnfinishedNextAndRejectsGapAfterHidingIt() throws {
        let finished = book("free", "one", title: "One", series: "Saga #1")
        let next = book("free", "two", title: "Two", series: "Saga #2")
        let later = book("free", "three", title: "Three", series: "Saga #3")
        let saved = [DiscoverySavedSnapshot(id: "saved-one", book: finished, finished: true), DiscoverySavedSnapshot(id: "saved-two", book: next, finished: false)]
        let result = try DiscoverFeedProjection.make(candidates: [later], saved: saved, feedback: [], authors: [], followedAuthors: [], followedSeries: [], hidden: [], metadataOnly: [])
        XCTAssertEqual(result.next.map(\.bookID), ["two"])
        XCTAssertEqual(result.localIDs[next.id], "saved-two")
        let hidden = try DiscoverFeedProjection.make(candidates: [later], saved: saved, feedback: [], authors: [], followedAuthors: [], followedSeries: [], hidden: [next.workKey], metadataOnly: [])
        XCTAssertTrue(hidden.next.isEmpty)
    }
}
