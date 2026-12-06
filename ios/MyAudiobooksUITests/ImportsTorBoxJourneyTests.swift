import XCTest

final class ImportsTorBoxJourneyTests: XCTestCase {
    @MainActor func testPublicShelfPreviewSelectImportAndPersist() {
        let app = XCUIApplication()
        let namespace = UUID().uuidString
        app.launchArguments = ["-qa-library", namespace, "-source-fixtures"]
        app.launch()
        app.tabBars.buttons["Settings"].tap()
        app.buttons["Sources"].tap()
        let shelves = app.buttons["Import public shelves"]
        for _ in 0..<8 { if shelves.isHittable { break }; app.swipeUp() }
        XCTAssertTrue(shelves.waitForExistence(timeout: 5)); shelves.tap()
        let profile = app.textFields["public-shelf-profile"]
        XCTAssertTrue(profile.waitForExistence(timeout: 5)); profile.tap(); profile.typeText("1234")
        app.buttons["public-shelf-load"].tap()
        let first = app.buttons["public-shelf-book-101"]
        guard first.waitForExistence(timeout: 8) else { XCTFail("Loaded public shelf preview missing"); return }
        let attachment = XCTAttachment(screenshot: app.screenshot()); attachment.name = "public-shelf-preview"; attachment.lifetime = .keepAlways; add(attachment)
        // Keep only one book: the fixture initially selects every entry.
        let second = app.buttons["public-shelf-book-102"]
        if !second.isHittable { app.swipeUp() }
        second.tap()
        let action = app.buttons["public-shelf-import"]
        if !action.isHittable { app.swipeUp() }
        XCTAssertTrue(action.isHittable); action.tap()
        XCTAssertTrue(app.staticTexts["public-shelf-status"].waitForExistence(timeout: 5))
        app.terminate(); app.launch()
        XCTAssertTrue(app.staticTexts["A Synthetic Book"].waitForExistence(timeout: 8))
        XCTAssertFalse(app.staticTexts["Another Fixture"].exists)
    }
    @MainActor func testTorBoxConnectCreateSelectAndQueueWithoutFakeReady() {
        let app = XCUIApplication()
        app.launchArguments = ["-qa-library", UUID().uuidString, "-torbox-fixtures"]
        app.launch(); app.tabBars.buttons["Settings"].tap(); app.buttons["TorBox"].tap()
        let key = app.secureTextFields["torbox-api-key"]
        XCTAssertTrue(key.waitForExistence(timeout: 5)); key.tap(); key.typeText("synthetic-api-key")
        app.buttons["torbox-connect"].tap()
        let transfers = app.buttons["TorBox transfers"]
        XCTAssertTrue(transfers.waitForExistence(timeout: 8)); transfers.tap()
        app.buttons["torbox-add-download"].tap()
        let title = app.textFields["torbox-book-title"]
        title.tap(); title.typeText("Synthetic TorBox audiobook")
        let magnet = app.textFields["torbox-magnet"]
        guard magnet.waitForExistence(timeout: 5) else { XCTFail("Magnet field missing"); return }; magnet.tap()
        magnet.typeText("magnet:?xt=urn:btih:" + String(repeating: "a", count: 40))
        app.buttons["torbox-create-transfer"].tap()
        let draft = app.buttons.containing(.staticText, identifier: "Synthetic TorBox audiobook").firstMatch
        XCTAssertTrue(draft.waitForExistence(timeout: 10)); draft.tap()
        XCTAssertFalse(app.staticTexts["cover.jpg"].exists)
        let file = app.buttons.containing(.staticText, identifier: "Disc1/Chapter2.mp3").firstMatch
        XCTAssertTrue(file.waitForExistence(timeout: 5)); file.tap()
        let enqueue = app.buttons["torbox-enqueue"]
        if !enqueue.isHittable { app.swipeUp() }
        XCTAssertTrue(enqueue.isHittable); enqueue.tap()
        XCTAssertTrue(app.staticTexts["torbox-transfer-status"].waitForExistence(timeout: 5))
        let attachment = XCTAttachment(screenshot: app.screenshot()); attachment.name = "torbox-selected-queue"; attachment.lifetime = .keepAlways; add(attachment)
        app.terminate()
    }
}
