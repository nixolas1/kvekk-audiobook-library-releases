import XCTest

final class FinishedBookJourneyTests: XCTestCase {
    @MainActor func testNaturalFinalAudioOpensFinishedDetailsAndListenAgainStartsAtBeginning() {
        let app = XCUIApplication()
        app.launchArguments = ["-qa-library", UUID().uuidString, "-source-fixtures", "-seed-fixture"]
        app.launch()
        let play = app.buttons["Play Listening fixture"]
        XCTAssertTrue(play.waitForExistence(timeout: 10)); play.tap()
        let position = app.descendants(matching: .any)["playback-position"].firstMatch, toggle = app.buttons["player-toggle"]
        XCTAssertTrue(position.waitForExistence(timeout: 8))
        // Seek close to the end, then let the actual audio engine play its remaining frames.
        app.buttons["Forward 30 seconds"].tap()
        app.buttons["Forward 30 seconds"].tap()
        if toggle.label == "Play" { toggle.tap() }
        let again = app.buttons["Listen again"]
        XCTAssertTrue(again.waitForExistence(timeout: 40))
        XCTAssertTrue(app.staticTexts["Book details"].exists)
        let finished = XCTAttachment(screenshot: app.screenshot()); finished.name = "natural-finished-book-details"; finished.lifetime = .keepAlways; add(finished)
        let deletion = app.buttons["Delete downloaded audio"]
        if !deletion.isHittable { app.swipeUp() }
        XCTAssertTrue(deletion.exists); deletion.tap()
        let destructive = app.buttons["Delete audio"]
        XCTAssertTrue(destructive.waitForExistence(timeout: 5))
        let dismissal = app.otherElements["PopoverDismissRegion"]
        XCTAssertTrue(dismissal.exists)
        // Its full-screen center lies inside the popover. Use the clear region above the dialog.
        let dialogTitle = app.staticTexts["Delete this app’s audio copy?"]
        XCTAssertTrue(dialogTitle.exists)
        let targetY = (dismissal.frame.minY + dialogTitle.frame.minY) / 2
        let offset = CGVector(dx: 0.5, dy: (targetY - dismissal.frame.minY) / dismissal.frame.height)
        dismissal.coordinate(withNormalizedOffset: offset).tap()
        XCTAssertFalse(destructive.exists)
        if !again.isHittable { app.swipeDown() }
        again.tap()
        XCTAssertTrue(toggle.waitForExistence(timeout: 8))
        if toggle.label == "Pause" { toggle.tap() }
        let seconds = (position.value as? String)?.components(separatedBy: " of ").first?.split(separator: ":").reduce(0.0) { $0 * 60 + (Double($1) ?? 0) } ?? -1
        XCTAssertGreaterThanOrEqual(seconds, 0); XCTAssertLessThan(seconds, 5)
        let restarted = XCTAttachment(screenshot: app.screenshot()); restarted.name = "listen-again-beginning-paused"; restarted.lifetime = .keepAlways; add(restarted)
        app.terminate()
    }
}
