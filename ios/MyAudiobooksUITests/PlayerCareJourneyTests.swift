import XCTest

@MainActor final class PlayerCareJourneyTests: XCTestCase {
    func testNamedBookmarkEditConfirmedDeleteAndThreeTimeLabels() throws {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["-qa-library", UUID().uuidString, "-seed-fixture", "-source-fixtures"]
        app.launch()
        defer { app.terminate() }
        func tap(_ button: XCUIElement, file: StaticString = #filePath, line: UInt = #line) {
            XCTAssertTrue(button.exists || button.waitForExistence(timeout: 10), file: file, line: line)
            XCTAssertTrue(button.isHittable || button.wait(for: \.isHittable, toEqual: true, timeout: 5), file: file, line: line)
            button.tap()
        }
        tap(app.buttons["Skip setup"])
        tap(app.buttons["Play Listening fixture"])
        let toggle = app.buttons["player-toggle"]
        XCTAssertTrue(toggle.wait(for: \.label, toEqual: "Pause", timeout: 10))
        tap(toggle)
        XCTAssertTrue(toggle.wait(for: \.label, toEqual: "Play", timeout: 5))
        tap(app.buttons["Bookmarks"])
        tap(app.buttons["Add Bookmark"])
        let name = app.textFields["bookmark-name"]
        XCTAssertTrue(name.waitForExistence(timeout: 5))
        replace(name, with: "A remembered moment")
        let note = app.textFields.matching(NSPredicate(format: "identifier != 'bookmark-name'")).firstMatch
        tap(note)
        note.typeText("Original QA note")
        tap(app.buttons["Save"])
        let edit = app.buttons["Edit A remembered moment"]
        XCTAssertTrue(edit.waitForExistence(timeout: 5))
        capture("named-bookmark", app)
        tap(edit)
        XCTAssertTrue(name.waitForExistence(timeout: 5))
        replace(name, with: "Renamed listening moment")
        tap(app.buttons["Save"])
        let delete = app.buttons["Delete Renamed listening moment"]
        XCTAssertTrue(delete.waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["Original QA note"].exists)
        tap(delete)
        let confirm = app.buttons["Delete Bookmark"]
        XCTAssertTrue(confirm.waitForExistence(timeout: 5))
        capture("bookmark-delete-confirmation", app)
        tap(confirm)
        XCTAssertTrue(app.staticTexts["No Bookmarks"].waitForExistence(timeout: 5))
        tap(app.navigationBars["Bookmarks"].buttons.firstMatch)
        tap(app.buttons["player-overflow"])
        tap(app.buttons["Player settings"])
        tap(app.buttons["Time Display"])
        XCTAssertTrue(app.navigationBars["Time Display"].waitForExistence(timeout: 5))
        for position in ["Left", "Middle", "Right"] {
            XCTAssertTrue(app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", position)).firstMatch.exists)
        }
        capture("three-time-label-settings", app)
        tap(app.buttons["Close"])
        XCTAssertTrue(toggle.waitForExistence(timeout: 5))
        XCTAssertEqual(toggle.label, "Play")
        capture("three-time-label-player", app)
    }

    private func replace(_ field: XCUIElement, with value: String) {
        field.tap()
        let old = field.value as? String ?? ""
        field.typeText(String(repeating: XCUIKeyboardKey.delete.rawValue, count: old.count) + value)
    }

    private func capture(_ name: String, _ app: XCUIApplication) {
        let screenshot = app.screenshot()
        let attachment = XCTAttachment(screenshot: screenshot)
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
        saveLiveCapture(screenshot, name: name)
    }
}
