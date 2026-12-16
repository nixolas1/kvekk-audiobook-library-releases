import XCTest

final class SourceInstallReviewJourneyTests: XCTestCase {
    @MainActor func testPackageURLRequiresPermissionReviewAndCancelPreservesLibrary() throws {
        continueAfterFailure = false
        let app = XCUIApplication()
        defer { app.terminate() }
        SourceJourneyHelper.launch(app, arguments: ["-seed-fixture"])
        XCTAssertTrue(app.buttons["Open Listening fixture"].waitForExistence(timeout: 15))
        try SourceJourneyHelper.manageSources(in: app)
        try SourceJourneyHelper.reveal(app.buttons["Add sources"].firstMatch, in: app).tap()
        let url = app.textFields["HTTPS catalog URL"]
        XCTAssertTrue(url.waitForExistence(timeout: 5))
        url.tap()
        url.typeText("https://sources.example.org/qa.source.json")
        app.buttons["Load Catalog"].tap()
        let review = app.navigationBars["Review Source"]
        XCTAssertTrue(review.waitForExistence(timeout: 10))
        let websites = app.staticTexts.matching(NSPredicate(format: "label ==[c] 'Website Access'")).firstMatch
        XCTAssertTrue(websites.waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["archive.org"].exists)
        XCTAssertTrue(app.staticTexts["librivox.org"].exists)
        captureSourceJourney(app, "source-link-websites")
        let install = app.buttons["Install Reviewed Source"]
        try SourceJourneyHelper.reveal(install, in: app)
        XCTAssertTrue(install.isEnabled)
        captureSourceJourney(app, "source-link-permission-review")
        review.buttons["source-review-cancel"].tap()
        XCTAssertTrue(review.waitForNonExistence(timeout: 5))
        XCTAssertTrue(app.navigationBars["Source Marketplace"].waitForExistence(timeout: 5))
        let library = app.tabBars.buttons["Library"]
        XCTAssertTrue(library.wait(for: \.isHittable, toEqual: true, timeout: 5))
        library.tap()
        XCTAssertTrue(app.buttons["Open Listening fixture"].waitForExistence(timeout: 8))
        XCTAssertTrue(app.buttons["Play Listening fixture"].waitForExistence(timeout: 8))
    }
}
