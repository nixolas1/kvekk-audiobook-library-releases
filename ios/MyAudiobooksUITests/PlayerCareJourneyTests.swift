import XCTest

final class PlayerCareJourneyTests: XCTestCase {
    func testNamedBookmarkEditConfirmedDeleteAndThreeTimeLabels() throws {
        let app = XCUIApplication()
        app.launchArguments = ["-qa-library", UUID().uuidString, "-seed-fixture", "-source-fixtures"]
        app.launch()
        let play = app.buttons["Play Listening fixture"]
        XCTAssertTrue(play.waitForExistence(timeout: 15)); play.tap()
        XCTAssertTrue(app.buttons["Player options"].waitForExistence(timeout: 10))
        if app.buttons["player-toggle"].label == "Pause" { app.buttons["player-toggle"].tap() }
        app.buttons["Player options"].tap(); app.buttons["Bookmarks"].tap()
        XCTAssertTrue(app.buttons["Add bookmark"].waitForExistence(timeout: 5)); app.buttons["Add bookmark"].tap()
        let name = app.textFields["bookmark-name"]
        XCTAssertTrue(name.waitForExistence(timeout: 5)); replace(name, with: "A remembered moment")
        let multiline = app.textViews["Note (optional)"]
        let note = multiline.exists ? multiline : app.textFields["Note (optional)"]
        note.tap(); note.typeText("Original QA note")
        app.buttons["Save"].tap()
        let row = app.buttons.containing(.staticText, identifier: "A remembered moment").firstMatch
        XCTAssertTrue(row.waitForExistence(timeout: 5)); capture("named-bookmark", app)
        row.press(forDuration: 1); app.buttons["Edit bookmark"].tap()
        XCTAssertTrue(name.waitForExistence(timeout: 5)); replace(name, with: "Renamed listening moment")
        app.buttons["Save"].tap()
        let renamed = app.buttons.containing(.staticText, identifier: "Renamed listening moment").firstMatch
        XCTAssertTrue(renamed.waitForExistence(timeout: 5)); XCTAssertTrue(app.staticTexts["Original QA note"].exists)
        renamed.swipeLeft(); app.buttons["Delete"].tap()
        XCTAssertTrue(app.buttons["Delete bookmark"].waitForExistence(timeout: 5)); capture("bookmark-delete-confirmation", app)
        app.buttons["Delete bookmark"].tap()
        XCTAssertTrue(app.staticTexts["Keep a listening moment"].waitForExistence(timeout: 5))
        app.buttons["Done"].tap()
        app.buttons["Player options"].tap(); app.buttons["Player settings"].tap()
        XCTAssertTrue(app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Left,'")).firstMatch.waitForExistence(timeout: 5))
        capture("three-time-label-settings", app)
        app.buttons["Done"].tap()
        if app.buttons["player-toggle"].label == "Pause" { app.buttons["player-toggle"].tap() }
        capture("three-time-label-player", app)
    }
    private func replace(_ field: XCUIElement, with value: String) {
        field.tap()
        let old = field.value as? String ?? ""
        field.typeText(String(repeating: XCUIKeyboardKey.delete.rawValue, count: old.count) + value)
    }
    private func capture(_ name: String, _ app: XCUIApplication) {
        let attachment = XCTAttachment(screenshot: app.screenshot()); attachment.name = name; attachment.lifetime = .keepAlways; add(attachment)
    }
}
