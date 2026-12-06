import XCTest
import UIKit
@testable import MyAudiobooks

@MainActor final class PlayerOutputControlTests: XCTestCase {
    func testPreparationAndDetachedReopenReuseOneNativeControl() {
        var created = 0
        let slot = RetainedPlayerControl { created += 1; return UIView() }
        slot.prepare(); slot.prepare()
        let first = slot.acquire(), second = slot.acquire()
        XCTAssertTrue(first === second); XCTAssertEqual(created, 1)
    }
    func testOverlappingHostNeverStealsLiveControlAndCanReuseAfterDetach() {
        var created = 0
        let slot = RetainedPlayerControl { created += 1; return UIView() }
        let first = slot.acquire(), host = UIView(); host.addSubview(first)
        let overlap = slot.acquire()
        XCTAssertFalse(first === overlap); XCTAssertTrue(first.superview === host)
        first.removeFromSuperview()
        XCTAssertTrue(slot.acquire() === first); XCTAssertEqual(created, 2)
    }
}
