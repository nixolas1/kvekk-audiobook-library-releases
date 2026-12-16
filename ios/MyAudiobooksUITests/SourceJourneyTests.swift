import XCTest

final class SourceJourneyTests: XCTestCase {
    @MainActor func testBundledCatalogSearchCompareSaveFollowAndOrderedAudioFiles() throws {
        continueAfterFailure = false
        let app = XCUIApplication()
        defer { app.terminate() }
        SourceJourneyHelper.launch(app)
        let result = try SourceJourneyHelper.search("Pride and Prejudice version 4", title: SourceJourneyHelper.pride,
                                                    source: "LibriVox", in: app)
        captureSourceJourney(app, "source-results")
        result.tap()
        try SourceJourneyHelper.addToLibrary(in: app)
        let author = app.descendants(matching: .any).matching(NSPredicate(format: "label == %@", "Jane Austen")).firstMatch
        try SourceJourneyHelper.reveal(author, in: app, towardTop: true).tap()
        let follow = app.buttons["Follow"]
        XCTAssertTrue(follow.waitForExistence(timeout: 8))
        follow.tap()
        XCTAssertTrue(app.buttons["Unfollow"].waitForExistence(timeout: 5))
        app.navigationBars.firstMatch.buttons.firstMatch.tap()
        let files = try SourceJourneyHelper.recordingAction(in: app)
        captureSourceJourney(app, "compare-recordings")
        files.tap()
        try SourceJourneyHelper.assertOrderedFiles(in: app)
        captureSourceJourney(app, "ordered-source-files")
        app.buttons["Cancel"].firstMatch.tap()
        app.tabBars.buttons["Discover"].tap()
        XCTAssertTrue(app.buttons["Following"].firstMatch.waitForExistence(timeout: 8))
        app.buttons["Following"].firstMatch.tap()
        try SourceJourneyHelper.reveal(SourceJourneyHelper.button("Jane Austen", in: app), in: app).tap()
        XCTAssertTrue(app.buttons["Unfollow"].waitForExistence(timeout: 8))
        app.tabBars.buttons["Library"].tap()
        XCTAssertTrue(app.buttons["Open " + SourceJourneyHelper.pride].waitForExistence(timeout: 8))
    }

    @MainActor func testSearchScopeLeavesOneLocalMatchAboveKeyboard() throws {
        continueAfterFailure = false
        let app = XCUIApplication()
        defer { app.terminate() }
        SourceJourneyHelper.launch(app, arguments: ["-seed-fixture"])
        XCTAssertTrue(app.buttons["Open Listening fixture"].waitForExistence(timeout: 15))
        app.tabBars.buttons["Search"].tap()
        let field = app.searchFields.firstMatch
        XCTAssertTrue(field.waitForExistence(timeout: 8))
        field.tap()
        field.typeText("Listening")
        let row = app.buttons.matching(NSPredicate(format: "label CONTAINS 'Listening fixture' AND label CONTAINS 'On This Device'")).firstMatch
        XCTAssertTrue(row.waitForExistence(timeout: 8))
        XCTAssertTrue(row.isHittable)
        if app.keyboards.firstMatch.exists { XCTAssertLessThanOrEqual(row.frame.maxY, app.keyboards.firstMatch.frame.minY) }
        let scope = app.buttons["catalog-source-menu"].firstMatch
        XCTAssertTrue(scope.exists)
        XCTAssertFalse(app.buttons["Manage Sources"].exists)
        XCTAssertFalse(app.buttons["catalog-sort"].exists)
        XCTAssertTrue(app.buttons["Search Sources"].exists)
        captureSourceJourney(app, "search-one-local-keyboard")
        scope.tap()
        try SourceJourneyHelper.reveal(app.buttons["LibriVox"].firstMatch, in: app).tap()
        XCTAssertEqual(scope.value as? String, "LibriVox")
        XCTAssertTrue(row.exists)
        XCTAssertTrue(app.buttons["Search Sources"].exists)
        XCTAssertFalse(SourceJourneyHelper.button(SourceJourneyHelper.pride, in: app).exists,
                       "A change of scope must not submit the typed text")
        scope.tap()
        try SourceJourneyHelper.reveal(app.buttons["Manage Sources"].firstMatch, in: app).tap()
        XCTAssertTrue(app.navigationBars["Sources"].waitForExistence(timeout: 8))
        app.navigationBars["Sources"].buttons.firstMatch.tap()
        XCTAssertTrue(scope.waitForExistence(timeout: 8))
        XCTAssertEqual(scope.value as? String, "LibriVox")
    }

