import XCTest

final class UnifiedBookJourneyTests: XCTestCase {
    @MainActor func testSavedMetadataOriginFindsOtherSourceDownloadsAndPlaysInSameBook() {
        let app = XCUIApplication()
        app.launchArguments = ["-qa-library", UUID().uuidString, "-source-fixtures", "-torrent-fixture"]
        app.launch()
        XCTAssertTrue(app.staticTexts["Your listening starts here"].waitForExistence(timeout: 10))
        capture(app, "unified-fresh-library")
        app.tabBars.buttons["Search"].tap()
        let search = app.searchFields.firstMatch
        XCTAssertTrue(search.waitForExistence(timeout: 8)); search.tap(); search.typeText("Original tones\n")
        // Select metadata explicitly, so the origin cannot accidentally be ABB.
        app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Source,")).firstMatch.tap()
        app.buttons["Open Library (book metadata)"].tap()
        let result = app.buttons.containing(.staticText, identifier: "Original tones").firstMatch
        XCTAssertTrue(result.waitForExistence(timeout: 12)); result.tap()
        XCTAssertTrue(app.navigationBars["Book details"].waitForExistence(timeout: 5))
        let save = app.buttons["Save for later"]
        XCTAssertTrue(save.waitForExistence(timeout: 5)); save.tap()
        app.tabBars.buttons["Library"].tap()
        let saved = app.buttons.containing(.staticText, identifier: "Original tones").firstMatch
        XCTAssertTrue(saved.waitForExistence(timeout: 8)); saved.tap()
        let choose = app.buttons["Choose torrent files"]
        for _ in 0..<4 { if choose.exists && choose.isHittable { break }; app.swipeUp() }
        XCTAssertTrue(choose.waitForExistence(timeout: 10))
        capture(app, "unified-saved-metadata-cross-source")
        choose.tap()
        let file = app.buttons["native-torrent-file-0"]
        guard file.waitForExistence(timeout: 95) else { XCTFail("Controlled ABB source did not reach file selection"); return }
        XCTAssertFalse(app.buttons["native-torrent-download"].isEnabled)
        file.tap(); app.buttons["native-torrent-download"].tap()
        let play = app.buttons["native-torrent-play"]
        guard play.waitForExistence(timeout: 45) else { XCTFail("Original tone did not become playable"); return }
        capture(app, "unified-cross-source-download-ready")
        play.tap()
        let slider = app.sliders["playback-position"], toggle = app.buttons["player-toggle"]
        XCTAssertTrue(slider.waitForExistence(timeout: 8))
        let advanced = NSPredicate { _, _ in
            (slider.value as? String)?.split(separator: ":").reduce(0.0) { $0 * 60 + (Double($1) ?? 0) } ?? 0 >= 1
        }
        expectation(for: advanced, evaluatedWith: slider); waitForExpectations(timeout: 8)
        if toggle.label == "Pause" { toggle.tap() }
        capture(app, "unified-cross-source-playing-advanced-paused")
        app.terminate(); app.launch()
        XCTAssertTrue(toggle.waitForExistence(timeout: 8)); XCTAssertEqual(toggle.label, "Play")
        app.terminate()
    }
    @MainActor private func capture(_ app: XCUIApplication, _ name: String) {
        let attachment = XCTAttachment(screenshot: app.screenshot()); attachment.name = name; attachment.lifetime = .keepAlways; add(attachment)
    }
}
