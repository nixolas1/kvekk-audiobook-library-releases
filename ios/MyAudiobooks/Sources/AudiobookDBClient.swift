import Foundation
import SharedCore

struct AudiobookDBClient {
    let transport: any SourceTransport
    func search(_ query: String, package: SourcePackage) async throws -> [SourceBook] {
        var found: [String: SourceBook] = [:]; var firstError: Error?
        for variant in SearchRanking.shared.queryVariants(query: query).prefix(3) {
            do {
                let url = try package.template(package.raw["search"]["url"], variables: ["query"]).expand(["query": variant])
                for book in try Self.products(await transport.fetch(url, hosts: package.hosts)) { found[book.id] = book }
            } catch is CancellationError { throw CancellationError() }
            catch { if firstError == nil { firstError = error } }
            if found.values.contains(where: { SearchRanking.shared.score(query: query, book: $0.shared) >= 500 }) { break }
        }
        if found.isEmpty, let firstError { throw firstError }
        let ranked = SearchRanking.shared.rank(query: query, books: found.values.map(\.shared))
        return ranked.prefix(50).compactMap { found[$0.sourceId + ":" + $0.id] }
    }
    static func products(_ data: Data) throws -> [SourceBook] {
        guard data.count <= 8 * 1024 * 1024, let rows = try JSONSerialization.jsonObject(with: data) as? [[String: Any]] else { throw SourceError.invalid("AudiobookDB returned an unreadable catalog.") }
        return rows.prefix(300).compactMap { row in
            guard let id = row["id"] as? String, !id.isEmpty, let title = row["title"] as? String, !title.isEmpty else { return nil }
            let authors = (row["authors"] as? [[String: Any]] ?? []).compactMap { $0["name"] as? String }
            let series = row["series"] as? [String: Any]
            let seriesTitle = (series?["series"] as? [String: Any])?["title"] as? String
            let position = (series?["position"] as? [String: Any])?["label"] as? String ?? (series?["ordinal"]).map { String(describing: $0) }
            let cover = ((row["image"] as? [String: Any])?["url"] as? String).flatMap(URL.init(string:)).flatMap { try? SourceURLPolicy.validate($0, hosts: ["cdn.audiobookdb.org"]).absoluteString }
            let tags = ["genres", "tags"].flatMap { (row[$0] as? [[String: Any]] ?? []).compactMap { $0["title"] as? String } }
            return SourceBook(sourceID: "audiobookdb", bookID: id, title: sourceText(title, limit: 500), author: sourceText(authors.joined(separator: ", "), limit: 500), summary: sourceText(row["description"] as? String ?? "", limit: 20000), coverURL: cover,
                series: seriesTitle.map { $0 + (position.map { " #" + $0 } ?? "") }, narrator: nil, releaseDate: nil, durationSeconds: 0, sizeBytes: 0, price: nil, availability: nil, tags: Array(Set(tags)).sorted())
        }
    }
}
