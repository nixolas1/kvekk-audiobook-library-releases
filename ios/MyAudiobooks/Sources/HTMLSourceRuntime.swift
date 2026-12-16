import Foundation
import SwiftSoup

enum HTMLSourceRuntime {
    static func document(_ data: Data, package: SourcePackage, detail: Bool, pageURL: URL? = nil) throws -> Document {
        guard data.count <= 3 * 1024 * 1024, let html = String(data: data, encoding: .utf8) else { throw SourceError.invalid("The source returned oversized or unreadable HTML.") }
        let document = try SwiftSoup.parseHTML(html, pageURL?.absoluteString ?? package.raw["baseUrl"].text ?? "")
        guard try document.getAllElements().size() <= 50_000 else { throw SourceError.tooLarge }
        let block = package.raw[detail ? "detail" : "search"]
        if !detail, let login = block["loginRequired"].text, !(try document.select(login)).isEmpty() { throw SourceError.invalid("This page requires source sign-in. Open Sources settings to connect your account.") }
        guard let recognize = block["recognize"].text, !(try document.select(recognize)).isEmpty() else {
            if let login = block["loginRequired"].text, !(try document.select(login)).isEmpty() { throw SourceError.invalid("This page requires source sign-in. Open Sources settings to connect your account.") }
            throw SourceError.invalid("The source page layout changed or a verification challenge was returned.")
        }
        return document
    }
    static func searchURL(_ query: String, package: SourcePackage) throws -> URL {
        var query = query.split(whereSeparator: \.isWhitespace).joined(separator: " ")
        guard !query.isEmpty, query.count <= 240 else { throw SourceError.invalid("Search with 1–240 characters.") }
        if package.raw["search"]["lowercaseQuery"].text == "true" { query = query.lowercased() }
        let template = try SourceURLTemplate(package.raw["search"]["url"].text ?? "", hosts: package.hosts, variables: ["query"])
        let url = try template.expand(["query": query])
        if package.raw["search"]["queryEncoding"].text == "plus", let plus = URL(string: url.absoluteString.replacingOccurrences(of: "%20", with: "+")) { return plus }
        return url
    }
    static func bookID(_ reference: String, package: SourcePackage) throws -> String {
        guard let base = package.raw["baseUrl"].text.flatMap(URL.init(string:)), let url = URL(string: reference, relativeTo: base)?.absoluteURL,
              url.query == nil, let components = URLComponents(url: url, resolvingAgainstBaseURL: true) else { throw SourceError.invalid("Invalid source book reference.") }
        _ = try SourceURLPolicy.validate(url, hosts: package.hosts)
        let path = components.percentEncodedPath, rule = package.raw["bookPath"], prefix = rule["prefix"].text ?? "", suffix = rule["suffix"].text ?? ""
        guard path.hasPrefix(prefix), path.hasSuffix(suffix), path.count >= prefix.count + suffix.count else { throw SourceError.invalid("The source returned an unsupported book path.") }
        let segment = String(path.dropFirst(prefix.count).dropLast(suffix.count)), lower = segment.lowercased()
        guard (1...(Int(rule["maxSegment"].text ?? "300") ?? 300)).contains(segment.count),
              !lower.contains(".."), !["%2e", "%2f", "%5c"].contains(where: lower.contains),
              segment.range(of: "^[A-Za-z0-9._~!$&'()*+,;=:@%+-]+$", options: .regularExpression) != nil else { throw SourceError.invalid("The source returned an unsafe book path.") }
        try validateDecodedSegment(segment)
        return path
    }
    private static func validateDecodedSegment(_ segment: String) throws {
        var current = segment
        for depth in 0..<8 {
            guard let decoded = current.removingPercentEncoding else { throw SourceError.invalid("The source returned an invalid encoded book path.") }
            guard !decoded.contains(".."), !decoded.contains("/"), !decoded.contains("\\"),
                  !decoded.unicodeScalars.contains(where: CharacterSet.controlCharacters.contains) else {
                throw SourceError.invalid("The source returned an unsafe encoded book path.")
            }
            if decoded == current { return }
            current = decoded
            if current.range(of: "%[A-Fa-f0-9]{2}", options: .regularExpression) == nil { return }
            if depth == 7 { throw SourceError.invalid("The source returned an excessively encoded book path.") }
        }
    }
    static func validateDetailIdentity(_ finalURL: URL, bookID expected: String, package: SourcePackage) throws {
        _ = try detailURL(expected, package: package)
        _ = try SourceURLPolicy.validate(finalURL, hosts: package.hosts)
        guard var parts = URLComponents(url: finalURL, resolvingAgainstBaseURL: false), parts.query == nil else {
            throw SourceError.invalid("The source redirected away from the requested recording.")
        }
        // A canonical trailing slash redirect does not change recording identity.
        if package.raw["bookPath"]["suffix"].text == "/", !parts.percentEncodedPath.hasSuffix("/") { parts.percentEncodedPath += "/" }
        guard let normalizedURL = parts.url else { throw SourceError.invalid("Invalid source detail destination.") }
        let actual = try bookID(normalizedURL.absoluteString, package: package)
        guard canonicalPath(actual) == canonicalPath(expected) else {
            throw SourceError.invalid("The source redirected to a different recording. Existing library audio was kept.")
        }
    }
    private static func canonicalPath(_ value: String) -> String {
        let bytes = Array(value.utf8), unreserved = Set("ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~".utf8)
        var output = "", index = 0
        while index < bytes.count {
            if bytes[index] == 37, index + 2 < bytes.count,
               let byte = UInt8(String(decoding: bytes[(index+1)...(index+2)], as: UTF8.self), radix: 16) {
                output += unreserved.contains(byte) ? String(UnicodeScalar(byte)) : String(format: "%%%02X", byte)
                index += 3
            } else { output += String(UnicodeScalar(bytes[index])); index += 1 }
        }
        return output
    }

