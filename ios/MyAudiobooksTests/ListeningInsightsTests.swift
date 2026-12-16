import XCTest
@testable import MyAudiobooks

private func instant(_ value: String) throws -> Date {
    try XCTUnwrap(ISO8601DateFormatter().date(from: value))
}

@MainActor final class ListeningLedgerMigrationTests: XCTestCase {
    private func fixture() throws -> (UserDefaults, URL) {
        let name = "ListeningLedger." + UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: name))
        let folder = URL.temporaryDirectory.appending(path: UUID().uuidString)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        addTeardownBlock {
            defaults.removePersistentDomain(forName: name)
            try? FileManager.default.removeItem(at: folder)
        }
        return (defaults, folder)
    }

    func testExistingUnversionedLedgerMigratesWithoutFillingGapsOrInventingLocalHours() throws {
        let (defaults, root) = try fixture()
        let start = try instant("2026-11-30T09:59:00Z")
        let end = try instant("2026-11-30T11:30:00Z")
        let file = root.appending(path: "activity.json")
        let id = UUID()
        // The shipped format used Foundation's reference date and had no time zone or completion field.
        let legacy: [String: Any] = [
            "trackingSince": start.timeIntervalSinceReferenceDate, "enabled": true,
            "sessions": [["id": id.uuidString, "bookID": "source:42", "title": "Original",
                          "startedAt": start.timeIntervalSinceReferenceDate,
                          "endedAt": end.timeIntervalSinceReferenceDate, "seconds": 30.5]]
        ]
        try JSONSerialization.data(withJSONObject: legacy).write(to: file)
        let store = ListeningActivityStore(defaults: defaults, root: root, now: end, timeZone: .gmt)
        XCTAssertNil(store.errorMessage)
        XCTAssertEqual(store.sessions.count, 1)
        XCTAssertEqual(store.sessions.first?.id, id)
        XCTAssertNil(store.sessions.first?.recordedOffset)
        XCTAssertEqual(store.trackingSince, start)
        store.recordCompletion(bookID: "source:42", at: end, timeZone: .gmt)
        XCTAssertTrue(store.completions.isEmpty, "Loading a prior session cannot confirm current output")
        store.record(bookID: "source:42", title: "Original", seconds: 2, endingAt: end.addingTimeInterval(2), timeZone: .gmt)
        store.flush()
        let saved = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(contentsOf: file)) as? [String: Any])
        XCTAssertEqual(saved["version"] as? Int, 2)
        let reopened = ListeningActivityStore(defaults: defaults, root: root, now: end.addingTimeInterval(2), timeZone: .gmt)
        let insights = ListeningInsights(sessions: reopened.sessions, completions: reopened.completions, period: .week,
                                         today: ListeningDay(end, in: .gmt), trackingSince: reopened.trackingSince, timeZone: .gmt)
        XCTAssertTrue(insights.hasApproximateDates)
        XCTAssertTrue(insights.hasApproximateHours)
        XCTAssertEqual(insights.seconds, 32.5)
        XCTAssertEqual(insights.hours[.init(weekday: 0, hour: 9)], 30.5)
        XCTAssertNil(insights.hours[.init(weekday: 0, hour: 10)])
        XCTAssertEqual(insights.hours[.init(weekday: 0, hour: 11)], 2)
        XCTAssertEqual(insights.recent.count, 2)
        XCTAssertTrue(insights.finished.isEmpty)
    }

    func testFutureOrCorruptLedgerStaysByteIdenticalUntilExplicitClear() throws {
        let (defaults, root) = try fixture()
        let file = root.appending(path: "activity.json")
        for raw in [
            #"{"version":42,"trackingSince":0,"enabled":false,"sessions":[],"completions":[]}"#,
            #"{"version":2,"trackingSince":0,"enabled":true,"sessions":[]}"#,
            #"{"trackingSince":1e100,"enabled":true,"sessions":[]}"#
        ] {
            let bytes = Data(raw.utf8)
            try bytes.write(to: file)
            let store = ListeningActivityStore(defaults: defaults, root: root)
            XCTAssertTrue(store.unreadableLedger)
            store.setEnabled(false)
            store.record(bookID: "book", title: "Book", seconds: 1, endingAt: Date())
            store.recordCompletion(bookID: "book", at: Date())
            store.flush()
            XCTAssertEqual(try Data(contentsOf: file), bytes)
        }
    }

    func testMeasuredSlicesSurviveTravelMidnightAndPauseAndCoalesceAsOneSession() throws {
        let (defaults, root) = try fixture()
        let west = try XCTUnwrap(TimeZone(identifier: "America/Los_Angeles"))
        let east = try XCTUnwrap(TimeZone(identifier: "Asia/Tokyo"))
        let midnight = try instant("2027-01-01T08:00:00Z")
        let end = midnight.addingTimeInterval(15)
        let store = ListeningActivityStore(defaults: defaults, root: root, now: midnight, timeZone: west)
        store.record(bookID: "a", title: "A", seconds: 5, endingAt: midnight.addingTimeInterval(3), timeZone: west)
        store.record(bookID: "a", title: "A", seconds: 2, endingAt: end, timeZone: west)
        XCTAssertEqual(store.sessions.map(\.seconds), [2, 3, 2])
        XCTAssertEqual(Set(store.sessions.map(\.sessionID)).count, 1)
        XCTAssertEqual(store.seconds(since: midnight.addingTimeInterval(6)), 2,
                       "A cutoff during the pause must not count the earlier run")
        store.recordCompletion(bookID: "a", at: end, timeZone: west)
        let restored = ListeningActivityStore(defaults: defaults, root: root, now: end, timeZone: east)
        let result = ListeningInsights(sessions: restored.sessions, completions: restored.completions, period: .year,
                                       today: ListeningDay(end, in: east), trackingSince: restored.trackingSince, timeZone: east)
        XCTAssertEqual(result.seconds, 5)
        XCTAssertEqual(result.years, [2026, 2027])
        XCTAssertEqual(result.hours, [ListeningHour(weekday: 4, hour: 0): 5])
        XCTAssertEqual(result.recent.count, 1)
        XCTAssertEqual(result.recent.first?.seconds, 7)
        XCTAssertEqual(result.recent.first?.startedAt, midnight.addingTimeInterval(-2))
        XCTAssertEqual(result.finished.first?.calendarDays, 2)
        XCTAssertEqual(result.finished.first?.sessions, 1)
        XCTAssertEqual(result.finished.first?.seconds, 7)
        XCTAssertEqual(result.activity.first?.activeDays, 1)
        XCTAssertFalse(result.hasApproximateHours)
    }

    func testCompletionRequiresCurrentSelectionAndClearAndOptOutBreakEvidence() throws {
        let (defaults, root) = try fixture()
        let now = try instant("2026-12-03T11:00:00Z")
        let store = ListeningActivityStore(defaults: defaults, root: root, now: now)
        let selection = UUID()
        store.record(bookID: "book", title: "Title", seconds: 5, endingAt: now, selectionID: selection)
        store.recordCompletion(bookID: "other", at: now, selectionID: selection)
        store.recordCompletion(bookID: "book", at: now, selectionID: UUID())
        XCTAssertTrue(store.completions.isEmpty)
        store.recordCompletion(bookID: "book", at: now, selectionID: selection)
        store.recordCompletion(bookID: "book", at: now, selectionID: selection)
        XCTAssertEqual(store.completions.count, 1)
        store.setEnabled(false, now: now)
        store.record(bookID: "book", title: "Title", seconds: 2, endingAt: now.addingTimeInterval(2), selectionID: selection)
        store.setEnabled(true, now: now.addingTimeInterval(4))
        store.recordCompletion(bookID: "book", at: now.addingTimeInterval(5), selectionID: selection)
        XCTAssertEqual(store.completions.count, 1)
        store.record(bookID: "book", title: "Title", seconds: 5, endingAt: now.addingTimeInterval(6), selectionID: selection)
        XCTAssertEqual(store.sessions.map(\.seconds), [5, 2])
        store.clear(now: now.addingTimeInterval(7))
        store.recordCompletion(bookID: "book", at: now.addingTimeInterval(8), selectionID: selection)
        let reopened = ListeningActivityStore(defaults: defaults, root: root, now: now.addingTimeInterval(9))
        XCTAssertTrue(reopened.sessions.isEmpty)
        XCTAssertTrue(reopened.completions.isEmpty)
        XCTAssertEqual(reopened.trackingSince, now.addingTimeInterval(7))
    }

    func testShortBreakCoalescesOnlyMeasuredTimeAndLongBreakStartsAnotherSession() throws {
        let (defaults, root) = try fixture()
        let now = try instant("2026-11-30T09:59:58Z")
        let store = ListeningActivityStore(defaults: defaults, root: root, now: now, timeZone: .gmt)
        for offset in [0.0, 32.0, 65.0] {
            store.record(bookID: "book", title: "A", seconds: 2, endingAt: now.addingTimeInterval(offset), timeZone: .gmt)
        }
        let report = ListeningInsights(sessions: store.sessions, completions: [], period: .week,
                                       today: ListeningDay(now, in: .gmt), trackingSince: now, timeZone: .gmt)
        XCTAssertEqual(report.seconds, 6)
        XCTAssertEqual(report.hours[.init(weekday: 0, hour: 9)], 2)
        XCTAssertEqual(report.hours[.init(weekday: 0, hour: 10)], 4)
        XCTAssertEqual(report.recent.map(\.seconds), [2, 4])
        XCTAssertEqual(report.activity.first?.sessions, 2)
        XCTAssertEqual(report.activity.first?.activeDays, 1)
    }

    func testUnknownAuthorsStaySeparateAndCompletionDaySurvivesTravel() throws {
        let (defaults, root) = try fixture()
        let west = try XCTUnwrap(TimeZone(identifier: "America/Los_Angeles"))
        let east = try XCTUnwrap(TimeZone(identifier: "Asia/Tokyo"))
        let now = try instant("2027-01-01T00:30:00Z")
        let store = ListeningActivityStore(defaults: defaults, root: root, now: now, timeZone: west)
        for (index, id) in ["a", "b"].enumerated() {
            let time = now.addingTimeInterval(Double(index * 3))
            store.record(bookID: id, title: "Same title", seconds: 2, endingAt: time, timeZone: west,
                         author: index == 0 ? "" : "Unknown author")
            store.recordCompletion(bookID: id, at: time, timeZone: west)
        }
        func report(_ period: ListeningPeriod) -> ListeningInsights {
            .init(sessions: store.sessions, completions: store.completions, period: period,
                  today: ListeningDay(now, in: east), trackingSince: now, timeZone: east)
        }
        XCTAssertEqual(report(.week).finished.count, 2)
        XCTAssertEqual(report(.week).seconds, 4)
        XCTAssertEqual(report(.year).seconds, 0)
        XCTAssertTrue(report(.year).finished.isEmpty)
    }

    func testDistinctWorksAndReplayPaceWithEarlierRetainedHistory() throws {
        let (defaults, root) = try fixture()
        let first = try instant("2026-11-20T12:00:00Z")
        let now = try instant("2026-12-03T14:30:00Z")
        let store = ListeningActivityStore(defaults: defaults, root: root, now: first, timeZone: .gmt)
        func listen(_ id: String, _ when: Date, _ seconds: Double, title: String = "The Long Road") {
            store.record(bookID: id, title: title, seconds: seconds, endingAt: when, timeZone: .gmt, author: "Anne Reed")
        }
        func report() -> ListeningInsights {
            ListeningInsights(sessions: store.sessions, completions: store.completions, period: .week,
                              today: ListeningDay(now, in: .gmt), trackingSince: first, timeZone: .gmt)
        }
        listen("edition:A", first, 4)
        listen("edition:B", now, 6)
        store.recordCompletion(bookID: "edition:B", at: now, timeZone: .gmt)
        let original = report()
        XCTAssertEqual(original.seconds, 6)
        XCTAssertEqual(original.finished.count, 1)
        XCTAssertEqual(original.finished.first?.calendarDays, 14)
        XCTAssertEqual(original.finished.first?.seconds, 10)
        XCTAssertEqual(original.finished.first?.sessions, 2)
        XCTAssertEqual(original.activity.first?.sessions, 1)
        XCTAssertEqual(original.averageDays, 14)
        listen("edition:A", now.addingTimeInterval(6), 3)
        store.recordCompletion(bookID: "edition:A", at: now.addingTimeInterval(6), timeZone: .gmt)
        listen("edition:A", now.addingTimeInterval(10), 2)
        let replay = report()
        XCTAssertEqual(replay.finished.count, 1)
        XCTAssertEqual(replay.finished.first?.calendarDays, 1)
        XCTAssertEqual(replay.finished.first?.seconds, 3)
        XCTAssertEqual(replay.averageSessions, 1)
        XCTAssertEqual(replay.seconds, 11)
        XCTAssertEqual(replay.recent.count, 3)
        listen("volume:2", now.addingTimeInterval(15), 4, title: "The Long Road (Book 2)")
        store.recordCompletion(bookID: "volume:2", at: now.addingTimeInterval(15), timeZone: .gmt)
        XCTAssertEqual(report().finished.count, 2)
        store.prune(now: try instant("2027-12-03T00:00:00Z"), timeZone: .gmt)
        XCTAssertTrue(store.sessions.isEmpty)
        XCTAssertTrue(store.completions.isEmpty)
    }
}

