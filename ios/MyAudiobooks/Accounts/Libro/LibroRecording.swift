import CryptoKit
import Foundation
import SwiftSoup

/// Only the primary recording and its own purchase information describe an offer.
struct LibroRecording: Sendable {
    struct Recommendation: Hashable, Sendable {
        let text: String
        let reviewer: String
        let bookshop: String
    }

    static let sourceID = "librofm"
    static let libraryURL = URL(string: "https://libro.fm/user/library")!
    static let hosts: Set<String> = ["libro.fm", "covers.libro.fm", "cdn.libro.fm", "samples.libro.fm"]
    let book: SourceBook
    let recommendations: [Recommendation]

    static func validISBN(_ value: String) -> Bool {
        value.utf8.count == 13 && value.utf8.allSatisfy { (48...57).contains($0) }
    }

    static func product(_ isbn: String) throws -> URL {
        guard validISBN(isbn), let url = URL(string: "https://libro.fm/audiobooks/" + isbn) else {
            throw LibroError.recording
        }
        return url
    }

    static func requireIdentity(_ book: SourceBook) throws {
        guard book.sourceID == sourceID, validISBN(book.bookID),
              book.isbn == nil || book.isbn == book.bookID else { throw LibroError.recording }
    }

    static func search(_ response: [String: JSONValue]) throws -> [SourceBook] {
        guard let rows = response["audiobook_collection"]?.object?["audiobooks"]?.array,
              rows.count <= 10_000 else { throw LibroError.catalog }
        var seen = Set<String>(), books: [SourceBook] = []
        for row in rows {
            try Task.checkCancellation()
            guard let book = try? parse(row), seen.insert(book.bookID).inserted else { continue }
            books.append(book)
            if books.count == 50 { break }
        }
        guard rows.isEmpty || !books.isEmpty else { throw LibroError.catalog }
        return books
    }

    static func detail(_ response: [String: JSONValue], isbn: String) throws -> Self {
        guard let data = response["data"]?.object, let primary = data["audiobook"],
              let row = primary.object, scalar(row["isbn"]) == isbn else { throw LibroError.recording }
        var book = try parse(primary, purchase: data["purchase_info"]?.object)
        book.sampleURL = sampleURL(data["sample_url"]?.string, isbn: isbn)?.absoluteString
        var quotes: [Recommendation] = []
        for item in (row["recommendations"]?.array ?? []).prefix(200) {
            guard let quote = item.object,
                  let text = plain(quote["review"]?.string, limit: 4_000),
                  let reviewer = plain(quote["reviewer"]?.string, limit: 200),
                  let shop = plain(quote["org"]?.string, limit: 200) else { continue }
            let entry = Recommendation(text: text, reviewer: reviewer, bookshop: shop)
            if !quotes.contains(entry) { quotes.append(entry) }
            if quotes.count == 3 { break }
        }
        return Self(book: book, recommendations: quotes)
    }

    static func parse(_ value: JSONValue, purchase: [String: JSONValue]? = nil) throws -> SourceBook {
        guard let row = value.object, let isbn = scalar(row["isbn"]), validISBN(isbn),
              let title = clean(row["title"]?.string), title.count <= 1_000 else { throw LibroError.recording }
        let info = row["audiobook_info"]?.object ?? [:]
        let authors = names(row["authors"])
        let narrator = names(info["narrators"]) ?? names(row["narrators"])
        let seconds = scalar(info["duration"]).flatMap(Double.init) ?? 0
        let bytes = scalar(info["size_bytes"]).flatMap(Int64.init) ?? 0
        let position = clean(scalar(row["series_num"]))
        let series = clean(row["series"]?.string).map { $0 + (position.map { " #" + $0 } ?? "") }
        let genres = (row["genres"]?.array ?? []).compactMap { clean($0.object?["name"]?.string) }
        var book = SourceBook(sourceID: sourceID, bookID: isbn, title: title, author: authors ?? "Unknown author",
            summary: plain(row["description"]?.string, limit: 50_000) ?? "", coverURL: cover(row["cover_url"]?.string),
            series: series, narrator: narrator, releaseDate: releaseDate(row.text("publication_date")),
            durationSeconds: seconds.isFinite && (0...10_000_000).contains(seconds) ? seconds : 0,
            sizeBytes: max(0, bytes), price: price(purchase, isbn: isbn), availability: nil, tags: genres)
        book.sourceURL = try product(isbn).absoluteString
        book.isbn = isbn
        book.language = clean(info["audio_language"]?.string)
        // Neither a public "owned" flag nor a sample is playable, owned audio.
        return book
    }

    /// A sparse search hit must not hide a fuller library row for the same ISBN.
    static func supplement(_ hit: SourceBook, from owned: SourceBook) -> SourceBook {
        guard hit.sourceID == sourceID, owned.sourceID == sourceID, hit.bookID == owned.bookID else { return hit }
        var book = SourceBook(sourceID: sourceID, bookID: hit.bookID, title: hit.title,
            author: hit.author == "Unknown author" ? owned.author : hit.author,
            summary: hit.summary.isEmpty ? owned.summary : hit.summary, coverURL: hit.coverURL ?? owned.coverURL,
            series: hit.series ?? owned.series, narrator: hit.narrator ?? owned.narrator,
            releaseDate: hit.releaseDate ?? owned.releaseDate,
            durationSeconds: hit.durationSeconds > 0 ? hit.durationSeconds : owned.durationSeconds,
            sizeBytes: hit.sizeBytes > 0 ? hit.sizeBytes : owned.sizeBytes,
            price: hit.price, availability: nil, tags: hit.tags.isEmpty ? owned.tags : hit.tags)
        book.sourceURL = hit.sourceURL
        book.isbn = hit.bookID
        book.language = hit.language ?? owned.language
        book.sampleURL = hit.sampleURL
        return book
    }

