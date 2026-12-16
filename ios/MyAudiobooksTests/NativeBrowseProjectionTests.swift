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
    func testSearchKeepsAliasTextAndCloudMappingWithoutDuplicatingTheSurvivor() throws {
        let original = book("audible", "saved", title: "Dune Deluxe")
        let audio = book("audiobookbay", "audio")
        let other = book("other", "other")
        let saved = [CatalogSearchLocalSnapshot(id: "audio", book: audio, alias: original, aliasID: "original"),
                     CatalogSearchLocalSnapshot(id: "other", book: other)]
        let cloud = try CatalogSearchDisplayProjection.make(query: "deluxe", sort: "best",
            groups: [SourceGroup(id: "same", offers: [original])], saved: saved, suppressLocalIDs: [], connectedIDs: ["original"])
        XCTAssertEqual(cloud.localIDs, ["audio"])
        XCTAssertEqual(cloud.cloudIDs, ["audio"])
        XCTAssertTrue(cloud.groups.isEmpty)
        let disconnected = try CatalogSearchDisplayProjection.make(query: "Dune", sort: "best",
            groups: [SourceGroup(id: "same", offers: [original])], saved: saved, suppressLocalIDs: [])
        XCTAssertEqual(disconnected.localIDs, ["audio", "other"])
        XCTAssertTrue(disconnected.cloudIDs.isEmpty)
        XCTAssertEqual(disconnected.groups.count, 1)
    }

    func testSeriesShortcutUsesAnExactNormalizedNameCountsVolumesAndDefersMissingSeries() throws {
        let one = book("a", "one", title: "First Journey", series: "Saga #1")
        let otherEdition = book("b", "other", title: "First Journey", series: "Saga #1")
        let two = book("b", "two", title: "The Crossing", series: "Saga #2")
        let unrelated = book("a", "standalone", title: "A saga of its own")
        let groups = [SourceGroup(id: "standalone", offers: [unrelated]),
                      SourceGroup(id: "two", offers: [two]), SourceGroup(id: "one", offers: [one, otherEdition])]
        let result = try CatalogSearchDisplayProjection.make(query: "  sAGA  ", sort: "series", groups: groups, saved: [])
        XCTAssertEqual(result.groups.map(\.id), ["one", "two", "standalone"])
        XCTAssertEqual(result.series?.count, 2)
        XCTAssertEqual(result.series?.seed.author, "Frank Herbert")
        XCTAssertNil(try CatalogSearchSeries.exactMatch(query: "Sag", books: [one, two]))
        let conflict = book("c", "other", title: "A Different Story", author: "Another Writer", series: "Saga #1")
        let mixed = try XCTUnwrap(CatalogSearchSeries.exactMatch(query: "Saga", books: [one, two, conflict]))
        XCTAssertEqual(mixed.seed.sourceID, "discovery.series")
        XCTAssertEqual(mixed.seed.author, "")
        XCTAssertEqual(mixed.count, 3)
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
