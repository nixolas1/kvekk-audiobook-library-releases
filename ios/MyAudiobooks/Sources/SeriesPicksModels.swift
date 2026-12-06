import Foundation

struct SeriesCatalog: Codable, Sendable {
    let builtAt: String
    let upstreamVersion: String
    let works: [RankableSeries]
    let lists: [[String: Int]]
}
struct RankableSeries: Codable, Identifiable, Sendable {
    let id: String
    let title: String
    let authors: [String]
    var asins: Set<String> = []
    var tags: Set<String> = []
    var core = true
    var quality: Double? = nil
    var status = "unknown"
}
struct SeriesPick: Identifiable, Sendable {
    let series: RankableSeries
    let score: Double
    let reasons: [String]
    var id: String { series.id }
}

/// Pinned Loot Table MIT snapshot, retaining only series-ranking metadata.
enum LootTableImport {
    static let version = "0.1.6"
    static let commit = "3c2869cb79969c79160fd4c48244dd0ca38534cd"
    static let url = URL(string: "https://raw.githubusercontent.com/Feanaroo/loot-table/\(commit)/public/data.json")!
    static let sha256 = "8afd7dc8e30410f641830398906e04f17e94df28ee66499ee17ee1ba77cf5c31"
    static let maximumBytes = 6_000_000
    static func parse(_ data: Data) throws -> SeriesCatalog {
        guard data.count <= maximumBytes,
              let source = try JSONSerialization.jsonObject(with: data) as? [String: Any],
              source["format"] as? Int == 1, let entries = source["works"] as? [[String: Any]], !entries.isEmpty,
              entries.count <= 30_000, let tags = source["tags"] as? [String: [String: [String]]],
              let books = source["books"] as? [String: [[Any]]], let rawLists = source["lists"] as? [[[Any]]], rawLists.count <= 30_000,
              let quality = source["quality"] as? [String: Double], let builtAt = source["builtAt"] as? String else {
            throw SourceError.invalid("Unsupported series catalog.")
        }
        struct Edition { let key: String; let id: String; let title: String; let authors: [String]; let asin: String; let core: Bool; let mentions: Int }
        var editions: [Edition] = [], keys = Set<String>()
        for row in entries {
            guard let key = row["key"] as? String, let id = row["ident"] as? String, !key.isEmpty, !id.isEmpty,
                  key.count <= 500, id.count <= 500, keys.insert(key).inserted,
                  let title = row["title"] as? String, !title.isEmpty, title.count <= 1000,
                  let authors = row["authors"] as? [String], authors.count <= 100,
                  let core = row["core"] as? Bool else { throw SourceError.invalid("Invalid series metadata.") }
            editions.append(Edition(key: key, id: id, title: title, authors: authors, asin: row["firstAsin"] as? String ?? "", core: core, mentions: row["mentions"] as? Int ?? 0))
        }
        let status = source["status"] as? [String: [String]] ?? [:]
        let grouped = Dictionary(grouping: editions, by: \.id)
        let works = try grouped.keys.sorted().map { id -> RankableSeries in
            let rows = grouped[id]!
            let first = rows.sorted { $0.mentions != $1.mentions ? $0.mentions > $1.mentions : $0.key < $1.key }[0]
            var asins = Set(rows.map(\.asin).filter { !$0.isEmpty })
            for edition in rows {
                for row in books[edition.key] ?? [] {
                    guard let asin = row.first as? String else { throw SourceError.invalid("Invalid series audiobook reference.") }
                    if !asin.isEmpty { asins.insert(asin) }
                }
            }
            let value = quality[first.key]
            guard value?.isFinite ?? true else { throw SourceError.invalid("Invalid series quality.") }
            let tagSet = Set((tags[first.key] ?? [:]).flatMap { group, values in values.map { group + ":" + $0 } })
            return RankableSeries(id: id, title: first.title, authors: first.authors, asins: asins, tags: tagSet,
                                  core: first.core, quality: value, status: status[first.key]?.first ?? "unknown")
        }
        let ids = Dictionary(uniqueKeysWithValues: editions.map { ($0.key, $0.id) })
        let lists = try rawLists.map { rows -> [String: Int] in
            var ranks: [String: Int] = [:]
            for row in rows {
                guard row.count >= 2, let key = row[0] as? String, let id = ids[key],
                      let rank = row[1] as? Int, rank >= 0 else { throw SourceError.invalid("Invalid series tier list.") }
                ranks[id] = min(rank, ranks[id] ?? rank)
            }
            let positions = Dictionary(uniqueKeysWithValues: Set(ranks.values).sorted().enumerated().map { ($0.element, $0.offset) })
            return ranks.mapValues { positions[$0]! }
        }
        return SeriesCatalog(builtAt: builtAt, upstreamVersion: version, works: works, lists: lists)
    }
}
