import Foundation
import SharedCore

enum ExploreDistance: String, CaseIterable, Codable, Sendable { case close, stepOut, far
    var title: String { switch self { case .close: "Close"; case .stepOut: "Step out"; case .far: "Far out" } }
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
    private static func genres(_ book: SourceBook) -> Set<String> { Set((DiscoveryRanking.topics([book]) + book.tags).map(LibraryProjection.normalize)).subtracting([""]) }
    static func rank(
        candidates: [SourceBook], saved: [SourceBook], follows: [LibraryFollow], taste: [DiscoveryTaste],
        interested: [SourceBook], distance: ExploreDistance, freshGenre: String? = nil,
        trustedGenre: Bool = false, community: SeriesPicksEngine? = nil, tiers: [String: Int] = [:],
        trustedGenreIDs: Set<String> = [], archived: Set<String> = [], privateMode: Bool = false
    ) -> [ExploreDialPick] {
        let ownership = DiscoveryOwnership(saved)
        let history = privateMode ? [] : saved
        let follows = privateMode ? [] : follows
        let interested = privateMode ? [] : interested
        let excluded = Set(taste.map { $0.book.workKey }).union(interested.map(\.workKey)).union(archived)
        let rejected = Set(taste.filter { $0.verdict != "liked" }.map { $0.book.workKey })
        let genre = freshGenre.map(LibraryProjection.normalize)
        var seen = Set<String>()
        var eligible: [SourceBook] = []
        for book in candidates {
            guard !Task.isCancelled else { return [] }
            let key = book.workKey
            guard !excluded.contains(key), !ownership.excludesRecommendation(book) else { continue }
            if let genre, !trustedGenre, !trustedGenreIDs.contains(book.id), !genres(book).contains(genre) { continue }
            if seen.insert(key).inserted { eligible.append(book) }
        }
        if let freshGenre {
            return sortedPages(eligible.map { book in
                let evidence = quality(book)
                let reason = evidence.map { "supported by " + $0.provider + " ratings" } ?? "ratings unavailable"
                return ExploreDialPick(book: book, key: book.workKey, score: evidence?.score ?? 0, reason: freshGenre + " · " + reason)
            })
        }

        let positive = taste.filter { $0.verdict == "liked" }.map(\.book)
        var seedSeen = Set<String>()
        let seeds = (positive + interested + history).filter { seed in
            let key = seed.workKey
            return !rejected.contains(key) && seedSeen.insert(key).inserted
        }
        let personal = DiscoveryRanking.rank(candidates: eligible, seeds: seeds, owned: history,
                                             follows: follows, taste: taste + interested.map { DiscoveryTaste(book: $0, verdict: "liked") })
        let community = privateMode ? nil : community
        let communityScores = Dictionary((community?.recommend(ranks: tiers) ?? []).map { ($0.id, $0.score) }, uniquingKeysWith: { first, _ in first })
        let matches = Dictionary(personal.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        let familiarAuthors = Set((seeds.map(\.author) + follows.filter { $0.kind == "author" }.map(\.name))
            .flatMap(LibraryPresentation.authors)).subtracting(["unknown author"])
        func seriesName(_ name: String?) -> String {
            LibraryProjection.normalize(SearchRanking.shared.seriesName(series: name))
        }
        let familiarSeries = Set((seeds.compactMap(\.series) + follows.filter { $0.kind == "series" }.map(\.name))
            .map { seriesName($0) }).subtracting([""])
        let counts = Dictionary(seeds.flatMap { genres($0) }.map { ($0, 1) }, uniquingKeysWith: +)
        let dominant = counts.sorted { $0.value != $1.value ? $0.value > $1.value : $0.key < $1.key }.first?.key
        // Preserve the earliest supporting seed and the declared bridge order without rescanning
        // an entire library for every catalog result.
        var supports: [String: (index: Int, title: String)] = [:]
        for (index, seed) in seeds.enumerated() {
            for name in affinities(seed) where supports[name] == nil { supports[name] = (index, seed.title) }
        }
        let hasSignals = !seeds.isEmpty || !follows.isEmpty
        var picks: [ExploreDialPick] = []
        for book in eligible {
            guard !Task.isCancelled else { return [] }
            let key = book.workKey
            let evidence = quality(book)
            let series = community?.match(sourceID: book.sourceID, sourceBookID: book.bookID, series: book.series, author: book.author)
            let tierScore = series.flatMap { communityScores[$0.id] }
            let match = matches[key] ?? tierScore.map { DiscoveryRecommendation(book: book, score: $0, reasons: ["From your community series preferences"]) }
            let known = !Set(LibraryPresentation.authors(book.author)).isDisjoint(with: familiarAuthors)
                || familiarSeries.contains(seriesName(book.series))
            let candidateAffinities = affinities(book)
            var affinity: (index: Int, title: String, name: String)?
            for (name, _) in bridges where candidateAffinities.contains(name) {
                if let support = supports[name], support.index < (affinity?.index ?? Int.max) {
                    affinity = (support.index, support.title, name)
                }
            }
            let lane: ExploreDistance
            if !hasSignals || known {
                lane = .close
            } else if affinity != nil || match != nil {
                let detour = !seeds.isEmpty && !(dominant.map { genres(book).contains($0) } ?? false)
                lane = detour && (evidence?.score ?? 0) >= 0.45 ? .far : .stepOut
            } else {
                continue
            }
            guard lane == distance else { continue }
            let score: Double, reason: String
            switch lane {
            case .close:
                score = match?.score ?? evidence?.score ?? 0
                reason = match?.reasons.first ?? evidence.map { "Supported by " + $0.provider + " ratings" }
                    ?? (hasSignals ? "A familiar writer or series" : "Catalog pick · ratings unavailable")
            case .stepOut:
                if let affinity {
                    score = 3 + (evidence?.score ?? 0) + (match?.score ?? 0) * 0.15
                    reason = "Shares " + affinity.name + " with " + affinity.title
                } else if let match, let first = match.reasons.first {
                    score = match.score * 0.5
                    reason = first
                } else { continue }
            case .far:
                guard let evidence else { continue }
                let bridge = affinity.map { $0.name.capitalized + " like " + $0.title } ?? match?.reasons.first
                guard let bridge else { continue }
                score = evidence.score * 10
                reason = bridge + " · supported by " + evidence.provider + " ratings"
            }
            picks.append(ExploreDialPick(book: book, key: key, score: score, reason: reason))
        }
        return sortedPages(picks)
    }
    private static func sortedPages(_ picks: [ExploreDialPick]) -> [ExploreDialPick] {
        diversePages(picks.sorted { $0.score != $1.score ? $0.score > $1.score : $0.key < $1.key })
    }
    static func diversePages(_ ranked: [ExploreDialPick], size: Int = 6) -> [ExploreDialPick] {
        guard size > 0 else { return ranked }
        let entries = ranked.map { pick in
            (authors: Set(LibraryPresentation.authors(pick.book.author)).subtracting(["unknown author"]),
             series: SearchRanking.shared.seriesName(series: pick.book.series))
        }
        var remaining = Array(ranked.indices), result: [ExploreDialPick] = []
        while !remaining.isEmpty {
            var authors = Set<String>(), series = Set<String>()
            for _ in 0..<min(size, remaining.count) {
                let index = remaining.firstIndex { i in
                    entries[i].authors.isDisjoint(with: authors) && !series.contains(entries[i].series)
                } ?? 0
                let i = remaining.remove(at: index)
                result.append(ranked[i])
                authors.formUnion(entries[i].authors)
                if !entries[i].series.isEmpty { series.insert(entries[i].series) }
            }
        }
        return result
    }
}

struct ExploreDialSession: Sendable {
    private var displayed: [ExploreDialPick] = []
    mutating func visible(ranked: [ExploreDialPick], excluded: Set<String>, limit: Int,
                          hidden: Set<String> = [], reconcile: Bool = false) -> [ExploreDialPick] {
        guard limit > 0 else { return [] }
        // A complete rerank can revoke a work or replace its recording. An incremental page
        // only appends new works and does not invalidate earlier pages.
        let current = reconcile ? Dictionary(ranked.lazy.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first }) : nil
        func allowed(_ pick: ExploreDialPick) -> Bool {
            !excluded.contains(pick.id) && !hidden.contains(pick.id) && (!reconcile || current?[pick.id] != nil)
        }
        if let current {
            displayed = displayed.map { current[$0.id] ?? $0 }
        }
        var visible = Array(displayed.lazy.filter(allowed).prefix(limit))
        guard visible.count < limit else { return visible }
        var keys = Set(displayed.map(\.id))
        for pick in ranked where allowed(pick) && keys.insert(pick.id).inserted {
            displayed.append(pick)
            visible.append(pick)
            if visible.count == limit { break }
        }
        return visible
    }
}
