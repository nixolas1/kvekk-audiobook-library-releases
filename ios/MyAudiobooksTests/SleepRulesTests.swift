import XCTest
@testable import MyAudiobooks

final class SleepRulesTests: XCTestCase {
    func testNightWindowBoundariesAndSameNightKey() {
        XCTAssertFalse(SleepNightWindow.contains(hour: 21, startsAt: 22))
        XCTAssertTrue(SleepNightWindow.contains(hour: 22, startsAt: 22))
        XCTAssertTrue(SleepNightWindow.contains(hour: 5, startsAt: 22))
        XCTAssertFalse(SleepNightWindow.contains(hour: 6, startsAt: 22))
        XCTAssertFalse(SleepNightWindow.contains(hour: 0, startsAt: 2))
        XCTAssertTrue(SleepNightWindow.contains(hour: 2, startsAt: 2))
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(secondsFromGMT: 0)!
        let evening = calendar.date(from: DateComponents(year: 2026, month: 10, day: 23, hour: 23))!
        XCTAssertEqual(SleepNightWindow.key(for: evening, calendar: calendar), SleepNightWindow.key(for: evening.addingTimeInterval(6 * 3600), calendar: calendar))
        XCTAssertNotEqual(SleepNightWindow.key(for: evening, calendar: calendar), SleepNightWindow.key(for: evening.addingTimeInterval(7 * 3600), calendar: calendar))
    }
    func testMotionWindowExactBoundaries() {
        XCTAssertFalse(SleepNightWindow.motionWindow(remaining: 30.001, expiredAgo: nil, fadeSeconds: 0))
        XCTAssertTrue(SleepNightWindow.motionWindow(remaining: 30, expiredAgo: nil, fadeSeconds: 0))
        XCTAssertTrue(SleepNightWindow.motionWindow(remaining: 300, expiredAgo: nil, fadeSeconds: 300))
        XCTAssertTrue(SleepNightWindow.motionWindow(remaining: nil, expiredAgo: 120, fadeSeconds: 30))
        XCTAssertFalse(SleepNightWindow.motionWindow(remaining: nil, expiredAgo: 120.001, fadeSeconds: 30))
        XCTAssertFalse(SleepNightWindow.motionWindow(remaining: nil, expiredAgo: -1, fadeSeconds: 30))
    }
    func testPulseSpacingAndDebounce() {
        var detector = SleepSnoozeDetector()
        XCTAssertFalse(detector.sample(x: 3, y: 0, z: 0, at: 10))
        XCTAssertFalse(detector.sample(x: 3, y: 0, z: 0, at: 10.1))
        XCTAssertTrue(detector.sample(x: 3, y: 0, z: 0, at: 10.2))
        XCTAssertFalse(detector.sample(x: 3, y: 0, z: 0, at: 10.4))
        XCTAssertFalse(detector.sample(x: 3, y: 0, z: 0, at: 12.3))
        XCTAssertTrue(detector.sample(x: 3, y: 0, z: 0, at: 12.5))
    }
    func testTurnRequiresFilteredHoldAndRejectsInvalidInput() {
        var detector = SleepSnoozeDetector()
        XCTAssertFalse(detector.sample(x: .nan, y: 0, z: 1, at: 0))
        XCTAssertFalse(detector.sample(x: 0, y: 0, z: 1, at: 1))
        var triggered = false
        for index in 1...40 {
            if detector.sample(x: 0, y: 0, z: -1, at: 1 + Double(index) * 0.02) { triggered = true }
        }
        XCTAssertTrue(triggered)
    }
}