    static func detailURL(_ id: String, package: SourcePackage) throws -> URL {
        guard id.hasPrefix("/"), !id.hasPrefix("//"), try bookID(id, package: package) == id,
              let base = package.raw["baseUrl"].text.flatMap(URL.init(string:)), let url = URL(string: id, relativeTo: base)?.absoluteURL else { throw SourceError.invalid("Invalid saved source book reference.") }
        return url
    }
    /// `sessionCookies`: the page was fetched with, or absorbed, account cookies. Such a page's text
    /// must never choose the cover host; anonymous pages may only reuse an unmodified image `src`.
    static func search(_ data: Data, package: SourcePackage, pageURL: URL? = nil, sessionCookies: Bool = false) throws -> [SourceBook] {
        let doc = try document(data, package: package, detail: false, pageURL: pageURL), block = package.raw["search"], fields = block["fields"]
        let nodes = Array(try doc.select(block["item"].text ?? "").array().prefix(200))
        var books: [SourceBook] = [], seen = Set<String>()
        let extraction = HTMLSourceRules.ExtractionBudget()
        for node in nodes {
            try Task.checkCancellation()
            func values(_ key: String) throws -> [String] { if case .null = fields[key] { return [] }; return try HTMLSourceRules.values(fields[key], in: node, budget: extraction) }
            guard let rawID = try values("id").first, let id = try? bookID(rawID, package: package), seen.insert(id).inserted,
                  let title = try values("title").first else { continue }
            let rawCover = try values("cover").first
            var cover: String?
            if let reference = rawCover, let base = package.raw["baseUrl"].text.flatMap(URL.init(string:)), let url = URL(string: reference, relativeTo: base)?.absoluteURL, let host = url.host {
                let external = try package.raw["coverPolicy"].text == "any-https" && !sessionCookies &&
                    unmodifiedImageSource(fields["cover"], in: node) == reference
                cover = try? SourceURLPolicy.validate(url, hosts: external ? Set([host]) : package.hosts).absoluteString
            }
            let bytes = try values("sizeBytes").first.flatMap(Int64.init) ?? 0
            let author = sourceText(try values("author").joined(separator: ", "), limit: 120)
            var tagSet = Set<String>()
            let tags = try values("tags").map { sourceText($0, limit: 40) }.filter { !$0.isEmpty && tagSet.insert($0).inserted }.prefix(12)
            var book = SourceBook(sourceID: package.id, bookID: id, title: sourceText(title, limit: 200),
                author: author, summary: sourceText(try values("description").first ?? "", limit: 300), coverURL: cover,
                series: try values("series").first.map { sourceText($0, limit: 200) }, narrator: nil, releaseDate: nil,
                durationSeconds: 0, sizeBytes: max(0, bytes), price: nil, availability: nil, tags: Array(tags))
            book.sourceURL = try detailURL(id, package: package).absoluteString
            book.language = SourceRecordingFacts.language(try values("language").first)
            book.uploadDate = SourceRecordingFacts.uploadDate(try values("uploadDate").first)
            book.seeders = SourceRecordingFacts.seeders(try values("seeders").first)
            books.append(book)
            if books.count >= (Int(block["maxResults"].text ?? "50") ?? 50) { break }
        }
        return books
    }
    /// External public covers may only be the original `src` of an actual image element.
    private static func unmodifiedImageSource(_ spec: SourceJSON, in scope: Element) throws -> String? {
        guard spec["attr"].text == "src", spec["transforms"].array.isEmpty, spec["fallbacks"].array.isEmpty, spec["parts"].array.isEmpty, spec["join"].text == nil,
              [nil, "first"].contains(spec["pick"].text) else { return nil }
        let element: Element
        if let selector = spec["selector"].text {
            guard let match = try scope.select(selector).first() else { return nil }
            element = match
        } else {
            element = scope
        }
        return element.tagNameNormal() == "img" ? try element.attr("src").trimmingCharacters(in: .whitespacesAndNewlines) : nil
    }
    static func torrent(_ data: Data, book: SourceBook, package: SourcePackage, pageURL: URL? = nil, allowLocalTorrentFixture: Bool = false) throws -> SourceAcquisition {
        guard book.sourceID == package.id else { throw SourceError.invalid("This book belongs to another source.") }
        _ = try detailURL(book.bookID, package: package)
        if let pageURL { try validateDetailIdentity(pageURL, bookID: book.bookID, package: package) }
        let document = try document(data, package: package, detail: true, pageURL: pageURL), detail = package.raw["detail"]
        let title = sourceText(try HTMLSourceRules.values(detail["title"], in: document).first ?? "", limit: 300)
        guard !title.isEmpty else { throw SourceError.invalid("The source detail page has no title.") }
        let schemes = Set(detail["trackerSchemes"].strings.isEmpty ? ["http", "https", "udp"] : detail["trackerSchemes"].strings)
        let limit = Int(detail["maxTrackers"].text ?? "12") ?? 12
        var selected: [String] = []
        func keepTracker(_ raw: String) {
            guard selected.count < limit, raw.count <= 200, !selected.contains(raw),
                  !raw.unicodeScalars.contains(where: { CharacterSet.whitespacesAndNewlines.union(.controlCharacters).contains($0) }),
                  let url = URL(string: raw), let scheme = url.scheme?.lowercased(), schemes.contains(scheme),
                  let host = url.host, url.user == nil, url.password == nil, url.fragment == nil else { return }
            #if DEBUG
            let fixture = allowLocalTorrentFixture && scheme == "http" && host == "127.0.0.1" && (url.port ?? 80) > 0 && (url.port ?? 80) <= 65535
            #else
            let fixture = false
            #endif
            if SourceURLPolicy.validateHost(host) || fixture { selected.append(raw) }
        }
        var magnetName: String?, magnetHash: String?
        if let selector = detail["magnet"].text {
            for element in try document.select(selector).array().prefix(200) {
                let raw = try element.attr("href").trimmingCharacters(in: .whitespacesAndNewlines)
                guard let parsed = parsedMagnet(raw) else { continue }
                magnetName = URLComponents(string: raw)?.queryItems?.first(where: { $0.name == "dn" })?.value
                magnetHash = parsed.hash
                parsed.trackers.forEach(keepTracker)
                break
            }
        }
        let table = detail["table"]
        let hashLabels = Set(detail["infoHashLabels"].strings.map { $0.lowercased() })
        let trackerLabels = Set(detail["trackerLabels"].strings.map { $0.lowercased() })
        var hash = magnetHash
        if let rows = table["rows"].text, let label = table["label"].text, let value = table["value"].text {
            // The document is already byte- and node-bounded. A long file list may
            // precede the hash, even after the last tracker we intend to keep.
            for row in try document.select(rows).array() {
                try Task.checkCancellation()
                let key = try row.select(label).text().trimmingCharacters(in: .whitespacesAndNewlines).lowercased().trimmingCharacters(in: CharacterSet(charactersIn: ": "))
                guard hashLabels.contains(key) || (selected.count < limit && trackerLabels.contains(key)) else { continue }
                let text = try row.select(value).text().trimmingCharacters(in: .whitespacesAndNewlines)
                if hashLabels.contains(key) {
                    guard text.range(of: "^[A-Fa-f0-9]{40}$", options: .regularExpression) != nil else { continue }
                    if let hash, hash != text.lowercased() {
                        return .unavailable("The source supplied conflicting torrent identities.")
                    }
                    hash = text.lowercased()
                } else { keepTracker(text) }
            }
        }
        guard let hash else { return .unavailable("No verified torrent was found. Signing in to this source may reveal it.") }
        var components = URLComponents(); components.scheme = "magnet"
        components.queryItems = [URLQueryItem(name: "xt", value: "urn:btih:" + hash), URLQueryItem(name: "dn", value: sourceText(magnetName ?? title, limit: 120))] + selected.map { URLQueryItem(name: "tr", value: $0) }
        components.percentEncodedQuery = components.percentEncodedQuery?.replacingOccurrences(of: "+", with: "%2B")
        guard let magnet = components.url else { throw SourceError.invalid("The source torrent could not be represented safely.") }
        return .torrent(TorrentAcquisition(magnet: magnet, infoHash: hash, trackers: selected.compactMap(URL.init(string:))))
    }
    private static func parsedMagnet(_ raw: String) -> (hash: String, trackers: [String])? {
        guard raw.count <= 4096, raw.lowercased().hasPrefix("magnet:?"),
              let components = URLComponents(string: raw),
              let value = components.queryItems?.first(where: { $0.name == "xt" && $0.value?.lowercased().hasPrefix("urn:btih:") == true })?.value else { return nil }
        let hash = String(value.dropFirst(9))
        let normalized: String
        if hash.range(of: "^[A-Fa-f0-9]{40}$", options: .regularExpression) != nil { normalized = hash.lowercased() }
        else if hash.range(of: "^[A-Za-z2-7]{32}$", options: .regularExpression) != nil {
            let alphabet = Array("abcdefghijklmnopqrstuvwxyz234567".utf8)
            var buffer: UInt32 = 0, bits = 0, bytes = Data()
            for character in hash.lowercased().utf8 {
                guard let value = alphabet.firstIndex(of: character) else { return nil }
                buffer = (buffer << 5) | UInt32(value); bits += 5
                if bits >= 8 { bits -= 8; bytes.append(UInt8((buffer >> bits) & 255)); buffer &= (1 << bits) - 1 }
            }
            normalized = bytes.map { String(format: "%02x", $0) }.joined()
        }
        else { return nil }
        return (normalized, components.queryItems?.filter { $0.name == "tr" }.compactMap(\.value) ?? [])
    }
}

