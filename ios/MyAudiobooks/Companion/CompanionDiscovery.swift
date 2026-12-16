import Foundation
import SwiftSoup

enum CompanionAccess {
    static var localOnly: Bool {
        #if DEBUG
        return ProcessInfo.processInfo.arguments.contains("-source-fixtures")
        #else
        return false
        #endif
    }
}

struct CompanionDiscovery: Sendable {
    typealias Fetch = @Sendable (URL, URL?) async throws -> Data
    static let mirrors = ["libgen.la", "libgen.li", "libgen.vg"]
    let fetch: Fetch

    init(fetch: @escaping Fetch = { try await CompanionDiscovery.request($0, referer: $1) }) { self.fetch = fetch }

    static func request(_ url: URL, referer: URL?) async throws -> Data {
        guard !CompanionAccess.localOnly else { throw CompanionError.unreachable }
        let hosts = Set(mirrors)
        _ = try SourceURLPolicy.validate(url, hosts: hosts)
        let config = URLSessionConfiguration.ephemeral
        config.httpShouldSetCookies = false
        config.httpCookieStorage = nil
        config.urlCredentialStorage = nil
        config.urlCache = nil
        config.timeoutIntervalForResource = 20
        let session = URLSession(configuration: config, delegate: SourceRedirectGuard(hosts: hosts), delegateQueue: nil)
        defer { session.invalidateAndCancel() }
        var request = URLRequest(url: url)
        request.timeoutInterval = 15
        request.setValue("Kvekk (iOS; +https://kvekk.no)", forHTTPHeaderField: "User-Agent")
        request.setValue("en", forHTTPHeaderField: "Accept-Language")
        if let referer { request.setValue(referer.absoluteString, forHTTPHeaderField: "Referer") }
        let (bytes, response) = try await session.bytes(for: request)
        let maximum = 2 * 1024 * 1024
        guard let http = response as? HTTPURLResponse, http.statusCode == 200,
              let final = response.url, response.expectedContentLength <= maximum else { throw CompanionError.unreachable }
        _ = try SourceURLPolicy.validate(final, hosts: hosts)
        var data = Data()
        for try await byte in bytes {
            guard data.count < maximum else { throw CompanionError.tooLarge }
            data.append(byte)
        }
        try Task.checkCancellation()
        return data
    }

    private static func address(_ host: String, _ path: String, _ query: [(String, String)]) throws -> URL {
        var parts = URLComponents()
        parts.scheme = "https"
        parts.host = host
        parts.path = path
        parts.queryItems = query.map { URLQueryItem(name: $0.0, value: $0.1) }
        parts.percentEncodedQuery = parts.percentEncodedQuery?.replacingOccurrences(of: "+", with: "%2B")
        guard let url = parts.url else { throw CompanionError.unsafe }
        return try SourceURLPolicy.validate(url, hosts: Set(mirrors))
    }

    static func searchURL(_ query: String, mirror: String, page: Int) throws -> URL {
        var items = [("req", query), ("columns[]", "t"), ("columns[]", "a"), ("columns[]", "s"),
                     ("columns[]", "i"), ("objects[]", "f"), ("topics[]", "l"), ("topics[]", "f"), ("topics[]", "m"),
                     ("filesuns", "all"), ("curtab", "f"), ("order", "filesize"), ("ordermode", "desc")]
        if page > 1 { items.append(("page", String(page))) }
        return try address(mirror, "/index.php", items)
    }

