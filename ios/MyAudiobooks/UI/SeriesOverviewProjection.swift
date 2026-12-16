import Foundation
import SharedCore

struct SeriesOverviewWork: Identifiable, Sendable {
    let id: String
    let position: Double?
    let editions: [SourceBook]
    let finished: Bool
    let localID: String?
    let title: String
    let extra: Bool
    var ambiguous = false
    var preferred: SourceBook { editions[0] }
}

struct SeriesOverviewProjection: Sendable {
    let works: [SeriesOverviewWork]
    let nextID: String?
    var hiddenByLanguage = 0

    var covers: [SourceBook] {
        var covers: [SourceBook] = []
        var seen = Set<String>()
        for work in works {
            for edition in work.editions {
                guard let url = edition.coverURL?.trimmingCharacters(in: .whitespacesAndNewlines),
                      !url.isEmpty, seen.insert(url).inserted else { continue }
                covers.append(edition)
                break
            }
            if covers.count == 5 { break }
        }
        return covers
    }

    static func name(_ book: SourceBook) -> String {
        SearchRanking.shared.seriesName(series: book.series).trimmingCharacters(in: .whitespacesAndNewlines)
    }

    static func matchesFollow(_ follow: LibraryFollow, name: String) -> Bool {
        follow.kind == "series" &&
            LibraryProjection.normalize(SearchRanking.shared.seriesName(series: follow.name)) == LibraryProjection.normalize(name)
    }

    private static func scope(_ book: SourceBook) -> String {
        LibraryProjection.seriesKey(series: book.series, author: book.author, id: book.id) ?? ""
    }

    static func isExtra(_ title: String, position: Double?) -> Bool {
        guard let position, position.isFinite, position > 0, position.rounded() == position else { return true }
        return title.range(of: #"\b(omnibus|collection|anthology|boxed|box set|stories|novella|short story)\b"#,
                           options: [.regularExpression, .caseInsensitive]) != nil
    }

    static func make(seed: SourceBook, candidates: [SourceBook],
                     saved: [(book: SourceBook, id: String, finished: Bool, audio: Bool)],
                     language: DiscoveryLanguageFilter = .init(), reveal: Bool = false) -> Self {
        let name = Self.name(seed)
        guard !name.isEmpty else { return Self(works: [], nextID: nil) }
        let identity = scope(seed)
        let unscoped = seed.sourceID == "discovery.series" && seed.author.isEmpty
        let normalizedName = LibraryProjection.normalize(name)
        func belongs(_ book: SourceBook) -> Bool {
            unscoped ? LibraryProjection.normalize(Self.name(book)) == normalizedName : scope(book) == identity
        }
        let members = saved.filter { belongs($0.book) }
        var seen = Set<String>()
        let savedBooks = members.map(\.book).filter { seen.insert(AcquisitionStatusIndex.identity($0)).inserted }
        let incoming = candidates.filter { belongs($0) && seen.insert(AcquisitionStatusIndex.identity($0)).inserted }
        let hidden = incoming.filter { !language.accepts($0) }.count
        let books = savedBooks + (reveal ? incoming : incoming.filter(language.accepts))
        let authorGroups = Dictionary(grouping: books, by: scope)
        var works: [SeriesOverviewWork] = []
        for (authorKey, scoped) in authorGroups {
            let byID = Dictionary(scoped.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
            let local = members.filter { scope($0.book) == authorKey }
            // Conflicting titles at the same position remain separate works. Shared-core also
            // recognizes verified series aliases without moving any facts between recordings.
            let clusters = SeriesWorkMergeKt.seriesWorkClusters(books: scoped.map(\.shared), seriesName: name)
            for cluster in clusters {
                let named = cluster.filter { SeriesWorkMergeKt.isNamedSeriesWork(book: $0, seriesName: name) }
                let sorted = SeriesEditionsKt.groupSeriesEditions(books: cluster).flatMap(\.editions)
                let preferred = SeriesEditionsKt.groupSeriesEditions(books: named.isEmpty ? cluster : named).first?.editions.first
                guard let preferred, let first = byID[preferred.sourceId + ":" + preferred.id] else { continue }
                let editions = [first] + sorted.compactMap { byID[$0.sourceId + ":" + $0.id] }.filter { $0.id != first.id }
                let position = editions.compactMap { SearchRanking.shared.seriesPosition(series: $0.series)?.doubleValue }.first
                let matching = local.filter { item in editions.contains { $0.matchesDetailOffer(item.book) } }
                let playable = matching.filter(\.audio)
                let title = SeriesWorkMergeKt.seriesWorkDisplayTitle(editions: cluster, seriesName: name)
                let key = authorKey + "|" + (position.map { String($0) } ?? "extra") + "|" + first.workKey
                works.append(SeriesOverviewWork(id: key, position: position, editions: editions,
                                                finished: matching.contains(where: \.finished),
                                                localID: playable.count == 1 ? playable[0].id : nil,
                                                title: title.isEmpty ? first.title : title,
                                                extra: isExtra(first.title, position: position)))
            }
        }
        works.sort {
            if $0.extra != $1.extra { return !$0.extra }
            if $0.position != $1.position { return ($0.position ?? .greatestFiniteMagnitude) < ($1.position ?? .greatestFiniteMagnitude) }
            if $0.title != $1.title { return $0.title.localizedStandardCompare($1.title) == .orderedAscending }
            return $0.id < $1.id
        }
        let positions = Dictionary(grouping: works.filter { !$0.extra }, by: \.position)
        for index in works.indices where !works[index].extra {
            works[index].ambiguous = (positions[works[index].position]?.count ?? 0) > 1
        }
        let main = works.filter { !$0.extra }
        let anchor = main.filter(\.finished).compactMap(\.position).max() ?? 0
        let next = main.first { $0.position == anchor + 1 && !$0.finished && !$0.ambiguous }
        let authors = Set(main.map { LibraryPresentation.authors($0.preferred.author) })
        let confirmed = authors.count == 1 && authors.first?.isEmpty == false &&
            authors.first?.contains("unknown author") == false && !main.contains { $0.position == anchor && $0.ambiguous }
        return Self(works: works, nextID: confirmed ? next?.id : nil, hiddenByLanguage: hidden)
    }
}

struct SeriesCoverFan {
    struct Placement: Equatable {
        let x: Double, y: Double, angle: Double, scale: Double, depth: Double
    }

    static func placement(index: Int, count: Int, spread: Double) -> Placement {
        let slot = Double(index) - Double(count - 1) / 2
        let offset = slot * max(0, min(1, spread))
        return Placement(x: offset * 39, y: abs(offset) * 9, angle: offset * 11,
                         scale: 1 - abs(offset) * 0.08, depth: -abs(slot))
    }

    /// This flag belongs to the visit, never to the lazy list header or a catalog revision.
    private(set) var opened = false
    mutating func open(count: Int) {
        if count > 1 { opened = true }
    }
    func spread(count: Int, reduceMotion: Bool) -> Double {
        count > 1 && (opened || reduceMotion) ? 1 : 0
    }
}
