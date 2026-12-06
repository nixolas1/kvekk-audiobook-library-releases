import Foundation
import SwiftSoup

/// Public HTML only. Preserve document order; Goodreads vote ranks are not audio ranks.
enum GoodreadsCollectionsParser {
    static func parse(_ data: Data, url: URL) throws -> GoodreadsCollectionPage {
        _ = try GoodreadsCollectionsURLPolicy.validate(url)
        guard data.count <= 4 * 1024 * 1024 else { throw GoodreadsCollectionsError.tooLarge }
        guard let html = String(data: data, encoding: .utf8) else { throw GoodreadsCollectionsError.layout }
        try Task.checkCancellation()
        let doc = try SwiftSoup.parseHTML(html, url.absoluteString)
        guard try doc.getAllElements().size() <= 100_000 else { throw GoodreadsCollectionsError.tooLarge }
        let pageTitle = try doc.title().lowercased()
        let hasChallenge = !(try doc.select("#challenge-form, #cf-challenge-running, .g-recaptcha, form[action*='/challenge']")).isEmpty()
        if pageTitle.contains("just a moment") || pageTitle.contains("access denied") || hasChallenge { throw GoodreadsCollectionsError.blocked }
        let isList = url.path.hasPrefix("/list/show/"), isTag = url.path.hasPrefix("/list/tag/")
        let heading = try doc.select(isList ? ".pageHeader h2" : ".leftContainer h1, h1").first()?.text() ?? ""
        guard !heading.isEmpty else { throw GoodreadsCollectionsError.layout }
        let title = sourceText(heading.components(separatedBy: ">").last ?? heading, limit: 300)
        var books: [SourceBook] = [], collections: [GoodreadsCollectionLink] = [], seen = Set<String>()
        if !isTag {
            let rows = try doc.select(isList ? "#all_votes table.tableList tr, table.tableList tr[itemtype='http://schema.org/Book']" : "div.elementList").array()
            for row in rows.prefix(300) {
                try Task.checkCancellation()
                guard let anchor = try row.select("a.bookTitle[href]").first(), let id = bookID(try anchor.attr("href"), base: url), seen.insert(id).inserted else { continue }
                let bookTitle = sourceText(try anchor.text(), limit: 1000)
                guard !bookTitle.isEmpty else { continue }
                var authorNames: [String] = []
                for author in try row.select("a.authorName").array().prefix(8) {
                    let name = sourceText(try author.text(), limit: 150)
                    if !name.isEmpty && !authorNames.contains(name) { authorNames.append(name) }
                }
                let rawCover = try row.select("img[src]").first()?.attr("src")
                let cover = rawCover.flatMap(URL.init(string:)).flatMap { address -> String? in
                    guard let host = address.host, ["i.gr-assets.com", "images.gr-assets.com"].contains(host), (try? SourceURLPolicy.validate(address, hosts: [host])) != nil else { return nil }
                    return address.absoluteString
                }
                let sourceURL = "https://www.goodreads.com/book/show/" + id
                var book = SourceBook(sourceID: "goodreads", bookID: id, title: bookTitle, author: authorNames.isEmpty ? "Unknown author" : authorNames.joined(separator: ", "), summary: "", coverURL: cover, series: nil, narrator: nil, releaseDate: nil, durationSeconds: 0, sizeBytes: 0, price: nil, availability: nil, tags: [], sourceURL: sourceURL)
                book.goodreadsURL = sourceURL
                books.append(book)
                if books.count == 100 { break }
            }
        }
        seen = []
        for anchor in try doc.select("a.listTitle[href]").array().prefix(250) {
            try Task.checkCancellation()
            guard let address = URL(string: try anchor.attr("href"), relativeTo: url)?.absoluteURL,
                  (try? GoodreadsCollectionsURLPolicy.validate(address)) != nil, address.path.hasPrefix("/list/show/") else { continue }
            let id = GoodreadsCollectionsURLPolicy.identity(address)
            guard seen.insert(id).inserted else { continue }
            let name = sourceText(try anchor.text(), limit: 300)
            guard !name.isEmpty else { continue }
            let details = try anchor.parent()?.select(".listFullDetails").text() ?? ""
            let count = capture(#"([0-9][0-9,]*)\s+books?\b"#, in: details).flatMap { Int($0.replacingOccurrences(of: ",", with: "")) }
            collections.append(.init(id: id, title: name, url: address, kind: .list, bookCount: count))
            if collections.count == 200 { break }
        }
        let hasContent = isTag ? !collections.isEmpty : !books.isEmpty
        if !hasContent {
            let emptyText = try doc.select(".noResults, #noResults, .notice, .leftContainer").text().lowercased()
            guard ["no books found", "no lists found", "no results", "showing 0"].contains(where: emptyText.contains) else { throw GoodreadsCollectionsError.layout }
        }
        if url.path.hasPrefix("/shelf/show/") {
            let slug = url.lastPathComponent
            collections.insert(.init(id: "tag:" + slug, title: "Lists for " + slug.replacingOccurrences(of: "-", with: " "), url: URL(string: "https://www.goodreads.com/list/tag/" + slug)!, kind: .category, bookCount: nil), at: 0)
        }
        var next: URL?, warning: String?
        if let anchor = try doc.select("a.next_page[href], a[rel=next][href]").first() {
            let raw = try anchor.attr("href")
            if let proposed = URL(string: raw, relativeTo: url)?.absoluteURL, let components = URLComponents(url: proposed, resolvingAgainstBaseURL: false),
               GoodreadsCollectionsURLPolicy.hosts.contains(proposed.host?.lowercased() ?? ""), proposed.scheme == "https", proposed.user == nil, proposed.password == nil,
               GoodreadsCollectionsURLPolicy.identity(proposed) == GoodreadsCollectionsURLPolicy.identity(url),
               let items = components.queryItems, items.filter({ $0.name == "page" }).count == 1,
               let page = items.first(where: { $0.name == "page" })?.value.flatMap(Int.init),
               page == currentPage(url) + 1, page <= 1000 {
                // Retain only the page number. Public list links sometimes contain unrelated
                // user-controlled title/tracking parameters; never replay those parameters.
                var safe = URLComponents(); safe.scheme = "https"; safe.host = "www.goodreads.com"; safe.path = proposed.path
                safe.queryItems = [URLQueryItem(name: "page", value: String(page))]
                if let candidate = safe.url { next = try? GoodreadsCollectionsURLPolicy.validate(candidate) }
            }
            if next == nil { warning = "Goodreads supplied an unsupported next-page link. Open Goodreads to continue." }
        }
        return GoodreadsCollectionPage(title: title, url: url, books: books, collections: collections, nextURL: next, warning: warning)
    }
    private static func currentPage(_ url: URL) -> Int { URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems?.first(where: { $0.name == "page" })?.value.flatMap(Int.init) ?? 1 }
    private static func bookID(_ raw: String, base: URL) -> String? {
        guard let url = URL(string: raw, relativeTo: base)?.absoluteURL,
              (try? SourceURLPolicy.validate(url, hosts: GoodreadsCollectionsURLPolicy.hosts)) != nil,
              let id = capture(#"^/book/show/([1-9][0-9]{0,9})(?:[.\-][^/]*)?$"#, in: url.path),
              let value = Int64(id), value <= Int32.max else { return nil }
        return id
    }
    private static func capture(_ pattern: String, in text: String) -> String? {
        guard let regex = try? NSRegularExpression(pattern: pattern), let match = regex.firstMatch(in: text, range: NSRange(text.startIndex..., in: text)), let range = Range(match.range(at: 1), in: text) else { return nil }
        return String(text[range])
    }
}
