import Foundation

private extension SourceJSON {
    var hooplaID: String? {
        switch self {
        case .string(let raw): return HooplaID.valid(raw) ? raw : nil
        case .number(let number):
            guard number >= 0, number < 9_007_199_254_740_992, let id = Int64(exactly: number) else { return nil }
            return String(id)
        default: return nil
        }
    }

    func label(_ limit: Int = 500) -> String? {
        guard case .string(let raw) = self else { return nil }
        let clean = sourceText(raw, limit: limit)
        return clean.isEmpty || clean.lowercased() == "null" ? nil : clean
    }

    var names: [String] {
        let items: [SourceJSON]
        if case .array(let values) = self { items = values } else { items = [self] }
        return items.prefix(32).compactMap { $0["name"].label(200) ?? $0.label(200) }
    }

    var countRemaining: Int? {
        guard let count = hooplaID.flatMap(Int.init), count >= 0 else { return nil }
        return count
    }
}

enum HooplaProtocol {
    static func decode(_ data: Data) throws -> SourceJSON {
        guard let value = try? JSONDecoder().decode(SourceJSON.self, from: data) else { throw HooplaError.response }
        return value
    }

    static func graphData(_ data: Data) throws -> SourceJSON {
        let root = try decode(data)
        if let field = root.object["errors"] {
            guard case .array(let errors) = field else { throw HooplaError.response }
            for error in errors {
                let code = error["extensions"]["code"].text?.uppercased()
                let reason = error["message"].text?.lowercased() ?? ""
                if code == "UNAUTHENTICATED" || code == "FORBIDDEN" ||
                    reason.contains("unauthorized") || reason.contains("unauthenticated") {
                    throw HooplaError.signIn
                }
            }
            // Partial data cannot establish that a circulation is missing.
            if !errors.isEmpty { throw HooplaError.response }
        }
        guard case .object = root["data"] else { throw HooplaError.response }
        return root["data"]
    }

    static func token(_ data: Data) throws -> String {
        guard let raw = String(data: data, encoding: .utf8)?.trimmingCharacters(in: .whitespacesAndNewlines),
              !raw.isEmpty else { throw HooplaError.signIn }
        let token: String?
        if raw.first == "{" || raw.first == "\"" {
            let json = try decode(data)
            if case .string(let value) = json {
                token = value
            } else {
                token = ["token", "accessToken", "access_token"].compactMap { key -> String? in
                    if case .string(let value) = json[key] { return value }
                    return nil
                }.first
            }
        } else {
            token = raw
        }
        guard let token, HooplaID.validToken(token) else { throw HooplaError.signIn }
        return token
    }

    static func profile(_ data: Data, token: String) throws -> HooplaSession {
        let root = try decode(data)
        let user: SourceJSON
        if case .array(let users) = root {
            guard users.count == 1, let only = users.first else { throw HooplaError.response }
            user = only
        } else {
            user = root.object["user"] ?? root
        }
        guard let userID = user["id"].hooplaID ?? user["userId"].hooplaID,
              case .array(let rows) = user["patrons"], rows.count <= 100 else { throw HooplaError.response }
        let patrons = rows.compactMap { row -> HooplaPatron? in
            guard let id = row["id"].hooplaID else { return nil }
            let libraryID = row["library"]["id"].hooplaID ?? row["libraryId"].hooplaID
            let library = row["library"]["name"].label() ?? row["libraryName"].label() ?? row["name"].label()
            return HooplaPatron(id: id, libraryID: libraryID, library: library ?? "Public library")
        }
        guard let first = patrons.first else { throw HooplaError.noCards }
        let session = HooplaSession(token: token, userID: userID, patrons: patrons, patronID: first.id)
        guard session.isValid else { throw HooplaError.response }
        return session
    }

    static func genres(_ root: SourceJSON) throws -> [SourceTopicReference] {
        guard case .array(let rows) = root["genres"], rows.count <= 200 else { throw HooplaError.response }
        var seen = Set<String>()
        return rows.compactMap { row in
            guard let id = row["id"].hooplaID, let label = row["name"].label(200),
                  seen.insert(id).inserted else { return nil }
            return SourceTopicReference(sourceID: "hoopla", value: id, label: label, kind: "genre")
        }
    }

    static func search(_ root: SourceJSON) throws -> [SourceBook] {
        guard case .array(let rows) = root["search"]["hits"], rows.count <= 200 else { throw HooplaError.response }
        var seen = Set<String>()
        let results: [SourceBook] = rows.compactMap { row in
            guard let book = Self.book(row), seen.insert(book.bookID).inserted else { return nil }
            return book
        }
        if results.isEmpty && rows.contains(where: { $0["kind"]["id"].hooplaID == "8" }) { throw HooplaError.response }
        return results
    }

    static func detail(_ root: SourceJSON, expectedID: String) throws -> SourceBook {
        guard let book = Self.book(root["title"]), book.bookID == expectedID else { throw HooplaError.invalidTitle }
        return book
    }

