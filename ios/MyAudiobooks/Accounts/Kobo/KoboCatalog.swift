import Foundation
import CoreFoundation
import SwiftSoup

/// Only the public storefront is consulted here. A product link, preview or
/// advertised price is never a source of download authorization.
struct KoboCatalog: Sendable {
    let transport: any KoboTransport

    static func query(_ raw: String) -> String {
        raw.split(whereSeparator: \.isWhitespace).joined(separator: " ")
    }

    static func searchURL(_ raw: String) -> URL? {
        let query = Self.query(raw)
        guard !query.isEmpty, query.count <= 1000, !query.contains("://") else { return nil }
        var components = URLComponents(string: "https://www.kobo.com/search")!
        components.queryItems = [URLQueryItem(name: "query", value: query), URLQueryItem(name: "fcmedia", value: "AudioBook")]
        components.percentEncodedQuery = components.percentEncodedQuery?.replacingOccurrences(of: "+", with: "%2B")
        return components.url
    }

    static func productURL(_ raw: String, relativeTo base: URL? = nil) -> URL? {
        let raw = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let url = URL(string: raw, relativeTo: base)?.absoluteURL,
              var components = URLComponents(url: url, resolvingAgainstBaseURL: false),
              components.percentEncodedPath.range(of: #"^/(?:[a-zA-Z]{2}/[a-zA-Z]{2}/)?audiobook/[a-zA-Z0-9][a-zA-Z0-9-]{0,200}/?$"#, options: .regularExpression) != nil else { return nil }
        components.query = nil
        components.fragment = nil
        guard let clean = components.url else { return nil }
        return try? SourceURLPolicy.validate(clean, hosts: KoboURL.publicHosts)
    }

    func search(_ raw: String) async throws -> [SourceBook] {
        if let url = Self.productURL(raw) { return [try await product(url)] }
        guard let url = Self.searchURL(raw) else { throw KoboError.product }
        do {
            let (data, finalURL) = try await load(url, productID: nil)
            return try await SourceParsing.run { try Self.parseSearch(data, url: finalURL) }
        } catch is CancellationError { throw CancellationError() }
        catch { try Task.checkCancellation(); throw KoboError.search }
    }

    func product(_ url: URL) async throws -> SourceBook {
        guard let clean = Self.productURL(url.absoluteString) else { throw KoboError.product }
        do {
            let (data, finalURL) = try await load(clean, productID: clean.lastPathComponent)
            return try await SourceParsing.run { try Self.parseProduct(data, url: finalURL) }
        } catch is CancellationError { throw CancellationError() }
        catch let error as KoboError { throw error }
        catch { try Task.checkCancellation(); throw KoboError.product }
    }

    private func load(_ initial: URL, productID: String?) async throws -> (Data, URL) {
        var url = initial
        for _ in 0...5 {
            try Task.checkCancellation()
            guard (try? SourceURLPolicy.validate(url, hosts: KoboURL.publicHosts)) != nil else { throw KoboError.product }
            if let productID {
                guard let product = Self.productURL(url.absoluteString), product.lastPathComponent == productID else { throw KoboError.product }
                url = product
            } else {
                guard url.path.range(of: #"^/(?:[a-zA-Z]{2}/[a-zA-Z]{2}/)?search/?$"#, options: .regularExpression) != nil else { throw KoboError.search }
            }
            var request = URLRequest(url: url)
            request.setValue("text/html", forHTTPHeaderField: "Accept")
            let reply = try await transport.send(request, limit: 4 * 1024 * 1024)
            if KoboURL.redirects.contains(reply.status), let location = reply.location,
               let next = URL(string: location, relativeTo: url)?.absoluteURL {
                url = next
                continue
            }
            guard reply.status == 200 else { throw KoboError.search }
            return (reply.data, url)
        }
        throw KoboError.search
    }

    private static func document(_ data: Data, url: URL) throws -> Document {
        try Task.checkCancellation()
        guard data.count <= 4 * 1024 * 1024, let html = String(data: data, encoding: .utf8) else { throw KoboError.search }
        let doc = try SwiftSoup.parseHTML(html, url.absoluteString)
        guard try doc.getAllElements().size() <= 100_000,
              try !doc.title().lowercased().contains("just a moment"),
              try doc.select("#challenge-form, [name=cf-turnstile-response], #cf-challenge-running").isEmpty() else { throw KoboError.search }
        let start = try doc.text().prefix(1500).lowercased()
        guard !start.contains("checking your browser"), !start.contains("verify you are human") else { throw KoboError.search }
        return doc
    }

    static func parseSearch(_ data: Data, url: URL) throws -> [SourceBook] {
        let doc = try document(data, url: url)
        var results = [SourceBook](), ids = Set<String>()
        for anchor in try doc.select("a[href*='/audiobook/']").array() {
            try Task.checkCancellation()
            guard let product = productURL(try anchor.attr("href"), relativeTo: url) else { continue }
            let label = try anchor.select("[itemprop=name], .title").first()?.text()
            let alt = try anchor.select("img[alt]").first()?.attr("alt")
            let title = [label, anchor.ownText(), alt].compactMap { $0 }.map { sourceText($0, limit: 1001) }.first { !$0.isEmpty }
            guard let title, title.count <= 1000, !["audiobook", "also available as audiobook"].contains(title.lowercased()),
                  ids.insert(product.lastPathComponent).inserted else { continue }
            results.append(SourceBook(sourceID: "kobo", bookID: product.lastPathComponent, title: title,
                                      author: "Unknown author", summary: "", coverURL: nil, series: nil, narrator: nil,
                                      releaseDate: nil, durationSeconds: 0, sizeBytes: 0, price: nil, availability: nil,
                                      tags: [], sourceURL: product.absoluteString))
            if results.count == 50 { break }
        }
        if results.isEmpty, try doc.text().range(of: #"(?i)\b(no results|0 results|couldn.t find any|no matches)\b"#, options: .regularExpression) == nil {
            throw KoboError.search
        }
        return results
    }

    static func parseProduct(_ data: Data, url: URL) throws -> SourceBook {
        guard let product = productURL(url.absoluteString) else { throw KoboError.product }
        let doc = try document(data, url: product)
        if let canonical = try doc.select("link[rel=canonical]").first()?.attr("href") {
            guard productURL(canonical, relativeTo: product)?.lastPathComponent == product.lastPathComponent else { throw KoboError.product }
        }
        func text(_ selector: String) throws -> String? {
            guard let raw = try doc.select(selector).first()?.text() else { return nil }
            let value = sourceText(raw, limit: 1001)
            return value.isEmpty || value.count > 1000 ? nil : value
        }
        guard let title = try text("h1") else { throw KoboError.product }
        let body = try doc.text()
        let isbn = body.koboCapture(#"(?i)\b(?:ISBN|Book ID)\s*:?\s*([0-9]{13})\b"#)
        let hours = body.koboCapture(#"(?i)\b([0-9]{1,3}(?:\.[0-9]{1,2})?)\s*Hours\b"#).flatMap(Double.init)
        let language = body.koboCapture(#"(?i)\bLanguage\s*:\s*([A-Za-z]{2,30})\b"#)
        let image = try doc.select("meta[property='og:image']").first()?.attr("content")
        let cover = image.flatMap { raw -> String? in
            guard let url = URL(string: raw), url.query == nil,
                  (try? SourceURLPolicy.validate(url, hosts: KoboURL.publicHosts.union(["cdn.kobo.com"]))) != nil else { return nil }
            return url.absoluteString
        }
        return SourceBook(sourceID: "kobo", bookID: product.lastPathComponent, title: title,
                          author: try text("a[href*='/author/']") ?? "Unknown author", summary: "", coverURL: cover,
                          series: nil, narrator: try text("a[href*='/narrator/']"), releaseDate: nil,
                          durationSeconds: (hours ?? 0) * 3600, sizeBytes: 0, price: try price(doc, product: product),
                          availability: nil, tags: [], sourceURL: product.absoluteString, language: language, isbn: isbn,
                          sampleURL: try preview(doc, productID: product.lastPathComponent))
    }

    private static func preview(_ doc: Document, productID: String) throws -> String? {
        var matches = Set<String>()
        for audio in try doc.select("audio").array().prefix(20) {
            let owner = try audio.attr("data-book-id")
            guard owner.isEmpty || owner == productID else { continue }
            let sources = try audio.select("source[src]").array().map { try $0.attr("src") }
            for raw in [try audio.attr("src")] + sources {
                guard let url = URL(string: raw), url.query == nil, KoboURL.valid(url, host: "cdn.kobo.com"),
                      ["mp3", "m4a"].contains(url.pathExtension.lowercased()),
                      url.path.range(of: #"(?i)(^|[/_-])(sample|preview)([./_-]|$)"#, options: .regularExpression) != nil,
                      owner == productID || url.pathComponents.contains(productID) else { continue }
                matches.insert(url.absoluteString)
            }
        }
        return matches.count == 1 ? matches.first : nil
    }

    private static func price(_ doc: Document, product: URL) throws -> String? {
        typealias Row = [String: Any]
        func rows(_ object: Any?) -> [Row] {
            if let row = object as? Row { return [row] }
            return object as? [Row] ?? []
        }
        func same(_ raw: Any?) -> Bool {
            guard let raw = raw as? String, let url = productURL(raw, relativeTo: product) else { return false }
            return url.host == product.host && url.path == product.path
        }
        var prices = Set<String>()
        for script in try doc.select("script[type='application/ld+json']").array().prefix(40) {
            let encoded = Data(script.data().utf8)
            guard encoded.count <= 512 * 1024, let object = try? JSONSerialization.jsonObject(with: encoded) else { continue }
            for item in rows(object).flatMap({ [$0] + rows($0["@graph"]) }) {
                let kinds = item["@type"] as? [String] ?? [item["@type"] as? String ?? ""]
                guard kinds.contains("Product") || kinds.contains("Audiobook"), same(item["url"]) || same(item["@id"]) else { continue }
                for offer in rows(item["offers"]) {
                    if let number = offer["price"] as? NSNumber, CFGetTypeID(number) == CFBooleanGetTypeID() { continue }
                    let status = (offer["availability"] as? String)?.split(separator: "/").last.map(String.init) ?? ""
                    guard offer["@type"] as? String != "AggregateOffer", offer["eligibleCustomerType"] == nil,
                          !["OutOfStock", "Discontinued", "SoldOut"].contains(status),
                          let code = offer["priceCurrency"] as? String, Locale.commonISOCurrencyCodes.contains(code),
                          let raw = offer["price"] as? String ?? (offer["price"] as? NSNumber)?.stringValue,
                          raw.range(of: #"^[0-9]{1,12}(?:\.[0-9]{1,20})?$"#, options: .regularExpression) != nil,
                          let value = Decimal(string: raw, locale: Locale(identifier: "en_US_POSIX")) else { continue }
                    let format = NumberFormatter()
                    format.locale = Locale(identifier: "en_US")
                    format.numberStyle = .currencyISOCode
                    format.currencyCode = code
                    format.roundingMode = .halfUp
                    if let amount = format.string(from: value as NSDecimalNumber) {
                        prices.insert(amount.split(whereSeparator: \.isWhitespace).joined(separator: " "))
                    }
                }
            }
        }
        return prices.count == 1 ? prices.first : nil
    }
}

extension String {
    func koboCapture(_ pattern: String) -> String? {
        guard let regex = try? NSRegularExpression(pattern: pattern),
              let match = regex.firstMatch(in: self, range: NSRange(startIndex..., in: self)),
              let range = Range(match.range(at: 1), in: self) else { return nil }
        return String(self[range])
    }
}
