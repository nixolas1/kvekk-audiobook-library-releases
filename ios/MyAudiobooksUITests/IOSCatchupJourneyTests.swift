import XCTest

/// Normal-text, isolated simulator journeys. Images and audio are explicitly QA
/// fixtures; the background check establishes simulator continuity, not phone output.
final class IOSCatchupJourneyTests: XCTestCase {
    @MainActor private func launch(_ namespace: String = UUID().uuidString, seeded: Bool = false,
                                   dark: Bool = false) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments = ["-qa-library", namespace, "-source-fixtures"]
        if seeded { app.launchArguments.append("-seed-fixture") }
        app.launchArguments += ["-appearance", dark ? "dark" : "light"]
        app.launch()
        return app
    }
    @MainActor private func capture(_ name: String, _ app: XCUIApplication) {
        let screenshot = app.screenshot()
        let image = XCTAttachment(screenshot: screenshot)
        image.name = name
        image.lifetime = .keepAlways
        add(image)
        saveLiveCapture(screenshot, name: name)
    }
    @MainActor private func skipWelcome(_ app: XCUIApplication) {
        let skip = app.buttons["Skip setup"]
        if skip.waitForExistence(timeout: 10) { skip.tap() }
        XCTAssertTrue(app.tabBars.buttons["Library"].waitForExistence(timeout: 10))
    }
    @MainActor func testSelectedLibraryControlsAndCenteredCannon() {
        let namespace = UUID().uuidString
        let app = launch(namespace, seeded: true)
        skipWelcome(app)
        XCTAssertTrue(app.buttons["Play Listening fixture"].firstMatch.waitForExistence(timeout: 15))
        XCTAssertTrue(app.buttons["Library collection"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["1 book"].exists)
        let collection = app.buttons["Library collection"]
        let selection = collection.value as? String
        XCUIDevice.shared.press(.home)
        expectation(for: NSPredicate { _, _ in app.state == .runningBackground }, evaluatedWith: app)
        waitForExpectations(timeout: 10)
        app.activate()
        XCTAssertTrue(app.buttons["Play Listening fixture"].firstMatch.waitForExistence(timeout: 10))
        XCTAssertTrue(collection.waitForExistence(timeout: 5))
        XCTAssertEqual(collection.value as? String, selection)
        XCTAssertFalse(app.staticTexts["Loading library…"].exists)
        capture("fixture-library-selected-B-light", app)
        app.buttons["Library collection"].tap()
        XCTAssertTrue(app.buttons["All Books"].firstMatch.waitForExistence(timeout: 3))
        app.buttons["All Books"].firstMatch.tap()
        app.buttons["Sort library"].tap()
        XCTAssertTrue(app.buttons["Newest Added"].firstMatch.waitForExistence(timeout: 3))
        app.buttons["Newest Added"].firstMatch.tap()
        app.tabBars.buttons["Profile"].tap()
        let cannon = app.buttons["Kvekk!"]
        for _ in 0..<3 {
            if cannon.isHittable { break }
            app.swipeUp()
        }
        XCTAssertTrue(cannon.isHittable)
        capture("fixture-profile-centered-frog-light", app)
        cannon.press(forDuration: 0.15)
        let shot = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        shot.name = "fixture-profile-cannon-pressed-light"; shot.lifetime = .keepAlways; add(shot)
        XCTAssertTrue(cannon.exists)
        app.terminate()
    }
    @MainActor func testFreshWelcomeFourStepsCompletionAndReplay() throws {
        let namespace = UUID().uuidString
        let app = launch(namespace)
        XCTAssertTrue(app.staticTexts["Welcome to Kvekk"].waitForExistence(timeout: 15))
        capture("fresh-welcome-1-light", app)
        app.buttons["Continue"].tap()
        XCTAssertTrue(app.staticTexts["Choose your sources"].waitForExistence(timeout: 5))
        assertHooplaHidden(app)
        let server = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@ AND label CONTAINS %@",
                                                     "Audiobookshelf", "Connect server")).firstMatch
        XCTAssertTrue(server.waitForExistence(timeout: 5))
        XCTAssertFalse(app.switches["source-enabled-audiobookshelf"].exists)
        capture("fresh-welcome-2-sources-light", app)
        app.buttons["Continue"].tap()
        XCTAssertTrue(app.staticTexts["Bring your own books"].waitForExistence(timeout: 5))
        capture("fresh-welcome-3-folder-light", app)
        app.buttons["Continue"].tap()
        XCTAssertTrue(app.staticTexts["All set."].waitForExistence(timeout: 5))
        capture("fresh-welcome-4-ready-light", app)
        app.buttons["Browse books"].tap()
        XCTAssertTrue(app.tabBars.buttons["Profile"].waitForExistence(timeout: 5))
        app.terminate()
        app.launch()
        XCTAssertTrue(app.tabBars.buttons["Library"].waitForExistence(timeout: 10))
        XCTAssertFalse(app.staticTexts["Welcome to Kvekk"].exists)
        app.tabBars.buttons["Profile"].tap()
        try SourceJourneyHelper.reveal(app.buttons["About and Help"], in: app).tap()
        let replay = app.buttons["Replay welcome setup"]
        try SourceJourneyHelper.reveal(replay, in: app).tap()
        XCTAssertTrue(app.staticTexts["Welcome to Kvekk"].waitForExistence(timeout: 5))
        app.buttons["Close setup"].tap()
        XCTAssertTrue(app.buttons["Replay welcome setup"].waitForExistence(timeout: 5))
        app.terminate()
    }
    @MainActor func testPopulatedLibraryPlayerToolsCoverAndActualBackgroundReturn() {
        let namespace = UUID().uuidString
        let app = launch(namespace, seeded: true)
        skipWelcome(app)
        let play = app.buttons["Play Listening fixture"].firstMatch
        XCTAssertTrue(play.waitForExistence(timeout: 20))
        capture("fixture-populated-library-light", app)
        let detail = app.buttons["Open Listening fixture"].firstMatch
        XCTAssertTrue(detail.exists); detail.tap()
        XCTAssertTrue(app.staticTexts["Added to library"].waitForExistence(timeout: 8))
        capture("fixture-saved-details-light", app)
        app.navigationBars.buttons.firstMatch.tap()
        XCTAssertTrue(play.waitForExistence(timeout: 5)); play.tap()
        let toggle = app.buttons["player-toggle"]
        XCTAssertTrue(toggle.waitForExistence(timeout: 10))
        let timeline = app.sliders["playback-position"]
        XCTAssertTrue(timeline.waitForExistence(timeout: 5))
        let progressing = NSPredicate { _, _ in self.seconds(timeline.value as? String) >= 1 }
        expectation(for: progressing, evaluatedWith: timeline)
        waitForExpectations(timeout: 10)
        let before = seconds(timeline.value as? String)
        XCUIDevice.shared.press(.home)
        // Keep the app backgrounded across one durable five-second checkpoint.
        Thread.sleep(forTimeInterval: 6)
        app.activate()
        XCTAssertTrue(toggle.waitForExistence(timeout: 8))
        XCTAssertEqual(toggle.label, "Pause")
        XCTAssertGreaterThan(seconds(timeline.value as? String), before + 3)
        toggle.tap()
        XCTAssertEqual(toggle.label, "Play")
        Thread.sleep(forTimeInterval: 0.4) // Settle the play/pause symbol transition before the evidence image.
        capture("fixture-player-background-return-paused-light", app)
        let cover = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Current Book,")).firstMatch
        XCTAssertTrue(cover.exists); cover.press(forDuration: 0.7)
        XCTAssertTrue(app.navigationBars["Change cover"].waitForExistence(timeout: 5))
        capture("fixture-cover-selection-light", app)
        app.buttons["Cancel"].tap()
        XCTAssertEqual(toggle.label, "Play", "Long press must not toggle playback")
        app.buttons["Playback Speed"].tap()
        XCTAssertTrue(app.navigationBars["Playback Speed"].waitForExistence(timeout: 5))
        capture("fixture-player-speed-light", app)
        app.buttons["Close"].tap()
        let chapters = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Chapters,")).firstMatch
        XCTAssertTrue(chapters.exists); chapters.tap()
        XCTAssertTrue(app.staticTexts["Chapter numbering"].waitForExistence(timeout: 5))
        app.buttons["Chapter numbering"].tap()
        capture("fixture-player-chapters-light", app)
        app.buttons["Done"].tap()
        let expected = seconds(timeline.value as? String)
        app.terminate()
        app.launch()
        XCTAssertTrue(toggle.waitForExistence(timeout: 15))
        XCTAssertEqual(toggle.label, "Play")
        XCTAssertEqual(seconds(timeline.value as? String), expected, accuracy: 2)
        app.buttons["player-collapse"].tap()
        XCTAssertTrue(app.buttons["player-expand"].waitForExistence(timeout: 8))
        app.tabBars.buttons["Profile"].tap()
        capture("fixture-profile-top-light", app)
        app.buttons["Manage Sources"].tap()
        XCTAssertTrue(app.navigationBars["Sources"].waitForExistence(timeout: 5))
        assertHooplaHidden(app)
        // Setup and Manage Sources both link to the server account. It must
        // never appear as a switchable discovery catalog.
        let server = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Audiobookshelf")).firstMatch
        XCTAssertTrue(server.waitForExistence(timeout: 8))
        XCTAssertFalse(app.switches["source-enabled-audiobookshelf"].exists)
        capture("fixture-sources-rows-light", app)
        app.terminate()
    }
    @MainActor func testDarkProfileAndPondContext() {
        let app = launch(seeded: true, dark: true)
        skipWelcome(app)
        app.tabBars.buttons["Profile"].tap()
        XCTAssertTrue(app.navigationBars["Profile"].waitForExistence(timeout: 5))
        capture("fixture-profile-top-dark", app)
        let game = app.buttons["profile-frog-game"]
        for _ in 0..<5 where !game.isHittable { app.swipeUp(velocity: .slow) }
        XCTAssertTrue(game.isHittable)
        XCTAssertEqual(game.label, "Play the frog game")
        XCTAssertTrue(app.buttons["Kvekk!"].isHittable)
        capture("fixture-profile-pond-dark", app)
        app.terminate()
    }
    @MainActor func testCatalogRecordingAndSavedState() throws {
        continueAfterFailure = false
        let app = launch()
        defer { app.terminate() }
        skipWelcome(app)
        app.tabBars.buttons["Discover"].tap()
        let result = try SourceJourneyHelper.search("Pride and Prejudice version 4", title: SourceJourneyHelper.pride,
                                                    source: "LibriVox", in: app)
        result.tap()
        try SourceJourneyHelper.reveal(app.buttons["Add to library"].firstMatch, in: app)
        capture("fixture-catalog-recording-detail-light", app)
        try SourceJourneyHelper.addToLibrary(in: app)
        capture("fixture-catalog-added-state-light", app)
        XCTAssertFalse(app.buttons["Add to library"].exists)
        try SourceJourneyHelper.reveal(app.buttons["Open saved book"].firstMatch, in: app).tap()
        XCTAssertTrue(app.staticTexts["Added to library"].waitForExistence(timeout: 8))
    }
    @MainActor func testSelectedPhotoCoverRendersAndSurvivesRelaunch() {
        // Setup: one original three-band QA PNG is added to this disposable
        // simulator's Photos library before running this case.
        let namespace = UUID().uuidString
        let app = launch(namespace, seeded: true)
        skipWelcome(app)
        let play = app.buttons["Play Listening fixture"].firstMatch
        XCTAssertTrue(play.waitForExistence(timeout: 20)); play.tap()
        let toggle = app.buttons["player-toggle"]
        XCTAssertTrue(toggle.waitForExistence(timeout: 10))
        if toggle.label == "Pause" { toggle.tap() }
        let cover = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Current Book,")).firstMatch
        cover.press(forDuration: 0.7)
        XCTAssertTrue(app.buttons["Choose from Photos"].waitForExistence(timeout: 5))
        app.buttons["Choose from Photos"].tap()
        let photo = app.images.matching(identifier: "PXGGridLayout-Info").firstMatch
        XCTAssertTrue(photo.waitForExistence(timeout: 10))
        // PHPicker exposes its thumbnail as an AXImage without a hit point;
        // derive the touch from that live semantic element's frame.
        photo.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
        let closed = NSPredicate(format: "exists == false")
        expectation(for: closed, evaluatedWith: app.navigationBars["Change cover"])
        waitForExpectations(timeout: 10)
        XCTAssertEqual(toggle.label, "Play")
        Thread.sleep(forTimeInterval: 0.4)
        capture("fixture-selected-custom-cover-player-light", app)
        cover.press(forDuration: 0.7)
        XCTAssertTrue(app.buttons["Use Original Cover"].waitForExistence(timeout: 5))
        app.buttons["Cancel"].tap()
        app.buttons["player-collapse"].tap()
        XCTAssertTrue(app.navigationBars["Library"].waitForExistence(timeout: 8))
        let libraryOptions = app.buttons["Library Options"]
        expectation(for: NSPredicate { _, _ in libraryOptions.isHittable && !toggle.isHittable }, evaluatedWith: app)
        waitForExpectations(timeout: 8)
        Thread.sleep(forTimeInterval: 0.5) // Complete the fullscreen-cover dismissal before capture.
        capture("fixture-selected-custom-cover-library-light", app)
        app.terminate(); app.launch()
        XCTAssertTrue(toggle.waitForExistence(timeout: 15))
        XCTAssertEqual(toggle.label, "Play")
        Thread.sleep(forTimeInterval: 0.4)
        capture("fixture-selected-custom-cover-restored-player-light", app)
        app.terminate()
    }
    private func seconds(_ value: String?) -> Double {
        guard let value else { return -1 }
        let elapsed = value.components(separatedBy: " of ").first ?? value
        return elapsed.split(separator: ":").reduce(0) { $0 * 60 + (Double($1) ?? 0) }
    }
}
