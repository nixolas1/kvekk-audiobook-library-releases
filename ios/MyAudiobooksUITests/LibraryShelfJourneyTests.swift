import XCTest

extension XCTestCase {
    @MainActor func launchListeningFixture(seed: String? = nil) -> XCUIApplication {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["-qa-library", UUID().uuidString, "-source-fixtures", "-AppleInterfaceStyle", "Light", "-appearance", "light"]
        if let seed { app.launchArguments.append(seed) }
        app.launch()
        journeyTap(app.buttons["Skip setup"], timeout: 15)
        journeyReady(app.tabBars.buttons["Library"])
        return app
    }

    @MainActor func journeyReady(_ element: XCUIElement, timeout: TimeInterval = 8,
                                 file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertTrue(element.exists || element.waitForExistence(timeout: timeout), "Missing \(element)", file: file, line: line)
        XCTAssertTrue(element.isHittable || element.wait(for: \.isHittable, toEqual: true, timeout: timeout),
                      "Not hittable \(element)", file: file, line: line)
    }

    @MainActor func journeyTap(_ element: XCUIElement, timeout: TimeInterval = 8,
                               file: StaticString = #filePath, line: UInt = #line) {
        journeyReady(element, timeout: timeout, file: file, line: line)
        XCTAssertTrue(element.isEnabled || element.wait(for: \.isEnabled, toEqual: true, timeout: timeout), file: file, line: line)
        element.tap()
    }

    @MainActor func journeyCapture(_ app: XCUIApplication, _ name: String) {
        let shot = app.screenshot()
        saveLiveCapture(shot, name: "listening-" + name)
        let attachment = XCTAttachment(screenshot: shot)
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }

    @MainActor func journeySeconds(_ slider: XCUIElement) -> Double {
        guard let value = slider.value as? String, let time = value.components(separatedBy: " of ").first else { return -1 }
        let parts = time.split(separator: ":").compactMap { Double($0) }
        guard parts.count >= 2 else { return -1 }
        return parts.reduce(0) { $0 * 60 + $1 }
    }

    @MainActor func journeyAwaitTime(_ slider: XCUIElement, minimum: Double, maximum: Double = .infinity,
                                     timeout: TimeInterval = 8, file: StaticString = #filePath, line: UInt = #line) {
        let expected = NSPredicate { _, _ in
            let value = self.journeySeconds(slider)
            return minimum...maximum ~= value
        }
        if expected.evaluate(with: slider) { return }
        let check = XCTNSPredicateExpectation(predicate: expected, object: slider)
        XCTAssertEqual(XCTWaiter.wait(for: [check], timeout: timeout), .completed, "Unexpected position \(journeySeconds(slider))", file: file, line: line)
    }
}

/// Uses the app's synthetic local recording and an isolated library. No accounts or network.
final class LibraryShelfJourneyTests: XCTestCase {
    @MainActor func testSeriesShelfPlayAndBookDetailsHaveSeparateTargets() {
        let app = launchListeningFixture(seed: "-seed-fixture")
        defer { app.terminate() }
        let open = app.buttons["Open Listening fixture"].firstMatch
        let play = app.buttons["Play Listening fixture"].firstMatch
        journeyReady(open)
        journeyReady(play)
        // The generated placeholder fills the 132 × 176 pt jacket slot.
        XCTAssertEqual(play.frame.width, 44, accuracy: 1)
        XCTAssertEqual(play.frame.height, 44, accuracy: 1)
        XCTAssertEqual(play.frame.maxX, open.frame.maxX, accuracy: 1)
        XCTAssertEqual(play.frame.maxY, open.frame.minY + 176, accuracy: 1)
        journeyTap(open)
        journeyReady(app.buttons["Book options"])
        XCTAssertFalse(app.buttons["player-toggle"].exists)
        journeyTap(app.navigationBars.buttons.firstMatch)
        journeyTap(play)
        journeyReady(app.buttons["player-toggle"])
        journeyAwaitTime(app.sliders["playback-position"], minimum: 1)
        journeyTap(app.buttons["player-toggle"])
    }

    @MainActor func testMoveIntoEmptyShelfCancelDragAndReturnToDefault() throws {
        let app = launchListeningFixture(seed: "-seed-fixture")
        defer { app.terminate() }

        func tap(_ label: String) throws {
            journeyTap(app.buttons[label].firstMatch)
        }

        let arrange = app.buttons["Arrange Listening fixture"].firstMatch
        func verifyShelf(_ name: String) {
            journeyReady(arrange)
            if arrange.value as? String == name { return }
            let updated = NSPredicate(format: "exists == true AND value == %@", name)
            expectation(for: updated, evaluatedWith: arrange)
            waitForExpectations(timeout: 8)
        }

        let display = app.buttons["Display"].firstMatch
        journeyReady(display, timeout: 15)
        let previous = display.value as? String
        if previous != "Bookshelf" {
            try tap("Display")
            try tap("Bookshelf")
        }
        journeyReady(app.buttons["Open Listening fixture"].firstMatch, timeout: 15)
        try tap("New list")
        let field = app.textFields["List name"].firstMatch
        journeyTap(field)
        field.typeText("Weekend")
        try tap("Save")
        try tap("Display")
        try tap("Edit shelves")
        verifyShelf("Default")
        try tap("Arrange Listening fixture")
        try tap("Move to list")
        try tap("Weekend")
        verifyShelf("Weekend")

        // The collection selector is outside all shelf drop destinations. Ending the drag
        // there should leave the arrangement and membership exactly as they were.
        let cover = app.descendants(matching: .any)["Move Listening fixture"].firstMatch
        journeyReady(cover)
        cover.press(forDuration: 1, thenDragTo: app.buttons["Library collection"].firstMatch)
        try tap("Done")
        try tap("Display")
        try tap("Edit shelves")
        verifyShelf("Weekend")
        journeyCapture(app, "library-shelf-after-cancelled-drag")

        try tap("Arrange Listening fixture")
        try tap("Move to list")
        try tap("Default")
        verifyShelf("Default")
        try tap("Done")
        if let previous, previous != "Bookshelf" {
            try tap("Display")
            try tap(previous)
        }
    }
}