final class ListeningPeriodTests: XCTestCase {
    func testCalendarMonthLabelsRespectTheLocaleWithoutChangingTheDayCalendar() {
        let original = ListeningDay.calendar
        let labels = ListeningHeatmaps.monthLabels(for: Locale(identifier: "en_US"))
        XCTAssertEqual(labels.count, 12)
        XCTAssertEqual(Array(labels.prefix(2)), ["Jan", "Feb"])
        XCTAssertEqual(labels.last, "Dec")
        let localized = ListeningHeatmaps.monthLabels(for: Locale(identifier: "fr_FR"))
        XCTAssertEqual(localized.count, 12)
        XCTAssertNotEqual(localized, labels)
        XCTAssertTrue(localized.allSatisfy { !$0.isEmpty && $0.count <= 4 })
        XCTAssertEqual(ListeningDay.calendar, original)
    }

    func testRealCalendarRangesBucketsAndNoFutureDates() throws {
        let now = try instant("2027-01-03T23:00:00Z")
        let today = ListeningDay(now, in: .gmt)
        let sessions = (-1...365).map { offset -> ListeningActivitySession in
            let end = now.addingTimeInterval(Double(-offset * 86400))
            return .init(id: UUID(), bookID: "book", title: "A", startedAt: end.addingTimeInterval(-2),
                         endedAt: end, seconds: 2, recordedOffset: 0)
        }
        let expected: [ListeningPeriod: Int] = [.week: 7, .month: 30, .sixMonths: 184, .twelveMonths: 365, .year: 3, .all: 365]
        for period in ListeningPeriod.allCases {
            let result = ListeningInsights(sessions: sessions, completions: [], period: period, today: today,
                                           trackingSince: today.adding(days: -500).date, timeZone: .gmt)
            XCTAssertEqual(result.seconds, Double(try XCTUnwrap(expected[period])) * 2, period.rawValue)
            XCTAssertEqual(result.buckets.last?.end, today)
            XCTAssertEqual(result.hours.values.reduce(0, +), result.seconds)
            XCTAssertNil(result.days[today.adding(days: 1)])
            for (left, right) in zip(result.buckets, result.buckets.dropFirst()) {
                XCTAssertEqual(left.end.adding(days: 1), right.start)
            }
            if period == .month {
                XCTAssertEqual(result.buckets.map { $0.start.days(until: $0.end) + 1 }, [7, 7, 7, 7, 2])
            }
            if period == .week {
                XCTAssertEqual(result.buckets.count, 7)
                XCTAssertEqual(result.buckets.first?.start, today.adding(days: -6))
            }
        }
    }