    @MainActor func testEmptySourceSetupAndMultipleLocalMatches() throws {
        continueAfterFailure = false
        let app = XCUIApplication()
        defer { app.terminate() }
        SourceJourneyHelper.launch(app, arguments: ["-seed-series-read-fixture"])
        app.tabBars.buttons["Search"].tap()
        let manage = app.buttons["Manage Sources"].firstMatch
        XCTAssertTrue(manage.waitForExistence(timeout: 8))
        XCTAssertFalse(app.buttons["catalog-source-menu"].exists)
        captureSourceJourney(app, "search-sources-disabled")
        let field = app.searchFields.firstMatch
        XCTAssertTrue(field.waitForExistence(timeout: 8))
        field.tap()
        field.typeText("Lantern")
        let first = SourceJourneyHelper.button("The Lantern Road 1", in: app)
        XCTAssertTrue(first.waitForExistence(timeout: 8))
        XCTAssertTrue(app.buttons["catalog-sort"].firstMatch.waitForExistence(timeout: 8))
        XCTAssertFalse(app.buttons["Search Sources"].exists)
        XCTAssertTrue(SourceJourneyHelper.button("The Lantern Road 2", in: app).exists)
        captureSourceJourney(app, "search-multiple-local-keyboard")
        try SourceJourneyHelper.reveal(manage, in: app, towardTop: true).tap()
        XCTAssertTrue(app.navigationBars["Sources"].waitForExistence(timeout: 8))
    }

    @MainActor func testAccessibleSourceComparison() {
        let app = XCUIApplication()
        app.launchArguments = ["-qa-library", UUID().uuidString, "-source-fixtures", "-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"]
        app.launch()
        let fresh = XCTAttachment(screenshot: app.screenshot()); fresh.name = "fresh-library-xxxl"; fresh.lifetime = .keepAlways; add(fresh)
        app.buttons["Find audiobooks"].tap()
        let search = app.textFields["catalog.search.query"]
        XCTAssertTrue(search.waitForExistence(timeout: 8)); search.tap(); search.typeText("Pride and Prejudice version 4\n")
        let book = app.staticTexts["Pride and Prejudice (version 4)"].firstMatch
        _ = book.waitForExistence(timeout: 5)
        for _ in 0..<6 {
            if book.exists && book.isHittable { break }
            app.collectionViews.firstMatch.swipeUp()
        }
        XCTAssertTrue(book.exists)
        book.tap()
        let action = app.buttons["Find audio files"]
        XCTAssertTrue(action.waitForExistence(timeout: 8))
        let compare = XCTAttachment(screenshot: app.screenshot()); compare.name = "compare-recordings-xxxl"; compare.lifetime = .keepAlways; add(compare)
        if !action.isHittable { app.swipeUp() }
        XCTAssertTrue(action.isHittable); action.tap()
        XCTAssertTrue(app.navigationBars["Audio files"].waitForExistence(timeout: 8))
        let files = XCTAttachment(screenshot: app.screenshot()); files.name = "ordered-files-xxxl"; files.lifetime = .keepAlways; add(files)
        app.terminate()
    }

}

@MainActor
enum SourceJourneyHelper {
    static let pride = "Pride and Prejudice (version 4)"
    static let tones = "Original tones"

