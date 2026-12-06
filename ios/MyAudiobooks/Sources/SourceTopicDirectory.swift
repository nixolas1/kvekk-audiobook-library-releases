import Foundation
import SwiftSoup

struct SourceTopicReference: Identifiable, Hashable, Sendable {
    let sourceID: String
    let value: String
    let label: String
    var count: Int? = nil
    var kind = "tag"
    var id: String { sourceID + ":" + value }
}
actor SourceTopicDirectory {
    static let shared = SourceTopicDirectory()
    private var cache: [String: (Date, [SourceTopicReference])] = [:]
    private let transport: any SourceTransport
    init(transport: any SourceTransport = URLSessionSourceTransport()) { self.transport = transport }
    func topics(package: SourcePackage, market: AudibleMarket, library: LibbyLibrary, force: Bool = false) async throws -> [SourceTopicReference] {
        let key = package.id + package.version + market.id + library.key
        if !force, let cached = cache[key], Date().timeIntervalSince(cached.0) < 12 * 3600 { return cached.1 }
        let result = try await fetchTopics(package: package, market: market, library: library)
        try Task.checkCancellation()
        if cache.count > 32 { cache.removeAll() }
        cache[key] = (Date(), result)
        return result
    }
    private func fetchTopics(package: SourcePackage, market: AudibleMarket, library: LibbyLibrary) async throws -> [SourceTopicReference] {
        if package.id == AudibleCatalog.sourceID {
            return try await AudibleCatalogClient(transport: transport).categories(market: market).map { SourceTopicReference(sourceID: package.id, value: market.id + ":" + $0.id, label: $0.name, kind: "category") }
        }
        if LibbyCatalogAdapter.applies(package) {
            let url = URL(string: "https://thunder.api.overdrive.com/v2/libraries/\(library.key)/media?mediaTypes=audiobook&perPage=1")!
            return try Self.libbyTopics(await transport.fetch(url, hosts: package.hosts), sourceID: package.id, libraryKey: library.key)
        }
        if package.id == "audiobookbay", let base = URL(string: package.raw["baseUrl"].text ?? "") {
            let url = base.appending(path: "audio-books/tag/fantasy/")
            let data = try await transport.fetch(url, hosts: package.hosts)
            var topics = try Self.htmlTopics(data, sourceID: package.id, base: base)
            let books = try HTMLSourceRuntime.search(data, package: package, pageURL: url)
            for book in books.prefix(3) {
                try Task.checkCancellation()
                do {
                    let detail = try HTMLSourceRuntime.detailURL(book.bookID, package: package)
                    topics += try Self.htmlTopics(await transport.fetch(detail, hosts: package.hosts), sourceID: package.id, base: base)
                } catch is CancellationError { throw CancellationError() } catch { continue }
            }
            var seen = Set<String>(); return Array(topics.filter { seen.insert($0.id).inserted }.prefix(200))
        }
        return []
    }
    func books(topic: SourceTopicReference, package: SourcePackage, market: AudibleMarket, library: LibbyLibrary) async throws -> [SourceBook] {
        guard topic.sourceID == package.id else { throw SourceError.unknownSource }
        if package.id == AudibleCatalog.sourceID {
            let parts = topic.value.split(separator: ":", maxSplits: 1).map(String.init)
            guard parts.count == 2, parts[0] == market.id else { throw SourceError.invalid("Marketplace changed. Choose a category again.") }
            return try await AudibleCatalogClient(transport: transport).browse(categoryID: parts[1], market: market)
        }
        if LibbyCatalogAdapter.applies(package) {
            let parts = topic.value.split(separator: ":", maxSplits: 1).map(String.init)
            guard parts.count == 2, parts[0] == library.key, parts[1].range(of: "^[0-9]+$", options: .regularExpression) != nil else { throw SourceError.invalid("Library changed. Choose a subject again.") }
            let url = URL(string: "https://thunder.api.overdrive.com/v2/libraries/\(library.key)/media?mediaTypes=audiobook&perPage=24&subject=\(parts[1])")!
            let data = try await transport.fetch(url, hosts: package.hosts)
            let root = try JSONDecoder().decode(SourceJSON.self, from: data), block = package.raw["search"]
            let records = try root.select(block["resultsPath"].text ?? "items").flatMap { if case .array(let values) = $0 { return values }; return [$0] }
            return try records.prefix(300).compactMap { record in
                guard let book = try package.map(record, block: block) else { return nil }
                return SourceBook(sourceID: book.sourceID, bookID: library.key + ":" + book.bookID, title: book.title, author: book.author, summary: book.summary, coverURL: book.coverURL, series: book.series, narrator: book.narrator, releaseDate: book.releaseDate, durationSeconds: book.durationSeconds, sizeBytes: book.sizeBytes, price: book.price, availability: book.availability, tags: book.tags, language: book.language)
            }
        }
        if package.id == "audiobookbay", Self.validHTMLPath(topic.value), let base = URL(string: package.raw["baseUrl"].text ?? ""), let url = URL(string: topic.value, relativeTo: base)?.absoluteURL {
            _ = try SourceURLPolicy.validate(url, hosts: package.hosts)
            return try HTMLSourceRuntime.search(await transport.fetch(url, hosts: package.hosts), package: package, pageURL: url)
        }
        throw SourceError.invalid("This source does not support this topic. Use Search instead.")
    }
    static func libbyTopics(_ data: Data, sourceID: String, libraryKey: String) throws -> [SourceTopicReference] {
        guard let root = try JSONSerialization.jsonObject(with: data) as? [String: Any], let facets = root["facets"] as? [String: Any], let subjects = facets["subjects"] as? [String: Any], let items = subjects["items"] as? [[String: Any]] else { throw SourceError.invalid("Libby subjects changed.") }
        var seen = Set<String>()
        return Array(items.compactMap { row -> SourceTopicReference? in
            let id = (row["id"] as? String) ?? (row["id"] as? NSNumber)?.stringValue ?? ""
            guard id.range(of: "^[0-9]+$", options: .regularExpression) != nil, let label = row["name"] as? String, !label.isEmpty, seen.insert(id).inserted else { return nil }
            return SourceTopicReference(sourceID: sourceID, value: libraryKey + ":" + id, label: String(label.prefix(80)), count: row["totalItems"] as? Int, kind: "subject")
        }.prefix(200))
    }
    static func validHTMLPath(_ path: String) -> Bool { path.range(of: "^/audio-books/(tag|type)/[a-z0-9][a-z0-9-]{0,100}/$", options: .regularExpression) != nil }
    static func htmlTopics(_ data: Data, sourceID: String, base: URL) throws -> [SourceTopicReference] {
        guard data.count <= 4 * 1024 * 1024, let html = String(data: data, encoding: .utf8) else { throw SourceError.invalid("Topic page changed.") }
        let document = try SwiftSoup.parse(html, base.absoluteString)
        var seen = Set<String>()
        return try document.select("a[href], link[rel=canonical][href]").array().compactMap { link -> SourceTopicReference? in
            guard let url = URL(string: try link.attr("href"), relativeTo: base)?.absoluteURL,
                  let components = URLComponents(url: url, resolvingAgainstBaseURL: true),
                  url.host == base.host, url.query == nil,
                  validHTMLPath(components.percentEncodedPath), seen.insert(components.percentEncodedPath).inserted else { return nil }
            let path = components.percentEncodedPath
            let label = try link.text().trimmingCharacters(in: .whitespacesAndNewlines)
            guard !label.isEmpty else { return nil }
            return SourceTopicReference(sourceID: sourceID, value: path, label: String(label.prefix(80)), kind: path.contains("/type/") ? "category" : "tag")
        }.prefix(200).map { $0 }
    }
}