    static func results(_ data: Data, illustrated: Bool) throws -> (rows: [CompanionCandidate], pages: Int) {
        let document = try CompanionMarkup.html(data)
        guard let table = try document.select("table#tablelibgen").first() else { throw CompanionError.unreachable }
        var results = [CompanionCandidate]()
        let rows = try table.select("tr")
        guard rows.size() <= 1000 else { throw CompanionError.tooLarge }
        for row in rows {
            let cells = row.children().filter { $0.tagName() == "td" }
            guard cells.count == 9, try cells[7].text().lowercased() == "epub",
                  let title = try cells[0].select("a[href^=edition.php]").first(),
                  let link = try cells[8].select("a[title=libgen][href]").first(),
                  let components = URLComponents(string: try link.attr("href")), components.path == "/ads.php",
                  let digest = components.queryItems?.first(where: { $0.name == "md5" })?.value?.lowercased(),
                  digest.range(of: #"^[0-9a-f]{32}$"#, options: .regularExpression) != nil else { continue }
            let sizeText = try cells[6].select("a").first()?.text() ?? cells[6].text()
            let year = try cells[3].text().prefix(4)
            let series = try cells[0].select("b").first()?.text() ?? ""
            results.append(CompanionCandidate(title: CompanionMarkup.line(title.ownText()),
                                              author: CompanionMarkup.line(try cells[1].text(), limit: 240),
                                              series: CompanionRanking.series(series), year: Int(year),
                                              language: CompanionMarkup.line(try cells[4].text(), limit: 60),
                                              size: CompanionRanking.size(CompanionMarkup.line(sizeText, limit: 32)),
                                              md5: digest, illustratedQuery: illustrated))
        }
        let scripts = try document.select("script").map { $0.data() }.joined(separator: " ")
        let count = CompanionRanking.groups(#"new\s+Paginator\(\s*["'][^"']+["']\s*,\s*(\d+)"#, in: scripts)?.first
        return (results, max(1, count.flatMap(Int.init) ?? 1))
    }

    func search(_ work: CompanionWork) async throws -> [CompanionCandidate] {
        let queries = work.queries
        guard let first = queries.first, !first.isEmpty else { throw CompanionError.notFound }
        var editions = [CompanionCandidate](), plainSearchComplete = false
        var mirrors = Self.mirrors
        let passes = ["\(first) illustrated"] + queries
        for (pass, query) in passes.enumerated() {
            if pass > 1 && (!editions.isEmpty || !plainSearchComplete) { break }
            let order = mirrors
            for host in order {
                do {
                    var page = 1, pages = 1
                    repeat {
                        try Task.checkCancellation()
                        let url = try Self.searchURL(query, mirror: host, page: page)
                        let result = try Self.results(await fetch(url, nil), illustrated: pass == 0)
                        if page == 1 { pages = result.pages }
                        let compatible = CompanionRanking.rank(result.rows, for: work)
                        editions.append(contentsOf: compatible)
                        if compatible.contains(where: \.english) { break }
                        page += 1
                    } while page <= min(8, pages)
                    if pass > 0, page > pages { plainSearchComplete = true }
                    mirrors = [host] + order.filter { $0 != host }
                    break
                } catch {
                    try Task.checkCancellation()
                }
            }
        }
        guard !editions.isEmpty else { throw plainSearchComplete ? CompanionError.notFound : CompanionError.unreachable }
        return Array(CompanionRanking.rank(editions, for: work).prefix(8))
    }

    static func downloadLink(_ data: Data, page: URL, digest: String) throws -> URL {
        guard let host = page.host?.lowercased(), mirrors.contains(host) else { throw CompanionError.unsafe }
        let document = try CompanionMarkup.html(data)
        for anchor in try document.select("a[href]") {
            let raw = try anchor.attr("href")
            guard raw.utf8.count <= 4096, let url = URL(string: raw, relativeTo: page)?.absoluteURL,
                  (try? SourceURLPolicy.validate(url, hosts: [host])) != nil, url.path == "/get.php",
                  let items = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems,
                  items.filter({ $0.name == "md5" }).count == 1,
                  items.first(where: { $0.name == "md5" })?.value?.lowercased() == digest,
                  let key = items.first(where: { $0.name == "key" })?.value, !key.isEmpty else { continue }
            return url
        }
        throw CompanionError.unreachable
    }

    func downloadURL(for edition: CompanionCandidate) async throws -> (url: URL, referer: URL) {
        guard edition.md5.range(of: #"^[a-f0-9]{32}$"#, options: .regularExpression) != nil else { throw CompanionError.unsafe }
        for mirror in Self.mirrors {
            do {
                try Task.checkCancellation()
                let page = try Self.address(mirror, "/ads.php", [("md5", edition.md5)])
                let link = try Self.downloadLink(await fetch(page, page), page: page, digest: edition.md5)
                return (link, page)
            } catch { try Task.checkCancellation() }
        }
        throw CompanionError.unreachable
    }
}
