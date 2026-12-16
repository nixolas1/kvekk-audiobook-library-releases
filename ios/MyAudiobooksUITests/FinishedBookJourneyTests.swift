import XCTest

final class FinishedBookJourneyTests: XCTestCase {
    @MainActor func testNaturalFinalAudioOpensFinishedDetailsAndListenAgainStartsAtBeginning() {
        let app = launchListeningFixture(seed: "-seed-fixture")
        defer { app.terminate() }
        journeyTap(app.buttons["Play Listening fixture"], timeout: 20)
        let position = app.sliders["playback-position"], toggle = app.buttons["player-toggle"]
        journeyReady(position)
        journeyAwaitTime(position, minimum: 1)
        // Seek close to the end, then let the actual audio engine play its remaining frames.
        journeyTap(app.buttons["Forward 30 seconds"])
        journeyAwaitTime(position, minimum: 30)
        journeyTap(app.buttons["Forward 30 seconds"])
        journeyAwaitTime(position, minimum: 60)
        if toggle.label == "Play" { journeyTap(toggle) }
        let again = app.buttons["Listen again"].firstMatch
        journeyReady(again, timeout: 40)
        let expand = app.buttons["player-expand"].firstMatch
        journeyReady(expand)
        XCTAssertTrue(!toggle.exists || toggle.waitForNonExistence(timeout: 5))
        XCTAssertEqual(expand.value as? String, "Finished")
        XCTAssertTrue(app.staticTexts["Listening fixture"].exists)
        XCTAssertTrue(app.buttons["Book options"].exists)
        journeyCapture(app, "natural-finished-book-details")

        // The current detail flow reviews the actual app copy before asking for deletion.
        let deletion = app.buttons["Delete Audio Files…"].firstMatch
        if !deletion.isHittable { app.swipeUp() }
        journeyTap(deletion)
        XCTAssertTrue(app.navigationBars["Delete Audio Files"].waitForExistence(timeout: 5))
        let review = app.buttons["Delete Selected Files"]
        XCTAssertTrue(review.exists || review.waitForExistence(timeout: 5))
        XCTAssertFalse(review.isEnabled)
        let file = app.switches.firstMatch
        journeyReady(file)
        let control = file.switches.firstMatch
        journeyTap(control.exists && control.isHittable ? control : file)
        journeyTap(review)
        let alert = app.alerts["Permanently Delete Selected Files?"]
        let destructive = alert.buttons["Delete 1 File"]
        journeyReady(destructive)
        XCTAssertTrue(alert.staticTexts.matching(NSPredicate(format: "label CONTAINS %@ AND label CONTAINS %@",
                                                              "app copy", "0000.wav")).firstMatch.exists)
        journeyCapture(app, "finished-delete-confirmation")
        journeyTap(alert.buttons["Cancel"])
        XCTAssertTrue(!destructive.exists || destructive.waitForNonExistence(timeout: 5))
        XCTAssertTrue(review.isEnabled)
        XCTAssertTrue(file.exists)
        XCTAssertEqual((control.exists ? control : file).value as? String, "1")
        journeyTap(app.buttons["Close"])
        if again.exists && !again.isHittable { app.swipeDown() }
        journeyTap(again)
        journeyReady(toggle)
        if toggle.label == "Pause" { journeyTap(toggle) }
        XCTAssertTrue(toggle.label == "Play" || toggle.wait(for: \.label, toEqual: "Play", timeout: 5))
        journeyReady(position)
        journeyAwaitTime(position, minimum: 0, maximum: 4)
        XCTAssertGreaterThanOrEqual(journeySeconds(position), 0)
        XCTAssertLessThan(journeySeconds(position), 5)
        journeyCapture(app, "listen-again-beginning-paused")
        journeyTap(app.buttons["player-collapse"])
        journeyReady(expand)
        XCTAssertNotEqual(expand.value as? String, "Finished")
    }
}
