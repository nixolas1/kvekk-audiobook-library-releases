import XCTest
@testable import MyAudiobooks

final class PlaybackParityHistorySnapshotTests: XCTestCase {
    func testSnapshotPreservesJournalOrderAcrossChangedClockAndRepeatedDay() {
        var calendar = Calendar(identifier: .gregorian); calendar.timeZone = TimeZone(secondsFromGMT: 0)!
        let events = [event("first", 100000), event("second", 100010), event("third", 1000), event("fourth", 100020)]
        let rows = PlaybackHistoryPresentation.rows(events, calendar: calendar)
        XCTAssertEqual(rows.map(\.id), ["first", "second", "third", "fourth"])
        XCTAssertEqual(rows.map(\.startsDay), [true, false, true, true])
        XCTAssertEqual(rows.filter(\.latest).map(\.id), ["first"])
    }
    func testSnapshotIsIndependentOfSubsequentJournalChanges() {
        var events = [event("captured", 10)]
        let snapshot = PlaybackHistoryPresentation.rows(events)
        events.insert(event("later", 20), at: 0)
        XCTAssertEqual(snapshot.map(\.id), ["captured"])
        XCTAssertEqual(PlaybackHistoryPresentation.rows(events).first?.id, "later")
    }
    private func event(_ id: String, _ seconds: TimeInterval) -> PlaybackHistoryEvent {
        PlaybackHistoryEvent(id: id, bookID: "book", kind: "pause", occurredAt: Date(timeIntervalSince1970: seconds), location: .init(trackIndex: 0, positionSeconds: seconds))
    }
}
