import XCTest
@testable import MyAudiobooks

final class BackgroundConfigurationTests: XCTestCase {
    func testResigningWithoutRewritingPermittedNamesUsesForegroundFallback() {
        let original = "app.mybooks.ios", signed = "app.mybooks.ios.example"
        let token = UUID().uuidString
        let old = BackgroundTaskPermissions(bundleID: signed,
            identifiers: [original + ".weekly-backup", original + ".download.*"], processing: true)
        XCTAssertNil(old.weeklyBackupID)
        XCTAssertFalse(old.allowsDownload(original + ".download." + token))
        XCTAssertFalse(old.allowsDownload(signed + ".download." + token))
        let current = BackgroundTaskPermissions(bundleID: signed,
            identifiers: [signed + ".weekly-backup", signed + ".download.*"], processing: true)
        XCTAssertEqual(current.weeklyBackupID, signed + ".weekly-backup")
        XCTAssertTrue(current.allowsDownload(signed + ".download." + token))
        XCTAssertFalse(current.allowsDownload(signed + ".download."))
        XCTAssertFalse(current.allowsDownload(signed + ".download.*"))
        XCTAssertFalse(current.allowsDownload(original + ".download." + token))
        let noMode = BackgroundTaskPermissions(bundleID: signed, identifiers: current.identifiers, processing: false)
        XCTAssertNil(noMode.weeklyBackupID)
        XCTAssertFalse(noMode.allowsDownload(signed + ".download." + token))
    }

    func testExactDownloadPermissionDoesNotAuthorizeOtherRequestsOrWeeklyProcessing() {
        let bundleID = "dev.example.app", id = bundleID + ".download." + UUID().uuidString
        let exact = BackgroundTaskPermissions(bundleID: bundleID,
            identifiers: [id, bundleID + ".*", bundleID + ".weekly-*"], processing: true)
        XCTAssertTrue(exact.allowsDownload(id))
        XCTAssertFalse(exact.allowsDownload(bundleID + ".download." + UUID().uuidString))
        XCTAssertNil(exact.weeklyBackupID)
    }

    func testPackagedAppDeclaresContinuedProcessingEligibility() throws {
        let bundle = ProcessInfo.processInfo.environment["MYAUDIOBOOKS_TEST_APP_BUNDLE"]
            .flatMap { Bundle(path: $0) } ?? Bundle.main
        XCTAssertEqual(bundle.bundleIdentifier, "app.mybooks.ios", "Read the packaged app, not the standalone test runner.")
        let identifier = try XCTUnwrap(bundle.bundleIdentifier)
        let modes = try XCTUnwrap(bundle.object(forInfoDictionaryKey: "UIBackgroundModes") as? [String])
        XCTAssertTrue(modes.contains("audio"), "Playback must retain its background mode.")
        XCTAssertTrue(modes.contains("processing"), "BGTaskScheduler processing needs its packaged execution mode.")
        let permitted = try XCTUnwrap(bundle.object(forInfoDictionaryKey: "BGTaskSchedulerPermittedIdentifiers") as? [String])
        XCTAssertTrue(permitted.contains(identifier + ".download.*"), "Dynamic continued requests must match the permitted bundle-prefixed wildcard.")
        XCTAssertTrue(permitted.contains(identifier + ".weekly-backup"), "The weekly processing job must be permitted by the packaged app.")
    }
}
