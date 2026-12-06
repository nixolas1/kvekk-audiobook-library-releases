import Foundation
import SharedCore

enum ReleaseDatePrecision: String, Codable, Sendable { case day, month, unknown, removed }
struct ReleaseDay: Equatable, Comparable, Sendable {
    let year: Int, month: Int, day: Int
    static var localCalendar: Calendar { var value = Calendar(identifier: .gregorian); value.timeZone = .current; return value }
    static func < (a: Self, b: Self) -> Bool { [a.year, a.month, a.day].lexicographicallyPrecedes([b.year, b.month, b.day]) }
    var text: String { String(format: "%04d-%02d-%02d", year, month, day) }
    func date(calendar: Calendar = ReleaseDay.localCalendar, hour: Int = 12) -> Date? { calendar.date(from: DateComponents(year: year, month: month, day: day, hour: hour)) }
    static func today(_ date: Date = Date(), calendar: Calendar = ReleaseDay.localCalendar) -> Self { let c = calendar.dateComponents([.year, .month, .day], from: date); return Self(year: c.year!, month: c.month!, day: c.day!) }
    static func parse(_ raw: String?) -> Self? {
        guard let raw, raw.range(of: "^[0-9]{4}-[0-9]{2}-[0-9]{2}$", options: .regularExpression) != nil else { return nil }
        let values = raw.split(separator: "-").compactMap { Int($0) }
        var calendar = Calendar(identifier: .gregorian); calendar.timeZone = TimeZone(secondsFromGMT: 0)!
        let result = Self(year: values[0], month: values[1], day: values[2])
        guard let date = result.date(calendar: calendar), Self.today(date, calendar: calendar) == result else { return nil }
        return result
    }
    static func precision(_ raw: String?) -> ReleaseDatePrecision {
        if parse(raw) != nil { return .day }
        if let raw, raw.range(of: "^[0-9]{4}-[0-9]{2}$", options: .regularExpression) != nil, parse(raw + "-01") != nil { return .month }
        return .unknown
    }
}
struct ReleaseObservation: Identifiable, Codable, Sendable {
    let key: String
    let workKey: String
    let book: SourceBook
    let market: String
    var date: String?
    var precision: ReleaseDatePrecision
    var explicitFollow: Bool
    let checkedAt: Date
    let reason: String
    var available = false
    var id: String { key }
    var day: ReleaseDay? { precision == .day ? ReleaseDay.parse(date) : nil }
    var event: String { key + ":day:" + (date ?? "unknown") }
    var workEvent: String { workKey + ":" + market + ":day:" + (date ?? "unknown") }
}
enum ReleaseEvidence {
    struct Saved: Sendable { let book: SourceBook; let listened: Bool }
    static func hasRecordingEvidence(_ book: SourceBook, market: AudibleMarket) -> Bool {
        guard book.sourceID == "audible", book.sourceMarketplace == nil || book.sourceMarketplace == market.id,
              book.bookID.range(of: "^[A-Za-z0-9]{10}$", options: .regularExpression) != nil,
              let raw = book.sourceURL, let url = URL(string: raw),
              (try? DownloadURLPolicy.publicHTTPS(url)) != nil,
              url.host == "www.audible." + market.domain,
              url.pathComponents.contains(where: { $0.caseInsensitiveCompare(book.bookID) == .orderedSame }) else { return false }
        return true
    }
    static func matches(_ book: SourceBook, follow: LibraryFollow) -> Bool {
        if follow.kind == "author" { return LibraryPresentation.authors(book.author).contains(LibraryProjection.normalize(follow.name)) }
        if follow.kind == "series" { return SearchRanking.shared.seriesName(series: book.series) == SearchRanking.shared.seriesName(series: follow.name) }
        return false
    }
    static func observations(candidates: [SourceBook], saved: [Saved], follows: [LibraryFollow], market: AudibleMarket, now: Date = Date()) -> [ReleaseObservation] {
        let scopedSeries = Dictionary(follows.filter { $0.kind == "series" }.map { follow -> (String, Set<String>) in
            let name = SearchRanking.shared.seriesName(series: follow.name)
            let local = Set(saved.map(\.book).filter { SearchRanking.shared.seriesName(series: $0.series) == name }.map { LibraryPresentation.seriesKey($0) }.filter { !$0.isEmpty })
            let observed = Set(candidates.filter { SearchRanking.shared.seriesName(series: $0.series) == name }.map { LibraryPresentation.seriesKey($0) }.filter { !$0.isEmpty })
            return (follow.id, local.isEmpty ? (observed.count == 1 ? observed : []) : local)
        }, uniquingKeysWith: { first, _ in first })
        let listened = Set(saved.filter(\.listened).flatMap { LibraryPresentation.authors($0.book.author) }).subtracting(["unknown author"])
        var seen = Set<String>()
        return candidates.compactMap { book in
            guard hasRecordingEvidence(book, market: market), seen.insert(book.id).inserted else { return nil }
            let follow = follows.first { follow in
                matches(book, follow: follow) && (follow.kind != "series" || scopedSeries[follow.id]?.contains(LibraryPresentation.seriesKey(book)) == true)
            }
            guard follow != nil || !Set(LibraryPresentation.authors(book.author)).isDisjoint(with: listened) else { return nil }
            // Safe portable metadata never carries download URLs or local authority.
            guard let json = try? book.portableFeedbackJSON(), var clean = SourceBook.decodePortableCatalogJSON(json) else { return nil }
            clean.sourceURL = book.sourceURL.flatMap { raw in var c = URLComponents(string: raw); c?.query = nil; c?.fragment = nil; return c?.url?.absoluteString }
            clean.sourceMarketplace = market.id
            return ReleaseObservation(key: book.sourceID + ":" + book.bookID + ":" + market.id, workKey: book.workKey, book: clean, market: market.id, date: book.releaseDate, precision: ReleaseDay.precision(book.releaseDate), explicitFollow: follow != nil, checkedAt: now, reason: follow.map { "Following " + $0.name } ?? "An author you listened to")
        }
    }
}
struct ReleaseAgendaState: Codable {
    var entries: [ReleaseObservation] = []
    var suspended: [ReleaseObservation] = []
    var reminders = Set<String>()
    var hidden = Set<String>()
    var delivered = Set<String>()
    var accepted: [String: Date] = [:]
    var revealed = Set<String>()
    var eligible = Set<String>()
    var followBaseline = Set<String>()
    var initialized = false
    enum CodingKeys: String, CodingKey { case entries, suspended, reminders, hidden, delivered, revealed, eligible, followBaseline, accepted, initialized }
    init() {}
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        entries = try c.decodeIfPresent([ReleaseObservation].self, forKey: .entries) ?? []
        suspended = try c.decodeIfPresent([ReleaseObservation].self, forKey: .suspended) ?? []
        reminders = try c.decodeIfPresent(Set<String>.self, forKey: .reminders) ?? []
        hidden = try c.decodeIfPresent(Set<String>.self, forKey: .hidden) ?? []
        delivered = try c.decodeIfPresent(Set<String>.self, forKey: .delivered) ?? []
        revealed = try c.decodeIfPresent(Set<String>.self, forKey: .revealed) ?? []
        eligible = try c.decodeIfPresent(Set<String>.self, forKey: .eligible) ?? []
        followBaseline = try c.decodeIfPresent(Set<String>.self, forKey: .followBaseline) ?? []
        accepted = try c.decodeIfPresent([String: Date].self, forKey: .accepted) ?? [:]
        initialized = try c.decodeIfPresent(Bool.self, forKey: .initialized) ?? false
    }
    mutating func observe(_ incoming: [ReleaseObservation], follows: [LibraryFollow], today: ReleaseDay) {
        guard initialized || !incoming.isEmpty else { return }
        let currentFollows = Set(follows.map(\.id)), newFollows = currentFollows.subtracting(followBaseline)
        for entry in incoming {
            let newFollow = follows.contains { newFollows.contains($0.id) && ReleaseEvidence.matches(entry.book, follow: $0) }
            let baseline = !initialized || newFollow
            if baseline, let day = entry.day, day <= today { revealed.insert(entry.event) }
            if entry.explicitFollow, let day = entry.day, !baseline || day > today { eligible.insert(entry.event) }
        }
        let keys = Set(incoming.map(\.key))
        // A partial/empty source refresh is not proof that a previously observed recording vanished.
        entries = Array((incoming + entries.filter { !keys.contains($0.key) }).prefix(2000)).map { entry in
            var entry = entry
            if entry.explicitFollow, !follows.contains(where: { ReleaseEvidence.matches(entry.book, follow: $0) }) { entry.explicitFollow = false }
            return entry
        }
        initialized = true; followBaseline = currentFollows
    }
    mutating func reconcile(enabled: Set<String>, market: String) {
        let all = entries + suspended
        var seen = Set<String>()
        entries = all.filter { $0.market == market && enabled.contains($0.book.sourceID) && seen.insert($0.key).inserted }
        let active = Set(entries.map(\.key)); seen = []
        suspended = all.filter { !active.contains($0.key) && seen.insert($0.key).inserted }
    }
    func pendingReveal(today: ReleaseDay, calendar: Calendar = ReleaseDay.localCalendar) -> [ReleaseObservation] {
        let earliest = today.date(calendar: calendar).flatMap { calendar.date(byAdding: .day, value: -7, to: $0) }.map { ReleaseDay.today($0, calendar: calendar) } ?? today
        var works = Set<String>()
        return Array(entries.filter { entry in
            guard !hidden.contains(entry.key), eligible.contains(entry.event), !revealed.contains(entry.event), !revealed.contains(entry.workEvent), entry.explicitFollow || reminders.contains(entry.key), let day = entry.day else { return false }
            return day <= today && day >= earliest && works.insert(entry.workKey).inserted
        }.prefix(20))
    }
}
