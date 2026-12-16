import XCTest

/// Actual native, normal-text screenshots of explicitly isolated synthetic/local fixtures.
final class FiveFeatureJourneyTests: XCTestCase {
    @MainActor private func launch(_ flags: [String], namespace: String = UUID().uuidString) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments = ["-qa-library", namespace, "-source-fixtures"] + flags + ["-appearance", "light"]
        app.launch()
        if app.buttons["Skip setup"].waitForExistence(timeout: 8) { app.buttons["Skip setup"].tap() }
        XCTAssertTrue(app.tabBars.buttons["Library"].waitForExistence(timeout: 10))
        return app
    }
    @MainActor private func capture(_ name: String, _ app: XCUIApplication) {
        let screenshot = XCUIScreen.main.screenshot()
        let a = XCTAttachment(screenshot: screenshot); a.name = name; a.lifetime = .keepAlways; add(a)
        saveLiveCapture(screenshot, name: name)
    }
    @MainActor func testSoundControls() {
        let app = launch(["-seed-chapter-fixture"])
        let play = app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Play '")).firstMatch
        XCTAssertTrue(play.waitForExistence(timeout: 15)); play.tap()
        let toggle = app.buttons["player-toggle"]
        XCTAssertTrue(toggle.waitForExistence(timeout: 10))
        if toggle.label == "Pause" { toggle.tap() }
        app.buttons["Equalizer"].tap()
        XCTAssertTrue(app.navigationBars["Sound"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.sliders["Bass Level"].exists); XCTAssertTrue(app.sliders["Treble Level"].exists)
        XCTAssertFalse(app.sliders["Low mids · 500 Hz Level"].exists)
        capture("fixture-sound-primary-off", app)
        app.buttons["More Bands"].tap()
        let mids = app.sliders["Low mids · 500 Hz Level"]
        XCTAssertTrue(mids.waitForExistence(timeout: 5))
        mids.adjust(toNormalizedSliderPosition: 0.625)
        let saved = mids.value as? String
        capture("fixture-sound-expanded-bands", app)
        app.buttons["More Bands"].tap(); app.buttons["More Bands"].tap()
        XCTAssertEqual(mids.value as? String, saved)
        app.buttons["More Bands"].tap()
        let loudness = app.buttons["speaker-loudness"]
        if !loudness.isHittable { app.swipeUp() }
        XCTAssertTrue(loudness.waitForExistence(timeout: 5)); loudness.tap()
        app.buttons["Level 3"].tap()
        XCTAssertTrue(app.staticTexts["Loudness is active on this output."].waitForExistence(timeout: 5))
        capture("fixture-sound-speaker-level3", app)
        app.swipeDown()
        app.buttons["Reset Sound Settings"].tap()
        app.buttons["Close"].tap()
        app.terminate()
    }
    @MainActor func testChapterBookmarkEditor() {
        let app = launch(["-seed-chapter-fixture"])
        let play = app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Play '")).firstMatch
        XCTAssertTrue(play.waitForExistence(timeout: 15)); play.tap()
        let toggle = app.buttons["player-toggle"]
        XCTAssertTrue(toggle.waitForExistence(timeout: 10))
        if toggle.label == "Pause" { toggle.tap() }
        app.buttons["Bookmarks"].tap()
        XCTAssertTrue(app.buttons["Add Bookmark"].waitForExistence(timeout: 5)); app.buttons["Add Bookmark"].tap()
        let name = app.textFields["bookmark-name"]
        XCTAssertTrue(name.waitForExistence(timeout: 5)); XCTAssertTrue(app.keyboards.firstMatch.waitForExistence(timeout: 5))
        app.typeText(" QA") // No tap: verifies the editor's initial focus.
        XCTAssertTrue((name.value as? String ?? "").contains(" QA"))
        expectation(for: NSPredicate { _, _ in app.keys["space"].isHittable }, evaluatedWith: app)
        waitForExpectations(timeout: 5)
        capture("fixture-bookmark-focused-chapter-editor", app)
        // Observed native hierarchy: multiline Note is a TextField whose placeholder disappears after typing.
        let note = app.textFields.matching(NSPredicate(format: "identifier != 'bookmark-name'")).firstMatch
        note.tap(); app.typeText("Fixture note"); app.typeText(" remains in Note")
        XCTAssertTrue((note.value as? String ?? "").contains("remains in Note"))
        let savedName = name.value as? String ?? ""
        app.buttons["Save"].tap()
        XCTAssertTrue(app.staticTexts["Fixture note remains in Note"].waitForExistence(timeout: 5))
        capture("fixture-bookmark-saved-chapter-row", app)
        app.buttons["Edit " + savedName].tap()
        XCTAssertTrue(name.waitForExistence(timeout: 5)); XCTAssertTrue(app.keyboards.firstMatch.waitForExistence(timeout: 5))
        capture("fixture-bookmark-edit-focused", app)
        app.buttons["Cancel"].tap()
        app.terminate()
    }
    @MainActor func testDiscoveryCompletionMenusAndSeriesSelection() {
        let app = launch(["-seed-series-read-fixture"])
        app.tabBars.buttons["Discover"].tap()
        let first = app.buttons["series-options-lantern-1"]
        XCTAssertTrue(first.waitForExistence(timeout: 12)); first.tap()
        XCTAssertTrue(app.buttons["Mark finished"].waitForExistence(timeout: 5))
        capture("fixture-discovery-completion-menu", app)
        app.buttons["series-mark-read"].tap()
        let last = app.buttons["series-read-lantern-3"]
        XCTAssertTrue(last.waitForExistence(timeout: 5))
        capture("fixture-discovery-series-selection", app)
        last.tap(); app.buttons["series-read-cancel"].tap()
        XCTAssertTrue(first.waitForExistence(timeout: 5)); first.tap(); app.buttons["series-mark-read"].tap()
        XCTAssertEqual(last.value as? String, "Selected")
        last.tap(); app.buttons["series-read-save"].tap()
        let next = app.buttons["series-options-lantern-3"]
        XCTAssertTrue(next.waitForExistence(timeout: 8)); XCTAssertFalse(first.exists)
        capture("fixture-discovery-next-unfinished", app)
        next.tap(); app.buttons["Mark finished"].tap()
        expectation(for: NSPredicate(format: "exists == false"), evaluatedWith: next)
        waitForExpectations(timeout: 8)
        app.terminate()
    }
    @MainActor func testRelatedRecommendationCompletionMenu() {
        let app = launch(["-seed-series-read-fixture"])
        let book = app.buttons["Open The Lantern Road 1"].firstMatch
        XCTAssertTrue(book.waitForExistence(timeout: 12)); book.tap()
        let options = app.buttons["Options for The Lantern Road 2"].firstMatch
        for _ in 0..<5 {
            if options.exists && options.isHittable { break }
            app.swipeUp()
        }
        XCTAssertTrue(options.isHittable); options.tap()
        XCTAssertTrue(app.buttons["Mark finished"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["Mark series finished…"].exists)
        capture("fixture-related-recommendation-completion-menu", app)
        app.terminate()
    }
    @MainActor func testSyntheticAudibleKnownUnknownRetryAndRemoval() {
        let namespace = UUID().uuidString
        let app = launch(["-seed-fixture", "-audible-estimate-preview", "known"], namespace: namespace)
        func openDetails() {
            let book = app.buttons["Open Listening fixture"].firstMatch
            XCTAssertTrue(book.waitForExistence(timeout: 15)); book.tap()
            XCTAssertTrue(app.staticTexts["Synthetic Audible estimate preview"].waitForExistence(timeout: 8))
        }
        openDetails(); XCTAssertTrue(app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH 'Estimated Audible download:'")).firstMatch.waitForExistence(timeout: 5)); capture("synthetic-audible-known-estimate", app)
        app.terminate()
        app.launchArguments = ["-qa-library", namespace, "-source-fixtures", "-audible-estimate-preview", "unknown", "-appearance", "light"]
        app.launch(); openDetails(); XCTAssertTrue(app.staticTexts["Download size unavailable"].waitForExistence(timeout: 5)); capture("synthetic-audible-unknown-estimate", app)
        app.terminate()
        app.launchArguments = ["-qa-library", namespace, "-source-fixtures", "-audible-estimate-preview", "retry", "-appearance", "light"]
        app.launch(); openDetails(); XCTAssertTrue(app.staticTexts["Download size unavailable"].waitForExistence(timeout: 5)); capture("synthetic-audible-unavailable-estimate", app)
        app.buttons["Retry Audible size estimate"].tap()
        XCTAssertTrue(app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH 'Estimated Audible download:'")).firstMatch.waitForExistence(timeout: 8))
        capture("synthetic-audible-retried-estimate", app)
        app.terminate()
        app.launchArguments = ["-qa-library", namespace, "-source-fixtures"]
        app.launch(); app.buttons["Open Listening fixture"].firstMatch.tap()
        XCTAssertFalse(app.staticTexts["Synthetic Audible estimate preview"].exists)
        app.terminate()
    }
}
