import Foundation
import SharedCore

struct GroupDiscoveryRecommendation {
    let group: SourceGroup
    let score: Double
    let reason: String
}

extension DiscoveryRanking {
    static func tokens(_ text: String) -> Set<String> {
        let stop: Set<String> = ["the", "and", "with", "from", "this", "that", "have", "book", "audiobook", "their", "about", "into", "they", "will", "for"]
        return Set(LibraryProjection.normalize(text).split(separator: " ").map(String.init).filter { $0.count > 3 && !stop.contains($0) })
    }
    static func rank(_ groups: [SourceGroup], seeds: [SourceBook], followedAuthors: [String], followedSeries: [String], feedback: [(SourceBook, String)], excluded: Set<String>, limit: Int = 20) -> [GroupDiscoveryRecommendation] {
        let authors = Set(followedAuthors.flatMap(LibraryProjection.authors))
        let series = Set(followedSeries.map { LibraryProjection.normalize(SearchRanking.shared.seriesName(series: $0)) })
        let liked = feedback.filter { $0.1 == "liked" }.map(\.0)
        let disliked = feedback.filter { ["disliked", "not-for-me"].contains($0.1) }.map(\.0)
        let ownership = DiscoveryOwnership(seeds)
        let blocked = excluded.union(feedback.filter { $0.1 != "liked" }.map { $0.0.workKey })
        let profiles = seeds + liked
        let words = profiles.map { tokens($0.summary + " " + $0.tags.joined(separator: " ")) }.reduce(into: Set<String>()) { $0.formUnion($1) }
        var unique: [String: GroupDiscoveryRecommendation] = [:]
        for group in groups where !group.offers.contains(where: { blocked.contains($0.workKey) || ownership.excludesRecommendation($0) }) {
            let book = group.book
            let names = Set(LibraryProjection.authors(book.author))
            let seriesName = LibraryProjection.normalize(SearchRanking.shared.seriesName(series: book.series))
            var score = 0.0; var reasons: [String] = []
            if !names.isDisjoint(with: authors) { score += 5; reasons.append("You follow this author") }
            if !seriesName.isEmpty && series.contains(seriesName) { score += 4; reasons.append("You follow this series") }
            if profiles.contains(where: { !names.isDisjoint(with: Set(LibraryProjection.authors($0.author))) }) { score += 2; reasons.append("From an author in your library or likes") }
            if profiles.contains(where: { !seriesName.isEmpty && LibraryProjection.normalize(SearchRanking.shared.seriesName(series: $0.series)) == seriesName }) { score += 2; reasons.append("Continues a series you know") }
            let candidateWords = tokens(book.summary + " " + book.tags.joined(separator: " "))
            let overlap = candidateWords.intersection(words).count
            if overlap > 0 { score += min(3, Double(overlap) / sqrt(Double(max(1, candidateWords.count)))); reasons.append("Shares subjects with your books") }
            if disliked.contains(where: { !names.isDisjoint(with: Set(LibraryProjection.authors($0.author))) }) { score -= 3 }
            guard score > 0 else { continue }
            let result = GroupDiscoveryRecommendation(group: group, score: score, reason: reasons.first ?? "Matches your listening interests")
            if score > (unique[book.workKey]?.score ?? -1) { unique[book.workKey] = result }
        }
        // Penalize repeated authors while choosing, keeping a strongly relevant result ahead of weak matches.
        var pool = Array(unique.values); var selected: [GroupDiscoveryRecommendation] = []; var counts: [String: Int] = [:]
        while !pool.isEmpty && selected.count < limit {
            pool.sort {
                let a = $0.score / Double(1 + (counts[LibraryProjection.authors($0.group.book.author).joined(separator: ";")] ?? 0))
                let b = $1.score / Double(1 + (counts[LibraryProjection.authors($1.group.book.author).joined(separator: ";")] ?? 0))
                return a == b ? $0.group.id < $1.group.id : a > b
            }
            let next = pool.removeFirst(); selected.append(next)
            counts[LibraryProjection.authors(next.group.book.author).joined(separator: ";"), default: 0] += 1
        }
        return selected
    }
}
