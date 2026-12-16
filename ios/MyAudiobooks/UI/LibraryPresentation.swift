import Foundation
import SharedCore

struct LibraryPresentation {
    var query = ""
    var status = "all"
    var source = "all"
    var sort = "added"
    func books(_ books: [LibraryBook], hasAudio: (LibraryBook) -> Bool) -> [LibraryBook] {
        let normalized = CatalogRules().normalize(text: query)
        return books.filter { book in
            (source == "all" || (book.sourceID ?? "local") == source)
            && (status == "all" || (status == "finished" && book.finished) || (status == "unfinished" && !book.finished)
                || (status == "downloaded" && hasAudio(book)) || (status == "missing" && !hasAudio(book)))
            && (normalized.isEmpty || CatalogRules().normalize(text: book.title + " " + book.author + " " + (book.series ?? "")).contains(normalized))
        }.sorted { a, b in
            switch sort {
            case "title": return a.title.localizedStandardCompare(b.title) == .orderedAscending
            case "author": return a.author.localizedStandardCompare(b.author) == .orderedAscending
            case "played": return (a.lastPlayedAt ?? .distantPast) > (b.lastPlayedAt ?? .distantPast)
            default: return a.addedAt > b.addedAt
            }
        }
    }
    static func authorCredits(_ credits: String) -> [String] {
        let contributor = #"\s*(?:[-–—:]\s*|[(\[]\s*)(?:translator|translated by|narrator|narrated by|introduction(?: and notes)? by|foreword by|afterword by|editor|edited by|illustrator|illustrated by)\.?\s*[)\]]?\s*$"#
        let author = #"\s*(?:[-–—:]\s*|[(\[]\s*)author\s*[)\]]?\s*$"#
        let names = credits.components(separatedBy: CharacterSet(charactersIn: ",;"))
            .filter { $0.range(of: contributor, options: [.regularExpression, .caseInsensitive]) == nil }
            .map { $0.replacingOccurrences(of: author, with: "", options: [.regularExpression, .caseInsensitive]) }
            .flatMap { $0.replacingOccurrences(of: #"\s*(?:\band\b|&)\s*"#, with: ";", options: [.regularExpression, .caseInsensitive]).components(separatedBy: ";") }
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }.filter { !$0.isEmpty }
        var seen = Set<String>()
        return names.filter { seen.insert(CatalogRules().normalize(text: $0)).inserted }
    }
    static func authors(_ credits: String) -> [String] { Array(Set(authorCredits(credits).map { CatalogRules().normalize(text: $0) })).sorted() }
    static func seriesKey(_ book: LibraryBook) -> String { seriesKey(book.sourceSeed, fallbackID: book.id) }
    static func seriesKey(_ book: SourceBook, fallbackID: String? = nil) -> String {
        let name = SearchRanking.shared.seriesName(series: book.series)
        guard !name.isEmpty else { return "" }
        let names = authors(book.author)
        let identity = names.isEmpty || names.contains("unknown author") ? "unknown:" + (fallbackID ?? book.id) : names.joined(separator: ";")
        return name + "|" + identity
    }
}

struct LibraryProjectionRow: Sendable {
    let id: String
    let title: String
    let author: String
    let searchable: String
    let source: String
    let finished: Bool
    let audio: Bool
    let added: Date
    let played: Date
    let seriesKey: String
    let seriesPosition: Double
    var release: String? = nil
    var duration: Double = 0
    var size: Int64 = 0
    var narrator: String? = nil
}
struct PreparedLibraryProjection: Sendable {
    let ids: [String]
    let shelves: [[String]]
    static func prepare(rows: [LibraryProjectionRow], query: String, status: String, source: String, sort: String) -> Self {
        let selected = rows.filter {
            (source == "all" || $0.source == source) && (query.isEmpty || $0.searchable.contains(query)) && (sort != "played" || $0.played != .distantPast)
            && (status == "all" || (status == "finished" && $0.finished) || (status == "unfinished" && !$0.finished) || (status == "downloaded" && $0.audio) || (status == "missing" && !$0.audio))
        }.sorted { a, b in
            compare(a, b, sort: sort)
        }
        var keys: [String] = []; var grouped: [String: [LibraryProjectionRow]] = [:]
        for row in selected {
            let key = row.seriesKey.isEmpty ? "standalone" : row.seriesKey
            if grouped[key] == nil { keys.append(key) }; grouped[key, default: []].append(row)
        }
        let shelves = keys.map { key in
            let entries = grouped[key] ?? []
            return (key == "standalone" ? entries : entries.sorted { $0.seriesPosition == $1.seriesPosition ? $0.title.localizedStandardCompare($1.title) == .orderedAscending : $0.seriesPosition < $1.seriesPosition }).map(\.id)
        }
        return Self(ids: selected.map(\.id), shelves: shelves)
    }
    static func descendingByDefault(_ sort: String) -> Bool {
        ["added", "release", "recent", "played", "size"].contains(sort)
    }

