import Foundation
import SharedCore

/// Public product lookup is separate from account credentials and download rights.
struct AudibleCatalogClient {
    let transport: any SourceTransport
    init(transport: any SourceTransport = URLSessionSourceTransport()) { self.transport = transport }
    static func package(market: AudibleMarket) throws -> SourcePackage {
        let declaration: [String: Any] = [
            "coverPolicy": "any-https", "protocolVersion": 1, "execution": "declarative-json", "id": "audible", "name": "Audible",
            "description": "Public Audible catalog. Download owned books through your Audible account.", "version": "1.0.0",
            "domains": [market.apiHost, "www.audible.\(market.domain)"], "baseUrl": "https://www.audible.\(market.domain)",
            "capabilities": ["catalog.search", "acquisition.resolve"], "authentication": ["type": "none"],
            "search": ["url": "https://\(market.apiHost)/1.0/catalog/products?keywords={query}", "fields": ["id": ["asin"], "title": ["title"]]],
            "acquisition": ["type": "external", "externalUrl": "https://www.audible.\(market.domain)/pd/{id}", "label": "Open on Audible"]]
        return try SourcePackage(data: JSONSerialization.data(withJSONObject: declaration), nativeDeclaration: true)
    }
    static func audiobookDBPackage() throws -> SourcePackage {
        let declaration: [String: Any] = [
            "protocolVersion": 1, "execution": "declarative-json", "id": "audiobookdb", "name": "AudiobookDB",
            "description": "Metadata from audiobookdb.org for personal, noncommercial use. No audio downloads.", "version": "1.0.0",
            "domains": ["audiobookdb.org", "cdn.audiobookdb.org"], "baseUrl": "https://audiobookdb.org",
            "capabilities": ["catalog.search"], "search": ["url": "https://audiobookdb.org/api/books?take=25&q={query}",
                "fields": ["id": ["id"], "title": ["title"], "author": ["authors[].name"], "description": ["description"], "cover": ["image.url"], "series": ["series.series.title"], "tags": ["genres[].title"]]]]
        return try SourcePackage(data: JSONSerialization.data(withJSONObject: declaration), metadataOnly: true, nativeDeclaration: true)
    }
    func search(_ query: String, package: SourcePackage) async throws -> [SourceBook] {
        let primary = try await page(parameter: "keywords", value: query, sort: "Relevance", page: nil, package: package)
        func key(_ value: String?) -> String { SearchRanking.shared.withoutLeadingArticle(normalized: LibraryProjection.normalize(SearchRanking.shared.seriesName(series: value))) }
        let wanted = key(query)
        guard let series = primary.first(where: { key($0.series) == wanted }),
              let author = series.author.components(separatedBy: ",").first, !author.isEmpty else { return primary }
        do {
            let extra = try await page(parameter: "keywords", value: author, sort: "Relevance", page: nil, package: package)
            var seen = Set(primary.map(\.id))
            return primary + extra.filter { key($0.series) == wanted && LibraryProjection.authors($0.author) == LibraryProjection.authors(series.author) && seen.insert($0.id).inserted }
        } catch is CancellationError { throw CancellationError() }
        catch { return primary }
    }
    func details(_ book: SourceBook, package: SourcePackage) async throws -> SourceBook {
        guard ["audible", "audible.catalog"].contains(book.sourceID), book.bookID.range(of: "^[A-Z0-9]{10}$", options: .regularExpression) != nil,
              let host = package.hosts.first(where: { $0.hasPrefix("api.audible.") }) else { throw SourceError.invalid("Invalid Audible recording.") }
        var parts = URLComponents(); parts.scheme = "https"; parts.host = host; parts.path = "/1.0/catalog/products/" + book.bookID
        parts.queryItems = [URLQueryItem(name: "response_groups", value: "contributors,media,product_attrs,product_desc,series,rating"), URLQueryItem(name: "image_sizes", value: "500")]
        guard let url = parts.url else { throw SourceError.invalid("Invalid Audible recording URL.") }
        let data = try await transport.fetch(url, hosts: package.hosts)
        guard let root = try JSONSerialization.jsonObject(with: data) as? [String: Any] else { throw SourceError.invalid("Audible returned an unreadable recording.") }
        let products = (root["products"] as? [[String: Any]]) ?? (root["product"] as? [String: Any]).map { [$0] } ?? []
        guard let detailed = try Self.products(JSONSerialization.data(withJSONObject: ["products": products]), domain: String(host.dropFirst("api.audible.".count))).first(where: { $0.bookID == book.bookID }) else { throw SourceError.invalid("Audible did not return this recording.") }
        return detailed
    }
    func releases(author: String, market: AudibleMarket, pages: Int = 3) async throws -> [SourceBook] {
        let package = try Self.package(market: market)
        var found: [SourceBook] = []; var seen = Set<String>()
        for page in 1...max(1, min(3, pages)) {
            let books = try await self.page(parameter: "author", value: author, sort: "-ReleaseDate", page: page, package: package)
            found += books.filter { LibraryProjection.authors($0.author).contains(LibraryProjection.normalize(author)) && seen.insert($0.id).inserted }
            if books.count < 50 { break }
        }
        return found
    }
    func browse(categoryID: String, market: AudibleMarket) async throws -> [SourceBook] {
        guard categoryID.range(of: "^[A-Za-z0-9-]{1,100}$", options: .regularExpression) != nil else { throw SourceError.invalid("Invalid Audible category.") }
        return try await page(parameter: "category_id", value: categoryID, sort: "BestSellers", page: nil, package: Self.package(market: market))
    }
    private func page(parameter: String, value: String, sort: String, page: Int?, package: SourcePackage) async throws -> [SourceBook] {
        guard let host = package.hosts.first(where: { $0.hasPrefix("api.audible.") }) else { throw SourceError.unknownSource }
        var parts = URLComponents(); parts.scheme = "https"; parts.host = host; parts.path = "/1.0/catalog/products"
        parts.queryItems = [URLQueryItem(name: parameter, value: value), URLQueryItem(name: "num_results", value: "50"),
            URLQueryItem(name: "products_sort_by", value: sort),
            URLQueryItem(name: "response_groups", value: "contributors,media,product_attrs,product_desc,series,rating"), URLQueryItem(name: "image_sizes", value: "500")]
        if let page { parts.queryItems?.append(URLQueryItem(name: "page", value: String(page))) }
        guard let url = parts.url else { throw SourceError.invalid("Invalid catalog query.") }
        let data = try await transport.fetch(url, hosts: package.hosts)
        return try Self.products(data, domain: String(host.dropFirst("api.audible.".count)))
    }
    static func products(_ data: Data, domain: String) throws -> [SourceBook] {
        guard data.count <= 8 * 1024 * 1024,
              let root = try JSONSerialization.jsonObject(with: data) as? [String: Any], let values = root["products"] as? [[String: Any]] else { throw SourceError.invalid("Audible returned an unreadable catalog.") }
        return values.prefix(300).compactMap { value in
            guard let item = AudibleAPI.libraryItem(value) else { return nil }
            let distribution = (value["rating"] as? [String: Any])?["overall_distribution"] as? [String: Any]
            let rating = AudibleProtocol.number(distribution?["average_rating"])
            let count = AudibleProtocol.number(distribution?["num_ratings"]).flatMap { $0 > 0 && $0 < Double(Int.max) ? Int($0) : nil }
            let validRating = rating.flatMap { $0 > 0 && $0 <= 5 && count != nil ? $0 : nil }
            return SourceBook(sourceID: "audible", bookID: item.id, title: item.title, author: item.author,
                summary: sourceText(item.summary, limit: 20000), coverURL: item.coverURL?.absoluteString, series: item.series,
                narrator: item.narrator, releaseDate: item.releaseDate, durationSeconds: item.durationSeconds ?? 0, sizeBytes: 0,
                price: nil, availability: value["availability"] as? String, tags: [], audibleRating: validRating, audibleRatingCount: validRating == nil ? nil : count, sourceURL: "https://www.audible.\(domain)/pd/\(item.id)", language: value["language"] as? String)
        }
    }
}

@MainActor enum AudibleCatalogOwnership {
    static func matches(_ publicBook: SourceBook, owned: LibraryBook, market: AudibleMarket) -> Bool {
        ["audible", "audible.catalog"].contains(publicBook.sourceID) &&
        publicBook.sourceURL.flatMap(URL.init(string:))?.host == "www.audible." + market.domain &&
        ["audible", "audible.owned"].contains(owned.sourceID ?? "") &&
        owned.sourceBookID == publicBook.bookID && owned.sourceMarketplace == market.id
    }
}
