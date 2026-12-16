import Foundation
import SwiftSoup

enum BookSupport {
    static func eligible(finished: Bool, feedback: String?, acquisitionSourceID: String?) -> Bool {
        finished && feedback == "liked" && acquisitionSourceID == "audiobookbay"
    }

    static func worldCat(_ seed: SourceBook) -> URL? {
        if let isbn = seed.isbn.flatMap(LibraryThingProtocol.isbn) {
            return URL(string: "https://search.worldcat.org/isbn/\(isbn)")
        }
        let title = seed.title.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !title.isEmpty else { return nil }
        let query = "ti:" + title + (CoverSearch.author(seed).map { " au:" + $0 } ?? "")
        var parts = URLComponents(string: "https://search.worldcat.org/search")!
        parts.queryItems = [URLQueryItem(name: "q", value: query)]
        parts.percentEncodedQuery = parts.percentEncodedQuery?.replacingOccurrences(of: "+", with: "%2B")
        return parts.url
    }

    static func nativeOffers(seed: SourceBook, offers: [SourceBook], enabled: Set<String>) -> [SourceBook] {
        var seen = Set<String>()
        return offers.filter { offer in
            guard enabled.contains(offer.sourceID), let raw = offer.sourceURL, let url = URL(string: raw),
                  seed.matchesDetailOffer(offer), !seen.contains(offer.recordingID) else { return false }
            switch offer.sourceID {
            case "kobo":
                guard KoboCatalog.productURL(raw)?.lastPathComponent == offer.bookID else { return false }
            case "downpour":
                guard DownpourCatalog.handle(url) == offer.bookID,
                      offer.durationSeconds > 0 || offer.narrator?.isEmpty == false else { return false }
            default: return false
            }
            return seen.insert(offer.recordingID).inserted
        }
    }

    static func goodreadsID(seed: SourceBook, offers: [SourceBook]) -> String? {
        let ids = Set(([seed] + offers).compactMap { book -> String? in
            guard book.sourceID == "goodreads", book.bookID.range(of: #"^[1-9][0-9]{0,9}$"#, options: .regularExpression) != nil,
                  seed.matchesDetailOffer(book) else { return nil }
            return book.bookID
        })
        return ids.count == 1 ? ids.first : nil
    }
}

struct BookMerchant: Identifiable, Equatable, Sendable {
    let name: String
    let destination: URL
    var id: String { name }
    var audiobook: Bool { name == "Audible" }
}

/// Only links returned for one matching Goodreads edition may leave the app.
struct BookMerchantLookup: Sendable {
    static let hosts: Set<String> = ["www.goodreads.com", "goodreads.com"]
    private static let merchants: Set<String> = ["Audible", "Amazon", "Apple Books", "Google Play", "Barnes & Noble"]
    var transport: any SourceTransport = URLSessionSourceTransport(accept: "text/html", maximumBytes: 3 * 1024 * 1024)

