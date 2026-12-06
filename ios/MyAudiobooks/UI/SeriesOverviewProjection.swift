import Foundation
import SharedCore

struct SeriesOverviewWork: Identifiable, Sendable {
    let id: String
    let position: Double?
    let editions: [SourceBook]
    let finished: Bool
    let localID: String?
    var preferred: SourceBook { editions[0] }
    var ambiguous: Bool { Set(editions.map(\.workKey)).count > 1 }
    var extra: Bool { position == nil || position!.rounded(.down) != position! }
}
struct SeriesOverviewProjection: Sendable {
    let works: [SeriesOverviewWork]
    let nextID: String?
    static func make(seed: SourceBook, candidates: [SourceBook], saved: [(book: SourceBook, id: String, finished: Bool, audio: Bool)]) -> Self {
        let identity = LibraryPresentation.seriesKey(seed)
        let name = SearchRanking.shared.seriesName(series: seed.series)
        var seen = Set<String>()
        let books = (saved.map(\.book) + candidates).filter {
            let same = LibraryPresentation.authors(seed.author).isEmpty ? SearchRanking.shared.seriesName(series: $0.series) == name : LibraryPresentation.seriesKey($0) == identity
            return same && seen.insert(AcquisitionStatusIndex.identity($0)).inserted
        }
        // Shared-core groups known positions across languages, while full author sets
        // keep unrelated series apart. Conflicting titles remain explicit editions.
        let authorGroups = Dictionary(grouping: books, by: { LibraryPresentation.seriesKey($0) })
        var works: [SeriesOverviewWork] = []
        for (authorKey, scoped) in authorGroups {
            let byID = Dictionary(scoped.map { ($0.sourceID + "|" + $0.bookID, $0) }, uniquingKeysWith: { first, _ in first })
            for group in SeriesEditionsKt.groupSeriesEditions(books: scoped.map(\.shared)) {
                let editions = group.editions.compactMap { byID[$0.sourceId + "|" + $0.id] }
                guard !editions.isEmpty else { continue }
                let local = saved.filter { value in editions.contains { $0.matchesDetailOffer(value.book) } }
                let playable = local.filter(\.audio)
                works.append(SeriesOverviewWork(id: authorKey + "|" + group.key, position: group.position?.doubleValue, editions: editions, finished: local.contains(where: \.finished), localID: playable.count == 1 ? playable[0].id : nil))
            }
        }
        works.sort {
            if $0.position != $1.position { return ($0.position ?? .greatestFiniteMagnitude) < ($1.position ?? .greatestFiniteMagnitude) }
            return $0.preferred.title < $1.preferred.title
        }
        let main = works.filter { !$0.extra }
        let last = main.filter { $0.finished && !$0.ambiguous }.compactMap(\.position).max() ?? 0
        let expected = last + 1
        let next = main.filter { $0.position == expected && !$0.finished }
        return Self(works: works, nextID: next.count == 1 && !next[0].ambiguous ? next[0].id : nil)
    }
}
