import XCTest

final class ListeningJourneyTests: XCTestCase {
    @MainActor func testFreshImportPlaybackSeekAndPausedColdRestore() {
        let app = XCUIApplication()
        let library = UUID().uuidString
        app.launchArguments = ["-qa-library", library]
        app.launch()
        XCTAssertTrue(app.staticTexts["Your listening starts here"].waitForExistence(timeout: 15))
        let empty = XCTAttachment(screenshot: app.screenshot())
        empty.name = "fresh-library"; empty.lifetime = .keepAlways; add(empty)
        app.terminate()

        // Same import pipeline as Files, driven by a deterministic 90-second WAV fixture.
        app.launchArguments += ["-seed-fixture"]
        app.launch()
        let fixture = app.staticTexts["Listening fixture"].firstMatch
        XCTAssertTrue(fixture.waitForExistence(timeout: 20))
        let populated = XCTAttachment(screenshot: app.screenshot())
        populated.name = "populated-library"; populated.lifetime = .keepAlways; add(populated)
        app.tabBars.buttons["Search"].tap()
        let search = app.searchFields.firstMatch
        XCTAssertTrue(search.waitForExistence(timeout: 5))
        search.tap(); search.typeText("Listening")
        XCTAssertTrue(fixture.waitForExistence(timeout: 5))
        let searchShot = XCTAttachment(screenshot: app.screenshot())
        searchShot.name = "library-search"; searchShot.lifetime = .keepAlways; add(searchShot)
        app.tabBars.buttons["Library"].tap()
        fixture.tap()
        let detail = XCTAttachment(screenshot: app.screenshot())
        detail.name = "book-detail"; detail.lifetime = .keepAlways; add(detail)
        app.buttons["Play"].firstMatch.tap()
        let toggle = app.buttons["player-toggle"]
        XCTAssertTrue(toggle.waitForExistence(timeout: 10))
        let position = app.sliders["playback-position"]
        XCTAssertTrue(position.waitForExistence(timeout: 5))
        let advanced = NSPredicate { _, _ in self.seconds(position.value as? String) >= 1 }
        expectation(for: advanced, evaluatedWith: position)
        waitForExpectations(timeout: 10)
        toggle.tap()
        XCTAssertEqual(toggle.label, "Play")
        app.buttons["Forward 30 seconds"].tap()
        XCTAssertGreaterThanOrEqual(seconds(position.value as? String), 30)
        let beforeRewind = seconds(position.value as? String)
        app.buttons["Back 20 seconds"].tap()
        XCTAssertEqual(seconds(position.value as? String), max(0, beforeRewind - 20), accuracy: 1)
        let expected = seconds(position.value as? String)
        let player = XCTAttachment(screenshot: app.screenshot())
        player.name = "paused-player-after-seek"; player.lifetime = .keepAlways; add(player)
        app.terminate()
        app.launchArguments = ["-qa-library", library]
        app.launch()
        XCTAssertTrue(toggle.waitForExistence(timeout: 15))
        XCTAssertEqual(toggle.label, "Play", "Cold restore must remain paused")
        XCTAssertEqual(seconds(position.value as? String), expected, accuracy: 2)
    }

    private func seconds(_ value: String?) -> Double {
        guard let value else { return -1 }
        return value.split(separator: ":").reduce(0) { $0 * 60 + (Double($1) ?? 0) }
    }
}
