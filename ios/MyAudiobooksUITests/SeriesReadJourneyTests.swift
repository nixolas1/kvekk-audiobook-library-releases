import XCTest

final class SeriesReadJourneyTests: XCTestCase {
    @MainActor func testDiscoverSeriesReadDraftCancelSaveAndNextUnreadPersist() {
        let app = XCUIApplication()
        app.launchArguments = ["-qa-library", UUID().uuidString, "-seed-series-read-fixture"]
        app.launch()
        app.buttons["Discover"].tap()
        let first = app.buttons["series-options-lantern-1"]
        XCTAssertTrue(first.waitForExistence(timeout: 10))
        capture(app, "series-read-discover")
        first.tap()
        capture(app, "series-read-menu")
        app.buttons["series-mark-read"].tap()
        let last = app.buttons["series-read-lantern-3"]
        XCTAssertTrue(last.waitForExistence(timeout: 8))
        for index in 1...3 { XCTAssertEqual(app.buttons["series-read-lantern-\(index)"].value as? String, "Selected") }
        XCTAssertFalse(app.buttons["series-read-other-1"].exists)
        capture(app, "series-read-all-selected")
        app.buttons["Select none"].tap()
        for index in 1...3 { XCTAssertEqual(app.buttons["series-read-lantern-\(index)"].value as? String, "Not selected") }
        XCTAssertFalse(app.buttons["series-read-save"].isEnabled)
        app.buttons["Select all"].tap()
        for index in 1...3 { XCTAssertEqual(app.buttons["series-read-lantern-\(index)"].value as? String, "Selected") }
        last.tap()
        XCTAssertEqual(last.value as? String, "Not selected")
        capture(app, "series-read-last-unchecked")
        app.buttons["series-read-cancel"].tap()
        XCTAssertTrue(first.waitForExistence(timeout: 5))
        first.tap(); app.buttons["series-mark-read"].tap()
        XCTAssertTrue(last.waitForExistence(timeout: 5))
        XCTAssertEqual(last.value as? String, "Selected")
        last.tap()
        app.buttons["series-read-save"].tap()
        let next = app.buttons["series-options-lantern-3"]
        XCTAssertTrue(next.waitForExistence(timeout: 8))
        XCTAssertFalse(first.exists)
        capture(app, "series-read-next-unread")
        app.terminate(); app.launch()
        app.buttons["Discover"].tap()
        XCTAssertTrue(next.waitForExistence(timeout: 8))
        XCTAssertFalse(first.exists)
        app.terminate()
    }
    @MainActor private func capture(_ app: XCUIApplication, _ name: String) {
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = name; attachment.lifetime = .keepAlways; add(attachment)
    }
}
