import XCTest

final class BackgroundConfigurationTests: XCTestCase {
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
    }
}
