import XCTest

/// The app's DEBUG namespace isolates defaults, listening activity and the entire sample library.
final class FrogAvatarJourneyTests: XCTestCase {
    @MainActor private func launch(seeded: Bool = false) -> XCUIApplication {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["-qa-library", UUID().uuidString, "-source-fixtures",
                               "-appearance", seeded ? "dark" : "light"]
        if seeded { app.launchArguments.append("-seed-fixture") }
        app.launch()
        let skip = app.buttons["Skip setup"]
        if skip.waitForExistence(timeout: 10) { skip.tap() }
        XCTAssertTrue(app.tabBars.buttons["Profile"].waitForExistence(timeout: 12))
        if seeded { XCTAssertTrue(app.buttons["Open Listening fixture"].firstMatch.waitForExistence(timeout: 20)) }
        return app
    }

    @MainActor private func item(_ identifier: String, _ app: XCUIApplication) -> XCUIElement {
        if identifier == "save" { return app.buttons["frog-save"].firstMatch }
        return app.descendants(matching: .any).matching(identifier: "frog-" + identifier).firstMatch
    }

    @MainActor private func assertSave(_ enabled: Bool, in app: XCUIApplication,
                                       file: StaticString = #filePath, line: UInt = #line) {
        let button = item("save", app)
        XCTAssertTrue(button.exists || button.waitForExistence(timeout: 5), file: file, line: line)
        XCTAssertTrue(button.isEnabled == enabled || button.wait(for: \.isEnabled, toEqual: enabled, timeout: 5),
                      "Expected Save enabled = \(enabled). \(button.debugDescription)", file: file, line: line)
    }

    @MainActor private func tap(_ button: XCUIElement, file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertTrue(button.waitForExistence(timeout: 8), "Missing \(button)", file: file, line: line)
        XCTAssertTrue(button.isHittable || button.wait(for: \.isHittable, toEqual: true, timeout: 5),
                      "Not hittable: \(button)", file: file, line: line)
        XCTAssertTrue(button.isEnabled, file: file, line: line)
        button.tap()
    }

    @MainActor private func openProfile(_ app: XCUIApplication) {
        tap(app.tabBars.buttons["Profile"])
        XCTAssertTrue(item("edit", app).waitForExistence(timeout: 8))
    }

    @MainActor private func relaunchProfile(_ app: XCUIApplication) {
        app.terminate()
        app.launchArguments.removeAll { $0 == "-seed-fixture" }
        app.launch()
        openProfile(app)
    }

    @MainActor private func choose(_ part: String, _ name: String, in app: XCUIApplication) {
        tap(item("part-" + part, app))
        let option = item("choice-" + name, app)
        for _ in 0..<3 {
            if option.exists && option.isHittable { break }
            item("options", app).swipeUp(velocity: .slow)
        }
        tap(option)
        XCTAssertTrue(option.isSelected || option.wait(for: \.isSelected, toEqual: true, timeout: 3))
    }

    @MainActor private func value(_ id: String, _ app: XCUIApplication) throws -> String {
        let element = item(id, app)
        XCTAssertTrue(element.waitForExistence(timeout: 8))
        return try XCTUnwrap(element.value as? String)
    }

    @MainActor private func capture(_ name: String, _ app: XCUIApplication) {
        let shot = app.screenshot()
        let attachment = XCTAttachment(screenshot: shot)
        attachment.name = "frog-" + name
        attachment.lifetime = .keepAlways
        add(attachment)
        saveLiveCapture(shot, name: "frog-" + name)
    }