    static func launch(_ app: XCUIApplication, arguments: [String] = []) {
        app.launchArguments = ["-qa-library", UUID().uuidString, "-source-fixtures"] + arguments
        app.launch()
        let skip = app.buttons["Skip setup"]
        XCTAssertTrue(skip.waitForExistence(timeout: 15))
        skip.tap()
        XCTAssertTrue(app.tabBars.buttons["Library"].waitForExistence(timeout: 8))
    }

    static func button(_ prefix: String, in app: XCUIApplication) -> XCUIElement {
        app.buttons.matching(NSPredicate(format: "label BEGINSWITH[c] %@", prefix)).firstMatch
    }

    @discardableResult
    static func reveal(_ element: XCUIElement, in app: XCUIApplication, towardTop: Bool = false,
                       timeout: TimeInterval = 5, attempts: Int = 6,
                       file: StaticString = #filePath, line: UInt = #line) throws -> XCUIElement {
        if !element.exists { _ = element.waitForExistence(timeout: timeout) }
        for _ in 0..<attempts {
            if element.exists && element.isHittable { return element }
            if towardTop { app.swipeDown() } else { app.swipeUp() }
        }
        return try XCTUnwrap(element.exists && element.isHittable ? element : nil,
                             "Couldn’t reach \(element)", file: file, line: line)
    }

    static func manageSources(in app: XCUIApplication) throws {
        app.tabBars.buttons["Profile"].tap()
        try reveal(app.buttons["Manage Sources"], in: app).tap()
        XCTAssertTrue(app.navigationBars["Sources"].waitForExistence(timeout: 8))
    }

    static func search(_ query: String, title: String, source: String, in app: XCUIApplication) throws -> XCUIElement {
        app.tabBars.buttons["Search"].tap()
        let picker = app.buttons["catalog-source-menu"].firstMatch
        try reveal(picker, in: app).tap()
        try reveal(app.buttons[source].firstMatch, in: app).tap()
        let field = app.searchFields.firstMatch
        XCTAssertTrue(field.waitForExistence(timeout: 8))
        field.tap()
        field.typeText(query + "\n")
        let result = button(title, in: app)
        try reveal(result, in: app, timeout: 10)
        XCTAssertTrue(result.label.contains(source), "Search must show the selected source for this recording")
        return result
    }

    static func addToLibrary(in app: XCUIApplication) throws {
        try reveal(app.buttons["Add to library"].firstMatch, in: app).tap()
        XCTAssertTrue(app.buttons["Open saved book"].firstMatch.waitForExistence(timeout: 8))
    }

    static func recordingAction(in app: XCUIApplication) throws -> XCUIElement {
        try reveal(app.buttons["Choose Files…"].firstMatch, in: app, timeout: 10)
    }

