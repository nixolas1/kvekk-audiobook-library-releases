import XCTest

final class ChapterPresentationTests: XCTestCase {
    @MainActor private func capture(_ app: XCUIApplication, _ name: String) {
        let attachment = XCTAttachment(screenshot: app.screenshot()); attachment.name = name; attachment.lifetime = .keepAlways; add(attachment)
    }
    @MainActor private func inspectChapters(largeText: Bool) {
        let app = XCUIApplication()
        app.launchArguments = ["-qa-library", UUID().uuidString, "-seed-chapter-fixture"]
        if largeText { app.launchArguments += ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"] }
        app.launch()
        let book = app.staticTexts["chapters"].firstMatch
        XCTAssertTrue(book.waitForExistence(timeout: 10)); book.tap()
        let file = app.buttons.containing(.staticText, identifier: "chapters").firstMatch
        if !file.isHittable { app.swipeUp() }
        XCTAssertTrue(file.waitForExistence(timeout: 5)); file.tap()
        XCTAssertTrue(app.navigationBars["Now playing"].waitForExistence(timeout: 8))
        let next = app.buttons["Next chapter"]
        for _ in 0..<4 {
            if next.exists && next.isHittable { break }
            app.scrollViews.firstMatch.swipeUp()
        }
        XCTAssertTrue(next.isHittable)
        capture(app, largeText ? "multi-chapter-xxxl" : "multi-chapter-normal")
        next.tap()
        XCTAssertTrue(app.buttons["Finale"].waitForExistence(timeout: 5))
        let chapters = app.buttons["chapter-list"]
        if !chapters.isHittable { app.scrollViews.firstMatch.swipeDown() }
        chapters.tap()
        XCTAssertTrue(app.navigationBars["Chapters"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["Opening"].exists)
        XCTAssertTrue(app.staticTexts["Finale"].exists)
        capture(app, largeText ? "chapters-sheet-xxxl" : "chapters-sheet-normal")
        app.terminate()
    }
    @MainActor func testMultiChapterNormal() { inspectChapters(largeText: false) }
    @MainActor func testMultiChapterLargestText() { inspectChapters(largeText: true) }
}
