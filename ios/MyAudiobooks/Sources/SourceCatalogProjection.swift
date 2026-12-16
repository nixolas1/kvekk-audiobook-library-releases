import Foundation
import SharedCore

/// Immutable ranking snapshot; never bridge/rank the catalog from a SwiftUI body.
enum SourceCatalogProjection {
    static func make(books: [SourceBook], query: String, metadata: Set<String>, browsing: Bool = false, order: SourceOrder = SourceOrder()) -> [SourceGroup] {
        var unique: [String: SourceBook] = [:]
        for book in books where !NativeSourceProviders.isHidden(book.sourceID) && unique[book.id] == nil { unique[book.id] = book }
        var seen = Set<String>()
        let ranked = browsing ? books.filter { seen.insert($0.id).inserted }.map(\.shared) : CatalogRules().rank(query: query, books: unique.values.map(\.shared))
        var keys: [String] = []; var grouped: [String: [SourceBook]] = [:]
        for result in ranked {
            guard let book = unique[result.sourceId + ":" + result.id] else { continue }
            let key = book.workKey
            if grouped[key] == nil { keys.append(key) }
            grouped[key, default: []].append(book)
        }
        return keys.flatMap { key -> [SourceGroup] in
            let offers = order.sorted(grouped[key]!, id: { $0.sourceID }, metadata: { metadata.contains($0.sourceID) })
            let positions = Set(offers.compactMap { SearchRanking.shared.seriesPosition(series: $0.series)?.doubleValue })
            guard positions.count > 1 else { return [SourceGroup(id: key, offers: offers)] }
            let partitioned = Dictionary(grouping: offers, by: { SearchRanking.shared.seriesPosition(series: $0.series)?.doubleValue })
            return partitioned.keys.sorted { ($0 ?? -.greatestFiniteMagnitude) < ($1 ?? -.greatestFiniteMagnitude) }.map { position in
                SourceGroup(id: key + (position.map { "#" + String($0) } ?? ""), offers: partitioned[position]!)
            }
        }
    }
}
