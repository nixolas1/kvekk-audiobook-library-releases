import XCTest
@testable import MyAudiobooks

final class DownloadRemainingTimeEstimatorTests: XCTestCase {
    func testMeasuredCurrentStageRequiresWarmupAndKnownRemainingBytes() {
        var now = 0.0
        var estimator = DownloadRemainingTimeEstimator(clock: { now })
        XCTAssertNil(estimator.update(done: 100, total: 1000))
        now = 1; XCTAssertNil(estimator.update(done: 200, total: 1000))
        now = 2; XCTAssertEqual(estimator.update(done: 300, total: 1000), 7)
        now = 3; XCTAssertNil(estimator.update(done: 400, total: 0))
        now = 4; XCTAssertNil(estimator.update(done: 1000, total: 1000))
    }
    func testStallExpiresWithoutProgressCallbackAndResumedRateStartsFresh() {
        var now = 0.0
        var estimator = DownloadRemainingTimeEstimator(clock: { now })
        estimator.update(done: 0, total: 1000)
        now = 2; XCTAssertEqual(estimator.update(done: 200, total: 1000), 8)
        now = 17; XCTAssertNil(estimator.remainingSeconds)
        estimator.reset()
        now = 20; XCTAssertNil(estimator.update(done: 500, total: 1000))
        now = 22; XCTAssertEqual(estimator.update(done: 700, total: 1000), 3)
    }
    func testByteRegressionClockRollbackAndLongStalledWindowResetEvidence() {
        var now = 0.0
        var estimator = DownloadRemainingTimeEstimator(clock: { now })
        estimator.update(done: 0, total: 1000)
        now = 2; XCTAssertEqual(estimator.update(done: 200, total: 1000), 8)
        now = 3; XCTAssertNil(estimator.update(done: 100, total: 1000))
        now = 5; XCTAssertEqual(estimator.update(done: 300, total: 1000), 7)
        now = 1; XCTAssertNil(estimator.update(done: 400, total: 1000))
        now = 3; XCTAssertEqual(estimator.update(done: 600, total: 1000), 4)
        now = 20; XCTAssertNil(estimator.update(done: 600, total: 1000))
        XCTAssertNil(estimator.remainingSeconds)
    }
    func testPlainApproximateLabelsDoNotInventJourneyScope() {
        XCTAssertEqual(DownloadRemainingTimeEstimator.durationLabel(seconds: 6), "10 sec")
        XCTAssertEqual(DownloadRemainingTimeEstimator.durationLabel(seconds: 61), "2 min")
        XCTAssertEqual(DownloadRemainingTimeEstimator.durationLabel(seconds: 3661), "1 hr 2 min")
    }
}
