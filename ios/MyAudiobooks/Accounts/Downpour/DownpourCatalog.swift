import Foundation
import SwiftSoup

/// Public catalog only. No website credentials are sent to the storefront search service.
struct DownpourCatalog: Sendable {
    static let storefront: Set<String> = ["downpour.com", "www.downpour.com"]
    static let imageHosts = storefront.union(["cdn.shopify.com"])
    static let searchHost: Set<String> = ["services.mybcapps.com"]
    static let library = URL(string: "https://downpour.com/pages/my-library")!
    static let unknownAuthor = "Unknown author"
    var transport: any SourceTransport = URLSessionSourceTransport(accept: "application/json, text/html")

    static func product(_ handle: String) -> URL? {
        guard handle.range(of: #"\Abook-[a-zA-Z0-9][a-zA-Z0-9-]{0,145}\z"#, options: .regularExpression) != nil else { return nil }
        return URL(string: "https://downpour.com/products/" + handle)
    }

    static func handle(_ url: URL) -> String? {
        guard (try? SourceURLPolicy.validate(url, hosts: storefront)) != nil,
              let path = URLComponents(url: url, resolvingAgainstBaseURL: true)?.percentEncodedPath else { return nil }
        let handle = url.lastPathComponent
        guard let product = product(handle), path == product.path || path == product.path + "/" else { return nil }
        return handle
    }

    static func cover(_ raw: String?) -> String? {
        guard let raw, let url = URL(string: raw), (try? SourceURLPolicy.validate(url, hosts: imageHosts)) != nil,
              var components = URLComponents(url: url, resolvingAgainstBaseURL: false) else { return nil }
        components.query = nil
        return components.url?.absoluteString
    }

    /// Only a public, explicitly labelled excerpt can feed the preview player.
    /// Never copy temporary signatures or use a preview as an acquisition.
    static func sample(_ raw: String?) -> String? {
        guard let raw, let url = URL(string: raw), url.query == nil,
              (try? SourceURLPolicy.validate(url, hosts: imageHosts)) != nil,
              ["mp3", "m4a", "aac", "m4b"].contains(url.pathExtension.lowercased()),
              url.path.range(of: #"(?i)(?:^|[/_.-])(?:samples?|preview|excerpt)(?:[/_.-]|$)"#, options: .regularExpression) != nil else { return nil }
        return url.absoluteString
    }

    func search(_ raw: String) async throws -> [SourceBook] {
        let query = raw.split(whereSeparator: \.isWhitespace).joined(separator: " ")
        guard !query.isEmpty, query.count <= 200, !query.unicodeScalars.contains(where: CharacterSet.controlCharacters.contains) else {
            throw SourceError.invalid("Search Downpour with 1–200 characters.")
        }
        let books: [SourceBook]
        do {
            books = try await results(query, predictive: false)
        } catch {
            try Task.checkCancellation()
            if error is CancellationError { throw error }
            do { books = try await results(query, predictive: true) }
            catch {
                try Task.checkCancellation()
                if error is CancellationError { throw error }
                throw SourceError.invalid("Downpour search is unavailable. Try again later.")
            }
        }
        // Predictive results omit contributors. Bound requests and preserve the provider's order.
        var enriched = books.map(Optional.some)
        let missing = books.indices.filter { books[$0].author == Self.unknownAuthor }
        for start in stride(from: 0, to: missing.count, by: 4) {
            try Task.checkCancellation()
            try await withThrowingTaskGroup(of: (Int, SourceBook?).self) { group in
                for index in missing.dropFirst(start).prefix(4) {
                    group.addTask { (index, try await self.detail(books[index], seconds: 2)) }
                }
                for try await (index, book) in group { enriched[index] = book }
            }
        }
        return enriched.compactMap { $0 }
    }

    private func results(_ query: String, predictive: Bool) async throws -> [SourceBook] {
        let hosts = predictive ? Self.storefront : Self.searchHost
        let template = predictive
            ? "https://downpour.com/search/suggest.json?q={query}&resources%5Btype%5D=product&resources%5Blimit%5D=10"
            : "https://services.mybcapps.com/bc-sf-filter/search?shop=572864-5.myshopify.com&q={query}&limit=10&page=1&build_filter_tree=false"
        let url = try SourceURLTemplate(template, hosts: hosts, variables: ["query"]).expand(["query": query])
        let data = try await fetch(url, hosts: hosts, seconds: 4)
        return try Self.parse(data, predictive: predictive)
    }

    // SourceCatalog already owns a global operation slot. Bound each leg
    // without taking another slot while the parent is waiting for this one.
    private func fetch(_ url: URL, hosts: Set<String>, seconds: TimeInterval) async throws -> Data {
        try await withThrowingTaskGroup(of: Data.self) { group in
            group.addTask { try await transport.fetch(url, hosts: hosts) }
            group.addTask {
                try await Task.sleep(for: .seconds(seconds))
                throw SourceError.invalid("Downpour took too long to respond.")
            }
            defer { group.cancelAll() }
            guard let data = try await group.next() else { throw CancellationError() }
            try Task.checkCancellation()
            return data
        }
    }

    func detail(_ book: SourceBook, seconds: TimeInterval = 8) async throws -> SourceBook? {
        guard book.sourceID == "downpour", let url = Self.product(book.bookID) else { throw SourceError.unknownSource }
        do {
            let data = try await fetch(url, hosts: Self.storefront, seconds: seconds)
            guard data.count <= 3 * 1024 * 1024, let html = String(data: data, encoding: .utf8) else { return book }
            return try Self.enrich(book, html: html)
        } catch {
            try Task.checkCancellation()
            if error is CancellationError { throw error }
            return book // A throttled product page must not erase a valid list price.
        }
    }

    static func parse(_ data: Data, predictive: Bool = false) throws -> [SourceBook] {
        guard data.count <= 8 * 1024 * 1024 else { throw SourceError.tooLarge }
        let root = try JSONDecoder().decode(SourceJSON.self, from: data)
        let products = predictive ? root["resources"]["results"]["products"] : root["products"]
        guard case .array(let rows) = products else { throw SourceError.noResults }
        var seen = Set<String>()
        return rows.prefix(10).compactMap { row in
            guard let handle = row["handle"].text, let product = product(handle),
                  case .string(let raw) = row["title"], raw.count <= 1000 else { return nil }
            let title = sourceText(raw, limit: 1000)
            let type = row[predictive ? "type" : "product_type"].text?.lowercased() ?? ""
            guard !title.isEmpty, type.isEmpty || type.contains("audio") else { return nil }
            let variants = row["variants"].array
            let audio = variants.filter(isAudiobook)
            guard variants.isEmpty || !audio.isEmpty, seen.insert(handle).inserted else { return nil }
            let variant = audio.count == 1 ? audio.first : nil
            let listPrice: String?
            if !predictive, let variant, available(variant), let amount = money(variant["price_usd"].text, currency: "USD") {
                listPrice = amount + " (list price)"
            } else { listPrice = nil }

            func names(_ role: String) -> String? {
                guard !predictive else { return nil }
                var names: [String] = []
                for field in row["metafields"].array.prefix(100) where field["namespace"].text == role && field["key"].text == "name" {
                    guard let raw = field["value"].text, raw.count < 10_000,
                          let list = try? JSONDecoder().decode([String].self, from: Data(raw.utf8)) else { continue }
                    for name in list.prefix(20) where name.count <= 500 {
                        let value = sourceText(name, limit: 500)
                        if !value.isEmpty, !names.contains(value) { names.append(value) }
                    }
                }
                let joined = names.joined(separator: ", ")
                return !joined.isEmpty && joined.count <= 1000 ? joined : nil
            }

            let image = predictive ? row["image"].text : row["images_info"].array.first?["src"].text
            return SourceBook(sourceID: "downpour", bookID: handle, title: title, author: names("author") ?? unknownAuthor,
                summary: sourceText(row[predictive ? "body" : "body_html"].text ?? ""), coverURL: cover(image), series: nil,
                narrator: variant != nil && variants.count == 1 ? names("narrator") : nil,
                releaseDate: nil, durationSeconds: 0, sizeBytes: 0, price: listPrice, availability: nil, tags: [],
                sourceURL: product.absoluteString, isbn: variant?["barcode"].text.flatMap(LibraryThingProtocol.isbn),
                sampleURL: sample(variant?["sample_url"].text ?? variant?["preview_url"].text))
        }
    }

    static func enrich(_ book: SourceBook, html: String) throws -> SourceBook? {
        guard book.sourceID == "downpour", let url = product(book.bookID) else { throw SourceError.unknownSource }
        let doc = try SwiftSoup.parseHTML(html, url.absoluteString)
        guard try doc.getAllElements().size() <= 50_000 else { throw SourceError.tooLarge }
        let canonicals = try doc.select("link[rel=canonical]").array()
        for link in canonicals {
            guard let canonical = URL(string: try link.attr("href"), relativeTo: url)?.absoluteURL,
                  handle(canonical) == book.bookID else { return book }
        }
        let coverURL = cover(book.coverURL) ?? (canonicals.isEmpty ? nil :
            cover(try? doc.select("meta[property='og:image']").first()?.attr("content")))
        var summary = book.summary
        if summary.isEmpty, !canonicals.isEmpty, let blurb = try doc.select("meta[property='og:description']").first()?.attr("content") {
            summary = sourceText(blurb)
        }

        func contributor(_ label: String) throws -> String? {
            for node in try doc.select("div.flex-container").array().prefix(80) {
                let links = try node.select("a.product-meta__author-link").array()
                let names = try links.map { try $0.text().trimmingCharacters(in: CharacterSet(charactersIn: " ,")) }.filter { !$0.isEmpty }
                let text = try node.text()
                guard let first = names.first, let start = text.range(of: first)?.lowerBound else { continue }
                let heading = String(text[..<start]).trimmingCharacters(in: CharacterSet(charactersIn: " :\n"))
                guard heading.caseInsensitiveCompare(label) == .orderedSame else { continue }
                return sourceText(names.joined(separator: ", "), limit: 500)
            }
            return nil
        }

        let formats = try doc.select("[data-variant-options]").array().map { try $0.attr("data-variant-options").lowercased() }
        let sections = try doc.select(".tab-item-content__product-details").array()
        if !sections.isEmpty, !formats.isEmpty, !formats.contains("audiobook") { return nil }
        var facts: [String: String] = [:]
        func audioText(_ node: Element) throws -> String? {
            let options = try node.select("[data-variant-options]").array()
            if options.isEmpty { return try node.text() }
            let audio = try options.filter { try $0.attr("data-variant-options").lowercased() == "audiobook" }
            return audio.count == 1 ? try audio[0].text() : nil
        }
        for section in sections {
            let columns = try section.select(".product-details__col").array()
            for index in stride(from: 0, to: columns.count - 1, by: 2) {
                guard let label = try audioText(columns[index]), let value = try audioText(columns[index + 1]), !value.isEmpty else { continue }
                facts[label.trimmingCharacters(in: CharacterSet(charactersIn: " :\n")).lowercased()] = value
            }
        }
        let isbn = facts["isbn"].flatMap(LibraryThingProtocol.isbn)
        if let prior = book.isbn, let isbn, prior != isbn { return book }
        let runtime = facts["runtime"]?.lowercased() ?? ""
        func component(_ suffix: String) -> Int {
            guard let range = runtime.range(of: #"\b[0-9]{1,3}\s*"# + suffix, options: .regularExpression) else { return 0 }
            return Int(runtime[range].prefix(while: \.isNumber)) ?? 0
        }
        let seconds = (component("h") * 60 + component("m")) * 60
        let price = try offerPrice(doc, handle: book.bookID, audioOnly: !formats.isEmpty && formats.allSatisfy { $0 == "audiobook" })
        var samples = Set<String>()
        if !canonicals.isEmpty, let form = try doc.select("main .product-form").first() {
            for element in try form.select("audio[src], audio source[src]").array() {
                let ancestors = element.parents().array()
                guard !ancestors.contains(where: { node in
                    let classes = (try? node.className().lowercased()) ?? ""
                    return classes.contains("recommend") || classes.contains("related") ||
                        node.tagName() == "quick-buy-drawer" || node.tagName() == "product-recommendations"
                }) else { continue }
                let formats = ([element] + ancestors).compactMap { try? $0.attr("data-variant-title") }.filter { !$0.isEmpty }
                guard formats.allSatisfy({ $0.lowercased() == "audiobook" }) else { continue }
                if let url = URL(string: try element.attr("src"), relativeTo: url)?.absoluteURL,
                   let sample = sample(url.absoluteString) { samples.insert(sample) }
            }
        }
        return SourceBook(sourceID: "downpour", bookID: book.bookID, title: book.title,
            author: try contributor("By") ?? book.author, summary: summary, coverURL: coverURL,
            series: book.series, narrator: try contributor("Read by") ?? book.narrator,
            releaseDate: AudibleProtocol.releaseDate(facts["release"]) ?? book.releaseDate,
            durationSeconds: seconds > 0 ? Double(seconds) : book.durationSeconds, sizeBytes: book.sizeBytes,
            price: price ?? book.price, availability: nil, tags: book.tags, sourceURL: url.absoluteString,
            language: SourceRecordingFacts.language(facts["language"]) ?? book.language, isbn: isbn ?? book.isbn,
            sampleURL: samples.count == 1 ? samples.first : sample(book.sampleURL))
    }

    private static func isAudiobook(_ row: SourceJSON) -> Bool {
        row["title"].text?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() == "audiobook"
    }

    private static func available(_ row: SourceJSON) -> Bool {
        row["available"].text == nil || row["available"].text == "true"
    }

    private static func money(_ amount: String?, currency: String?) -> String? {
        guard let amount, let currency, Locale.commonISOCurrencyCodes.contains(currency),
              amount.range(of: #"\A[0-9]{1,12}(\.[0-9]{1,20})?\z"#, options: .regularExpression) != nil,
              let decimal = Decimal(string: amount, locale: Locale(identifier: "en_US_POSIX")) else { return nil }
        let format = NumberFormatter()
        format.locale = Locale(identifier: "en_US_POSIX")
        format.numberStyle = .currency
        format.currencyCode = currency
        format.currencySymbol = ""
        format.usesGroupingSeparator = false
        format.roundingMode = .halfUp
        guard let value = format.string(from: NSDecimalNumber(decimal: decimal)) else { return nil }
        return currency + " " + value.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    /// A price on a mixed-format page must identify the digital variant by SKU or variant ID.
    private static func offerPrice(_ doc: Document, handle expected: String, audioOnly: Bool) throws -> String? {
        var rows: [SourceJSON] = []
        func collect(_ json: SourceJSON, depth: Int) {
            guard depth < 12, rows.count < 5000 else { return }
            switch json {
            case .object(let fields):
                if fields["handle"] != nil || fields["@type"] != nil { rows.append(json) }
                for child in fields.values { collect(child, depth: depth + 1) }
            case .array(let values): for child in values.prefix(1000) { collect(child, depth: depth + 1) }
            default: break
            }
        }
        for script in try doc.select("script[type='application/json'], script[type='application/ld+json']").array().prefix(100) {
            if let json = try? JSONDecoder().decode(SourceJSON.self, from: Data(script.data().utf8)) { collect(json, depth: 0) }
        }
        let variants = rows.filter { $0["handle"].text == expected }.flatMap { $0["variants"].array }
        let digital = variants.filter(isAudiobook)
        let identities = Set(digital.map { ($0["id"].text ?? "") + "|" + ($0["sku"].text ?? "") })
        guard variants.isEmpty ? audioOnly : (identities.count == 1 && digital.allSatisfy(available)) else { return nil }
        let sku = digital.first?["sku"].text, id = digital.first?["id"].text
        var prices = Set<String>()
        for row in rows where !Set(row["@type"].strings).isDisjoint(with: ["Product", "Audiobook"]) {
            let links = [row["url"].text, row["@id"].text].compactMap { $0.flatMap(URL.init(string:)) }
            guard links.contains(where: { handle($0) == expected }) else { continue }
            let offers = row["offers"]
            for offer in offers.array.isEmpty ? [offers] : offers.array {
                guard offer["@type"].text == "Offer", offer.object["eligibleCustomerType"] == nil,
                      !["OutOfStock", "Discontinued", "SoldOut"].contains(offer["availability"].text?.components(separatedBy: "/").last ?? "") else { continue }
                let url = offer["url"].text.flatMap(URL.init(string:))
                if offer["url"].text != nil, url.map({ handle($0) == expected }) != true { continue }
                let ids = url.flatMap { URLComponents(url: $0, resolvingAgainstBaseURL: false)?.queryItems }?.filter { $0.name == "variant" } ?? []
                let matchesID = id != nil && ids.count == 1 && ids.first?.value == id
                let matchesSKU = sku?.isEmpty == false && sku == offer["sku"].text
                if !ids.isEmpty && !matchesID { continue }
                if sku != nil && offer["sku"].text != nil && !matchesSKU { continue }
                guard matchesID || matchesSKU || (audioOnly && variants.isEmpty) else { continue }
                if let price = money(offer["price"].text, currency: offer["priceCurrency"].text) { prices.insert(price) }
            }
        }
        return prices.count == 1 ? prices.first : nil
    }
}
