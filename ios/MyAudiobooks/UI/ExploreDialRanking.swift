import Foundation
import SharedCore

enum ExploreDistance: String, CaseIterable, Codable, Sendable { case close, stepOut, far
    var title: String { switch self { case .close: "Close"; case .stepOut: "A Step Out"; case .far: "Far" } }
}
struct ExploreDialPick: Identifiable, Sendable {
    let book: SourceBook
    let key: String
    let score: Double
    let reason: String
    var id: String { key }
}
/// Android ExploreDialRanking's distance/quality/bridge rules; all inputs are snapshots.
enum ExploreDialRanking {
    private static let bridges: [(String, Set<String>)] = [
        ("wit", ["wit", "witty", "humor", "humour", "comic", "comedy", "funny"]),
        ("satire", ["satire", "satirical", "absurd", "absurdist"]),
        ("myth", ["myth", "myths", "mythology", "folklore", "legend", "fable"]),
        ("narrative voice", ["lyrical", "narrator", "storytelling", "voice", "poetic"])
    ]
    static func quality(_ book: SourceBook) -> (score: Double, provider: String)? {
        func evidence(_ rating: Double?, _ count: Int?, _ provider: String) -> (Double, String)? {
            guard let rating, rating.isFinite, (0...5).contains(rating), let count, count > 0 else { return nil }
            let n = Double(count)
            return ((rating * n + 350) / (n + 100) / 5 * min(1, log(1 + n) / log(10001)), provider)
        }
        return [evidence(book.goodreadsRating, book.goodreadsRatingCount, "Goodreads"), evidence(book.audibleRating, book.audibleRatingCount, "Audible")].compactMap { $0 }.max { $0.0 < $1.0 }.map { ($0.0, $0.1) }
    }
    private static func affinities(_ book: SourceBook) -> Set<String> {
        let words = Set(LibraryProjection.normalize(String(book.summary.prefix(20_000)) + " " + book.tags.joined(separator: " ")).split(separator: " ").map(String.init).filter { $0.count >= 4 })
        return Set(bridges.filter { !words.isDisjoint(with: $0.1) }.map(\.0))
    }
    private static func genres(_ book: SourceBook) -> Set<String> { Set((DiscoveryRanking.topics([book]) + book.tags).map(LibraryProjection.normalize)) }
    static func rank(candidates: [SourceBook], saved: [SourceBook], follows: [LibraryFollow], taste: [DiscoveryTaste], interested: [SourceBook], distance: ExploreDistance, freshGenre: String? = nil, trustedGenre: Bool = false, community: SeriesPicksEngine? = nil, tiers: [String: Int] = [:]) -> [ExploreDialPick] {
        let excluded = Set(saved.map(\.workKey) + interested.map(\.workKey) + taste.filter { $0.verdict != "liked" }.map { $0.book.workKey })
        let positive = taste.filter { $0.verdict == "liked" }.map(\.book)
        var seedSeen = Set<String>()
        let seeds = (positive + interested + saved).filter { seed in !taste.contains(where: { $0.verdict != "liked" && $0.book.workKey == seed.workKey }) && seedSeen.insert(seed.workKey).inserted }
        let personal = DiscoveryRanking.rank(candidates: candidates, seeds: seeds, owned: saved, follows: follows, taste: taste + interested.map { DiscoveryTaste(book: $0, verdict: "liked") })
        let communityScores = Dictionary((community?.recommend(ranks: tiers) ?? []).map { ($0.id, $0.score) }, uniquingKeysWith: { first, _ in first })
        let matches = Dictionary(personal.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        let familiar = Set(seeds.flatMap { LibraryPresentation.authors($0.author) })
        let counts = Dictionary(seeds.flatMap { genres($0) }.map { ($0, 1) }, uniquingKeysWith: +)
        let dominant = counts.sorted { $0.value != $1.value ? $0.value > $1.value : $0.key < $1.key }.first?.key
        var seen = Set<String>(), picks: [ExploreDialPick] = []
        for book in candidates {
            let key = book.workKey
            guard !excluded.contains(key), seen.insert(key).inserted else { continue }
            let quality = quality(book)
            let series = community?.match(sourceID: book.sourceID, sourceBookID: book.bookID, series: book.series, author: book.author)
            let tierScore = series.flatMap { communityScores[$0.id] }
            let match = matches[key] ?? tierScore.map { DiscoveryRecommendation(book: book, score: $0, reasons: ["From your community series preferences"]) }
            if let freshGenre {
                guard trustedGenre || genres(book).contains(LibraryProjection.normalize(freshGenre)) else { continue }
                picks.append(ExploreDialPick(book: book, key: key, score: quality?.score ?? 0, reason: quality.map { freshGenre + " · supported by " + $0.provider + " ratings" } ?? freshGenre + " · ratings unavailable")); continue
            }
            let candidateAffinities = affinities(book)
            let affinity: (SourceBook, String)? = seeds.lazy.compactMap { seed in
                bridges.first(where: { affinities(seed).contains($0.0) && candidateAffinities.contains($0.0) }).map { (seed, $0.0) }
            }.first
            let known = !Set(LibraryPresentation.authors(book.author)).isDisjoint(with: familiar)
            let detour = !known && !seeds.isEmpty && (dominant == nil || !genres(book).contains(dominant!) || affinity != nil)
            let score: Double, reason: String
            switch distance {
            case .close:
                score = match?.score ?? quality?.score ?? 0
                reason = match?.reasons.first ?? quality.map { "Supported by " + $0.provider + " ratings" } ?? "Catalog pick · ratings unavailable"
            case .stepOut:
                if let affinity, !known { score = 3 + (quality?.score ?? 0) + (match?.score ?? 0) * 0.15; reason = "Shares " + affinity.1 + " with " + affinity.0.title }
                else { score = match.map { $0.score * 0.5 } ?? quality?.score ?? 0; reason = match?.reasons.first ?? quality.map { "A different writer · supported by " + $0.provider + " ratings" } ?? "Catalog pick · evidence limited" }
            case .far:
                guard detour, let quality, quality.score >= 0.45, affinity != nil || match != nil else { continue }
                score = quality.score * 10
                reason = affinity.map { $0.1.capitalized + " like " + $0.0.title + " · supported by " + quality.provider + " ratings" } ?? (match?.reasons.first ?? "A different writer") + " · supported by " + quality.provider + " ratings"
            }
            picks.append(ExploreDialPick(book: book, key: key, score: score, reason: reason))
        }
        return diversePages(picks.sorted { $0.score != $1.score ? $0.score > $1.score : $0.key < $1.key })
    }
    static func diversePages(_ ranked: [ExploreDialPick], size: Int = 6) -> [ExploreDialPick] {
        guard size > 0 else { return ranked }
        var remaining = ranked, result: [ExploreDialPick] = []
        while !remaining.isEmpty {
            var authors = Set<String>(), series = Set<String>()
            for _ in 0..<min(size, remaining.count) {
                let index = remaining.firstIndex { pick in
                    Set(LibraryPresentation.authors(pick.book.author)).subtracting(["unknown author"]).isDisjoint(with: authors) && (pick.book.series.map { !series.contains(SearchRanking.shared.seriesName(series: $0)) } ?? true)
                } ?? 0
                let pick = remaining.remove(at: index); result.append(pick)
                authors.formUnion(LibraryPresentation.authors(pick.book.author))
                if let name = pick.book.series { series.insert(SearchRanking.shared.seriesName(series: name)) }
            }
        }
        return result
    }
}
struct ExploreDialSession: Sendable {
    private var displayed: [ExploreDialPick] = []
    mutating func visible(ranked: [ExploreDialPick], excluded: Set<String>, limit: Int, hidden: Set<String> = []) -> [ExploreDialPick] {
        let visible = displayed.filter { !excluded.contains($0.id) && !hidden.contains($0.id) }
        if visible.count < limit {
            let keys = Set(displayed.map(\.id))
            displayed += ranked.filter { !keys.contains($0.id) && !excluded.contains($0.id) && !hidden.contains($0.id) }.prefix(limit - visible.count)
        }
        return Array(displayed.filter { !excluded.contains($0.id) && !hidden.contains($0.id) }.prefix(limit))
    }
}
