import CoreFoundation
import Foundation

enum LibbyProtocol {
    static func trustedPlayer(_ url: URL) -> Bool {
        guard url.scheme == "https", url.user == nil, url.password == nil, url.port == nil || url.port == 443,
              let host = url.host?.lowercased() else { return false }
        guard !host.hasPrefix("."), !host.contains("..") else { return false }
        return host.hasSuffix(".libbyapp.com") || host.hasSuffix(".overdrive.com")
            || host.hasSuffix(".listen.libbyshelf.com")
    }

    static func validCardID(_ value: String) -> Bool {
        value.range(of: #"^[A-Za-z0-9_-]{1,256}\z"#, options: .regularExpression) != nil
    }

    static func validTitleID(_ value: String) -> Bool {
        value.range(of: #"^[0-9]{1,40}\z"#, options: .regularExpression) != nil
    }

    static func text(_ raw: Any?, limit: Int = 200) -> String? {
        guard let value = (raw as? String)?.trimmingCharacters(in: .whitespacesAndNewlines),
              !value.isEmpty, value != "null", value.count <= limit,
              !value.unicodeScalars.contains(where: CharacterSet.controlCharacters.contains) else { return nil }
        return value
    }

    static func number(_ raw: Any?) -> Int? {
        guard let value = raw as? NSNumber, CFGetTypeID(value) != CFBooleanGetTypeID(),
              let result = Int(value.stringValue), result >= 0 else { return nil }
        return result
    }

    static func identifier(_ raw: Any?) -> String? {
        text(raw, limit: 256) ?? number(raw).map { String($0) }
    }

    static func period(_ raw: Any?) -> LibbyPeriod? {
        guard let pair = raw as? [Any], pair.count == 2, let amount = number(pair.first), amount > 0,
              let units = pair.last as? String, ["days", "hours"].contains(units) else { return nil }
        return LibbyPeriod(amount: amount, units: units)
    }

    static func reserveID(_ raw: Any?) -> String? {
        guard let value = text(raw), let parsed = UUID(uuidString: value) else { return nil }
        return parsed.uuidString.lowercased()
    }

    private static func date(_ raw: Any?) -> Date? {
        guard let value = text(raw) else { return nil }
        let formatter = ISO8601DateFormatter()
        if let date = formatter.date(from: value) { return date }
        formatter.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        return formatter.date(from: value)
    }

    private static func cards(_ root: [String: Any], accountID: String, now: Date) throws -> [LibbyCard] {
        guard let rows = root["cards"] as? [[String: Any]], rows.count <= 500 else { throw LibbyError.invalidResponse }
        var seen = Set<String>()
        return try rows.map { row in
            guard let id = identifier(row["cardId"]), validCardID(id), seen.insert(id).inserted else {
                throw LibbyError.invalidResponse
            }
            let library = row["library"] as? [String: Any] ?? [:]
            let keys = [row["advantageKey"], library["baseKey"], library["preferredKey"]]
                .compactMap { text($0) }.filter(LibbyLibrary.validKey)
            let periods = row["lendingPeriods"] as? [String: [String: Any]]
            let expiry = text(row["expireTime"])
            let expired = row["isExpired"] as? Bool == true || (expiry != nil && (date(expiry) ?? .distantPast) <= now)
            func quantities(_ field: String) throws -> [String: Int] {
                guard let values = row[field] as? [String: Any] else { return [:] }
                var output: [String: Int] = [:]
                for key in ["loan", "audiobook", "hold"] {
                    guard let raw = values[key], !(raw is NSNull) else { continue }
                    guard let value = number(raw) else { throw LibbyError.invalidResponse }
                    output[key] = value
                }
                return output
            }
            return LibbyCard(cardID: id, accountID: accountID, name: text(row["cardName"]),
                libraryName: text(library["name"]), libraryKey: keys.first, libraryKeys: Set(keys),
                websiteID: identifier(library["websiteId"]) ?? identifier(row["websiteId"]),
                isExpired: expired, isSuspended: row["isSuspended"] as? Bool == true,
                canPlaceHolds: row["canPlaceHolds"] as? Bool == true,
                counts: try quantities("counts"), limits: try quantities("limits"),
                preferredPeriod: period(periods?["audiobook"]?["preference"]))
        }
    }

    static func snapshot(_ root: [String: Any], accountID: String, now: Date = Date()) throws -> LibbySnapshot {
        let cards = try Self.cards(root, accountID: accountID, now: now)
        let byID = Dictionary(uniqueKeysWithValues: cards.map { ($0.id, $0) })
        let loans = try Self.loans(root, byID: byID, accountID: accountID)
        guard let entries = (root["holds"] ?? []) as? [[String: Any]], entries.count <= 2_000 else {
            throw LibbyError.invalidResponse
        }
        var seen = Set<String>()
        let holds = try entries.compactMap { row -> LibbyHold? in
            guard let cardID = identifier(row["cardId"]), let card = byID[cardID],
                  let id = identifier(row["id"]), validTitleID(id) else { throw LibbyError.invalidResponse }
            if let key = text(row["libraryKey"]), !card.libraryKeys.contains(key) { throw LibbyError.invalidResponse }
            if let website = identifier(row["websiteId"]), let expected = card.websiteID, website != expected {
                throw LibbyError.invalidResponse
            }
            guard seen.insert(cardID + ":" + id).inserted else { return nil }
            return LibbyHold(titleID: id, title: text(row["title"], limit: 1000) ?? "Title on hold", card: card,
                position: number(row["holdListPosition"]).flatMap { $0 > 0 ? $0 : nil })
        }
        return LibbySnapshot(cards: cards, loans: loans, holds: holds)
    }

    /// Standalone parsing supports partial fixtures. An authenticated sync always requires the owning card.
    static func loans(_ root: [String: Any]) throws -> [LibbyLoan] {
        let cards = try Self.cards(root, accountID: "", now: Date())
        return try loans(root, byID: Dictionary(uniqueKeysWithValues: cards.map { ($0.id, $0) }), accountID: nil)
    }

    private static func loans(_ root: [String: Any], byID: [String: LibbyCard], accountID: String?) throws -> [LibbyLoan] {
        guard let entries = root["loans"] as? [[String: Any]], entries.count <= 2000 else { throw LibbyError.invalidResponse }
        var seen: [String: LibbyLoan] = [:]
        return try entries.compactMap { entry -> LibbyLoan? in
            let type = (entry["type"] as? [String: Any])?["id"] as? String ?? entry["type"] as? String
            guard type == "audiobook" else { return nil }
            guard let id = identifier(entry["id"]), validTitleID(id),
                  let cardID = identifier(entry["cardId"]), validCardID(cardID),
                  let title = text(entry["title"], limit: 1000) else { throw LibbyError.invalidResponse }
            let card = byID[cardID]
            if accountID != nil {
                guard let card, card.accountID == accountID else { throw LibbyError.invalidResponse }
                if let key = text(entry["libraryKey"]), !card.libraryKeys.contains(key) { throw LibbyError.invalidResponse }
                if let website = identifier(entry["websiteId"]), let expected = card.websiteID, expected != website {
                    throw LibbyError.invalidResponse
                }
            }
            let covers = entry["covers"] as? [String: [String: Any]] ?? [:]
            let cover = covers.values.sorted { ($0["width"] as? Int ?? 0) > ($1["width"] as? Int ?? 0) }
                .compactMap { ($0["href"] as? String).flatMap(URL.init(string:)) }
                .first { $0.scheme == "https" && $0.user == nil && $0.password == nil }
            let due = date(entry["expireDate"])
            if entry["expireDate"] != nil, !(entry["expireDate"] is NSNull), due == nil { throw LibbyError.invalidResponse }
            let loan = LibbyLoan(titleID: id, cardID: cardID, title: title,
                author: text(entry["firstCreatorName"], limit: 1000) ?? "Unknown author", coverURL: cover,
                libraryKey: card?.libraryKey, websiteID: card?.websiteID, dueAt: due, libraryName: card?.libraryName,
                reserveID: reserveID(entry["reserveId"]), accountID: accountID, cardName: card?.name,
                libraryKeys: card?.libraryKeys ?? [])
            if let existing = seen[loan.id] {
                guard existing == loan else { throw LibbyError.invalidResponse }
                return nil
            }
            seen[loan.id] = loan
            return loan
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
