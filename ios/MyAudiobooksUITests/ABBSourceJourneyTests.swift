import XCTest

final class ABBSourceJourneyTests: XCTestCase {
    @MainActor func testSourceResultOpensNativeFileSelectionBeforePayload() throws {
        continueAfterFailure = false
        let app = XCUIApplication()
        defer { app.terminate() }
        try SourceJourneyHelper.launchLocalTones(in: app)
        let title = SourceJourneyHelper.tones
        try SourceJourneyHelper.search(title, title: title, source: "AudiobookBay", in: app).tap()
        let action = try SourceJourneyHelper.recordingAction(in: app)
        captureSourceJourney(app, "abb-recording-provenance")
        action.tap()
        try SourceJourneyHelper.assertLocalTorrentSelection(in: app)
        captureSourceJourney(app, "abb-native-picker-before-selection")
    }

    @MainActor func testSelectedOriginalSourceTorrentDownloadsAndPlays() throws {
        continueAfterFailure = false
        let app = XCUIApplication()
        defer { app.terminate() }
        try SourceJourneyHelper.torrentSelection(in: app)
        try SourceJourneyHelper.startTorrent(in: app)
        captureSourceJourney(app, "abb-original-selected-ready")
        try assertTonesPlaybackAndRestore(app, paused: "abb-original-native-progress-paused",
                                          restored: "abb-original-native-cold-paused")
        // The read-only hash check runs in the same simulator's app host after this test.
        let flag = try XCTUnwrap(app.launchArguments.firstIndex(of: "-qa-library"))
        let namespace = try XCTUnwrap(app.launchArguments.dropFirst(flag + 1).first.flatMap(UUID.init(uuidString:)))
        let evidence = XCTAttachment(string: namespace.uuidString)
        evidence.name = "selected-peer-library-uuid"
        evidence.lifetime = .keepAlways
        add(evidence)
    }
}
