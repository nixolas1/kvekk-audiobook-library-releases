import XCTest

final class SeriesReadJourneyTests: XCTestCase {
    @MainActor func testDiscoverSeriesReadDraftCancelSaveAndNextUnreadPersist() {
        let app = launchListeningFixture(seed: "-seed-series-read-fixture")
        defer { app.terminate() }
        journeyTap(app.tabBars.buttons["Discover"])
        let first = app.buttons["series-options-lantern-1"]
        journeyReady(first, timeout: 10)
        journeyCapture(app, "series-read-discover")
        journeyTap(first)
        journeyReady(app.buttons["series-mark-read"])
        journeyCapture(app, "series-read-menu")
        journeyTap(app.buttons["series-mark-read"])
        let last = app.buttons["series-read-lantern-3"]
        XCTAssertTrue(last.waitForExistence(timeout: 8))
        for index in 1...3 { XCTAssertEqual(app.buttons["series-read-lantern-\(index)"].value as? String, "Selected") }
        XCTAssertFalse(app.buttons["series-read-other-1"].exists)
        journeyCapture(app, "series-read-all-selected")
        journeyTap(app.buttons["Select none"])
        for index in 1...3 { XCTAssertEqual(app.buttons["series-read-lantern-\(index)"].value as? String, "Not selected") }
        XCTAssertFalse(app.buttons["series-read-save"].isEnabled)
        journeyTap(app.buttons["Select all"])
        for index in 1...3 { XCTAssertEqual(app.buttons["series-read-lantern-\(index)"].value as? String, "Selected") }
        if !last.isHittable { app.swipeUp() }
        journeyTap(last)
        XCTAssertEqual(last.value as? String, "Not selected")
        journeyCapture(app, "series-read-last-unchecked")
        journeyTap(app.buttons["series-read-cancel"])
        journeyTap(first)
        journeyTap(app.buttons["series-mark-read"])
        XCTAssertTrue(last.waitForExistence(timeout: 5))
        XCTAssertEqual(last.value as? String, "Selected")
        if !last.isHittable { app.swipeUp() }
        journeyTap(last)
        journeyTap(app.buttons["series-read-save"])
        let next = app.buttons["series-options-lantern-3"]
        journeyReady(next)
        XCTAssertFalse(first.exists)
        journeyCapture(app, "series-read-next-unread")
        app.terminate()
        app.launchArguments.removeAll { $0 == "-seed-series-read-fixture" }
        app.launch()
        journeyTap(app.tabBars.buttons["Discover"])
        journeyReady(next)
        XCTAssertFalse(first.exists)
    }
}
