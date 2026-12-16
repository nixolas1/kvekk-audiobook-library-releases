import Foundation

struct DiscoveryReleaseDate {
    let date: String
    let lead: String?
    let countdown: Int?
    var compact: String { lead.map { $0 + " · " + date } ?? date }

    init(_ entry: ReleaseObservation, today: ReleaseDay, locale: Locale = .current) {
        guard let day = entry.day, let target = day.date(), let start = today.date() else {
            lead = nil
            countdown = nil
            if entry.precision == .month, let value = entry.date, let month = Self.month(value, locale: locale) {
                date = month
            } else {
                date = entry.precision == .removed ? "Date no longer announced" : "Date to be announced"
            }
            return
        }
        let days = ReleaseDay.localCalendar.dateComponents([.day], from: start, to: target).day ?? 0
        countdown = days > 1 ? days : nil
        switch days {
        case 2...: lead = "\(days) days"
        case 1: lead = "Tomorrow"
        case 0: lead = entry.available ? "Available today" : "Scheduled for today"
        default:
            lead = entry.available ? (days == -1 ? "1 day ago" : "\(-days) days ago") : "Date passed"
        }
        let formatter = Self.formatter(pattern: "MMM", locale: locale)
        let month = formatter.string(from: target).trimmingCharacters(in: CharacterSet(charactersIn: "."))
        if locale.language.languageCode?.identifier == "en" {
            let suffix: String
            switch day.day {
            case 1, 21, 31: suffix = "st"
            case 2, 22: suffix = "nd"
            case 3, 23: suffix = "rd"
            default: suffix = "th"
            }
            date = "\(month) \(day.day)\(suffix)" + (day.year == today.year ? "" : ", \(day.year)")
        } else {
            date = "\(day.day). \(month)" + (day.year == today.year ? "" : " \(day.year)")
        }
    }

    static func month(_ value: String, locale: Locale = .current) -> String? {
        guard let date = ReleaseDay.parse(value + "-01")?.date() else { return nil }
        return formatter(pattern: "MMMM yyyy", locale: locale).string(from: date)
    }

    private static func formatter(pattern: String, locale: Locale) -> DateFormatter {
        let formatter = DateFormatter()
        formatter.locale = locale
        formatter.calendar = ReleaseDay.localCalendar
        formatter.timeZone = .current
        formatter.dateFormat = pattern
        return formatter
    }
}

struct DiscoveryReleaseAgenda {
    let entries: [ReleaseObservation]
    let months: [String]
    let hiddenByLanguage: Int
    let selectedMonth: String?

    init(state: ReleaseAgendaState, released: Bool, today: ReleaseDay, month: String? = nil,
         language: DiscoveryLanguageFilter = .init(), reveal: Bool = false) {
        let matching = state.entries.filter { entry in
            let past = entry.day.map { $0 < today || ($0 == today && entry.available) } ?? false
            return past == released && !state.hidden.contains(entry.key)
        }
        let allowed = matching.filter { language.accepts($0.book) }
        hiddenByLanguage = Set(matching.map(\.workKey)).subtracting(allowed.map(\.workKey)).count
        var seen = Set<String>()
        let visible = (reveal ? matching : allowed).filter { seen.insert($0.workKey).inserted }.sorted { a, b in
            if let lhs = a.day, let rhs = b.day, lhs != rhs { return released ? lhs > rhs : lhs < rhs }
            if (a.day == nil) != (b.day == nil) { return a.day != nil }
            if a.date != b.date { return (a.date ?? "9999") < (b.date ?? "9999") }
            return a.book.title.localizedStandardCompare(b.book.title) == .orderedAscending
        }
        let values = Set(visible.compactMap { $0.day.map { String($0.text.prefix(7)) } })
        months = values.sorted()
        let active = month.flatMap { values.contains($0) ? $0 : nil }
        selectedMonth = active
        entries = visible.filter { entry in
            guard let active else { return true }
            return entry.day?.text.hasPrefix(active) == true
        }
    }

    static func group(_ entry: ReleaseObservation) -> String {
        if let day = entry.day { return String(day.text.prefix(7)) }
        return entry.precision == .month ? "Month announced" : "Date to be announced"
    }
}
