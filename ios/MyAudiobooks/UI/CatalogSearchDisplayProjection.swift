import Foundation
import SharedCore

struct CatalogSearchLocalSnapshot: Sendable {
    let id: String
    let book: SourceBook
    var alias: SourceBook?
    var aliasID: String?

    @MainActor static func presented(in store: LibraryStore) -> [Self] {
        store.presentedLibraryBooks.map { book in
            let alias = store.libraryCompanions[book.id]
            return Self(id: book.id, book: book.sourceSeed, alias: alias?.sourceSeed, aliasID: alias?.id)
        }
    }

    var recordings: [SourceBook] { [book, alias].compactMap { $0 } }

    func matchesAny(_ ids: Set<String>) -> Bool {
        ids.contains(id) || aliasID.map(ids.contains) == true
    }
}

struct CatalogSearchSeries: Sendable {
    let seed: SourceBook
    let name: String
    let count: Int

    static func exactMatch(query: String, books: [SourceBook]) throws -> Self? {
        let normalized = LibraryProjection.normalize(query)
        guard !normalized.isEmpty else { return nil }
        var matched: [SourceBook] = []
        for book in books where book.series != nil {
            try Task.checkCancellation()
            if LibraryProjection.normalize(SeriesOverviewProjection.name(book)) == normalized { matched.append(book) }
        }
        guard let first = matched.first else { return nil }
        let name = SeriesOverviewProjection.name(first)
        let authors = Set(matched.map { LibraryPresentation.authors($0.author) })
        let seed: SourceBook
        if authors.count == 1, let author = authors.first, !author.isEmpty, !author.contains("unknown author") {
            seed = first
        } else {
            // The series overview recognizes an authorless series seed and
            // keeps each author's volumes separate.
            seed = SourceBook(sourceID: "discovery.series", bookID: normalized, title: name, author: "",
                              summary: "", coverURL: nil, series: name, narrator: nil, releaseDate: nil,
                              durationSeconds: 0, sizeBytes: 0, price: nil, availability: nil, tags: [])
        }
        let overview = SeriesOverviewProjection.make(seed: seed, candidates: matched, saved: [], reveal: true)
        guard !overview.works.isEmpty else { return nil }
        return Self(seed: seed, name: name, count: overview.works.count)
    }
}

struct CatalogSearchDisplayProjection: Sendable {
    let localIDs: [String]
    let groups: [SourceGroup]
    var cloudIDs = Set<String>()
    var series: CatalogSearchSeries?

    static func make(query: String, sort: String, groups: [SourceGroup], saved: [CatalogSearchLocalSnapshot],
                     suppressLocalIDs: Set<String>? = nil, connectedIDs: Set<String> = []) throws -> Self {
        let normalized = CatalogRules().normalize(text: query)
        var local: [CatalogSearchLocalSnapshot] = []
        if !normalized.isEmpty {
            for row in saved {
                try Task.checkCancellation()
                if row.recordings.contains(where: { book in
                    CatalogRules().normalize(text: book.title + " " + book.author + " " + (book.series ?? "")).contains(normalized)
                }) { local.append(row) }
            }
        }
        let cloudIDs = Set(local.filter { $0.matchesAny(connectedIDs) }.map(\.id))
        let suppress = suppressLocalIDs.map { ids in local.filter { $0.matchesAny(ids) || cloudIDs.contains($0.id) } } ?? local
        let recordings = suppress.flatMap(\.recordings)
        var visible: [SourceGroup] = []
        for group in groups {
            try Task.checkCancellation()
            if !recordings.contains(where: { saved in group.offers.contains { $0.matchesDetailOffer(saved) } }) { visible.append(group) }
        }
        func sorted<T>(_ values: [T], book: (T) -> SourceBook) -> [T] {
            guard sort != "best" else { return values }
            let keys = values.map { value -> (T, String, Double, String) in
                let item = book(value)
                return (value, sort == "series" ? SearchRanking.shared.seriesName(series: item.series) : "", sort == "series" ? SearchRanking.shared.seriesPosition(series: item.series)?.doubleValue ?? .greatestFiniteMagnitude : 0, item.title)
            }
            return keys.enumerated().sorted { a, b in
                let left = a.element, right = b.element
                if left.1.isEmpty != right.1.isEmpty { return !left.1.isEmpty }
                if left.1 != right.1 { return left.1.localizedStandardCompare(right.1) == .orderedAscending }
                if left.2 != right.2 { return left.2 < right.2 }
                let result = left.3.localizedStandardCompare(right.3)
                return result == .orderedSame ? a.offset < b.offset : result == .orderedAscending
            }.map { $0.element.0 }
        }
        let series = try CatalogSearchSeries.exactMatch(query: query, books: local.map(\.book) + groups.flatMap(\.offers))
        return Self(localIDs: sorted(local, book: { $0.book }).map(\.id),
                    groups: sorted(visible, book: { $0.offers.first(where: { $0.series?.isEmpty == false }) ?? $0.book }),
                    cloudIDs: cloudIDs, series: series)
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
