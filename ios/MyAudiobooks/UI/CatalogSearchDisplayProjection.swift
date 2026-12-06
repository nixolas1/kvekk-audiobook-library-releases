import Foundation
import SharedCore

struct CatalogSearchLocalSnapshot: Sendable {
    let id: String
    let book: SourceBook
}
struct CatalogSearchDisplayProjection: Sendable {
    let localIDs: [String]
    let groups: [SourceGroup]
    static func make(query: String, sort: String, groups: [SourceGroup], saved: [CatalogSearchLocalSnapshot], suppressLocalIDs: Set<String>? = nil) throws -> Self {
        let normalized = CatalogRules().normalize(text: query)
        var local: [CatalogSearchLocalSnapshot] = []
        if !normalized.isEmpty {
            for row in saved {
                try Task.checkCancellation()
                if CatalogRules().normalize(text: row.book.title + " " + row.book.author + " " + (row.book.series ?? "")).contains(normalized) { local.append(row) }
            }
        }
        let suppress = suppressLocalIDs.map { ids in local.filter { ids.contains($0.id) } } ?? local
        var visible: [SourceGroup] = []
        for group in groups {
            try Task.checkCancellation()
            if !suppress.contains(where: { row in group.offers.contains { $0.id == row.book.id || $0.matchesDetailOffer(row.book) } }) { visible.append(group) }
        }
        func sorted<T>(_ values: [T], book: (T) -> SourceBook) -> [T] {
            guard sort != "best" else { return values }
            let keys = values.map { value -> (T, String, Double, String) in
                let item = book(value)
                return (value, sort == "series" ? SearchRanking.shared.seriesName(series: item.series) : "", sort == "series" ? SearchRanking.shared.seriesPosition(series: item.series)?.doubleValue ?? .greatestFiniteMagnitude : 0, item.title)
            }
            return keys.enumerated().sorted { a, b in
                let left = a.element, right = b.element
                if left.1 != right.1 { return left.1.localizedStandardCompare(right.1) == .orderedAscending }
                if left.2 != right.2 { return left.2 < right.2 }
                let result = left.3.localizedStandardCompare(right.3)
                return result == .orderedSame ? a.offset < b.offset : result == .orderedAscending
            }.map { $0.element.0 }
        }
        return Self(localIDs: sorted(local, book: { $0.book }).map(\.id), groups: sorted(visible, book: { $0.book }))
    }
}

struct SavedRecordingMatchProjection {
    static func uniqueID(for seed: SourceBook, in saved: [CatalogSearchLocalSnapshot]) throws -> String? {
        var found: String?
        for row in saved {
            try Task.checkCancellation()
            let matches: Bool
            if ["audible", "audible.catalog"].contains(seed.sourceID) {
                let host = seed.sourceURL.flatMap(URL.init(string:))?.host
                let market = AudibleMarket.all.first { host == "www.audible." + $0.domain }
                matches = market != nil && ["audible", "audible.owned"].contains(row.book.sourceID) && row.book.bookID == seed.bookID && row.book.sourceMarketplace == market?.id
            } else { matches = seed.matchesDetailOffer(row.book) }
            if matches { if found != nil { return nil }; found = row.id }
        }
        return found
    }
}