    func testCalendarIncludesBothPartialWeeksAndLeapDay() throws {
        let first = ListeningDay(try instant("2024-01-01T00:00:00Z"), in: .gmt)
        let days = ListeningDay.weeks(in: 2024).flatMap { $0 }.compactMap { $0 }
        XCTAssertEqual(days.count, 366)
        XCTAssertEqual(Set(days).count, 366)
        XCTAssertEqual(days.first, first)
        XCTAssertEqual(days.last, first.adding(days: 365))
        let leapDay = ListeningDay(try instant("2024-02-29T12:00:00Z"), in: .gmt)
        XCTAssertTrue(days.contains(leapDay))
        XCTAssertEqual(ListeningPeriod.twelveMonths.start(today: leapDay), first.adding(months: -10))
        let other = ListeningDay.weeks(in: 2026)
        XCTAssertNil(other.first?.first ?? nil)
        XCTAssertEqual(other.flatMap { $0 }.compactMap { $0 }.count, 365)
    }

    func testClockChangesConserveMeasuredSecondsAndRespectRepeatedHours() throws {
        let zone = try XCTUnwrap(TimeZone(identifier: "Europe/Oslo"))
        let spring = ListeningLocalTime.slices(seconds: 5, endingAt: try instant("2026-03-29T01:00:03Z"), in: zone)
        let fall = ListeningLocalTime.slices(seconds: 5, endingAt: try instant("2026-10-25T01:00:03Z"), in: zone)
        XCTAssertEqual(spring.map(\.local.hour), [1, 3])
        XCTAssertEqual(fall.map(\.local.hour), [2, 2])
        XCTAssertEqual(fall.map(\.local.offset), [7200, 3600])
        XCTAssertEqual(spring.map { $0.end.timeIntervalSince($0.start) }, [2, 3])
        XCTAssertEqual(fall.map { $0.end.timeIntervalSince($0.start) }, [2, 3])
        let kathmandu = try XCTUnwrap(TimeZone(identifier: "Asia/Kathmandu"))
        let quarterHour = ListeningLocalTime.slices(seconds: 4, endingAt: try instant("2026-12-31T18:15:02Z"), in: kathmandu)
        XCTAssertEqual(quarterHour.map(\.local.hour), [23, 0])
        XCTAssertEqual(quarterHour.map(\.local.day.year), [2026, 2027])
        XCTAssertEqual(quarterHour.map(\.local.offset), [20_700, 20_700])
        XCTAssertTrue(ListeningLocalTime.slices(seconds: 16, endingAt: Date(), in: zone).isEmpty)
        XCTAssertTrue(ListeningLocalTime.slices(seconds: .infinity, endingAt: Date(), in: zone).isEmpty)
    }

