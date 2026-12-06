import XCTest

final class TopicBrowseJourneyTests: XCTestCase {
    @MainActor func testExploreTopicReachesUnifiedDetailsAndRecordingFileSelection() {
        let app = XCUIApplication()
        app.launchArguments = ["-qa-library", UUID().uuidString, "-source-fixtures"]
        app.launch()
        app.tabBars.buttons["Discover"].tap()
        let topic = app.buttons["Science fiction"].firstMatch
        for _ in 0..<4 { if topic.exists && topic.isHittable { break }; app.swipeUp() }
        XCTAssertTrue(topic.waitForExistence(timeout: 8)); topic.tap()
        XCTAssertTrue(app.navigationBars["Science fiction"].waitForExistence(timeout: 8))
        let source = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Source,")).firstMatch
        XCTAssertTrue(source.waitForExistence(timeout: 5)); source.tap()
        app.buttons["LibriVox (Internet Archive)"].tap()
        let result = app.buttons.containing(.staticText, identifier: "Pride and Prejudice (version 4)").firstMatch
        XCTAssertTrue(result.waitForExistence(timeout: 10)); result.tap()
        XCTAssertTrue(app.navigationBars["Book details"].waitForExistence(timeout: 8))
        let files = app.buttons["Find audio files"].firstMatch
        for _ in 0..<6 { if files.exists && files.isHittable { break }; app.swipeUp() }
        XCTAssertTrue(files.waitForExistence(timeout: 10)); files.tap()
        XCTAssertTrue(app.navigationBars["Audio files"].waitForExistence(timeout: 10))
        XCTAssertTrue(app.buttons["Download audio"].exists)
        let capture = XCTAttachment(screenshot: app.screenshot()); capture.name = "topic-browse-unified-audio-selection"; capture.lifetime = .keepAlways; add(capture)
        app.terminate()
    }
}