    @MainActor func testPreviewUndoShuffleSaveRelaunchCancelAndReset() throws {
        let app = launch()
        defer { app.terminate() }
        openProfile(app)
        let original = try value("edit", app)
        tap(item("edit", app))
        XCTAssertEqual(try value("preview", app), original)
        XCTAssertTrue(item("choice-pond", app).isSelected)
        XCTAssertTrue(item("streak", app).label.contains("1 min counts today"))
        capture("editor-light", app)

        tap(item("achievements", app))
        XCTAssertTrue(item("reward-tiger", app).waitForExistence(timeout: 5))
        capture("achievements-light", app)
        tap(item("reward-tiger", app))
        let locked = item("locked", app)
        XCTAssertTrue(locked.waitForExistence(timeout: 5))
        XCTAssertTrue(locked.label.contains("Best 0 of 3 days"))
        assertSave(false, in: app)
        XCTAssertTrue(try value("preview", app).contains("Tiger"))
        capture("locked-light", app)
        tap(item("stop-preview", app))
        XCTAssertEqual(try value("preview", app), original)
        assertSave(true, in: app)
        tap(item("randomize", app))
        let shuffled = try value("preview", app)
        XCTAssertNotEqual(shuffled, original)
        tap(item("save", app))
        XCTAssertTrue(item("save", app).waitForNonExistence(timeout: 5))
        XCTAssertEqual(try value("edit", app), shuffled)

        relaunchProfile(app)
        XCTAssertEqual(try value("edit", app), shuffled)
        tap(item("edit", app))
        XCTAssertEqual(try value("preview", app), shuffled)
        tap(item("reset", app))
        XCTAssertEqual(try value("preview", app), original)
        tap(item("cancel", app))
        XCTAssertEqual(try value("edit", app), shuffled)
        tap(item("edit", app))
        tap(item("reset", app))
        choose("type", "speckled", in: app)
        choose("color", "mint", in: app)
        choose("mood", "wink", in: app)
        choose("hat", "beanie", in: app)
        choose("glasses", "round", in: app)
        choose("neckwear", "bowtie", in: app)
        let custom = "Speckled, Mint, Winking, Beanie, Round, Bow tie"
        XCTAssertEqual(try value("preview", app), custom)
        capture("outfit-light", app)
        tap(item("save", app))
        XCTAssertTrue(item("save", app).waitForNonExistence(timeout: 5))
        XCTAssertEqual(try value("edit", app), custom)
        capture("profile-light", app)
        relaunchProfile(app)
        XCTAssertEqual(try value("edit", app), custom)
        let cannon = app.buttons["Kvekk!"]
        for _ in 0..<4 {
            if cannon.exists && cannon.isHittable { break }
            app.swipeUp()
        }
        XCTAssertTrue(cannon.isHittable)
        capture("pond-light", app)
        cannon.press(forDuration: 0.15)
        let game = app.buttons["profile-frog-game"]
        XCTAssertEqual(game.label, "Play the frog game")
        tap(game)
        XCTAssertTrue(app.buttons["Start"].waitForExistence(timeout: 8))
        capture("game-light", app)
        tap(app.buttons["Close"])
        for _ in 0..<4 {
            if item("edit", app).isHittable { break }
            app.swipeDown()
        }
        tap(item("edit", app))
        tap(item("reset", app))
        tap(item("save", app))
        XCTAssertTrue(item("save", app).waitForNonExistence(timeout: 5))
        relaunchProfile(app)
        XCTAssertEqual(try value("edit", app), original)
    }

    @MainActor func testCustomListEarnsMoodAndResetKeepsIt() throws {
        let app = launch(seeded: true)
        defer { app.terminate() }
        let display = app.buttons["Display"].firstMatch
        if display.value as? String != "Bookshelf" {
            tap(display)
            tap(app.buttons["Bookshelf"].firstMatch)
        }
        tap(app.buttons["New list"].firstMatch)
        let field = app.textFields["List name"].firstMatch
        tap(field)
        field.typeText("Pond picks")
        tap(app.buttons["Save"].firstMatch)
        XCTAssertTrue(field.waitForNonExistence(timeout: 5))
        openProfile(app)
        tap(item("edit", app))
        choose("mood", "surprise", in: app)
        XCTAssertEqual(try value("choice-surprise", app), "Earned")
        assertSave(true, in: app)
        choose("hat", "sprout", in: app)
        capture("editor-dark", app)
        tap(item("save", app))
        XCTAssertTrue(item("save", app).waitForNonExistence(timeout: 5))
        relaunchProfile(app)
        XCTAssertTrue(try value("edit", app).contains("Surprised"))
        capture("profile-dark", app)
        tap(item("edit", app))
        tap(item("reset", app))
        tap(item("save", app))
        XCTAssertTrue(item("save", app).waitForNonExistence(timeout: 5))
        tap(item("edit", app))
        choose("mood", "surprise", in: app)
        XCTAssertEqual(try value("choice-surprise", app), "Earned")
        tap(item("cancel", app))
    }

    /// The 90-second local tone drives the real confirmed-output clock; no progress injection or seeks.
    @MainActor func testTodayMinuteUpdatesDuringListening() throws {
        let app = launch(seeded: true)
        defer { app.terminate() }
        tap(app.buttons["Play Listening fixture"].firstMatch)
        let toggle = app.buttons["player-toggle"]
        XCTAssertTrue(toggle.waitForExistence(timeout: 10))
        XCTAssertTrue(toggle.wait(for: \.label, toEqual: "Pause", timeout: 8))
        tap(app.buttons["player-collapse"])
        openProfile(app)
        tap(item("edit", app))
        let streak = item("streak", app)
        XCTAssertTrue(streak.waitForExistence(timeout: 8))
        XCTAssertTrue(streak.label.contains("1 min counts today"))
        let counted = XCTNSPredicateExpectation(
            predicate: NSPredicate(format: "label CONTAINS %@ AND label CONTAINS %@", "1-day streak", "Today’s minute counted"),
            object: streak)
        XCTAssertEqual(XCTWaiter.wait(for: [counted], timeout: 80), .completed)
        choose("type", "tiger", in: app)
        assertSave(false, in: app)
        XCTAssertTrue(item("locked", app).label.contains("Best 1 of 3 days"))
        capture("streak-dark", app)
        tap(item("achievements", app))
        XCTAssertTrue(item("reward-tiger", app).waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["Best streak 1 day · Next reward at 2 days"].firstMatch.waitForExistence(timeout: 5))
        capture("achievements-dark", app)
    }
}
