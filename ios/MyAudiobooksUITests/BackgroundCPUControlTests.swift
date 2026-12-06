import XCTest

/// Only the dedicated CPU-control scheme runs this. The app must already hold
/// the explicitly imported original fixture; no data is seeded or erased here.
final class BackgroundCPUControlTests: XCTestCase {
    @MainActor func testStartOriginalFixtureAndBackground() {
        let app = XCUIApplication(bundleIdentifier: "app.mybooks.ios")
        app.activate()
        guard app.staticTexts["Original CPU fixture"].firstMatch.waitForExistence(timeout: 15) else {
            XCTFail("This control must only operate on the task's original CPU fixture")
            return
        }
        let toggle = app.buttons["player-toggle"]
        if !toggle.waitForExistence(timeout: 2) {
            let fixturePlay = app.buttons["Play Original CPU fixture"].firstMatch
            guard fixturePlay.waitForExistence(timeout: 8) else { XCTFail("Expected the original fixture's library playback action"); return }
            fixturePlay.tap()
        }
        guard toggle.waitForExistence(timeout: 8) else { XCTFail("Expected actual full player"); return }
        if toggle.label == "Play" { toggle.tap() }
        XCTAssertEqual(toggle.label, "Pause")
        XCUIDevice.shared.press(.home)
        expectation(for: NSPredicate { _, _ in app.state == .runningBackground }, evaluatedWith: app)
        waitForExpectations(timeout: 10)
        guard app.state == .runningBackground else { XCTFail("The real app must be backgrounded"); return }
        print("KVEKK_STANDALONE_BACKGROUND_READY")
    }
}
