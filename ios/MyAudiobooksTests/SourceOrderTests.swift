import XCTest
@testable import MyAudiobooks

final class SourceOrderTests: XCTestCase {
    func testGroupingTakesPriorityOverOrderAndNamesRemainDistinct() {
        let order = SourceOrder(["goodreads", "kobo", "audible.owned", "audible", "libby.loan", "invalid id", ""])
        XCTAssertEqual(order.preferred, ["goodreads", "kobo", "audible", "no.deichman.libby"])
        let ids = ["goodreads", "audible", "kobo", "audiobookshelf", "soulseek", "audiobookbay", "no.deichman.libby", "librarything"]
        let sorted = order.sorted(ids, id: { $0 }, metadata: { ["goodreads", "librarything"].contains($0) })
        XCTAssertEqual(sorted, ["kobo", "audible", "no.deichman.libby", "audiobookbay", "soulseek", "audiobookshelf", "goodreads", "librarything"])
        XCTAssertEqual(SourceOrder().sorted(["hoopla", "librofm", "no.deichman.libby", "downpour", "kobo"],
            id: { $0 }, metadata: { _ in false }), ["no.deichman.libby", "downpour", "kobo", "librofm"])
    }

    func testDragMovesOnlyVisibleSlotsWithHiddenAndRemovedProvidersPreserved() {
        let prior = SourceOrder(["kobo", "removed.addon", "goodreads", "downpour", "librofm", "audible"])
        let visible = ["kobo", "downpour", "librofm", "audible"]
        let moved = prior.moved(visible: visible, from: IndexSet(integer: 3), to: 0)
        XCTAssertEqual(Array(moved.preferred.prefix(6)), ["audible", "removed.addon", "goodreads", "kobo", "downpour", "librofm"])
        let down = moved.moved(visible: ["audible", "kobo", "downpour", "librofm"], from: IndexSet(integer: 0), to: 4)
        XCTAssertEqual(Array(down.preferred.prefix(6)), prior.preferred)
        XCTAssertEqual(prior.moved(visible: visible, from: IndexSet(integer: 2), to: 3), prior)
        XCTAssertEqual(prior.moved(visible: visible, from: IndexSet(integer: 9), to: 0), prior)
        XCTAssertEqual(prior.moved(visible: visible, from: IndexSet(integer: 0), to: 8), prior)
    }
}
