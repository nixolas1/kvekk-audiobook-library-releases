import Foundation
import SharedCore

struct DiscoverySavedSnapshot: Sendable { let id: String; let book: SourceBook; let finished: Bool }
struct DiscoverFeedProjection: Sendable {
    let next: [SourceBook]
    let releases: [SourceBook]
    let related: [SourceBook]
    let reasons: [String: String]
    let localIDs: [String: String]
    static func make(candidates: [SourceBook], saved: [DiscoverySavedSnapshot], feedback: [(SourceBook, String)], authors: [String], followedAuthors: [String], followedSeries: [String], hidden: Set<String>, metadataOnly: Set<String>) throws -> Self {
        let finished = Set(saved.filter(\.finished).map { $0.book.workKey })
        var seen = Set<String>()
        var visible: [SourceBook] = []
        for book in saved.map(\.book) + candidates {
            try Task.checkCancellation()
            let key = book.workKey
            if !hidden.contains(key), !finished.contains(key), seen.insert(key).inserted { visible.append(book) }
        }
        let grouped = Dictionary(grouping: visible.filter { !LibraryPresentation.seriesKey($0).isEmpty }, by: { LibraryPresentation.seriesKey($0) })
        var next: [SourceBook] = []
        for key in grouped.keys.sorted() {
            try Task.checkCancellation()
            let local = saved.filter { LibraryPresentation.seriesKey($0.book) == key }
            guard !local.isEmpty else { continue }
            let anchor = local.filter(\.finished).compactMap { SearchRanking.shared.seriesPosition(series: $0.book.series)?.doubleValue }.max() ?? 0
            let matching = (grouped[key] ?? []).filter { SearchRanking.shared.seriesPosition(series: $0.series)?.doubleValue == anchor + 1 }
            if matching.count == 1, let book = matching.first,
               !local.contains(where: { $0.finished && book.matchesDetailOffer($0.book) }),
               !book.title.localizedCaseInsensitiveContains("collection"), !book.title.localizedCaseInsensitiveContains("omnibus") { next.append(book) }
        }
        let releases = DiscoveryProjection.releases(visible.filter { !metadataOnly.contains($0.sourceID) }, authors: Set(authors.flatMap(LibraryPresentation.authors)))
        let seeds = saved.map(\.book), excluded = Set(seeds.map(\.workKey)).union(hidden)
        let ranked = DiscoveryRanking.rank(candidates.map { SourceGroup(id: $0.workKey, offers: [$0]) }, seeds: seeds, followedAuthors: followedAuthors, followedSeries: followedSeries, feedback: feedback, excluded: excluded, limit: 60)
        let used = Set((next + releases).map(\.workKey))
        let related = ranked.map { $0.group.book }.filter { !used.contains($0.workKey) }
        let workToLocal = Dictionary(saved.map { ($0.book.workKey, $0.id) }, uniquingKeysWith: { first, _ in first })
        let localIDs = Dictionary(visible.compactMap { book in workToLocal[book.workKey].map { (book.id, $0) } }, uniquingKeysWith: { first, _ in first })
        return Self(next: next, releases: releases, related: related, reasons: Dictionary(ranked.map { ($0.group.book.id, $0.reason) }, uniquingKeysWith: { first, _ in first }), localIDs: localIDs)
    }
}
