import XCTest

final class ABBSourceJourneyTests: XCTestCase {
    @MainActor func testSourceResultOpensNativeFileSelectionBeforePayload() {
        let app = XCUIApplication()
        app.launchArguments = ["-qa-library", "5CBA1335-E220-489A-944E-523DF146EAD3", "-source-fixtures", "-torrent-fixture"]
        app.launch()
        XCTAssertTrue(app.staticTexts["Your listening starts here"].waitForExistence(timeout: 10))
        app.tabBars.buttons["Search"].tap()
        let search = app.searchFields.firstMatch
        XCTAssertTrue(search.waitForExistence(timeout: 5)); search.tap(); search.typeText("Original tones\n")
        let result = app.buttons.containing(.staticText, identifier: "Original tones").firstMatch
        guard result.waitForExistence(timeout: 10) else { XCTFail("ABB search result missing"); return }
        result.tap()
        let choose = app.buttons["Choose torrent files"]
        XCTAssertTrue(choose.waitForExistence(timeout: 5))
        capture(app, "abb-recording-provenance")
        choose.tap()
        let file = app.buttons["native-torrent-file-0"]
        guard file.waitForExistence(timeout: 95) else { XCTFail("Resolved source magnet did not reach native file picker"); return }
        XCTAssertEqual(file.value as? String, "Not selected")
        XCTAssertFalse(app.buttons["native-torrent-download"].isEnabled)
        XCTAssertFalse(app.buttons["native-torrent-play"].exists)
        capture(app, "abb-native-picker-before-selection")
        app.terminate()
    }
    @MainActor func testSelectedOriginalSourceTorrentDownloadsAndPlays() {
        let app = XCUIApplication()
        app.launchArguments = ["-qa-library", "5CBA1335-E220-489A-944E-523DF146EAD3", "-source-fixtures", "-torrent-fixture"]
        app.launch()
        app.tabBars.buttons["Settings"].tap(); app.buttons["Torrent downloads"].tap()
        let job = app.buttons.containing(.staticText, identifier: "Original tones").firstMatch
        guard job.waitForExistence(timeout: 8) else { XCTFail("Run source-to-picker fixture acceptance first"); return }
        job.tap()
        let file = app.buttons["native-torrent-file-0"]
        guard file.waitForExistence(timeout: 8) else { XCTFail("Original source fixture is not awaiting selection"); return }
        file.tap(); app.buttons["native-torrent-download"].tap()
        let play = app.buttons["native-torrent-play"]
        guard play.waitForExistence(timeout: 45) else { XCTFail("Selected source audio did not become Ready"); return }
        capture(app, "abb-original-selected-ready")
        play.tap()
        let position = app.sliders["playback-position"], toggle = app.buttons["player-toggle"]
        guard position.waitForExistence(timeout: 8) else { XCTFail("Native player missing"); return }
        let advanced = NSPredicate { _, _ in
            (position.value as? String)?.split(separator: ":").reduce(0.0) { $0 * 60 + (Double($1) ?? 0) } ?? 0 >= 1
        }
        expectation(for: advanced, evaluatedWith: position); waitForExpectations(timeout: 8)
        if toggle.label == "Pause" { toggle.tap() }
        XCTAssertEqual(toggle.label, "Play")
        capture(app, "abb-original-native-progress-paused")
        app.terminate(); app.launch()
        XCTAssertTrue(toggle.waitForExistence(timeout: 8))
        XCTAssertEqual(toggle.label, "Play", "Cold restore must remain paused")
        capture(app, "abb-original-native-cold-paused")
        app.terminate()
    }
    @MainActor private func capture(_ app: XCUIApplication, _ name: String) {
        let attachment = XCTAttachment(screenshot: app.screenshot()); attachment.name = name; attachment.lifetime = .keepAlways; add(attachment)
    }
}
