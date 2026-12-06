import Foundation
import SharedCore

/// Native port of Android's local Loot Table scoring. See ThirdPartyNotices/LootTable-LICENSE.txt.
struct SeriesPicksEngine: Sendable {
    static let tiers = ["S", "A", "B", "C", "D", "F"]
    let catalog: SeriesCatalog
    let works: [String: RankableSeries]
    let appearances: [String: Int]
    private let idf: [String: Double]
    private let norms: [String: Double]
    private let community: [RankableSeries]
    init(catalog: SeriesCatalog) {
        self.catalog = catalog
        works = Dictionary(catalog.works.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        appearances = catalog.lists.reduce(into: [:]) { result, list in for id in list.keys { result[id, default: 0] += 1 } }
        community = catalog.works.filter { $0.quality != nil }.sorted { $0.quality != $1.quality ? $0.quality! > $1.quality! : $0.id < $1.id }
        let tagged = catalog.works.filter { !$0.tags.isEmpty }
        let frequencies = tagged.reduce(into: [String: Int]()) { result, work in for tag in work.tags { result[tag, default: 0] += 1 } }
        let weights = frequencies.mapValues { log(Double(tagged.count) / Double($0)) + 0.5 }
        idf = weights
        norms = Dictionary(uniqueKeysWithValues: tagged.map { work in (work.id, sqrt(work.tags.reduce(0) { $0 + pow(weights[$1]!, 2) })) })
    }
    private static func name(_ value: String) -> String { SearchRanking.shared.withoutLeadingArticle(normalized: CatalogRules().normalize(text: value)) }
    func similarity(_ a: RankableSeries, _ b: RankableSeries) -> Double {
        let norm = (norms[a.id] ?? 0) * (norms[b.id] ?? 0)
        guard norm > 0 else { return 0 }
        return a.tags.intersection(b.tags).reduce(0) { $0 + pow(idf[$1] ?? 0, 2) } / norm
    }
    var communityRows: [SeriesPick] {
        community.prefix(100).enumerated().map { SeriesPick(series: $0.element, score: 0, reasons: ["#\($0.offset + 1) in the community snapshot"]) }
    }
    func browse(ranks: [String: Int], query: String = "", libraryIDs: Set<String>? = nil, myTiers: Bool = false) -> [SeriesPick] {
        let needle = Self.name(query)
        var rows = catalog.works.enumerated().sorted {
            let a = appearances[$0.element.id] ?? 0, b = appearances[$1.element.id] ?? 0
            if a != b { return a > b }
            if $0.element.title != $1.element.title { return $0.element.title < $1.element.title }
            return $0.offset < $1.offset
        }.map(\.element).filter { work in
            (libraryIDs == nil || libraryIDs!.contains(work.id)) && (!myTiers || ranks[work.id] != nil) &&
                (needle.isEmpty || Self.name(work.title + " " + work.authors.joined(separator: " ")).contains(needle))
        }
        if myTiers {
            rows = rows.enumerated().sorted {
                let a = ranks[$0.element.id] ?? 6, b = ranks[$1.element.id] ?? 6
                return a == b ? $0.offset < $1.offset : a < b
            }.map(\.element)
        }
        return rows.map { SeriesPick(series: $0, score: 0, reasons: []) }
    }
    func match(sourceID: String?, sourceBookID: String?, series: String?, author: String) -> RankableSeries? {
        if ["audible", "audible.owned"].contains(sourceID ?? ""), let sourceBookID {
            let candidates = catalog.works.filter { $0.asins.contains(sourceBookID) }
            if candidates.count == 1 { return candidates[0] }
        }
        guard let series, !series.isEmpty else { return nil }
        // Series picks uses Android discoverySeries, whose accepted suffixes include
        // comma-delimited Book/Volume labels in addition to the catalog's # labels.
        let stripped = series.replacingOccurrences(of: #"\s*(?:#|,?\s+(?:book|vol\.?|volume)\s+)\d+(?:[.\d–, -]*\d)?[a-z]?$"#,
            with: "", options: [.regularExpression, .caseInsensitive]).trimmingCharacters(in: .whitespacesAndNewlines)
        let wanted = Self.name(stripped)
        guard !wanted.isEmpty else { return nil }
        let authors = Set(author.replacingOccurrences(of: "\\s*(?:,|&|\\band\\b|;)\\s*", with: ",", options: [.regularExpression, .caseInsensitive]).components(separatedBy: ",").map(Self.name).filter { !$0.isEmpty })
        let candidates = catalog.works.filter { Self.name($0.title) == wanted && $0.authors.contains { authors.contains(Self.name($0)) } }
        return candidates.count == 1 ? candidates[0] : nil
    }
    @MainActor func match(book: LibraryBook) -> RankableSeries? { match(sourceID: book.sourceID, sourceBookID: book.sourceBookID, series: book.series, author: book.author) }
    @MainActor func libraryIDs(books: [LibraryBook]) -> Set<String> { Set(books.compactMap { match(book: $0)?.id }) }
    @MainActor func listenedIDs(books: [LibraryBook]) -> Set<String> {
        Set(books.filter { $0.finished || $0.lastPlayedAt != nil || $0.positionSeconds > 0 || $0.trackIndex > 0 }.compactMap { match(book: $0)?.id })
    }
    func neighbourWeights(ranks: [String: Int]) -> [Int: Double] {
        var result: [Int: Double] = [:]
        for (index, list) in catalog.lists.enumerated() {
            let shared = list.keys.filter { ranks[$0].map { (0...5).contains($0) } == true }.sorted()
            var agree = 0, disagree = 0
            for a in shared.indices {
                for b in shared.indices where b > a {
                    let mine = ranks[shared[a]]! - ranks[shared[b]]!, theirs = list[shared[a]]! - list[shared[b]]!
                    if mine != 0 && theirs != 0 { if (mine > 0) == (theirs > 0) { agree += 1 } else { disagree += 1 } }
                }
            }
            let n = agree + disagree
            if n >= 3 && agree > disagree { result[index] = Double(agree - disagree) / Double(n + 10) }
        }
        return result
    }
    func recommend(ranks: [String: Int], listened: Set<String> = []) -> [SeriesPick] {
        let valid = ranks.filter { works[$0.key] != nil && (0...5).contains($0.value) }
        let neighbours = neighbourWeights(ranks: valid)
        var numerator: [String: Double] = [:], denominator: [String: Double] = [:], support: [String: Int] = [:]
        for (index, weight) in neighbours {
            let list = catalog.lists[index], occupied = Set(catalog.lists[index].values).sorted()
            guard occupied.count > 1 else { continue }
            let positions = Dictionary(uniqueKeysWithValues: occupied.enumerated().map { ($0.element, $0.offset) })
            for (id, rank) in list {
                numerator[id, default: 0] += weight * (1 - Double(positions[rank]!) / Double(positions.count - 1))
                denominator[id, default: 0] += weight; support[id, default: 0] += 1
            }
        }
        // Stable catalog order gives deterministic tie behavior for equally similar seeds.
        let liked = catalog.works.compactMap { work -> (RankableSeries, Double)? in
            guard let tier = valid[work.id], tier <= 2 else { return nil }
            return (work, [1.0, 0.8, 0.4][tier])
        }
        let disliked = catalog.works.compactMap { work -> (RankableSeries, Double)? in
            guard let tier = valid[work.id], tier >= 4 else { return nil }; return (work, tier == 5 ? 1 : 0.5)
        }
        let favouriteAuthors = Set(catalog.works.filter { valid[$0.id].map { $0 <= 1 } == true }.flatMap(\.authors))
        let maxLists = max(1, appearances.values.max() ?? 1)
        return catalog.works.compactMap { work -> SeriesPick? in
            guard work.core, valid[work.id] == nil, !listened.contains(work.id) else { return nil }
            guard work.quality != nil || !work.tags.isEmpty || work.authors.contains(where: favouriteAuthors.contains) || support[work.id] != nil else { return nil }
            var best: RankableSeries?, bestValue = 0.0
            for (seed, weight) in liked { let value = weight * similarity(work, seed); if best == nil || value > bestValue { best = seed; bestValue = value } }
            let negative = disliked.map { $0.1 * similarity(work, $0.0) }.max() ?? 0
            let sameAuthor = work.authors.first(where: favouriteAuthors.contains)
            let neighbour = numerator[work.id].map { ($0 + 0.25) / (denominator[work.id]! + 0.5) } ?? 0.5
            let content = bestValue - 0.5 * negative
            let score = 0.5 * (work.quality ?? 0) + 2 * (neighbour - 0.5) + 2 * content + (sameAuthor == nil ? 0 : 0.5) + 1.5 * log(1 + Double(appearances[work.id] ?? 0)) / log(1 + Double(maxLists))
            var reasons: [String] = []
            if let best, bestValue >= 0.35 {
                let tags = work.tags.intersection(best.tags).sorted { idf[$0] == idf[$1] ? $0 < $1 : (idf[$0] ?? 0) > (idf[$1] ?? 0) }.prefix(3).map { String($0.split(separator: ":", maxSplits: 1).last ?? Substring($0)) }
                reasons.append("Like \(best.title): \(tags.joined(separator: ", "))")
            }
            if let count = support[work.id] { reasons.append("\(count) community \(count == 1 ? "list agrees" : "lists agree") with your ranking and includes this series") }
            if let sameAuthor { reasons.append("\(sameAuthor) also wrote one of your S or A picks") }
            if let index = community.firstIndex(where: { $0.id == work.id }) { reasons.append("#\(index + 1) of \(community.count) in the community snapshot") }
            if reasons.isEmpty { reasons.append("Story tags and community popularity; rank more series to refine your picks") }
            return SeriesPick(series: work, score: score, reasons: reasons)
        }.sorted { $0.score == $1.score ? $0.id < $1.id : $0.score > $1.score }
    }
}
