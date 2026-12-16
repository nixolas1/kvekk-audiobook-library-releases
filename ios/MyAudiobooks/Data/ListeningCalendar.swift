import Foundation

/// A Gregorian calendar date, independent of the device's current time zone.
/// The reference date is Monday, January 1, 2001. Day arithmetic never crosses a DST gap.
struct ListeningDay: Hashable, Comparable, Sendable {
    private let number: Int
    static let calendar: Calendar = {
        var value = Calendar(identifier: .gregorian)
        value.timeZone = .gmt
        return value
    }()

    private init(number: Int) { self.number = number }
    init(_ date: Date, in zone: TimeZone = .current) {
        self.init(date, offset: zone.secondsFromGMT(for: date))
    }
    init(_ date: Date, offset: Int) {
        number = Int(floor((date.timeIntervalSinceReferenceDate + Double(offset)) / 86_400))
    }
    static func < (lhs: Self, rhs: Self) -> Bool { lhs.number < rhs.number }

    /// Use only with a UTC formatter. This represents a date on a calendar, not an instant of playback.
    var date: Date { Date(timeIntervalSinceReferenceDate: Double(number) * 86_400) }
    var year: Int { Self.calendar.component(.year, from: date) }
    var month: Int { Self.calendar.component(.month, from: date) }
    var weekday: Int { (number % 7 + 7) % 7 } // Monday = 0
    var firstOfMonth: Self { adding(days: 1 - Self.calendar.component(.day, from: date)) }
    var firstOfYear: Self { firstOfMonth.adding(months: 1 - month) }
    func adding(days: Int) -> Self { Self(number: number + days) }
    func adding(months: Int) -> Self {
        Self(Self.calendar.date(byAdding: .month, value: months, to: date) ?? date, offset: 0)
    }
    func days(until end: Self) -> Int { end.number - number }

    /// Include partial weeks at both ends. Nil slots are outside this calendar year.
    static func weeks(in year: Int) -> [[Self?]] {
        guard let january = calendar.date(from: DateComponents(year: year, month: 1, day: 1)) else { return [] }
        let first = Self(january, offset: 0)
        let next = first.adding(months: 12)
        var monday = first.adding(days: -first.weekday)
        var result: [[Self?]] = []
        while monday < next {
            result.append((0..<7).map {
                let day = monday.adding(days: $0)
                return day >= first && day < next ? day : nil
            })
            monday = monday.adding(days: 7)
        }
        return result
    }
}

struct ListeningHour: Hashable, Sendable {
    let weekday: Int
    let hour: Int
}

struct ListeningLocalTime: Equatable, Sendable {
    let day: ListeningDay
    let hour: Int
    let offset: Int
    let nextHour: Date

    init(_ date: Date, offset: Int) {
        self.offset = offset
        day = ListeningDay(date, offset: offset)
        let local = date.timeIntervalSinceReferenceDate + Double(offset)
        let hours = floor(local / 3_600)
        hour = (Int(hours) % 24 + 24) % 24
        nextHour = Date(timeIntervalSinceReferenceDate: (hours + 1) * 3_600 - Double(offset))
    }

    /// Split the measured interval only. In particular, never walk from the previous checkpoint.
    static func slices(seconds: TimeInterval, endingAt end: Date, in zone: TimeZone) -> [(start: Date, end: Date, local: Self)] {
        guard seconds.isFinite, seconds > 0, seconds <= 15, end >= .distantPast, end <= .distantFuture else { return [] }
        var cursor = end.addingTimeInterval(-seconds)
        let endOffset = zone.secondsFromGMT(for: end)
        var result: [(Date, Date, Self)] = []
        while cursor < end {
            let local = Self(cursor, offset: zone.secondsFromGMT(for: cursor))
            var boundary = min(end, local.nextHour)
            // Some places change by half an hour, in the middle of a clock hour.
            if local.offset != endOffset, let change = zone.nextDaylightSavingTimeTransition(after: cursor), change > cursor {
                boundary = min(boundary, change)
            }
            guard boundary > cursor else { return [] }
            result.append((cursor, boundary, local))
            cursor = boundary
        }
        return result
    }
}

enum ListeningPeriod: String, CaseIterable, Sendable {
    case week = "Last 7 days"
    case month = "Last 30 days"
    case sixMonths = "Last 6 months"
    case twelveMonths = "Last 12 months"
    case year = "This year"
    case all = "All retained"

    func start(today: ListeningDay) -> ListeningDay? {
        switch self {
        case .week: today.adding(days: -6)
        case .month: today.adding(days: -29)
        case .sixMonths: today.adding(months: -6).adding(days: 1)
        case .twelveMonths: today.adding(months: -12).adding(days: 1)
        case .year: today.firstOfYear
        case .all: nil
        }
    }

    func buckets(days: [ListeningDay: Double], firstRetained: ListeningDay, today: ListeningDay) -> [ListeningBucket] {
        var cursor = start(today: today) ?? firstRetained
        var result: [ListeningBucket] = []
        while cursor <= today {
            let next: ListeningDay
            switch self {
            case .week: next = cursor.adding(days: 1)
            case .month: next = cursor.adding(days: 7)
            default: next = cursor.firstOfMonth.adding(months: 1)
            }
            let end = min(today, next.adding(days: -1))
            var seconds = 0.0
            let start = cursor
            while cursor <= end {
                seconds += days[cursor, default: 0]
                cursor = cursor.adding(days: 1)
            }
            result.append(ListeningBucket(start: start, end: end, seconds: seconds))
        }
        return result
    }
}

struct ListeningBucket: Identifiable, Sendable {
    var id: ListeningDay { start }
    let start: ListeningDay
    let end: ListeningDay
    let seconds: Double
}
