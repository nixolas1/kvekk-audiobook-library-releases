import Foundation
import SharedCore

struct DiscoveryProjection {
    static func nextSeries(candidates: [SourceBook], saved: [LibraryBook]) -> [SourceBook] {
        let unique = Dictionary(candidates.map { ($0.workKey, $0) }, uniquingKeysWith: { first, _ in first })
        let grouped = Dictionary(grouping: unique.values.filter { !LibraryPresentation.seriesKey($0).isEmpty }, by: { LibraryPresentation.seriesKey($0) })
        return grouped.keys.sorted().compactMap { key in
            let local = saved.filter { LibraryPresentation.seriesKey($0) == key }
            guard !local.isEmpty else { return nil }
            let anchor = local.filter(\.finished).compactMap { SearchRanking.shared.seriesPosition(series: $0.series)?.doubleValue }.max() ?? 0
            let expected = anchor + 1
            let matches = (grouped[key] ?? []).filter { SearchRanking.shared.seriesPosition(series: $0.series)?.doubleValue == expected }
            guard matches.count == 1, let next = matches.first,
                  !local.contains(where: { $0.finished && next.matchesDetailOffer($0.sourceSeed) }),
                  !next.title.localizedCaseInsensitiveContains("collection"), !next.title.localizedCaseInsensitiveContains("omnibus") else { return nil }
            return next
        }
    }
    static func releases(_ candidates: [SourceBook], authors: Set<String>, today: Date = Date()) -> [SourceBook] {
        let parser = ISO8601DateFormatter(); parser.formatOptions = [.withFullDate]
        let start = Calendar.current.startOfDay(for: today)
        let cutoff = Calendar.current.date(byAdding: .day, value: -90, to: start) ?? start
        return candidates.filter { book in
            guard !Set(LibraryPresentation.authors(book.author)).isDisjoint(with: authors),
                  let raw = book.releaseDate, let date = parser.date(from: String(raw.prefix(10))), date >= cutoff else { return false }
            return true
        }.sorted { a, b in
            let ad = parser.date(from: String((a.releaseDate ?? "").prefix(10))) ?? .distantPast
            let bd = parser.date(from: String((b.releaseDate ?? "").prefix(10))) ?? .distantPast
            let af = ad > start, bf = bd > start
            if af != bf { return af }
            return af ? ad < bd : ad > bd
        }
    }
    static func recommendations(_ candidates: [SourceBook], excluding finishedWorkKeys: Set<String>) -> [SourceBook] {
        candidates.filter { !finishedWorkKeys.contains($0.workKey) }
    }
    @MainActor static func finishedWorkKeys(_ store: LibraryStore) -> Set<String> {
        Set(store.books.filter(\.finished).map { $0.sourceSeed.workKey })
    }
    @MainActor static func hiddenKeys(_ store: LibraryStore) -> Set<String> {
        Set(store.discoveryFeedback.filter { $0["verdict"]?.string == "hidden" }.compactMap { $0["workKey"]?.string }).union(finishedWorkKeys(store))
    }
}
