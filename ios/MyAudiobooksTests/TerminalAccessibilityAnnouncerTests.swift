import XCTest
@testable import MyAudiobooks

@MainActor final class TerminalAccessibilityAnnouncerTests: XCTestCase {
    func testReplacedAndCanceledOperationsNeverAnnounce() {
        var messages: [String] = []
        let announcer = TerminalAccessibilityAnnouncer(isForeground: { true }) { messages.append($0) }
        let old = announcer.begin(), current = announcer.begin()
        announcer.finish(old, message: "Old", visible: true)
        announcer.finish(current, message: "Current", visible: true)
        announcer.finish(current, message: "Duplicate", visible: true)
        let canceled = announcer.begin(); announcer.cancel()
        announcer.finish(canceled, message: "Canceled", visible: true)
        XCTAssertEqual(messages, ["Current"])
    }
    func testOffscreenCompletionIsConsumedRatherThanReplayed() {
        var messages: [String] = []
        let announcer = TerminalAccessibilityAnnouncer(isForeground: { true }) { messages.append($0) }
        let id = announcer.begin()
        announcer.finish(id, message: "Loaded", visible: false)
        announcer.finish(id, message: "Loaded", visible: true)
        XCTAssertTrue(messages.isEmpty)
    }
    func testBackgroundCompletionConsumedAndSameErrorNewRetryAnnounced() {
        var foreground = false
        var messages: [String] = []
        let announcer = TerminalAccessibilityAnnouncer(isForeground: { foreground }) { messages.append($0) }
        let background = announcer.begin()
        announcer.finish(background, message: "Failed", visible: true)
        foreground = true
        announcer.finish(background, message: "Failed", visible: true)
        let retry = announcer.begin()
        announcer.finish(retry, message: "Failed", visible: true)
        XCTAssertEqual(messages, ["Failed"])
    }
}
