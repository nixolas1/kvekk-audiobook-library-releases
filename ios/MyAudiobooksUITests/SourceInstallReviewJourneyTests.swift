import XCTest

final class SourceInstallReviewJourneyTests: XCTestCase {
    @MainActor func testPackageURLRequiresPermissionReviewAndCancelPreservesLibrary() {
        let app = XCUIApplication()
        app.launchArguments = ["-qa-library", UUID().uuidString, "-source-fixtures", "-seed-fixture"]
        app.launch()
        app.tabBars.buttons["Settings"].tap()
        app.buttons["Sources"].tap()
        let marketplace = app.buttons["Source marketplace"]
        for _ in 0..<4 { if marketplace.exists && marketplace.isHittable { break }; app.swipeUp() }
        XCTAssertTrue(marketplace.waitForExistence(timeout: 8)); marketplace.tap()
        let url = app.textFields["HTTPS catalog URL"]
        XCTAssertTrue(url.waitForExistence(timeout: 5)); url.tap(); url.typeText("https://sources.example.org/qa.source.json\n")
        app.buttons["Load catalog"].tap()
        XCTAssertTrue(app.navigationBars["Review source"].waitForExistence(timeout: 10))
        XCTAssertTrue(app.staticTexts["Website access"].exists)
        let permissions = XCTAttachment(screenshot: app.screenshot()); permissions.name = "source-link-websites"; permissions.lifetime = .keepAlways; add(permissions)
        let install = app.buttons["Install reviewed source"]
        for _ in 0..<5 { if install.exists && install.isHittable { break }; app.swipeUp() }
        XCTAssertTrue(install.exists); XCTAssertTrue(install.isHittable)
        let capture = XCTAttachment(screenshot: app.screenshot()); capture.name = "source-link-permission-review"; capture.lifetime = .keepAlways; add(capture)
        app.buttons["Cancel"].tap()
        XCTAssertTrue(app.navigationBars["Source marketplace"].waitForExistence(timeout: 5))
        app.tabBars.buttons["Library"].tap()
        XCTAssertTrue(app.staticTexts["Listening fixture"].waitForExistence(timeout: 5))
        app.terminate()
    }
}
