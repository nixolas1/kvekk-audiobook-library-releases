import XCTest

final class UnifiedBookJourneyTests: XCTestCase {
    @MainActor func testSavedMetadataOriginFindsOtherSourceDownloadsAndPlaysInSameBook() throws {
        continueAfterFailure = false
        let app = XCUIApplication()
        defer { app.terminate() }
        try SourceJourneyHelper.launchLocalTones(in: app)
        XCTAssertTrue(app.staticTexts["Find your first listen"].waitForExistence(timeout: 10))
        captureSourceJourney(app, "unified-fresh-library")
        let title = SourceJourneyHelper.tones
        // Guarantee the saved record originated with metadata, not the audio provider.
        try SourceJourneyHelper.search(title, title: title, source: "Open Library (book metadata)", in: app).tap()
        try SourceJourneyHelper.addToLibrary(in: app)
        app.tabBars.buttons["Library"].tap()
        let saved = app.buttons.matching(identifier: "Open " + title)
        try SourceJourneyHelper.reveal(saved.firstMatch, in: app).tap()
        let files = try SourceJourneyHelper.recordingAction(in: app)
        XCTAssertTrue(app.staticTexts["AudiobookBay"].firstMatch.exists)
        captureSourceJourney(app, "unified-saved-metadata-cross-source")
        files.tap()
        try SourceJourneyHelper.assertLocalTorrentSelection(in: app)
        try SourceJourneyHelper.startTorrent(in: app)
        captureSourceJourney(app, "unified-cross-source-download-ready")
        try assertTonesPlaybackAndRestore(app, paused: "unified-cross-source-playing-advanced-paused",
                                          restored: "unified-cross-source-cold-paused")
        app.buttons["player-collapse"].tap()
        XCTAssertTrue(saved.firstMatch.waitForExistence(timeout: 8))
        XCTAssertEqual(saved.count, 1, "A second provider must attach to the existing saved recording")
        XCTAssertTrue(app.buttons["Play " + title].firstMatch.waitForExistence(timeout: 8))
    }
}
