import XCTest

final class ChapterPresentationTests: XCTestCase {
    @MainActor private func capture(_ app: XCUIApplication, _ name: String) {
        let screenshot = app.screenshot()
        let attachment = XCTAttachment(screenshot: screenshot); attachment.name = name; attachment.lifetime = .keepAlways; add(attachment)
        saveLiveCapture(screenshot, name: name)
    }
    @MainActor private func inspectChapters(largeText: Bool) {
        let app = XCUIApplication()
        app.launchArguments = ["-qa-library", UUID().uuidString, "-source-fixtures", "-seed-chapter-fixture"]
        if largeText { app.launchArguments += ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"] }
        app.launch()
        defer { app.terminate() }
        let skip = app.buttons["Skip setup"]
        XCTAssertTrue(skip.waitForExistence(timeout: 10))
        skip.tap()
        func reveal(_ element: XCUIElement) {
            for _ in 0..<6 {
                if element.exists && element.isHittable { return }
                app.swipeUp(velocity: .slow)
            }
            XCTAssertTrue(element.isHittable)
        }
        let book = app.buttons["Open chapters"]
        XCTAssertTrue(book.waitForExistence(timeout: 15))
        reveal(book)
        book.tap()
        let file = app.buttons["book-file-0"]
        XCTAssertTrue(file.waitForExistence(timeout: 8))
        reveal(file)
        file.tap()
        XCTAssertTrue(app.buttons["player-toggle"].waitForExistence(timeout: 8))
        XCTAssertEqual(app.buttons["player-toggle"].label, "Play")
        let previous = app.buttons["Previous Chapter"]
        let next = app.buttons["Next Chapter"]
        XCTAssertTrue(next.waitForExistence(timeout: 8))
        reveal(next)
        XCTAssertTrue(next.isHittable)
        XCTAssertTrue(previous.exists)
        XCTAssertFalse(previous.isEnabled)
        XCTAssertTrue(next.isEnabled)
        capture(app, largeText ? "multi-chapter-xxxl" : "multi-chapter-normal")
        next.tap()
        let chapters = app.buttons["Chapters, Finale"]
        XCTAssertTrue(chapters.waitForExistence(timeout: 5))
        XCTAssertTrue(previous.isEnabled)
        XCTAssertFalse(next.isEnabled)
        if !largeText { capture(app, "multi-chapter-last") }
        if !chapters.isHittable { app.swipeDown(velocity: .slow) }
        XCTAssertTrue(chapters.isHittable)
        chapters.tap()
        XCTAssertTrue(app.navigationBars["Chapters"].waitForExistence(timeout: 5))
        let rows = app.collectionViews.buttons
        XCTAssertTrue(rows.matching(NSPredicate(format: "label CONTAINS %@", "Opening")).firstMatch.exists)
        let finale = rows.matching(NSPredicate(format: "label CONTAINS %@", "Finale")).firstMatch
        XCTAssertTrue(finale.exists)
        XCTAssertEqual(finale.value as? String, "Current Chapter")
        capture(app, largeText ? "chapters-sheet-xxxl" : "chapters-sheet-normal")
        if !largeText {
            let numbering = app.buttons["Chapter numbering"]
            XCTAssertTrue(numbering.waitForExistence(timeout: 5))
            numbering.tap()
            XCTAssertTrue(app.steppers.firstMatch.waitForExistence(timeout: 5))
            capture(app, "chapters-sheet-numbering")
        }
    }
    @MainActor func testMultiChapterNormal() { inspectChapters(largeText: false) }
    @MainActor func testMultiChapterLargestText() { inspectChapters(largeText: true) }
}