    func testManualFlagsUnknownStartsAndEmptyPeriodsRemainHonest() throws {
        let now = try instant("2026-12-03T10:00:00Z")
        let today = ListeningDay(now, in: .gmt)
        let manual = ListeningCompletion(id: UUID(), bookID: "a", workKey: "a", title: "A",
                                         completedAt: now, recordedOffset: 0, kind: "manual")
        let unknown = ListeningCompletion(id: UUID(), bookID: "b", workKey: "b", title: "B",
                                          completedAt: now, recordedOffset: 0)
        for period in ListeningPeriod.allCases {
            let empty = ListeningInsights(sessions: [], completions: [manual], period: period, today: today, trackingSince: now, timeZone: .gmt)
            XCTAssertEqual(empty.seconds, 0)
            XCTAssertTrue(empty.finished.isEmpty && empty.activity.isEmpty && empty.recent.isEmpty)
            XCTAssertEqual(empty.years, [2026])
            let unknownStart = ListeningInsights(sessions: [], completions: [manual, unknown], period: period, today: today,
                                                 trackingSince: now, timeZone: .gmt)
            XCTAssertEqual(unknownStart.finished.count, 1)
            XCTAssertNil(unknownStart.finished.first?.calendarDays)
            XCTAssertNil(unknownStart.averageDays)
            XCTAssertNil(unknownStart.averageSessions)
        }
    }
}