extension HTMLSourceRuntime {
    /// Independent protected-page evidence only; never execute page scripts or infer
    /// success merely because a login form disappeared.
    static func verify(page: HTMLSourcePage, configurationRaw auth: SourceJSON) throws -> HTMLSourceVerification {
        guard auth["type"].text == "html-form", page.body.count <= 3 * 1024 * 1024 else { throw SourceError.tooLarge }
        _ = try SourceURLPolicy.validate(page.finalURL, hosts: Set(auth["cookieHosts"].strings))
        if [401, 403].contains(page.status) { return .anonymous }
        guard (200..<300).contains(page.status), let html = String(data: page.body, encoding: .utf8) else { return .inconclusive }
        let document = try SwiftSoup.parseHTML(html, page.finalURL.absoluteString)
        guard try document.getAllElements().size() <= 50_000 else { throw SourceError.tooLarge }
        let rules = auth["verify"], hints = rules["loginHints"].strings.map { $0.lowercased() }
        if hints.contains(where: page.finalURL.path.lowercased().contains) { return .anonymous }
        let forms = try document.select(rules["passwordForm"].text ?? "form:has(input[type=password])")
        for query in rules["loginForms"].strings where !(try document.select(query)).isEmpty() { return .anonymous }
        for element in try document.select("meta[http-equiv=refresh]").array() {
            let content = try element.attr("content").lowercased()
            if content.contains("url"), hints.contains(where: content.contains) { return .anonymous }
        }
        for element in try document.select("script:not([src])").array() {
            let script = element.data().lowercased()
            let pattern = #"(?:window\.)?location(?:\.href|\.replace|\.assign)?\s*(?:=|\()\s*['\"]([^'\"]+)['\"]"#
            let regex = try NSRegularExpression(pattern: pattern)
            let ns = script as NSString
            for match in regex.matches(in: script, range: NSRange(script.startIndex..., in: script)) {
                let target = ns.substring(with: match.range(at: 1))
                if hints.contains(where: target.contains) { return .anonymous }
            }
        }
        let challenge = auth["challenge"], markers = challenge["markers"].strings.map { $0.lowercased() }
        if !markers.isEmpty {
            let page = String(html.prefix(3 * 1024 * 1024)).lowercased()
            if markers.contains(where: page.contains) { return .inconclusive }
            if let selector = challenge["noticeSelector"].text {
                let notice = try document.select(selector).text().lowercased()
                if challenge["noticeWords"].strings.map({ $0.lowercased() }).contains(where: notice.contains) { return .inconclusive }
            }
        }
        // Native verification deliberately declines ambiguous password-only pages
        // even if shared navigation shows Logout. A change-password page is not
        // independent proof that this configured member endpoint verified login.
        if !forms.isEmpty() { return .inconclusive }
        for rule in rules["authenticated"].array { if try verifyRule(rule, document: document) { return .authenticated } }
        return .inconclusive
    }
    private static func verifyRule(_ rule: SourceJSON, document: Document) throws -> Bool {
        if let selector = rule["selector"].text {
            return try document.select(selector).size() >= (Int(rule["minCount"].text ?? "1") ?? 1)
        }
        if !rule["textAny"].strings.isEmpty {
            let text = try document.body()?.text().lowercased() ?? ""
            let matches = rule["textAny"].strings.filter { word in
                let escaped = NSRegularExpression.escapedPattern(for: word.lowercased())
                return text.range(of: "(?<![\\p{L}\\p{N}])" + escaped + "(?![\\p{L}\\p{N}])", options: .regularExpression) != nil
            }.count
            return matches >= (Int(rule["minMatches"].text ?? "1") ?? 1)
        }
        guard !rule["all"].array.isEmpty else { return false }
        for child in rule["all"].array { if try !verifyRule(child, document: document) { return false } }
        return true
    }
}