    static func compare(_ a: LibraryProjectionRow, _ b: LibraryProjectionRow, sort: String,
                        descending direction: Bool? = nil) -> Bool {
        let descending = direction ?? descendingByDefault(sort)
        func optional<T: Comparable>(_ x: T?, _ y: T?) -> Bool? {
            if x == nil && y == nil { return nil }
            guard let x else { return false }
            guard let y else { return true }
            return x == y ? nil : descending ? x > y : x < y
        }
        func name(_ value: String?) -> String? {
            guard let clean = value?.trimmingCharacters(in: .whitespacesAndNewlines),
                  !clean.isEmpty, clean.lowercased() != "unknown author" else { return nil }
            return clean.folding(options: [.caseInsensitive, .diacriticInsensitive], locale: .current)
        }
        let ordered: Bool?
        switch sort {
        case "title":
            let result = a.title.localizedStandardCompare(b.title)
            ordered = result == .orderedSame ? nil : result == (descending ? .orderedDescending : .orderedAscending)
        case "author": ordered = optional(name(a.author), name(b.author))
        case "narrator": ordered = optional(name(a.narrator), name(b.narrator))
        case "release": ordered = optional(validRelease(a.release), validRelease(b.release))
        case "duration": ordered = optional(a.duration.isFinite && a.duration > 0 ? a.duration : nil, b.duration.isFinite && b.duration > 0 ? b.duration : nil)
        case "size": ordered = optional(a.size > 0 ? a.size : nil, b.size > 0 ? b.size : nil)
        case "played", "recent": ordered = optional(a.played, b.played) ?? (a.added == b.added ? nil : a.added > b.added)
        default: ordered = optional(a.added > Date(timeIntervalSince1970: 0) ? a.added : nil, b.added > Date(timeIntervalSince1970: 0) ? b.added : nil)
        }
        if let ordered { return ordered }
        let title = a.title.localizedStandardCompare(b.title)
        if title != .orderedSame { return title == .orderedAscending }
        let author = a.author.localizedStandardCompare(b.author)
        return author == .orderedSame ? a.id < b.id : author == .orderedAscending
    }
    static func validRelease(_ value: String?) -> String? {
        guard let value, value.utf8.count == 10 else { return nil }
        let parts = value.split(separator: "-", omittingEmptySubsequences: false)
        guard parts.count == 3, parts[0].count == 4, parts[1].count == 2, parts[2].count == 2,
              parts.allSatisfy({ $0.utf8.allSatisfy { (48...57).contains($0) } }),
              let year = Int(parts[0]), year > 0, let month = Int(parts[1]), (1...12).contains(month), let day = Int(parts[2]) else { return nil }
        let leap = year % 4 == 0 && (year % 100 != 0 || year % 400 == 0)
        let lengths = [31, leap ? 29 : 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31]
        guard (1...lengths[month - 1]).contains(day) else { return nil }
        return value
    }
}