    static func assertOrderedFiles(in app: XCUIApplication) throws {
        XCTAssertTrue(app.navigationBars["Choose Audio Files"].waitForExistence(timeout: 10))
        let download = app.buttons["Download audio"].firstMatch
        XCTAssertTrue(download.waitForExistence(timeout: 5))
        XCTAssertTrue(download.isEnabled)
        for number in 1...4 {
            let row = app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "\(number). 0\(number) - Chapter 0\(number)")).firstMatch
            try reveal(row, in: app)
            XCTAssertTrue(row.isSelected)
        }
        // Check the real selection controls without requesting a public recording.
        try reveal(app.buttons["Clear selection"].firstMatch, in: app, towardTop: true).tap()
        XCTAssertFalse(download.isEnabled)
        app.buttons["Select all files"].firstMatch.tap()
        XCTAssertTrue(download.isEnabled)
    }

    static func launchLocalTones(in app: XCUIApplication) throws {
        guard ProcessInfo.processInfo.environment["MYAUDIOBOOKS_LOCAL_TORRENT_FIXTURE"] == "1" else {
            throw XCTSkip("Requires the twelve-second ios_torrent_fixture.py loopback peer on tracker port 46191 and MYAUDIOBOOKS_LOCAL_TORRENT_FIXTURE=1 in the test runner.")
        }
        launch(app, arguments: ["-torrent-fixture", "-extended-tone-fixture"])
    }

    static func torrentSelection(in app: XCUIApplication) throws {
        try launchLocalTones(in: app)
        try search(tones, title: tones, source: "AudiobookBay", in: app).tap()
        try recordingAction(in: app).tap()
        try assertLocalTorrentSelection(in: app)
    }

    static func assertLocalTorrentSelection(in app: XCUIApplication) throws {
        // The loopback fixture is native-only. Its magnet must never be
        // offered to a cloud account, even on the first transfer.
        let first = app.switches["native-torrent-file-0"].firstMatch
        try reveal(first, in: app, timeout: 95)
        XCTAssertFalse(app.buttons["torrent-provider-cloud"].exists)
        XCTAssertEqual(first.value as? String, "0")
        let second = app.switches["native-torrent-file-1"].firstMatch
        try reveal(second, in: app)
        XCTAssertEqual(second.value as? String, "0")
        XCTAssertFalse(app.switches["native-torrent-file-2"].exists, "Provenance is not an audio file")
        let download = app.buttons["native-torrent-download"]
        XCTAssertTrue(download.waitForExistence(timeout: 5))
        XCTAssertFalse(download.isEnabled)
        XCTAssertFalse(app.buttons["native-torrent-play"].exists)
    }

    static func startTorrent(in app: XCUIApplication) throws {
        let first = app.switches["native-torrent-file-0"].firstMatch
        try reveal(first, in: app, towardTop: true)
        let control = first.switches.firstMatch
        if control.exists && control.isHittable { control.tap() } else { first.tap() }
        XCTAssertEqual(first.value as? String, "1")
        XCTAssertEqual(app.switches["native-torrent-file-1"].firstMatch.value as? String, "0")
        let download = app.buttons["native-torrent-download"]
        try reveal(download, in: app)
        XCTAssertTrue(download.isEnabled)
        XCTAssertEqual(download.label, "Download 1 Selected File")
        download.tap()
        try reveal(app.buttons["native-torrent-play"], in: app, timeout: 45)
    }
}

extension XCTestCase {
    @MainActor func captureSourceJourney(_ app: XCUIApplication, _ name: String) {
        let shot = app.screenshot()
        saveLiveCapture(shot, name: name)
        let attachment = XCTAttachment(screenshot: shot)
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }

    @MainActor func assertTonesPlaybackAndRestore(_ app: XCUIApplication, paused: String, restored: String) throws {
        app.buttons["native-torrent-play"].tap()
        let position = app.sliders["playback-position"]
        let toggle = app.buttons["player-toggle"]
        let playing = app.buttons.matching(NSPredicate(format: "identifier == 'player-toggle' AND label == 'Pause'")).firstMatch
        XCTAssertTrue(playing.waitForExistence(timeout: 8))
        // The label includes both clocks. Checking only the duration would
        // incorrectly pass while the player is still loading at zero.
        let inProgress = NSPredicate(format: "value MATCHES %@", "^0+:(0[1-9]|1[01]) of 0+:12$")
        let advanced = XCTNSPredicateExpectation(predicate: inProgress, object: position)
        XCTAssertEqual(XCTWaiter.wait(for: [advanced], timeout: 6), .completed)
        toggle.tap()
        XCTAssertTrue(toggle.wait(for: \.label, toEqual: "Play", timeout: 5))
        let pausedTime = try XCTUnwrap(position.value as? String)
        XCTAssertTrue(inProgress.evaluate(with: position))
        captureSourceJourney(app, paused)
        app.terminate()
        app.launch()
        XCTAssertTrue(toggle.waitForExistence(timeout: 12))
        XCTAssertEqual(toggle.label, "Play", "Cold restore must remain paused")
        XCTAssertTrue(position.waitForExistence(timeout: 8))
        let resumed = XCTNSPredicateExpectation(predicate: NSPredicate(format: "value == %@", pausedTime), object: position)
        XCTAssertEqual(XCTWaiter.wait(for: [resumed], timeout: 5), .completed)
        captureSourceJourney(app, restored)
    }
}
