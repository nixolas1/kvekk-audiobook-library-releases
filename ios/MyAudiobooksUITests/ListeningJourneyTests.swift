import XCTest

final class ListeningJourneyTests: XCTestCase {
    @MainActor func testFreshImportPlaybackSeekAndPausedColdRestore() {
        let app = launchListeningFixture()
        defer { app.terminate() }
        XCTAssertTrue(app.staticTexts["Find your first listen"].waitForExistence(timeout: 10))
        journeyReady(app.buttons["Browse Books"])
        journeyReady(app.buttons["Import Audio Files"])
        journeyReady(app.buttons["Library collection"])
        journeyReady(app.buttons["Library Options"])
        XCTAssertFalse(app.staticTexts["0 books"].exists)
        XCTAssertFalse(app.buttons["Sort library"].exists)
        XCTAssertFalse(app.buttons["Display"].exists)
        XCTAssertFalse(app.buttons["Library lists"].exists)
        journeyCapture(app, "fresh-library")
        app.terminate()

        // Same import pipeline as Files, driven by a deterministic 90-second WAV fixture.
        app.launchArguments.append("-seed-fixture")
        app.launch()
        let fixture = app.buttons["Open Listening fixture"].firstMatch
        journeyReady(fixture, timeout: 20)
        XCTAssertEqual(fixture.value as? String, "On device")
        XCTAssertTrue(app.staticTexts["1 book"].exists)
        XCTAssertFalse(app.staticTexts["Other books"].exists)
        journeyReady(app.buttons["Play Listening fixture"])
        journeyReady(app.buttons["Display"])
        journeyReady(app.buttons["Sort library"])
        journeyReady(app.buttons["Library lists"])
        journeyCapture(app, "populated-library")
        journeyTap(app.buttons["Library collection"])
        journeyTap(app.buttons["Finished"].firstMatch)
        journeyReady(app.buttons["Show all books"])
        XCTAssertTrue(app.staticTexts["0 of 1 book"].exists)
        XCTAssertFalse(app.staticTexts["Find your first listen"].exists)
        journeyReady(app.buttons["Display"])
        journeyReady(app.buttons["Sort library"])
        journeyCapture(app, "filtered-empty-library")
        journeyTap(app.buttons["Show all books"])
        journeyReady(fixture)
        journeyTap(app.tabBars.buttons["Search"])
        let search = app.searchFields.firstMatch
        journeyTap(search)
        search.typeText("Listening")
        let result = app.buttons.matching(NSPredicate(format: "label CONTAINS %@ AND label CONTAINS %@", "Listening fixture", "On This Device")).firstMatch
        journeyReady(result)
        journeyCapture(app, "library-search")
        // Open the saved result directly. The tab bar can be replaced by the search field.
        journeyTap(result)
        let play = app.buttons["Play"].firstMatch
        journeyReady(play)
        XCTAssertTrue(app.staticTexts["Listening fixture"].exists)
        journeyCapture(app, "book-detail")
        journeyTap(play)
        let toggle = app.buttons["player-toggle"]
        journeyReady(toggle, timeout: 10)
        let position = app.sliders["playback-position"]
        journeyReady(position)
        journeyAwaitTime(position, minimum: 1, timeout: 10)
        journeyTap(toggle)
        XCTAssertTrue(toggle.label == "Play" || toggle.wait(for: \.label, toEqual: "Play", timeout: 5))
        let paused = journeySeconds(position)
        let transport = app.otherElements["full-player"].buttons
        journeyTap(transport["Forward 30 seconds"])
        journeyAwaitTime(position, minimum: paused + 29, maximum: paused + 31)
        XCTAssertGreaterThanOrEqual(journeySeconds(position), 30)
        let beforeRewind = journeySeconds(position)
        journeyTap(transport["Back 20 seconds"])
        journeyAwaitTime(position, minimum: beforeRewind - 21, maximum: beforeRewind - 19)
        let expected = journeySeconds(position)
        XCTAssertEqual(expected, max(0, beforeRewind - 20), accuracy: 1)
        journeyCapture(app, "paused-player-after-seek")
        app.terminate()
        app.launchArguments.removeAll { $0 == "-seed-fixture" }
        app.launch()
        journeyReady(toggle, timeout: 15)
        XCTAssertEqual(toggle.label, "Play", "Cold restore must remain paused")
        journeyReady(position)
        journeyAwaitTime(position, minimum: expected - 2, maximum: expected + 2)
        XCTAssertEqual(journeySeconds(position), expected, accuracy: 2)
        journeyCapture(app, "cold-restore-paused")
    }
}
