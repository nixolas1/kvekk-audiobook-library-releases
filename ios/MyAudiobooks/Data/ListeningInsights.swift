import Foundation

struct ListeningSessionSummary: Identifiable, Sendable {
    let id: UUID
    let bookID: String
    let title: String
    let startedAt: Date
    let recordedOffset: Int?
    let seconds: Double
}

struct ListeningBookActivity: Identifiable, Sendable {
    let id: String
    let title: String
    let seconds: Double
    let sessions: Int
    let activeDays: Int
    let lastDay: ListeningDay
}

struct FinishedListeningBook: Identifiable, Sendable {
    let id: String
    let bookID: String
    let title: String
    let finishedDay: ListeningDay
    let calendarDays: Int?
    let sessions: Int
    let seconds: Double
}

/// Values for the selected period, plus two deliberately wider views: the calendar
/// and the full retained history of the most recent completed listen to each work.
struct ListeningInsights: Sendable {
    let period: ListeningPeriod
    let today: ListeningDay
    let days: [ListeningDay: Double]
    let years: [Int]
    let buckets: [ListeningBucket]
    let hours: [ListeningHour: Double]
    let hasApproximateHours: Bool
    let hasApproximateDates: Bool
    let seconds: Double
    let recent: [ListeningSessionSummary]
    let activity: [ListeningBookActivity]
    let finished: [FinishedListeningBook]
    let averageDays: Double?
    let averageSessions: Double?

    private struct DatedSlice {
        let index: Int
        let row: ListeningActivitySession
        let day: ListeningDay
        let work: String
    }

    init(sessions: [ListeningActivitySession], completions: [ListeningCompletion],
         period: ListeningPeriod, today: ListeningDay, trackingSince: Date,
         timeZone: TimeZone = .current) {
        self.period = period
        self.today = today
        let earliest = today.adding(months: -12).adding(days: 1)
        let start = period.start(today: today) ?? earliest
        let retained = earliest...today
        let completed = completions.filter { $0.kind == "playback" && retained.contains($0.day) }
        var workByBook: [String: String] = [:]
        for finish in completed { workByBook[finish.bookID] = finish.workKey }
        var dated: [DatedSlice] = []
        var daily: [ListeningDay: Double] = [:]
        var hourly: [ListeningHour: Double] = [:]
        var legacyHours = false, legacyDates = false
        for (index, row) in sessions.enumerated() where row.seconds.isFinite && row.seconds > 0 {
            let local = row.localTime(in: timeZone)
            guard retained.contains(local.day) else { continue }
            let recordedWork = row.workKey.flatMap { $0.hasPrefix("source:local:") ? nil : $0 }
            let work = recordedWork ?? workByBook[row.bookID] ?? row.workKey ?? row.bookID
            dated.append(.init(index: index, row: row, day: local.day, work: work))
            daily[local.day, default: 0] += row.seconds
            if row.recordedOffset == nil { legacyDates = true }
            guard local.day >= start else { continue }
            hourly[.init(weekday: local.day.weekday, hour: local.hour), default: 0] += row.seconds
            if row.recordedOffset == nil { legacyHours = true }
        }
        days = daily
        hours = hourly
        hasApproximateHours = legacyHours
        hasApproximateDates = legacyDates
        years = Set(daily.keys.map(\.year) + [today.year]).sorted()
        let first = min(ListeningDay(trackingSince, in: timeZone), daily.keys.min() ?? today)
        buckets = period.buckets(days: daily, firstRetained: max(first, earliest), today: today)
        seconds = buckets.reduce(0) { $0 + $1.seconds }
        recent = Self.recentSessions(dated, start: start)
        activity = Self.bookActivity(dated.filter { $0.day >= start })
        let books = Self.finishedBooks(dated, completions: completed, start: start)
        finished = books
        let known = books.filter { $0.calendarDays != nil }
        averageDays = known.isEmpty ? nil : Double(known.compactMap(\.calendarDays).reduce(0, +)) / Double(known.count)
        averageSessions = known.isEmpty ? nil : Double(known.map(\.sessions).reduce(0, +)) / Double(known.count)
    }

    private static func recentSessions(_ slices: [DatedSlice], start: ListeningDay) -> [ListeningSessionSummary] {
        let groups = Dictionary(grouping: slices) { $0.row.sessionID }
        return groups.compactMap { id, rows -> ListeningSessionSummary? in
            guard rows.contains(where: { $0.day >= start }), let first = rows.first?.row else { return nil }
            return .init(id: id, bookID: first.bookID, title: first.title, startedAt: first.startedAt,
                         recordedOffset: first.recordedOffset, seconds: rows.reduce(0) { $0 + $1.row.seconds })
        }.sorted { $0.startedAt > $1.startedAt }
    }

    private static func bookActivity(_ slices: [DatedSlice]) -> [ListeningBookActivity] {
        let groups = Dictionary(grouping: slices) { $0.row.bookID }
        return groups.compactMap { id, rows -> ListeningBookActivity? in
            guard let latest = rows.last, let lastDay = rows.map(\.day).max() else { return nil }
            return .init(id: id, title: latest.row.title, seconds: rows.reduce(0) { $0 + $1.row.seconds },
                         sessions: Set(rows.map(\.row.sessionID)).count, activeDays: Set(rows.map(\.day)).count,
                         lastDay: lastDay)
        }.sorted { $0.seconds == $1.seconds ? $0.title < $1.title : $0.seconds > $1.seconds }
    }

    private static func finishedBooks(_ slices: [DatedSlice], completions: [ListeningCompletion],
                                      start: ListeningDay) -> [FinishedListeningBook] {
        let groups = Dictionary(grouping: slices, by: \.work)
        let finishes = Dictionary(grouping: completions, by: \.workKey)
        // A session ID anchors each end in journal order even if the clock was adjusted,
        // or two listens ended on the same day. A pruned anchor falls back to its timestamp.
        var lastSlice: [UUID: Int] = [:]
        for slice in slices { lastSlice[slice.row.sessionID] = slice.index }
        return finishes.compactMap { work, history -> FinishedListeningBook? in
            guard let index = history.lastIndex(where: { $0.day >= start }) else { return nil }
            let finish = history[index]
            let previous = index > 0 ? history[index - 1] : nil
            let measured = (groups[work] ?? []).filter { item in
                let beforeFinish = lastSlice[finish.id].map { item.index <= $0 } ?? (item.row.startedAt < finish.completedAt)
                guard beforeFinish else { return false }
                guard let previous else { return true }
                return lastSlice[previous.id].map { item.index > $0 } ?? (item.row.startedAt >= previous.completedAt)
            }
            let days = measured.map(\.day).min().map { max(1, $0.days(until: finish.day) + 1) }
            return .init(id: work, bookID: finish.bookID, title: finish.title, finishedDay: finish.day, calendarDays: days,
                         sessions: Set(measured.map(\.row.sessionID)).count,
                         seconds: measured.reduce(0) { $0 + $1.row.seconds })
        }.sorted { $0.finishedDay == $1.finishedDay ? $0.title < $1.title : $0.finishedDay > $1.finishedDay }
    }
}
