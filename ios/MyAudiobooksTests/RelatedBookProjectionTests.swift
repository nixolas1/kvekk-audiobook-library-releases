import XCTest
@testable import MyAudiobooks

final class RelatedBookProjectionTests: XCTestCase {
    private func book(_ id: Int, series: String? = nil) -> SourceBook {
        SourceBook(sourceID: "fixture", bookID: String(id), title: "Recording \(id)", author: "Ada Author",
                   summary: "An audiobook catalog result", coverURL: nil, series: series, narrator: nil,
                   releaseDate: nil, durationSeconds: 7200, sizeBytes: 0, price: nil, availability: nil, tags: [])
    }
    func testLargeCatalogNormalizesEachWorkOnceAndPreservesOrderAndNextExclusion() throws {
        let seed = book(0, series: "Saga #1")
        let next = book(1, series: "Saga #2")
        let candidates = [seed, next] + (2..<1200).map { book($0) } + [next]
        let hidden = book(2).workKey
        var normalizations = 0
        let result = try RelatedBookProjection.make(.init(seed: seed, candidates: candidates, hidden: [hidden])) { book in
            normalizations += 1
            return book.workKey
        }
        XCTAssertEqual(normalizations, candidates.count + 1, "Nested next/visible scans must never re-normalize the catalog")
        XCTAssertEqual(result.next.map(\.bookID), ["1"])
        XCTAssertEqual(result.similar.map(\.bookID), (3..<11).map(String.init), "Keep source order, exclude hidden/seed/next and bound rendered rows")
    }
    func testAmbiguousNextRemainsInOriginalRelatedOrder() throws {
        let seed = book(0, series: "Saga #1")
        let candidates = [book(1, series: "Saga #2"), book(2, series: "Saga #2"), book(3)]
        let result = try RelatedBookProjection.make(.init(seed: seed, candidates: candidates, hidden: []))
        XCTAssertTrue(result.next.isEmpty)
        XCTAssertEqual(result.similar.map(\.bookID), ["1", "2", "3"])
    }
    func testCancelledProjectionDoesNotPublishRows() async {
        let request = RelatedBookProjectionRequest(seed: book(0), candidates: (1..<100).map { book($0) }, hidden: [])
        let task = Task { () throws -> RelatedBookProjection in
            withUnsafeCurrentTask { $0?.cancel() }
            return try RelatedBookProjection.make(request)
        }
        do { _ = try await task.value; XCTFail("A dismissed detail must cancel projection work") }
        catch { XCTAssertTrue(error is CancellationError) }
    }
}