    func load(seed: SourceBook, id: String) async throws -> [BookMerchant] {
        guard id.range(of: #"^[1-9][0-9]{0,9}$"#, options: .regularExpression) != nil else { throw SourceError.unknownSource }
        let edition: String
        do { edition = try await audioEdition(seed: seed, id: id) ?? id }
        catch is CancellationError { throw CancellationError() }
        catch { edition = id }
        try Task.checkCancellation()
        let doc = try await document("/book/\(edition)/get_a_copy")
        let result = try Self.parse(doc, edition: edition)
        guard !result.isEmpty else { throw SourceError.invalid("No matching retailer links were returned.") }
        return result
    }

    private func document(_ path: String) async throws -> Document {
        guard let page = URL(string: "https://www.goodreads.com" + path) else { throw SourceError.unknownSource }
        let data = try await transport.fetch(page, hosts: Self.hosts)
        try Task.checkCancellation()
        guard data.count <= 3 * 1024 * 1024, let html = String(data: data, encoding: .utf8) else { throw SourceError.tooLarge }
        let document = try SwiftSoup.parseHTML(html, page.absoluteString)
        guard try document.getAllElements().size() <= 50_000 else { throw SourceError.tooLarge }
        return document
    }

    private func audioEdition(seed: SourceBook, id: String) async throws -> String? {
        let page = try await document("/book/show/" + id)
        if try page.select("[data-testid=bookFormat]").text().localizedCaseInsensitiveContains("audiobook") { return id }
        let paths = try page.select("a[href*='/work/editions/']").array().compactMap { try Self.link($0)?.path(percentEncoded: true) }
        guard let path = paths.first(where: { $0.range(of: #"^/work/editions/[0-9]+(?:[-.][^/]*)?$"#, options: .regularExpression) != nil }) else { return nil }
        let editions = try await document(path)
        for entry in try editions.select(".elementList").array().prefix(100) {
            try Task.checkCancellation()
            let format = try entry.select(".format, .editionFormat, [itemprop=bookFormat], [data-testid=bookFormat]").text()
            guard format.range(of: #"(?i)\b(?:Audiobook|Audible Audio)\b"#, options: .regularExpression) != nil,
                  let anchor = try entry.select("a.bookTitle[href]").first(),
                  let url = try Self.link(anchor), url.path.range(of: #"^/book/show/[1-9][0-9]{0,9}(?:[.-][^/]*)?$"#, options: .regularExpression) != nil else { continue }
            let number = String(url.lastPathComponent.prefix(while: \.isNumber))
            let author = try entry.select("a.authorName").array().map { try $0.text() }.joined(separator: ", ")
            let candidate = SourceBook(sourceID: "goodreads", bookID: number, title: try anchor.text(), author: author,
                summary: "", coverURL: nil, series: nil, narrator: nil, releaseDate: nil, durationSeconds: 0, sizeBytes: 0,
                price: nil, availability: nil, tags: [])
            if seed.matchesDetailOffer(candidate) { return number }
        }
        return nil
    }

    private static func link(_ element: Element) throws -> URL? {
        guard let url = URL(string: try element.attr("href"), relativeTo: URL(string: "https://www.goodreads.com"))?.absoluteURL else { return nil }
        return try? SourceURLPolicy.validate(url, hosts: hosts)
    }

    private static func parse(_ doc: Document, edition: String) throws -> [BookMerchant] {
        var found: [BookMerchant] = [], seen = Set<String>()
        for anchor in try doc.select("ol.bookLink > li > a.actionLinkLite[href]").array().prefix(100) {
            let name = try anchor.text().trimmingCharacters(in: .whitespacesAndNewlines)
            guard merchants.contains(name), let url = try link(anchor),
                  url.path(percentEncoded: true).range(of: #"^/book_link/follow/[1-9][0-9]{0,9}$"#, options: .regularExpression) != nil,
                  let items = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems else { continue }
            let ids = items.filter { $0.name == "book_id" }
            guard ids.count == 1, ids[0].value == edition, seen.insert(name).inserted else { continue }
            found.append(BookMerchant(name: name, destination: url))
        }
        return found.sorted { $0.audiobook && !$1.audiobook }
    }
}

/// A failed refresh never discards previously verified public links. Account state is not cached here.
actor BookMerchantCache {
    static let shared = BookMerchantCache()
    struct Result: Sendable {
        let links: [BookMerchant]
        let stale: Bool
    }
    private var cached: [String: (Date, [BookMerchant])] = [:]
    func links(seed: SourceBook, id: String, refresh: Bool, lookup: BookMerchantLookup = BookMerchantLookup()) async throws -> Result {
        let key = seed.workKey + "|" + id
        if !refresh, let (date, links) = cached[key], Date().timeIntervalSince(date) < 21_600 {
            return Result(links: links, stale: false)
        }
        do {
            let links = try await SourceOperationDeadline.run(seconds: 20) { try await lookup.load(seed: seed, id: id) }
            try Task.checkCancellation()
            if cached.count >= 64, let oldest = cached.min(by: { $0.value.0 < $1.value.0 }) { cached[oldest.key] = nil }
            cached[key] = (Date(), links)
            return Result(links: links, stale: false)
        } catch {
            try Task.checkCancellation()
            guard let (_, links) = cached[key] else { throw error }
            return Result(links: links, stale: true)
        }
    }
}