    private static func book(_ row: SourceJSON) -> SourceBook? {
        guard row["kind"]["id"].hooplaID == "8",
              row["kind"]["name"].text.map({ $0.uppercased() == "AUDIOBOOK" }) ?? true,
              let id = row["id"].hooplaID, let link = HooplaID.product(id),
              let title = row["title"].label() else { return nil }
        let synopsis = row["synopsis"].label(20_000)
        let subtitle = row["subtitle"].label()
        var summary = synopsis ?? ""
        if let subtitle, !summary.lowercased().hasPrefix(subtitle.lowercased()) {
            summary = summary.isEmpty ? subtitle : subtitle + "\n\n" + summary
        }
        let authors = row["authors"].names
        let author = authors.isEmpty ? row["primaryArtist"]["name"].label() ?? "Unknown author" : authors.joined(separator: ", ")
        let narrator = row["readers"].names.joined(separator: ", ")
        let seconds = row["seconds"].text.flatMap(Double.init) ?? 0
        var tags = [String]()
        if case .bool(true) = row["abridged"] { tags.append("Abridged") }
        if let publisher = row["publisher"]["name"].label() { tags.append(publisher) }
        let day = String((row["releaseDate"].text ?? "").prefix(10))
        let year = row["year"].hooplaID.flatMap(Int.init).flatMap { (1000...9999).contains($0) ? String($0) : nil }
        return SourceBook(sourceID: "hoopla", bookID: id, title: title, author: author, summary: summary,
                          coverURL: HooplaID.cover(row["artKey"].hooplaID), series: row["series"].names.first,
                          narrator: narrator.isEmpty ? nil : narrator, releaseDate: calendarDay(day) == nil ? year : day,
                          durationSeconds: seconds.isFinite && seconds > 0 && seconds < 1e9 ? seconds : 0,
                          sizeBytes: 0, price: nil, availability: nil, tags: tags, sourceURL: link.absoluteString,
                          isbn: row["isbn"].hooplaID)
    }

    private static func calendarDay(_ raw: String) -> Date? {
        let parts = raw.split(separator: "-", omittingEmptySubsequences: false)
        guard raw.utf8.count == 10, parts.count == 3, parts[0].count == 4, parts[1].count == 2,
              let year = Int(parts[0]), let month = Int(parts[1]), let day = Int(parts[2]) else { return nil }
        let calendar = Calendar(identifier: .gregorian)
        let value = DateComponents(year: year, month: month, day: day)
        guard value.isValidDate(in: calendar) else { return nil }
        return calendar.date(from: value)
    }

    static func dueDate(_ raw: String) -> Date? {
        if let day = calendarDay(raw) {
            return Calendar(identifier: .gregorian).date(byAdding: .day, value: 1, to: day)?.addingTimeInterval(-1)
        }
        let formatter = ISO8601DateFormatter()
        if let date = formatter.date(from: raw) { return date }
        formatter.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        return formatter.date(from: raw)
    }

    static func offer(_ root: SourceJSON, expectedID: String, patronID: String, scope: UUID) throws -> HooplaOffer {
        let book = try detail(root, expectedID: expectedID)
        let row = root["title"]
        guard let circulation = row.object["circulation"] else { throw HooplaError.response }
        let access: HooplaAccess
        if case .null = circulation {
            let state = row["status"].text?.uppercased()
            if let license = HooplaLicense(code: row["licenseType"].text),
               state == nil || ["LIVE", "ACTIVE", "AVAILABLE"].contains(state ?? "") {
                access = .borrowable(license)
            } else {
                access = .unknown
            }
        } else {
            access = .borrowed(try loan(circulation, patronID: patronID))
        }
        return HooplaOffer(book: book, access: access, scope: scope)
    }

    private static func loan(_ row: SourceJSON, patronID: String) throws -> HooplaLoan {
        guard row["patron"]["id"].hooplaID == patronID else { throw HooplaError.changed }
        guard let id = row["id"].hooplaID, let raw = row["dueDate"].text, let due = dueDate(raw) else {
            throw HooplaError.response
        }
        let renewable: Bool
        if case .bool(true) = row["isRenewable"] { renewable = true } else { renewable = false }
        return HooplaLoan(id: id, patronID: patronID, dueAt: due, renewable: renewable)
    }

    static func shelf(_ root: SourceJSON, patronID: String, scope: UUID) throws -> HooplaShelf {
        guard case .array(let rows) = root["currentlyBorrowed"], rows.count <= 500 else { throw HooplaError.response }
        let remaining = root["remainingBorrows"]
        let allowance = HooplaAllowance(instant: remaining["instantBorrowsRemaining"].countRemaining
                                      ?? remaining["borrowsRemaining"].countRemaining,
                                        flex: remaining["flexBorrowsRemaining"].countRemaining)
        var loans = [HooplaOffer]()
        var seen = Set<String>()
        for row in rows {
            guard let kind = row["kind"]["id"].hooplaID else { throw HooplaError.response }
            guard kind == "8" else { continue }
            let circulation = row["circulation"]
            if let owner = circulation["patron"]["id"].hooplaID, owner != patronID { continue }
            guard let book = Self.book(row), seen.insert(book.bookID).inserted else { throw HooplaError.response }
            let current = try loan(circulation, patronID: patronID)
            loans.append(HooplaOffer(book: book, access: .borrowed(current), scope: scope))
        }
        return HooplaShelf(loans: loans, allowance: allowance)
    }
}
