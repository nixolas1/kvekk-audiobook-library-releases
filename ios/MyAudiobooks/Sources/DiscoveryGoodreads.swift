import Foundation
import SwiftSoup
import CryptoKit

private final class GoodreadsNoRedirect: NSObject, URLSessionTaskDelegate, @unchecked Sendable {
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) { completionHandler(nil) }
}

struct GoodreadsRelatedResult: Codable {
    let books: [SourceBook]
    let checkedAt: Date
    var stale = false
    var warning: String? = nil
}

/// Public metadata adapter, matching Android's Goodreads getSimilarBooks relationship.
actor DiscoveryGoodreads {
    static let shared = DiscoveryGoodreads()
    private var configuration: (URL, String)?
    private var retryAt = Date.distantPast
    private var cache: [String: GoodreadsRelatedResult] = [:]
    private let delegate = GoodreadsNoRedirect()
    private lazy var session = URLSession(configuration: .ephemeral, delegate: delegate, delegateQueue: nil)
    private func fetch(_ url: URL, body: Data? = nil, key: String? = nil) async throws -> Data {
        var request = URLRequest(url: url); request.timeoutInterval = 25
        request.setValue("MyAudiobooks/GoodreadsMetadata", forHTTPHeaderField: "User-Agent")
        if let body { request.httpMethod = "POST"; request.httpBody = body; request.setValue("application/json", forHTTPHeaderField: "Content-Type") }
        if let key { request.setValue(key, forHTTPHeaderField: "x-api-key") }
        let (data, response) = try await session.data(for: request)
        guard let response = response as? HTTPURLResponse else { throw SourceError.invalid("Goodreads is unavailable.") }
        if response.statusCode == 429 { retryAt = Date().addingTimeInterval(min(86400, max(60, Double(response.value(forHTTPHeaderField: "Retry-After") ?? "300") ?? 300))); throw SourceError.invalid("Goodreads is rate limited. Try again later.") }
        if response.statusCode == 401 || response.statusCode == 403 { configuration = nil }
        guard response.statusCode == 200, data.count <= 4 * 1024 * 1024 else { throw SourceError.invalid("Goodreads recommendations are unavailable. Try again later.") }
        return data
    }
    private func config() async throws -> (URL, String) {
        if let configuration { return configuration }
        let html = try await fetch(URL(string: "https://www.goodreads.com/giveaway")!)
        let document = try SwiftSoup.parseHTML(String(decoding: html, as: UTF8.self))
        guard let script = try document.select("script#__NEXT_DATA__").first(),
              let root = try JSONSerialization.jsonObject(with: Data(script.data().utf8)) as? [String: Any],
              let props = root["props"] as? [String: Any], let page = props["pageProps"] as? [String: Any], let key = page["apiKey"] as? String else { throw SourceError.invalid("Goodreads public configuration is unavailable.") }
        let paths = try document.select("script[src]").array().map { try $0.attr("src") }
        guard let path = paths.first(where: { $0.range(of: #"^/_next/static/chunks/pages/_app-[a-zA-Z0-9]+\.js$"#, options: .regularExpression) != nil }) else { throw SourceError.invalid("Goodreads public configuration changed.") }
        let bundle = String(decoding: try await fetch(URL(string: "https://www.goodreads.com" + path)!), as: UTF8.self)
        let pattern = #""endpoint":"(https://[a-z0-9]+\.appsync-api\.[a-z]{2}-[a-z]+-[0-9]+\.amazonaws\.com/graphql)""#
        let regex = try NSRegularExpression(pattern: pattern)
        for match in regex.matches(in: bundle, range: NSRange(bundle.startIndex..., in: bundle)) {
            guard let range = Range(match.range(at: 1), in: bundle), let after = Range(match.range, in: bundle) else { continue }
            let suffix = bundle[after.upperBound...].components(separatedBy: "\"endpoint\"").first ?? ""
            if suffix.contains("\"shortName\":\"Prod\""), let endpoint = URL(string: String(bundle[range])) { configuration = (endpoint, key); return (endpoint, key) }
        }
        throw SourceError.invalid("Goodreads production endpoint is unavailable.")
    }
    private func graphql(_ query: String, variables: [String: Any]) async throws -> [String: Any] {
        let (url, key) = try await config()
        let data = try await fetch(url, body: JSONSerialization.data(withJSONObject: ["query": query, "variables": variables]), key: key)
        guard let root = try JSONSerialization.jsonObject(with: data) as? [String: Any], (root["errors"] as? [Any] ?? []).isEmpty, let result = root["data"] as? [String: Any] else { throw SourceError.invalid("Goodreads could not return recommendations.") }
        return result
    }
    static func legacyID(_ book: SourceBook) -> String? {
        guard book.sourceID == "goodreads", book.bookID.range(of: "^[1-9][0-9]{0,9}$", options: .regularExpression) != nil, let value = Int(book.bookID), value <= Int(Int32.max) else { return nil }
        return book.bookID
    }
    func load(seed: SourceBook, matches: [SourceBook], force: Bool = false, cacheDirectory: URL? = nil) async throws -> GoodreadsRelatedResult {
        let key = (cacheDirectory?.path ?? "memory") + "|" + seed.workKey
        let file: URL?
        if let directory = cacheDirectory?.standardizedFileURL, directory.isFileURL, directory.resolvingSymlinksInPath() == directory {
            let digest = SHA256.hash(data: Data(seed.workKey.utf8)).map { String(format: "%02x", $0) }.joined()
            file = directory.appendingPathComponent(digest + ".json")
        } else { file = nil }
        if cache[key] == nil, let file, file.resolvingSymlinksInPath() == file,
           let values = try? file.resourceValues(forKeys: [.fileSizeKey, .isRegularFileKey]), values.isRegularFile == true, (values.fileSize ?? Int.max) <= 2 * 1024 * 1024,
           let data = try? Data(contentsOf: file), let saved = try? JSONDecoder().decode(GoodreadsRelatedResult.self, from: data), saved.books.count <= 20 {
            cache[key] = saved
        }
        if !force, let cached = cache[key], Date().timeIntervalSince(cached.checkedAt) >= 0, Date().timeIntervalSince(cached.checkedAt) < 7 * 86400 { return cached }
        do {
            guard Date() >= retryAt else { throw SourceError.invalid("Goodreads is rate limited. Try again later.") }
            let ids = Set(([seed] + matches.filter { $0.workKey == seed.workKey }).compactMap(Self.legacyID))
            guard ids.count == 1, let id = ids.first, let numeric = Int(id) else { throw SourceError.invalid("This book could not be matched unambiguously on Goodreads.") }
            let identity = try await graphql("query($id:Int!){getBookByLegacyId(legacyId:$id){id}}", variables: ["id": numeric])
            guard let book = identity["getBookByLegacyId"] as? [String: Any], let kca = book["id"] as? String else { throw SourceError.invalid("This book could not be found on Goodreads.") }
            let result = try await graphql("query($id:ID!,$pagination:PaginationInput){getSimilarBooks(id:$id,pagination:$pagination){edges{node{legacyId title imageUrl work{stats{averageRating ratingsCount}} primaryContributorEdge{node{name}}}}}}", variables: ["id": kca, "pagination": ["limit": 20]])
            let books = try Self.parseSimilar(result)
            let response = GoodreadsRelatedResult(books: books, checkedAt: Date()); cache[key] = response
            if let file, let data = try? JSONEncoder().encode(response), data.count <= 2 * 1024 * 1024 {
                try? FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true, attributes: [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication])
                try? data.write(to: file, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
            }
            return response
        } catch is CancellationError { throw CancellationError() }
        catch {
            if var cached = cache[key] { cached.stale = true; cached.warning = "Saved Goodreads recommendations; refresh is currently unavailable."; return cached }
            throw error
        }
    }
    static func parseSimilar(_ data: [String: Any]) throws -> [SourceBook] {
        guard let result = data["getSimilarBooks"] as? [String: Any], let edges = result["edges"] as? [[String: Any]] else { throw SourceError.invalid("Goodreads recommendations changed.") }
        return try edges.prefix(20).map { edge in
            guard let node = edge["node"] as? [String: Any], let rawID = node["legacyId"], let title = node["title"] as? String, !title.isEmpty,
                  let contributor = node["primaryContributorEdge"] as? [String: Any], let author = (contributor["node"] as? [String: Any])?["name"] as? String else { throw SourceError.invalid("Goodreads returned incomplete book metadata.") }
            let id = String(describing: rawID)
            var cover: String?
            if let raw = node["imageUrl"] as? String, let url = URL(string: raw), url.scheme == "https", ["i.gr-assets.com", "images.gr-assets.com", "m.media-amazon.com"].contains(url.host ?? ""), url.user == nil, url.port == nil { cover = raw }
            var book = SourceBook(sourceID: "goodreads", bookID: id, title: title, author: author, summary: "", coverURL: cover, series: nil, narrator: nil, releaseDate: nil, durationSeconds: 0, sizeBytes: 0, price: nil, availability: "Book metadata only", tags: [])
            guard legacyID(book) != nil else { throw SourceError.invalid("Goodreads returned an invalid book identity.") }
            book.sourceURL = "https://www.goodreads.com/book/show/" + id
            return book
        }
    }
}
