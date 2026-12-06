import Foundation
import SharedCore

struct DiscoveryTaste: Sendable {
    let book: SourceBook
    let verdict: String
    static func decode(_ rows: [[String: JSONValue]]) -> [DiscoveryTaste] {
        rows.compactMap { row in
            guard let verdict = row["verdict"]?.string, ["liked", "disliked", "hidden"].contains(verdict),
                  let json = row["bookJson"]?.string, json.utf8.count <= 256_000,
                  let data = json.data(using: .utf8), let value = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
                  let title = value["title"] as? String, !title.isEmpty,
                  let author = value["author"] as? String else { return nil }
            let book = SourceBook(sourceID: value["sourceId"] as? String ?? "feedback", bookID: value["id"] as? String ?? "",
                title: title, author: author, summary: value["description"] as? String ?? "", coverURL: value["coverUrl"] as? String,
                series: value["series"] as? String, narrator: value["narrator"] as? String, releaseDate: value["releaseDate"] as? String,
                durationSeconds: 0, sizeBytes: 0, price: nil, availability: nil, tags: value["tags"] as? [String] ?? [])
            return DiscoveryTaste(book: book, verdict: verdict)
        }
    }
}
struct DiscoveryRecommendation: Identifiable, Sendable {
    let book: SourceBook
    let score: Double
    let reasons: [String]
    var id: String { book.workKey }
}
/// Evidence-based local scoring, adapted from Android PersonalDiscovery and LocalRecommender.
enum DiscoveryRanking {
    private static let stop = Set("the and with that this from into their they when will have must more than only been them book books story author about which where what after before world life new one all his her she him its are was were but for not you your can has who now out get just first series novel audiobook unabridged edition best selling bestseller read readers also through against finds find everything something other every most while then each these those does much some both over under between without could would should never even being across back".split(separator: " ").map(String.init))
    private static func tokens(_ book: SourceBook) -> Set<String> {
        Set(CatalogRules().normalize(text: String(book.summary.prefix(20_000)) + " " + book.tags.joined(separator: " "))
            .split(separator: " ").map(String.init).filter { $0.count >= 3 && !stop.contains($0) })
    }
    private static func authors(_ book: SourceBook) -> Set<String> { Set(LibraryPresentation.authors(book.author)).subtracting(["unknown author"]) }
    private static func series(_ book: SourceBook) -> String { SearchRanking.shared.seriesName(series: book.series) }
    static func topics(_ seeds: [SourceBook]) -> [String] {
        let lexicon: [(String, Set<String>)] = [
            ("Science fiction", ["space", "galaxy", "spaceship", "planet", "alien", "robot", "interstellar"]),
            ("Fantasy", ["magic", "wizard", "dragon", "magical", "sorcerer", "kingdom"]),
            ("Mystery", ["detective", "murder", "investigation", "crime"]),
            ("History", ["historian", "historical", "empire", "century"]),
            ("Romance", ["romance", "romantic", "marriage"]), ("Thriller", ["thriller", "conspiracy", "espionage"])
        ]
        let all = Set(seeds.flatMap { tokens($0) })
        var scored: [(index: Int, topic: String, count: Int)] = []
        for (index, entry) in lexicon.enumerated() {
            let count = entry.1.intersection(all).count
            if count > 0 { scored.append((index: index, topic: entry.0, count: count)) }
        }
        scored.sort { left, right in
            if left.count != right.count { return left.count > right.count }
            return left.index < right.index
        }
        return scored.map { $0.topic }
    }
    static func rank(candidates: [SourceBook], seeds: [SourceBook], owned: [SourceBook], follows: [LibraryFollow], taste: [DiscoveryTaste], relatedTo seed: SourceBook? = nil) -> [DiscoveryRecommendation] {
        let excluded = Set(owned.map(\.workKey) + taste.filter { $0.verdict != "liked" }.map { $0.book.workKey } + [seed?.workKey].compactMap { $0 })
        let latest = Dictionary(taste.map { ($0.book.workKey, $0) }, uniquingKeysWith: { _, last in last }).values
        var authorAffinity: [String: Double] = [:], seriesAffinity: [String: Double] = [:], tagAffinity: [String: Double] = [:]
        for item in latest {
            let weight = item.verdict == "liked" ? 1.5 : item.verdict == "disliked" ? -1.5 : -2
            for author in authors(item.book) { authorAffinity[author, default: 0] += weight }
            let key = series(item.book); if !key.isEmpty { seriesAffinity[key, default: 0] += weight }
            let tags = Set(item.book.tags.map { CatalogRules().normalize(text: $0) })
            for tag in tags where !tag.isEmpty { tagAffinity[tag, default: 0] += weight / sqrt(Double(max(1, tags.count))) }
        }
        let followedAuthors = Set(follows.filter { $0.kind == "author" }.flatMap { LibraryPresentation.authors($0.name) })
        let followedSeries = Set(follows.filter { $0.kind == "series" }.map { SearchRanking.shared.seriesName(series: $0.name) })
        let liked = taste.filter { $0.verdict == "liked" }.map(\.book)
        let seedBooks = seed.map { [$0] } ?? Array((liked + seeds).prefix(12))
        let documents = candidates + seedBooks
        let texts = Dictionary(documents.map { ($0.workKey, tokens($0)) }, uniquingKeysWith: { first, second in first.union(second) })
        var frequencies: [String: Int] = [:]
        for words in texts.values { for word in words { frequencies[word, default: 0] += 1 } }
        func weight(_ word: String) -> Double { log(1 + Double(texts.count) / Double(1 + (frequencies[word] ?? 0))) }
        func similarity(_ a: Set<String>, _ b: Set<String>) -> Double {
            let shared = a.intersection(b); guard shared.count >= 2 else { return 0 }
            let norm = sqrt(a.reduce(0) { $0 + pow(weight($1), 2) } * b.reduce(0) { $0 + pow(weight($1), 2) })
            return norm > 0 ? shared.reduce(0) { $0 + pow(weight($1), 2) } / norm : 0
        }
        let familiar = Set(owned.flatMap { authors($0) })
        var seen = Set<String>(), picks: [DiscoveryRecommendation] = []
        for candidate in candidates where !excluded.contains(candidate.workKey) && seen.insert(candidate.workKey).inserted {
            let credited = authors(candidate), seriesKey = series(candidate)
            var score = 0.0, reasons: [String] = []
            if seed == nil && !credited.isDisjoint(with: followedAuthors) { score += 5; reasons.append("You follow \(candidate.author)") }
            let affinity = credited.reduce(0) { $0 + (authorAffinity[$1] ?? 0) }
            score += affinity * 1.5
            if affinity > 0 { reasons.append("You liked other books by \(candidate.author)") }
            if !seriesKey.isEmpty {
                if seed == nil && followedSeries.contains(seriesKey) { score += 4; reasons.append("You follow this series") }
                let affinity = seriesAffinity[seriesKey] ?? 0
                score += affinity * 1.2
                if affinity > 0 { reasons.append("Same series as a book you liked") }
            }
            let tagScore = Set(candidate.tags.map { CatalogRules().normalize(text: $0) }).reduce(0) { $0 + (tagAffinity[$1] ?? 0) * 0.6 }
            score += min(3, max(-3, tagScore))
            let best = seedBooks.map { ($0, similarity(texts[candidate.workKey] ?? [], texts[$0.workKey] ?? [])) }.max { $0.1 < $1.1 }
            if let best, best.1 >= 0.12 { score += best.1 * 6; reasons.append("Related to \(best.0.title)") }
            if let seed, !credited.isDisjoint(with: authors(seed)) { score += 2; reasons.append("Also by \(seed.author)") }
            else if seed == nil && !credited.isDisjoint(with: familiar) { score += 1; reasons.append("An author in your library") }
            guard score > 0 else { continue }
            if reasons.isEmpty && tagScore > 0 { reasons.append("Story tags from books you liked") }
            guard !reasons.isEmpty else { continue }
            picks.append(DiscoveryRecommendation(book: candidate, score: score, reasons: Array(reasons.prefix(2))))
        }
        var authorCounts: [String: Int] = [:], usedSeries = Set<String>()
        return picks.sorted { $0.score == $1.score ? $0.id < $1.id : $0.score > $1.score }.filter { pick in
            let author = authors(pick.book).sorted().joined(separator: ";"), key = LibraryPresentation.seriesKey(pick.book)
            guard (authorCounts[author] ?? 0) < 2, key.isEmpty || !usedSeries.contains(key) else { return false }
            authorCounts[author, default: 0] += 1; if !key.isEmpty { usedSeries.insert(key) }; return true
        }.prefix(30).map { $0 }
    }
}
