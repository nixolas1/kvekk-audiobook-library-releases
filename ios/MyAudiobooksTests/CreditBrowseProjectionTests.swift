import XCTest
@testable import MyAudiobooks

final class CreditBrowseProjectionTests: XCTestCase {
    func testNarratorsAreCappedAtThreeWithoutChangingAuthorCredits() {
        XCTAssertEqual(CreditBrowseProjection.names(" One, Two, Three, Four ", kind: "narrator"), ["One", "Two", "Three"])
        XCTAssertEqual(CreditBrowseProjection.names("One, Two, Three, Four", kind: "author"), ["One", "Two", "Three", "Four"])
    }
    func testCommaInSeriesNameIsNotTreatedAsAnotherContributor() {
        XCTAssertEqual(CreditBrowseProjection.names("The Saga, Book 2", kind: "series"), ["The Saga, Book 2"])
    }
}
