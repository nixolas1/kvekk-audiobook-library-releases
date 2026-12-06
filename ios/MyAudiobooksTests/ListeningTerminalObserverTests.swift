import XCTest
@testable import MyAudiobooks

@MainActor final class ListeningTerminalObserverTests: XCTestCase {
    func testMountingReadyOrUnobservedCompletionDoesNotAnnounceButVisibleTransferFinishesOnce() {
        var messages: [String] = []
        let observer = ListeningTerminalObserver(announcer: TerminalAccessibilityAnnouncer(isForeground: { true }) { messages.append($0) })
        let ready = ListeningTerminalEvent(operation: "old", message: "Ready")
        observer.observe(ready, visible: true, baseline: true)
        observer.observe(.init(operation: "unseen", message: "Failed"), visible: true)
        observer.observe(.init(operation: "download-1", message: nil), visible: true)
        observer.observe(.init(operation: "download-1", message: "Ready"), visible: true)
        observer.observe(.init(operation: "download-1", message: "Ready"), visible: true)
        XCTAssertEqual(messages, ["Ready"])
    }
    func testPauseAndOffscreenCompletionCannotReplayOnReturnAndRetryMayRepeatFailure() {
        var messages: [String] = []
        let observer = ListeningTerminalObserver(announcer: TerminalAccessibilityAnnouncer(isForeground: { true }) { messages.append($0) })
        observer.observe(.init(operation: "first", message: nil), visible: true)
        observer.observe(nil, visible: true) // paused/cancelled, not a terminal error
        observer.observe(.init(operation: "first", message: "Ready"), visible: true)
        observer.observe(.init(operation: "second", message: nil), visible: true)
        observer.observe(.init(operation: "second", message: "Failed"), visible: false)
        observer.observe(.init(operation: "second", message: "Failed"), visible: true, baseline: true)
        observer.observe(.init(operation: "retry", message: nil), visible: true)
        observer.observe(.init(operation: "retry", message: "Failed"), visible: true)
        observer.observe(.init(operation: "retry-again", message: nil), visible: true)
        observer.observe(.init(operation: "retry-again", message: "Failed"), visible: true)
        XCTAssertEqual(messages, ["Failed", "Failed"])
    }
    func testReplacedOperationAndBackgroundPlaybackErrorCannotAnnounceLater() {
        var foreground = true
        var messages: [String] = []
        let observer = ListeningTerminalObserver(announcer: TerminalAccessibilityAnnouncer(isForeground: { foreground }) { messages.append($0) })
        observer.observe(.init(operation: "old-book", message: nil), visible: true)
        observer.observe(.init(operation: "new-book", message: nil), visible: true)
        observer.observe(.init(operation: "old-book", message: "Old failure"), visible: false)
        observer.observe(.init(operation: "new-book", message: nil), visible: true)
        foreground = false
        observer.observe(.init(operation: "new-book", message: "Playback error"), visible: true)
        foreground = true
        observer.observe(.init(operation: "new-book", message: "Playback error"), visible: true, baseline: true)
        XCTAssertTrue(messages.isEmpty)
    }
    func testVisiblePausedRecordAnnouncesCoalescedNewGenerationFailureOnce() {
        var messages: [String] = []
        let observer = ListeningTerminalObserver(announcer: TerminalAccessibilityAnnouncer(isForeground: { true }) { messages.append($0) })
        observer.observe(.init(operation: "paused-generation", message: nil, recordID: "torrent", active: false), visible: true, baseline: true)
        let failure = ListeningTerminalEvent(operation: "retry-generation", message: "Storage failure", recordID: "torrent")
        observer.observe(failure, visible: true)
        observer.observe(failure, visible: true)
        observer.observe(.init(operation: "next-retry", message: "Storage failure", recordID: "torrent"), visible: true)
        XCTAssertEqual(messages, ["Storage failure", "Storage failure"])
    }
    func testVisibleQueuedRecordChangingGenerationCanFailBeforeActiveFrameButNewRecordIsSilent() {
        var messages: [String] = []
        let observer = ListeningTerminalObserver(announcer: TerminalAccessibilityAnnouncer(isForeground: { true }) { messages.append($0) })
        observer.observe(.init(operation: "queued", message: nil, recordID: "download"), visible: true, baseline: true)
        observer.observe(.init(operation: "starting", message: "Could not save", recordID: "download"), visible: true)
        observer.observe(.init(operation: "other-complete", message: "Historical failure", recordID: "other"), visible: true)
        observer.observe(.init(operation: "after-dismiss", message: "Historical failure", recordID: "other"), visible: true, baseline: true)
        XCTAssertEqual(messages, ["Could not save"])
    }
    func testPausedSameGenerationLateTerminalRemainsSilent() {
        var messages: [String] = []
        let observer = ListeningTerminalObserver(announcer: TerminalAccessibilityAnnouncer(isForeground: { true }) { messages.append($0) })
        observer.observe(.init(operation: "generation", message: nil, recordID: "job"), visible: true)
        observer.observe(.init(operation: "generation", message: nil, recordID: "job", active: false), visible: true)
        observer.observe(.init(operation: "generation", message: "Late result", recordID: "job"), visible: true)
        XCTAssertTrue(messages.isEmpty)
    }

}
