import XCTest
@testable import MyAudiobooks

final class SourceTopicDirectoryTests: XCTestCase {
    func testLibbyNumericSubjectsAndCountsNeverInventedFromLabels() throws {
        let data = Data(#"{"facets":{"subjects":{"items":[{"id":"26","name":"Fiction","totalItems":2176},{"id":"bad","name":"Fake"}]}}}"#.utf8)
        let result = try SourceTopicDirectory.libbyTopics(data, sourceID: "libby", libraryKey: "deichman")
        XCTAssertEqual(result.map(\.value), ["deichman:26"])
        XCTAssertEqual(result.first?.count, 2176)
        XCTAssertThrowsError(try SourceTopicDirectory.libbyTopics(Data("{}".utf8), sourceID: "libby", libraryKey: "deichman"))
    }
    func testABBTopicsRetainExactObservedKindAndRejectForeignQueryPagination() throws {
        let html = """
        <a href='/audio-books/tag/fantasy/'>Fantasy</a><a href='/audio-books/type/fantasy/'>Fantasy category</a>
        <a href='https://evil.example/audio-books/tag/evil/'>Evil</a><a href='/?s=Fantasy'>Search</a><a href='/audio-books/tag/fantasy/page/2/'>Next</a>
        """
        let result = try SourceTopicDirectory.htmlTopics(Data(html.utf8), sourceID: "audiobookbay", base: URL(string: "https://audiobookbay.lu/")!)
        XCTAssertEqual(result.map(\.value), ["/audio-books/tag/fantasy/", "/audio-books/type/fantasy/"])
        XCTAssertEqual(result.map(\.kind), ["tag", "category"])
    }
}
