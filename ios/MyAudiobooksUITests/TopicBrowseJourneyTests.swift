import XCTest

final class TopicBrowseJourneyTests: XCTestCase {
    @MainActor func testExploreTopicReachesUnifiedDetailsAndRecordingFileSelection() throws {
        continueAfterFailure = false
        let app = XCUIApplication()
        defer { app.terminate() }
        SourceJourneyHelper.launch(app)
        app.tabBars.buttons["Discover"].tap()
        try SourceJourneyHelper.reveal(app.buttons["Explore"].firstMatch, in: app).tap()
        try SourceJourneyHelper.reveal(app.buttons["Browse topics"].firstMatch, in: app).tap()
        XCTAssertTrue(app.navigationBars["Browse Topics"].waitForExistence(timeout: 8))
        try SourceJourneyHelper.reveal(SourceJourneyHelper.button("Classics", in: app), in: app).tap()
        XCTAssertTrue(app.navigationBars["Classics"].waitForExistence(timeout: 8))
        let result = SourceJourneyHelper.button(SourceJourneyHelper.pride, in: app)
        try SourceJourneyHelper.reveal(result, in: app)
        XCTAssertTrue(result.label.contains("LibriVox"))
        captureSourceJourney(app, "topic-browse-classics")
        result.tap()
        XCTAssertTrue(app.navigationBars["Book preview"].waitForExistence(timeout: 8))
        try SourceJourneyHelper.reveal(app.buttons["Find listening sources"].firstMatch, in: app).tap()
        try SourceJourneyHelper.recordingAction(in: app).tap()
        try SourceJourneyHelper.assertOrderedFiles(in: app)
        captureSourceJourney(app, "topic-browse-unified-audio-selection")
    }
}
