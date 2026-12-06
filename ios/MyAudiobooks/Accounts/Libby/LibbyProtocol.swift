import Foundation

enum LibbyProtocol {
    static func trustedPlayer(_ url: URL) -> Bool {
        guard url.scheme == "https", url.user == nil, url.password == nil, url.port == nil || url.port == 443,
              let host = url.host?.lowercased() else { return false }
        return host.hasSuffix(".libbyapp.com") || host.hasSuffix(".overdrive.com")
    }
    static func loans(_ root: [String: Any]) throws -> [LibbyLoan] {
        guard let entries = root["loans"] as? [[String: Any]], entries.count <= 2000 else { throw LibbyError.invalidResponse }
        let cards = root["cards"] as? [[String: Any]] ?? []
        var seen = Set<String>()
        return try entries.compactMap { entry in
            let type = (entry["type"] as? [String: Any])?["id"] as? String ?? entry["type"] as? String
            guard type == "audiobook" else { return nil }
            guard let id = entry["id"] as? String, id.range(of: "^[0-9]+$", options: .regularExpression) != nil,
                  let card = entry["cardId"] as? String, card.range(of: "^[A-Za-z0-9_-]+$", options: .regularExpression) != nil,
                  let title = entry["title"] as? String, !title.isEmpty else { throw LibbyError.invalidResponse }
            guard seen.insert(card + ":" + id).inserted else { return nil }
            let account = cards.first { $0["cardId"] as? String == card }
            let library = account?["library"] as? [String: Any]
            let covers = entry["covers"] as? [String: [String: Any]] ?? [:]
            let cover = covers.values.sorted { ($0["width"] as? Int ?? 0) > ($1["width"] as? Int ?? 0) }.compactMap { ($0["href"] as? String).flatMap(URL.init(string:)) }.first { $0.scheme == "https" }
            let key = [account?["advantageKey"], library?["baseKey"], library?["preferredKey"]].compactMap { $0 as? String }.first { $0.range(of: "^[a-z0-9-]+$", options: .regularExpression) != nil }
            let date = (entry["expireDate"] as? String).flatMap { ISO8601DateFormatter().date(from: $0) }
            return LibbyLoan(titleID: id, cardID: card, title: title, author: entry["firstCreatorName"] as? String ?? "Unknown author", coverURL: cover,
                libraryKey: key, websiteID: library?["websiteId"] as? String ?? account?["websiteId"] as? String,
                dueAt: date, libraryName: library?["name"] as? String)
        }
    }
    static func audio(_ root: [String: Any], web: URL) throws -> LibbyAudioPlan {
        guard trustedPlayer(web), let raw = root["spine"] as? [[String: Any]], !raw.isEmpty, raw.count <= 1000 else { throw LibbyError.invalidResponse }
        let spine = raw.sorted { ($0["-odread-spine-position"] as? Int ?? -1) < ($1["-odread-spine-position"] as? Int ?? -1) }
        var positions = Set<Int>(), offsets: [String: Double] = [:], elapsed = 0.0
        let signatures = root["-odread-cmpt-params"] as? [String] ?? []
        let parts = try spine.map { entry -> LibbyAudioPart in
            guard let position = entry["-odread-spine-position"] as? Int, position >= 0, positions.insert(position).inserted,
                  let path = entry["path"] as? String, let original = entry["-odread-original-path"] as? String,
                  let duration = entry["audio-duration"] as? Double, duration.isFinite, duration > 0,
                  elapsed + duration <= 31_536_000,
                  let rawURL = URL(string: path, relativeTo: web)?.absoluteURL,
                  var components = URLComponents(url: rawURL, resolvingAgainstBaseURL: false) else { throw LibbyError.invalidResponse }
            offsets[normalize(original)] = elapsed; elapsed += duration
            if signatures.indices.contains(position), !signatures[position].isEmpty { components.percentEncodedQuery = signatures[position] }
            guard let url = components.url, trustedPlayer(url), url.host == web.host else { throw LibbyError.unsafeURL }
            let bytes = (entry["-odread-file-bytes"] as? NSNumber)?.int64Value
            return LibbyAudioPart(url: url, expectedBytes: bytes.flatMap { $0 > 0 ? $0 : nil }, durationSeconds: duration)
        }
        var starts: [(String, Double)] = []
        func visit(_ items: [[String: Any]], depth: Int) throws {
            guard depth < 20, starts.count <= 10000 else { throw LibbyError.invalidResponse }
            for item in items {
                if let path = item["path"] as? String, let title = item["title"] as? String {
                    let pieces = path.split(separator: "#", maxSplits: 1, omittingEmptySubsequences: false)
                    if let base = pieces.first.flatMap({ offsets[normalize(String($0))] }) {
                        let fragment = pieces.count > 1 ? Double(pieces[1]) : 0
                        if let fragment, fragment.isFinite, fragment >= 0, base + fragment < elapsed { starts.append((title, base + fragment)) }
                    }
                }
                if let children = item["contents"] as? [[String: Any]] { try visit(children, depth: depth + 1) }
            }
        }
        if let toc = (root["nav"] as? [String: Any])?["toc"] as? [[String: Any]] { try visit(toc, depth: 0) }
        var seen = Set<String>(); starts = starts.filter { seen.insert($0.0 + "\u{0}" + String($0.1)).inserted }.sorted { $0.1 < $1.1 }
        let chapters = starts.enumerated().map { index, chapter in ProtectedAudioChapter(title: chapter.0, startSeconds: chapter.1, durationSeconds: (index + 1 < starts.count ? starts[index + 1].1 : elapsed) - chapter.1) }
        return LibbyAudioPlan(parts: parts, chapters: chapters)
    }
    static func decodePlayer(_ html: String, web: URL) throws -> [String: Any] {
        guard html.utf8.count <= 4 * 1024 * 1024, trustedPlayer(web),
              let marker = html.range(of: #"window\.eData\s*=\s*"#, options: .regularExpression) else { throw LibbyError.invalidResponse }
        let suffix = html[marker.upperBound...]
        guard suffix.first == "[" else { throw LibbyError.invalidResponse }
        var quoted = false, escaped = false, finish: String.Index?
        for index in suffix.indices {
            let char = suffix[index]
            if escaped { escaped = false; continue }
            if quoted && char == "\\" { escaped = true; continue }
            if char == "\"" { quoted.toggle() }
            if char == "]" && !quoted { finish = suffix.index(after: index); break }
        }
        guard let finish, let values = try JSONSerialization.jsonObject(with: Data(suffix[..<finish].utf8)) as? [String] else { throw LibbyError.invalidResponse }
        let host = web.host!.components(separatedBy: ".")[0]
        let buid = host.components(separatedBy: "-").last ?? host
        let key = Array(buid.reversed()).map { $0.wholeNumberValue ?? 0 }
        guard !key.isEmpty else { throw LibbyError.invalidResponse }
        let encoded = values.joined(separator: "\"")
        var bytes: [UInt8] = []; bytes.reserveCapacity(encoded.utf8.count)
        for (index, byte) in encoded.utf8.enumerated() {
            var value = Int(byte); let digit = key[index % key.count]
            if digit != 0 { value += (index + digit) % 94; if value > 126 { value = value % 126 + 32 } }
            guard value <= 127 else { throw LibbyError.invalidResponse }; bytes.append(UInt8(value))
        }
        guard let decoded = Data(base64Encoded: Data(bytes)), let root = try JSONSerialization.jsonObject(with: decoded) as? [String: Any],
              let book = root["b"] as? [String: Any] else { throw LibbyError.invalidResponse }
        return book
    }
    private static func normalize(_ path: String) -> String { String(path.split(separator: "?", maxSplits: 1).first ?? "").removingPercentEncoding?.trimmingCharacters(in: CharacterSet(charactersIn: "/")) ?? path }
}
