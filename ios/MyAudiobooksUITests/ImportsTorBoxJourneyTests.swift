import XCTest

final class ImportsTorBoxJourneyTests: XCTestCase {
    @MainActor func testPublicShelfPreviewSelectImportAndPersist() throws {
        continueAfterFailure = false
        let app = XCUIApplication()
        defer { app.terminate() }
        SourceJourneyHelper.launch(app)
        try SourceJourneyHelper.manageSources(in: app)
        try SourceJourneyHelper.reveal(SourceJourneyHelper.button("Goodreads", in: app), in: app).tap()
        try SourceJourneyHelper.reveal(app.buttons["Import public shelves"], in: app).tap()
        let profile = app.textFields["public-shelf-profile"]
        XCTAssertTrue(profile.waitForExistence(timeout: 5))
        profile.tap()
        profile.typeText("1234")
        try SourceJourneyHelper.reveal(app.buttons["public-shelf-load"], in: app).tap()
        let first = app.buttons["public-shelf-book-101"]
        try SourceJourneyHelper.reveal(first, in: app)
        XCTAssertEqual(first.value as? String, "Selected")
        captureSourceJourney(app, "public-shelf-preview")
        let second = app.buttons["public-shelf-book-102"]
        try SourceJourneyHelper.reveal(second, in: app).tap()
        XCTAssertEqual(second.value as? String, "Not selected")
        let action = app.buttons["public-shelf-import"]
        try SourceJourneyHelper.reveal(action, in: app)
        XCTAssertEqual(action.label, "Import 1 book")
        action.tap()
        let message = app.staticTexts["public-shelf-status"]
        XCTAssertTrue(message.waitForExistence(timeout: 5))
        XCTAssertTrue(message.label.hasPrefix("Added 1 book."))
        app.terminate()
        app.launch()
        XCTAssertTrue(app.buttons["Open A Synthetic Book"].waitForExistence(timeout: 10))
        XCTAssertFalse(app.buttons["Open Another Fixture"].exists)
        XCTAssertFalse(app.buttons["Play A Synthetic Book"].exists)
        captureSourceJourney(app, "public-shelf-saved-library")
    }

    @MainActor func testTorBoxConnectCreateSelectAndQueueWithoutFakeReady() throws {
        continueAfterFailure = false
        let app = XCUIApplication()
        defer { app.terminate() }
        SourceJourneyHelper.launch(app, arguments: ["-torbox-fixtures"])
        app.tabBars.buttons["Profile"].tap()
        try SourceJourneyHelper.reveal(app.buttons["Accounts"], in: app).tap()
        try SourceJourneyHelper.reveal(SourceJourneyHelper.button("TorBox", in: app), in: app).tap()
        let key = app.secureTextFields["torbox-api-key"]
        XCTAssertTrue(key.waitForExistence(timeout: 5))
        key.tap()
        key.typeText("synthetic-api-key")
        app.buttons["torbox-connect"].tap()
        try SourceJourneyHelper.reveal(app.buttons["TorBox transfers"], in: app).tap()
        try SourceJourneyHelper.reveal(app.buttons["torbox-add-download"], in: app).tap()
        let title = app.textFields["torbox-book-title"]
        XCTAssertTrue(title.waitForExistence(timeout: 5))
        title.tap()
        title.typeText("Synthetic TorBox audiobook")
        let magnet = app.descendants(matching: .any).matching(identifier: "torbox-magnet").firstMatch
        XCTAssertTrue(magnet.waitForExistence(timeout: 5))
        magnet.tap()
        magnet.typeText("magnet:?xt=urn:btih:" + String(repeating: "a", count: 40))
        try SourceJourneyHelper.reveal(app.buttons["torbox-create-transfer"], in: app).tap()
        try SourceJourneyHelper.reveal(SourceJourneyHelper.button("Synthetic TorBox audiobook", in: app), in: app).tap()
        let file = app.switches.matching(NSPredicate(format: "label CONTAINS 'Disc1/Chapter2.mp3'")).firstMatch
        try SourceJourneyHelper.reveal(file, in: app)
        XCTAssertEqual(file.value as? String, "0")
        XCTAssertFalse(app.switches.matching(NSPredicate(format: "label CONTAINS 'cover.jpg'")).firstMatch.exists)
        let control = file.switches.firstMatch
        if control.exists && control.isHittable { control.tap() } else { file.tap() }
        XCTAssertEqual(file.value as? String, "1")
        let enqueue = app.buttons["torbox-enqueue"]
        try SourceJourneyHelper.reveal(enqueue, in: app)
        XCTAssertEqual(enqueue.label, "Download 1 Selected File")
        enqueue.tap()
        XCTAssertTrue(enqueue.waitForNonExistence(timeout: 5))
        let status = app.staticTexts["torbox-transfer-status"]
        try SourceJourneyHelper.reveal(status, in: app, towardTop: true)
        XCTAssertTrue(status.label.hasPrefix("Added to Downloads."))
        captureSourceJourney(app, "torbox-selected-queue")
        try SourceJourneyHelper.reveal(app.buttons["torbox-view-downloads"], in: app).tap()
        XCTAssertTrue(app.staticTexts["Synthetic TorBox audiobook"].firstMatch.waitForExistence(timeout: 8))
        XCTAssertFalse(app.buttons["Play Synthetic TorBox audiobook"].exists)
        XCTAssertFalse(app.staticTexts["Ready to play"].exists)
    }
}
