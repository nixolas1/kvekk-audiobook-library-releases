import XCTest
@testable import MyAudiobooks

final class LibrarySeriesRecoveryTests: XCTestCase {
    private func item(_ id: String, title: String, author: String = "Alice", series: String? = nil, source: String = "local") -> LibraryProjectionItem {
        LibraryProjectionItem(id: id, title: title, author: author, series: series, source: source,
                              added: .distantPast, played: nil, finished: false, directory: id, filenames: [])
    }
    func testRecoversOnlyExactNumberedEvidenceWithoutMutatingInput() {
        let evidence = item("known", title: "A recording", series: "Saga #2")
        let missing = item("missing", title: "Saga Book 2")
        let result = LibrarySeriesRecovery.resolve([evidence, missing, item("other-number", title: "Saga Book 3"), item("other-author", title: "Saga Book 2", author: "Bob")])
        XCTAssertEqual(result[1].series, "Saga #2")
        XCTAssertNil(missing.series)
        XCTAssertNil(result[2].series)
        XCTAssertNil(result[3].series)
    }
    func testUnknownAuthorsAndConflictingEvidenceRemainUnknown() {
        let result = LibrarySeriesRecovery.resolve([
            item("a", title: "One", series: "Saga #2"),
            item("b", title: "Two", series: "Saga #02"),
            item("c", title: "Saga Book 2"),
            item("d", title: "Saga Book 2", author: "Unknown author")])
        XCTAssertNil(result[2].series)
        XCTAssertNil(result[3].series)
    }
    func testDifferentNumberAndUnparseableStoredSeriesCannotSupplyEvidence() {
        let result = LibrarySeriesRecovery.resolve([
            item("first", title: "One", series: "Saga #1"),
            item("noncanonical", title: "Other", series: "Saga Book 2"),
            item("missing", title: "Saga Book 2")])
        XCTAssertNil(result[2].series, "Recovery requires an eligible explicit same-number recording, not merely a shared series name")
    }
    func testEvidenceSurvivesSourceFilterAndBulkMembershipUsesFullLibrary() {
        let items = [item("a", title: "A recording", series: "Saga #2", source: "hidden"), item("b", title: "Saga Book 2")]
        let result = LibraryProjection.prepare(LibraryProjectionRequest(items: items, root: FileManager.default.temporaryDirectory, query: "", status: "all", source: "local", sort: "title"))
        XCTAssertEqual(result.ids, ["b"])
        XCTAssertEqual(result.allSeriesMembers.values.first.map(Set.init), Set(["a", "b"]))
    }
}
