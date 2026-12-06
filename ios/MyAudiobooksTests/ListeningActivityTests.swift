import XCTest
@testable import MyAudiobooks

final class ListeningActivityClockTests: XCTestCase {
    func testOnlyAdvancingConfirmedSamplesCountAndSpeedUsesElapsedTime() {
        var clock = ListeningActivityClock()
        XCTAssertNil(clock.sample(book: "a", track: 0, position: 0, uptime: 0, rate: 2))
        XCTAssertEqual(clock.sample(book: "a", track: 0, position: 10, uptime: 5, rate: 2), 5)
        XCTAssertNil(clock.sample(book: "a", track: 0, position: 10, uptime: 10, rate: 2))
        XCTAssertNil(clock.sample(book: "a", track: 0, position: 90, uptime: 11, rate: 2), "Seek jumps are not listening")
        clock.reset()
        XCTAssertNil(clock.sample(book: "a", track: 0, position: 90, uptime: 12, rate: 2))
        XCTAssertEqual(clock.sample(book: "a", track: 0, position: 92, uptime: 13, rate: 2), 1)
        XCTAssertNil(clock.sample(book: "a", track: 0, position: 93, uptime: 14, rate: 1), "Rate transitions rebaseline")
        XCTAssertNil(clock.sample(book: "a", track: 0, position: 94, uptime: 40, rate: 1), "Unobserved gaps are not credited")
        XCTAssertNil(clock.sample(book: "b", track: 0, position: 95, uptime: 41, rate: 1))
        XCTAssertNil(clock.sample(book: "b", track: 1, position: 0, uptime: 42, rate: 1))
        clock.reset() // Pause, seek and stop use this same boundary.
        XCTAssertNil(clock.sample(book: "b", track: 1, position: 3, uptime: 45, rate: 1))
    }
}
@MainActor final class ListeningActivityStoreTests: XCTestCase {
    private func setup() throws -> (UserDefaults, URL) {
        let name = "ListeningActivityTests." + UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: name))
        let root = URL.temporaryDirectory.appending(path: UUID().uuidString)
        addTeardownBlock { defaults.removePersistentDomain(forName: name); try? FileManager.default.removeItem(at: root) }
        return (defaults, root)
    }
    func testRestartOptOutClearAndTrackingBoundaryKeepManualReadIndependent() throws {
        let (defaults, root) = try setup(); let now = Date(timeIntervalSince1970: 1_800_000_000)
        let store = ListeningActivityStore(defaults: defaults, root: root, now: now)
        store.record(bookID: "a", title: "Original", seconds: 5, endingAt: now.addingTimeInterval(5)); store.flush()
        let restored = ListeningActivityStore(defaults: defaults, root: root, now: now.addingTimeInterval(10))
        XCTAssertEqual(restored.sessions.first?.seconds, 5); XCTAssertEqual(restored.trackingSince, now)
        restored.setEnabled(false); restored.record(bookID: "a", title: "Original", seconds: 5, endingAt: now.addingTimeInterval(15))
        XCTAssertEqual(restored.sessions.first?.seconds, 5)
        let disabled = ListeningActivityStore(defaults: defaults, root: root, now: now)
        XCTAssertFalse(disabled.enabled)
        disabled.clear(now: now.addingTimeInterval(20))
        let cleared = ListeningActivityStore(defaults: defaults, root: root, now: now)
        XCTAssertTrue(cleared.sessions.isEmpty); XCTAssertEqual(cleared.trackingSince, now.addingTimeInterval(20)); XCTAssertFalse(cleared.enabled)
    }
    func testRetentionAndMidnightPeriodTotals() throws {
        let (defaults, root) = try setup(); let midnight = Calendar.current.startOfDay(for: Date())
        let store = ListeningActivityStore(defaults: defaults, root: root, now: midnight)
        store.record(bookID: "a", title: "A", seconds: 10, endingAt: midnight.addingTimeInterval(5))
        XCTAssertEqual(store.sessions.count, 2)
        XCTAssertEqual(store.seconds(since: midnight), 5, accuracy: 0.001)
        store.prune(now: midnight.addingTimeInterval(ListeningActivityStore.retention + 20))
        XCTAssertTrue(store.sessions.isEmpty)
    }
    func testUnreadableLedgerCannotBeOverwrittenByPreferenceToggleOrRetry() throws {
        let (defaults, root) = try setup(); try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        let file = root.appending(path: "activity.json"), original = Data("not a ledger".utf8)
        try original.write(to: file)
        let store = ListeningActivityStore(defaults: defaults, root: root)
        XCTAssertNotNil(store.errorMessage); store.setEnabled(false); store.flush()
        XCTAssertEqual(try Data(contentsOf: file), original)
        store.clear(); XCTAssertNotEqual(try Data(contentsOf: file), original)
    }
}
