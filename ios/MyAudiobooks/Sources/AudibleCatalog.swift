import Foundation
import SharedCore

/// Trusted native public catalog. Public catalog records never imply account ownership.
enum AudibleCatalog {
    static let sourceID = "audible"
    static let apiHosts: Set<String> = Set(AudibleMarket.all.map(\.apiHost))
    static func package() throws -> SourcePackage {
        let raw: [String: Any] = [
            "protocolVersion": 1, "id": sourceID, "name": "Audible", "version": "1",
            "description": "Search Audible recordings. Download owned books through your Audible account.",
            "execution": "declarative-json", "domains": Array(apiHosts.union(AudibleMarket.all.map { "www.audible." + $0.domain })).sorted(),
            "baseUrl": "https://api.audible.com", "capabilities": ["catalog.search", "catalog.details", "acquisition.resolve"],
            "coverPolicy": "any-https",
            "search": ["url": "https://api.audible.com/1.0/catalog/products?keywords={query}", "resultsPath": "products", "fields": ["id": "asin", "title": "title"]],
            "details": ["url": "https://api.audible.com/1.0/catalog/products/{id}", "fields": ["id": "product.asin", "title": "product.title"]],
            "acquisition": ["type": "external", "externalUrl": "https://www.audible.com/pd/{id}", "label": "View on Audible"]
        ]
        return try SourcePackage(data: JSONSerialization.data(withJSONObject: raw), nativeDeclaration: true)
    }
    static func market(for book: SourceBook, fallback: AudibleMarket) -> AudibleMarket {
        if let known = AudibleMarket.all.first(where: { $0.id == book.sourceMarketplace }) { return known }
        if let host = book.sourceURL.flatMap(URL.init(string:))?.host?.lowercased(),
           let known = AudibleMarket.all.first(where: { host == "www.audible." + $0.domain || host == "audible." + $0.domain }) { return known }
        return fallback
    }
    struct Page { let books: [SourceBook]; let rawCount: Int; let totalResults: Int? }
    enum Filter: String { case keywords, author, category = "category_id" }
    enum Sort: String { case relevance = "Relevance", newest = "-ReleaseDate" }
    static func page(_ query: String, filter: Filter = .keywords, sort: Sort = .relevance, page: Int = 1,
                     market: AudibleMarket, transport: any SourceTransport) async throws -> Page {
        let query = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !query.isEmpty, query.count <= 200, (1...2).contains(page) else { throw SourceError.invalid("Enter a shorter Audible search.") }
        var parts = URLComponents(string: "https://\(market.apiHost)/1.0/catalog/products")!
        parts.queryItems = [URLQueryItem(name: filter.rawValue, value: query), URLQueryItem(name: "num_results", value: "50"), URLQueryItem(name: "page", value: String(page)),
            URLQueryItem(name: "products_sort_by", value: sort.rawValue), URLQueryItem(name: "response_groups", value: "contributors,media,product_attrs,product_desc,series,rating,sample,price"), URLQueryItem(name: "image_sizes", value: "500")]
        let root = try await json(parts.url!, transport: transport)
        guard let products = root["products"] as? [[String: Any]] else { throw SourceError.invalid("Audible returned an unreadable catalog.") }
        var seen = Set<String>()
        let books = products.prefix(50).compactMap { product -> SourceBook? in
            guard let book = map(product, market: market), seen.insert(book.id).inserted else { return nil }
            return book
        }
        return Page(books: books, rawCount: products.count, totalResults: (root["total_results"] as? NSNumber)?.intValue)
    }
    static func search(_ query: String, market: AudibleMarket, transport: any SourceTransport) async throws -> [SourceBook] {
        let primary = try await page(query, market: market, transport: transport).books
        let target = seriesKey(query)
        guard !target.isEmpty, let author = primary.first(where: { seriesKey(SearchRanking.shared.seriesName(series: $0.series)) == target })?.author.components(separatedBy: ", ").first,
              !author.isEmpty, author != "Unknown author" else { return primary }
        do {
            let extra = try await page(author, market: market, transport: transport).books.filter { seriesKey(SearchRanking.shared.seriesName(series: $0.series)) == target }
            var seen = Set<String>()
            return (primary + extra).filter { seen.insert($0.id).inserted }
        } catch is CancellationError { throw CancellationError() }
        catch { return primary }
    }
    static func browse(_ topic: String, market: AudibleMarket, transport: any SourceTransport,
                       cache: AudibleCategoryCache = .shared) async throws -> [SourceBook] {
        let category: AudibleCategories.Node?
        do { category = AudibleCategories.match(topic, nodes: try await cache.nodes(market: market, transport: transport)) }
        catch is CancellationError { throw CancellationError() }
        catch { return try await search(topic, market: market, transport: transport) }
        guard let category else { return try await search(topic, market: market, transport: transport) }
        return try await page(category.id, filter: .category, market: market, transport: transport).books
    }
    /// Matches Android: exact credited author, newest first, at most two 50-record pages.
    static func newAudioByAuthor(_ author: String, market: AudibleMarket, transport: any SourceTransport) async throws -> [SourceBook] {
        let wanted = CatalogRules().normalize(text: author)
        guard !wanted.isEmpty else { throw SourceError.invalid("Enter an author to look up.") }
        var books: [SourceBook] = [], seen = Set<String>()
        for number in 1...2 {
            let result: Page
            do { result = try await page(author, filter: .author, sort: .newest, page: number, market: market, transport: transport) }
            catch is CancellationError { throw CancellationError() }
            catch { if number == 1 { throw error }; break }
            for book in result.books where book.author.components(separatedBy: ", ").contains(where: { CatalogRules().normalize(text: $0) == wanted }) {
                if seen.insert(book.id).inserted { books.append(book) }
            }
            if result.rawCount < 50 || result.totalResults.map({ $0 <= number * 50 }) == true { break }
        }
        return books
    }
    private static func seriesKey(_ name: String) -> String {
        SearchRanking.shared.withoutLeadingArticle(normalized: CatalogRules().normalize(text: name))
    }
    static func details(_ book: SourceBook, market: AudibleMarket, transport: any SourceTransport) async throws -> SourceBook {
        try validateASIN(book.bookID)
        var parts = URLComponents(string: "https://\(market.apiHost)/1.0/catalog/products/\(book.bookID)")!
        parts.queryItems = [URLQueryItem(name: "response_groups", value: "contributors,media,product_attrs,product_desc,series,rating,sample,price"), URLQueryItem(name: "image_sizes", value: "500")]
        let root = try await json(parts.url!, transport: transport)
        guard let product = root["product"] as? [String: Any], let result = map(product, market: market), result.bookID == book.bookID else { throw SourceError.invalid("Audible returned a different recording.") }
        return result
    }
    static func landingURL(_ book: SourceBook, market: AudibleMarket) throws -> URL {
        try validateASIN(book.bookID)
        return URL(string: "https://www.audible.\(market.domain)/pd/\(book.bookID)")!
    }
    private static func validateASIN(_ asin: String) throws {
        guard asin.range(of: "^[A-Z0-9]{10}$", options: .regularExpression) != nil else { throw SourceError.invalid("This Audible recording has an invalid identifier.") }
    }
    private static func json(_ url: URL, transport: any SourceTransport) async throws -> [String: Any] {
        let data = try await transport.fetch(url, hosts: apiHosts)
        try Task.checkCancellation()
        guard data.count <= 8 * 1024 * 1024, let root = try JSONSerialization.jsonObject(with: data) as? [String: Any] else { throw SourceError.invalid("Audible returned an unreadable catalog.") }
        return root
    }
    private static func retailPrice(_ price: [String: Any]?) -> String? {
        guard let price, let list = price["list_price"] as? [String: Any], list["type"] as? String == "list",
              let raw = list["base"] as? String ?? SourceRecordingFacts.ratingNumber(list["base"]),
              raw.range(of: #"^[0-9]{1,12}(?:\.[0-9]{1,20})?$"#, options: .regularExpression) != nil,
              let value = Decimal(string: raw, locale: Locale(identifier: "en_US_POSIX")) else { return nil }
        let code = (list["currency_code"] as? String).flatMap { code in
            Locale.Currency.isoCurrencies.contains(where: { $0.identifier == code }) ? code : nil
        }
        let formatter = NumberFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.numberStyle = .currency
        formatter.currencyCode = code ?? "USD"
        formatter.currencySymbol = ""
        formatter.usesGroupingSeparator = false
        formatter.roundingMode = .halfUp
        guard let number = formatter.string(from: NSDecimalNumber(decimal: value))?.trimmingCharacters(in: .whitespacesAndNewlines) else { return nil }
        var label = (code.map { $0 + " " + number } ?? number + " (currency unreported)") + " retail"
        if let credits = price["credit_price"] as? String ?? SourceRecordingFacts.ratingNumber(price["credit_price"]),
           credits.range(of: #"^\d{1,3}(?:\.0+)?$"#, options: .regularExpression) != nil,
           let count = Double(credits), (1...100).contains(count) {
            label += " · \(Int(count)) \(count == 1 ? "credit" : "credits")"
        }
        return label
    }
    static func map(_ product: [String: Any], market: AudibleMarket) -> SourceBook? {
        guard let item = AudibleAPI.libraryItem(product) else { return nil }
        var book = SourceBook(sourceID: sourceID, bookID: item.id, title: item.title,
            author: item.author.isEmpty ? "Unknown author" : item.author, summary: RecordingSummary.paragraphs(item.summary.isEmpty ? product["merchandising_summary"] as? String ?? "" : item.summary),
            coverURL: item.coverURL?.absoluteString, series: item.series, narrator: item.narrator,
            releaseDate: item.releaseDate, durationSeconds: item.durationSeconds ?? 0, sizeBytes: 0,
            price: retailPrice(product["price"] as? [String: Any]), availability: "Audible catalog · ownership not checked", tags: [])
        book.sampleURL = product["sample_url"] as? String
        book.sampleURL = book.validatedSample?.absoluteString
        book.sourceMarketplace = market.id
        book.sourceURL = try? landingURL(book, market: market).absoluteString
        book.language = SourceRecordingFacts.language(product["language"] as? String)
        if let overall = (product["rating"] as? [String: Any])?["overall_distribution"] as? [String: Any],
           let rating = SourceRecordingFacts.providerRating(SourceRecordingFacts.ratingNumber(overall["average_rating"]),
               count: SourceRecordingFacts.ratingNumber(overall["num_ratings"])) {
            book.audibleRating = rating.rating; book.audibleRatingCount = rating.count; book.audibleURL = book.sourceURL
        }
        return book
    }
}
