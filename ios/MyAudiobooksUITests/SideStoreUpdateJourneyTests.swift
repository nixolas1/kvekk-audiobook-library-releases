import XCTest

final class SideStoreUpdateJourneyTests: XCTestCase {
    @MainActor private func launch(_ fixture: String, dark: Bool = false) -> XCUIApplication {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["-qa-library", UUID().uuidString, "-source-fixtures",
                               "-qa-sidestore-update", fixture, "-appearance", dark ? "dark" : "light"]
        app.launch()
        XCTAssertTrue(app.buttons["Skip setup"].waitForExistence(timeout: 12))
        app.buttons["Skip setup"].tap()
        XCTAssertTrue(app.tabBars.buttons["Profile"].waitForExistence(timeout: 8))
        app.tabBars.buttons["Profile"].tap()
        XCTAssertTrue(app.navigationBars["Profile"].waitForExistence(timeout: 5))
        return app
    }

    @MainActor private func capture(_ name: String, _ app: XCUIApplication) {
        waitForSettledBars(app)
        let shot = app.screenshot()
        let attachment = XCTAttachment(screenshot: shot)
        attachment.name = "sidestore-" + name
        attachment.lifetime = .keepAlways
        add(attachment)
        saveLiveCapture(shot, name: "sidestore-" + name)
    }

    @MainActor private func reveal(_ element: XCUIElement, in app: XCUIApplication, towardsTop: Bool = false) {
        for _ in 0..<4 {
            if element.exists && element.isHittable { return }
            if towardsTop { app.swipeDown() } else { app.swipeUp() }
        }
        XCTAssertTrue(element.wait(for: \.isHittable, toEqual: true, timeout: 4))
    }

    @MainActor private func settings(_ app: XCUIApplication) -> XCUIElement {
        let storage = app.buttons["Storage and Display"]
        reveal(storage, in: app)
        storage.tap()
        XCTAssertTrue(app.navigationBars["Storage and Display"].waitForExistence(timeout: 5))
        let toggle = app.switches["sideStore.enabled"].firstMatch
        reveal(toggle, in: app)
        return toggle.switches.firstMatch.exists ? toggle.switches.firstMatch : toggle
    }

    @MainActor func testOptInAndExpandNewerRelease() {
        let app = launch("newer")
        defer { app.terminate() }
        let notes = app.buttons["sideStore.notes"]
        XCTAssertFalse(notes.exists)
        let toggle = settings(app)
        XCTAssertEqual(toggle.value as? String, "0")
        toggle.tap()
        XCTAssertEqual(toggle.value as? String, "1")
        app.navigationBars["Storage and Display"].buttons.firstMatch.tap()
        XCTAssertTrue(app.navigationBars["Profile"].waitForExistence(timeout: 5))
        reveal(notes, in: app, towardsTop: true)
        XCTAssertTrue(notes.label.contains("9.9.9"))
        XCTAssertEqual(notes.value as? String, "Collapsed")
        let height = notes.frame.height
        capture("newer-collapsed-light", app)
        notes.tap()
        XCTAssertEqual(notes.value as? String, "Expanded")
        XCTAssertGreaterThan(notes.frame.height, height)
        capture("newer-expanded-light", app)
        notes.tap()
        XCTAssertEqual(notes.value as? String, "Collapsed")
        app.terminate()
        app.launch()
        XCTAssertTrue(app.tabBars.buttons["Profile"].waitForExistence(timeout: 10))
        app.tabBars.buttons["Profile"].tap()
        XCTAssertTrue(notes.waitForExistence(timeout: 5))
        XCTAssertEqual(settings(app).value as? String, "1")
    }

    @MainActor func testManualCheckWhileNoticesAreOff() {
        let app = launch("current", dark: true)
        defer { app.terminate() }
        let toggle = settings(app)
        XCTAssertEqual(toggle.value as? String, "0")
        let check = app.buttons["sideStore.check"]
        reveal(check, in: app)
        check.tap()
        let result = app.staticTexts["No newer iPhone version is available."]
        XCTAssertTrue(result.waitForExistence(timeout: 5))
        reveal(result, in: app)
        // A text row behind the floating tab bar can still be hittable.
        let bar = app.tabBars.firstMatch
        XCTAssertTrue(bar.waitForExistence(timeout: 5))
        for _ in 0..<3 where result.frame.maxY + 8 > bar.frame.minY {
            app.swipeUp()
        }
        XCTAssertGreaterThan(result.frame.minY, app.navigationBars.firstMatch.frame.maxY)
        XCTAssertLessThanOrEqual(result.frame.maxY, bar.frame.minY)
        capture("manual-current-dark", app)
        XCTAssertEqual(toggle.value as? String, "0")
        XCTAssertFalse(app.buttons["sideStore.notes"].exists)
    }
}
