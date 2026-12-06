import XCTest

final class SourceJourneyTests: XCTestCase {
    @MainActor func testBundledCatalogSearchCompareSaveFollowAndOrderedAudioFiles() {
        let app = XCUIApplication()
        app.launchArguments = ["-qa-library", UUID().uuidString, "-source-fixtures"]
        app.launch()
        app.buttons["Find audiobooks"].tap()
        let search = app.textFields["catalog.search.query"]
        XCTAssertTrue(search.waitForExistence(timeout: 8))
        search.tap(); search.typeText("Pride and Prejudice version 4\n")
        let book = app.staticTexts["Pride and Prejudice (version 4)"].firstMatch
        _ = book.waitForExistence(timeout: 5)
        for _ in 0..<5 { if book.exists && book.isHittable { break }; app.swipeUp() }
        XCTAssertTrue(book.exists)
        let results = XCTAttachment(screenshot: app.screenshot()); results.name = "source-results"; results.lifetime = .keepAlways; add(results)
        book.tap()
        XCTAssertTrue(app.navigationBars["Book details"].waitForExistence(timeout: 5))
        let compare = XCTAttachment(screenshot: app.screenshot()); compare.name = "compare-recordings"; compare.lifetime = .keepAlways; add(compare)
        let save = app.buttons["Save for later"]
        if !save.isHittable { app.swipeUp() }
        XCTAssertTrue(save.waitForExistence(timeout: 5)); save.tap()
        XCTAssertTrue(app.buttons["Mark finished"].waitForExistence(timeout: 5))
        app.buttons["Jane Austen"].firstMatch.tap()
        let follow = app.buttons["Follow"]
        XCTAssertTrue(follow.waitForExistence(timeout: 5)); follow.tap()
        XCTAssertTrue(app.buttons["Unfollow"].waitForExistence(timeout: 5))
        app.buttons["Done"].tap()
        let files = app.buttons["Find audio files"]
        if !files.isHittable { app.swipeDown() }
        XCTAssertTrue(files.waitForExistence(timeout: 5)); files.tap()
        XCTAssertTrue(app.navigationBars["Audio files"].waitForExistence(timeout: 8))
        let selected = XCTAttachment(screenshot: app.screenshot()); selected.name = "ordered-source-files"; selected.lifetime = .keepAlways; add(selected)
        app.buttons["Done"].tap()
        app.tabBars.buttons["Discover"].tap()
        XCTAssertTrue(app.buttons["Jane Austen"].waitForExistence(timeout: 5))
        app.tabBars.buttons["Library"].tap()
        XCTAssertTrue(app.staticTexts["Pride and Prejudice (version 4)"].waitForExistence(timeout: 5))
        app.terminate()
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
