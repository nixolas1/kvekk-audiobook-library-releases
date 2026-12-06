import XCTest
import CryptoKit
@testable import MyAudiobooks

final class DiscoveryParityTests: XCTestCase {
    func testFeedbackRetainsLikesAndExcludesHiddenAndDisliked() {
        let feedback: [[String: JSONValue]] = [
            ["workKey": .string("a"), "verdict": .string("liked")],
            ["workKey": .string("b"), "verdict": .string("hidden")],
            ["workKey": .string("c"), "verdict": .string("disliked")]
        ]
        XCTAssertEqual(DiscoveryRules.hiddenKeys(feedback), Set(["b", "c"]))
    }
    func testRankingRequiresEvidenceAndExcludesKnownWorks() {
        let a = SourceBook(sourceID: "test", bookID: "a", title: "A", author: "Alice", summary: "space exploration across distant galaxies", coverURL: nil, series: nil, narrator: nil, releaseDate: nil, durationSeconds: 0, sizeBytes: 0, price: nil, availability: nil, tags: ["space"])
        let b = SourceBook(sourceID: "test", bookID: "b", title: "B", author: "Bob", summary: "", coverURL: nil, series: nil, narrator: nil, releaseDate: nil, durationSeconds: 0, sizeBytes: 0, price: nil, availability: nil, tags: [])
        let groups = [SourceGroup(id: "a", offers: [a]), SourceGroup(id: "b", offers: [b])]
        XCTAssertTrue(DiscoveryRanking.rank(groups, seeds: [], followedAuthors: [], followedSeries: [], feedback: [], excluded: []).isEmpty)
        let ranked = DiscoveryRanking.rank(groups, seeds: [], followedAuthors: ["Alice"], followedSeries: [], feedback: [], excluded: [])
        XCTAssertEqual(ranked.map { $0.group.id }, ["a"])
        XCTAssertEqual(ranked.first?.reason, "You follow this author")
        XCTAssertTrue(DiscoveryRanking.rank(groups, seeds: [], followedAuthors: ["Alice"], followedSeries: [], feedback: [], excluded: [a.workKey]).isEmpty)
    }
    func testPortableAndroidFeedbackInfluencesRanking() throws {
        let json = #"{"sourceId":"goodreads","id":"123","title":"Liked seed","author":"Alice","description":"space exploration","durationMs":120000,"sizeBytes":0,"tags":["space"]}"#
        let seed = try XCTUnwrap(SourceBook.decodePortableCatalogJSON(json))
        XCTAssertEqual(seed.durationSeconds, 120)
        let candidate = SourceBook(sourceID: "test", bookID: "candidate", title: "Another book", author: "Alice", summary: "", coverURL: nil, series: nil, narrator: nil, releaseDate: nil, durationSeconds: 0, sizeBytes: 0, price: nil, availability: nil, tags: [])
        let groups = [SourceGroup(id: "candidate", offers: [candidate])]
        XCTAssertEqual(DiscoveryRanking.rank(groups, seeds: [], followedAuthors: [], followedSeries: [], feedback: [(seed, "liked")], excluded: []).count, 1)
        XCTAssertTrue(DiscoveryRanking.rank(groups, seeds: [], followedAuthors: [], followedSeries: [], feedback: [(seed, "disliked")], excluded: []).isEmpty)
    }
    func testReleaseDatesDoNotInventUnknownAvailability() {
        XCTAssertNil(DiscoveryRules.releaseDate(nil))
        XCTAssertNil(DiscoveryRules.releaseDate("unknown"))
        XCTAssertNotNil(DiscoveryRules.releaseDate("2026-10-24T12:00:00Z"))
    }
    func testGoodreadsFreshDiskCacheLoadsWithoutRemoteMatching() async throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let seed = SourceBook(sourceID: "goodreads", bookID: "123", title: "Seed", author: "Author", summary: "", coverURL: nil, series: nil, narrator: nil, releaseDate: nil, durationSeconds: 0, sizeBytes: 0, price: nil, availability: nil, tags: [])
        let digest = SHA256.hash(data: Data(seed.workKey.utf8)).map { String(format: "%02x", $0) }.joined()
        let cached = GoodreadsRelatedResult(books: [seed], checkedAt: Date())
        try JSONEncoder().encode(cached).write(to: directory.appendingPathComponent(digest + ".json"))
        let loaded = try await DiscoveryGoodreads().load(seed: seed, matches: [], cacheDirectory: directory)
        XCTAssertEqual(loaded.books.map(\.bookID), ["123"])
        XCTAssertFalse(loaded.stale)
    }
    func testGoodreadsRelationshipParserRequiresIdentityAndRestrictsCovers() throws {
        let node: [String: Any] = ["legacyId": 123, "title": "Related book", "imageUrl": "https://untrusted.example/cover.jpg", "primaryContributorEdge": ["node": ["name": "Author"]]]
        let books = try DiscoveryGoodreads.parseSimilar(["getSimilarBooks": ["edges": [["node": node]]]])
        XCTAssertEqual(books.first?.bookID, "123")
        XCTAssertNil(books.first?.coverURL)
        XCTAssertEqual(books.first?.sourceURL, "https://www.goodreads.com/book/show/123")
        XCTAssertThrowsError(try DiscoveryGoodreads.parseSimilar([:]))
    }
    func testLibbyDirectoryDeduplicatesAndSelectionPersists() throws {
        let data = Data(#"{"systems":[{"fulfillmentId":"deichman","name":"Deichman"}],"branches":[{"city":"Oslo","country":"Norway","systems":[{"fulfillmentId":"deichman","name":"Duplicate"},{"fulfillmentId":"other","name":"Other"},{"fulfillmentId":"../bad","name":"Bad"}]}]}"#.utf8)
        let libraries = try LibbyLibraryDirectory.parse(data)
        XCTAssertEqual(libraries.map(\.key), ["deichman", "other"])
        XCTAssertEqual(libraries.last?.location, "Oslo, Norway")
        let suite = "LibbyParity-" + UUID().uuidString
        let defaults = UserDefaults(suiteName: suite)!
        defer { defaults.removePersistentDomain(forName: suite) }
        XCTAssertEqual(LibbyLibrary.selected(in: defaults), .deichman)
        try libraries[1].save(in: defaults)
        XCTAssertEqual(LibbyLibrary.selected(in: defaults), libraries[1])
        XCTAssertThrowsError(try LibbyLibrary(key: "../invalid", name: "Bad").save(in: defaults))
        XCTAssertThrowsError(try LibbyLibraryDirectory.parse(Data("{}".utf8)))
    }
    func testNextSeriesRejectsOtherAuthorsAndEarlierBooks() {
        func group(_ id: String, author: String, series: String) -> SourceGroup {
            let book = SourceBook(sourceID: "test", bookID: id, title: id, author: author, summary: "", coverURL: nil, series: series, narrator: nil, releaseDate: nil, durationSeconds: 0, sizeBytes: 0, price: nil, availability: nil, tags: [])
            return SourceGroup(id: id, offers: [book])
        }
        let results = DiscoveryRules.nextSeries([
            group("earlier", author: "Alice", series: "Example #1"),
            group("other", author: "Bob", series: "Example #3"),
            group("next", author: "Alice (Author)", series: "Example #3")
        ], series: "Example #2", author: "Alice", after: 2)
        XCTAssertEqual(results.map(\.id), ["next"])
        XCTAssertTrue(DiscoveryRules.nextSeries([group("gap", author: "Alice", series: "Example #4")], series: "Example #2", author: "Alice", after: 2).isEmpty)
        XCTAssertTrue(DiscoveryRules.nextSeries([group("one", author: "Alice", series: "Example #3"), group("conflict", author: "Alice", series: "Example #3")], series: "Example #2", author: "Alice", after: 2).isEmpty)

    }
}