    private static func releaseDate(_ raw: String) -> String? {
        let date = String(raw.prefix(10))
        guard date.range(of: #"^[0-9]{4}-[0-9]{2}-[0-9]{2}$"#, options: .regularExpression) != nil else { return nil }
        let fields = date.split(separator: "-").compactMap { Int($0) }
        guard fields.count == 3, fields[0] > 0 else { return nil }
        let parts = DateComponents(year: fields[0], month: fields[1], day: fields[2])
        return parts.isValidDate(in: Calendar(identifier: .gregorian)) ? date : nil
    }

    static func scalar(_ value: JSONValue?) -> String? {
        switch value {
        case .number(let number): return NSDecimalNumber(decimal: number).stringValue
        case .string(let string): return string
        default: return nil
        }
    }

    private static func clean(_ raw: String?) -> String? {
        guard let value = raw?.trimmingCharacters(in: .whitespacesAndNewlines), !value.isEmpty else { return nil }
        return value
    }

    private static func names(_ value: JSONValue?) -> String? {
        guard let value else { return nil }
        return clean((value.array ?? [value]).compactMap { clean($0.string) }.joined(separator: ", "))
    }

    private static func plain(_ raw: String?, limit: Int) -> String? {
        guard let raw = clean(raw), raw.count <= limit * 4 else { return nil }
        let text = raw.contains("<") || raw.contains("&") ? try? SwiftSoup.parseHTML(raw).text() : raw
        guard let value = clean(text), value.count <= limit else { return nil }
        return value
    }

    private static func cover(_ raw: String?) -> String? {
        guard let raw, let url = URL(string: raw.hasPrefix("//") ? "https:" + raw : raw),
              url.query == nil, url.host != "samples.libro.fm", (try? SourceURLPolicy.validate(url, hosts: hosts)) != nil else { return nil }
        return url.absoluteString
    }

    private static func sampleURL(_ raw: String?, isbn: String) -> URL? {
        guard let raw, let url = URL(string: raw), url.query == nil,
              (try? SourceURLPolicy.validate(url, hosts: ["samples.libro.fm"])) != nil,
              ["/\(isbn)_sample.m4a", "/\(isbn)_sample.mp3"].contains(url.path(percentEncoded: true)) else { return nil }
        return url
    }

    private static func price(_ purchase: [String: JSONValue]?, isbn: String) -> String? {
        guard let purchase, purchase["for_sale"]?.bool == true,
              purchase["isbn"] == nil || scalar(purchase["isbn"]) == isbn,
              let raw = scalar(purchase["price"]),
              raw.range(of: #"^[0-9]{1,12}(?:\.[0-9]{1,20})?$"#, options: .regularExpression) != nil,
              let amount = Decimal(string: raw, locale: Locale(identifier: "en_US_POSIX")) else { return nil }
        let declared = clean(purchase["currency"]?.string) ?? clean(purchase["price_currency"]?.string)
        let code = declared?.uppercased() ?? "USD"
        let valid = Locale.commonISOCurrencyCodes.contains(code)
        let format = NumberFormatter()
        format.locale = Locale(identifier: "en_US")
        format.numberStyle = .currency
        format.currencyCode = valid ? code : "USD"
        format.currencySymbol = ""
        format.usesGroupingSeparator = false
        format.roundingMode = .halfUp
        guard let number = clean(format.string(from: NSDecimalNumber(decimal: amount))) else { return nil }
        return valid ? code + " " + number : number + " (currency unreported)"
    }
}

/// A signed URL exists only in a transient download plan, with no account headers.
enum LibroDelivery {
    static func validate(_ url: URL) throws {
        try DownloadURLPolicy.publicHTTPS(url)
        guard let host = url.host?.lowercased(), let components = URLComponents(url: url, resolvingAgainstBaseURL: false) else {
            throw LibroError.delivery
        }
        let items = components.queryItems ?? []
        let official = host == "libro.fm" || host.hasSuffix(".libro.fm")
        let signedCDN = (host.hasSuffix(".amazonaws.com") || host.hasSuffix(".cloudfront.net")) && items.contains {
            ["x-amz-signature", "signature"].contains($0.name.lowercased()) && $0.value?.isEmpty == false
        }
        guard official || signedCDN, host != "samples.libro.fm", host != "covers.libro.fm",
              !["zip", "mp3", "m3u8", "html"].contains(url.pathExtension.lowercased()),
              !url.deletingPathExtension().lastPathComponent.lowercased().hasSuffix("_sample"),
              !items.contains(where: { ["password", "access_token", "refresh_token", "authorization"].contains($0.name.lowercased()) })
        else { throw LibroError.delivery }
    }

    static func plan(url: URL, book: SourceBook) throws -> DownloadPlan {
        try LibroRecording.requireIdentity(book)
        try validate(url)
        guard let host = url.host?.lowercased() else { throw LibroError.delivery }
        // Catalog size can describe the unpackaged tracks, not the packaged M4B.
        let identity = SHA256.hash(data: Data(("librofm:" + book.bookID + ":m4b").utf8))
            .map { String(format: "%02x", $0) }.joined()
        let file = DownloadFile(url: url, filename: book.bookID + ".m4b", title: book.title,
            stableIdentity: identity, redirectPolicy: .libroFM)
        return DownloadPlan(files: [file], allowedHosts: [host])
    }
}
