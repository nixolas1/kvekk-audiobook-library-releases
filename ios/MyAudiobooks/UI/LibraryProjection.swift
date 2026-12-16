import Foundation
import SharedCore

enum LibrarySourceFilter {
    static func excluded(legacy: String, raw: String, available: @autoclosure () -> [String]) -> Set<String> {
        // Keep old books visible even when their provider no longer has a filter switch.
        if !raw.isEmpty { return Set(raw.split(separator: "|").map(String.init).filter { !NativeSourceProviders.isHidden($0) }) }
        if legacy.isEmpty || legacy == "all" || NativeSourceProviders.isHidden(legacy) { return [] }
        if legacy == "without_goodreads" { return ["goodreads"] }
        return Set(available().filter { !NativeSourceProviders.isHidden($0) }).subtracting([legacy])
    }
    static func label(id: String, name: String?) -> String {
        if NativeSourceProviders.isHidden(id) { return "Saved books" }
        if id == "no.deichman.libby" { return "Libby" }
        if let name = name?.trimmingCharacters(in: .whitespacesAndNewlines), !name.isEmpty { return name }
        switch id {
        case "", "local": return "Imported audio"
        case "goodreads": return "Goodreads"
        case "audible": return "Audible"
        case "audible.owned": return "Audible library"
        case "audible.catalog": return "Audible catalog"
        case "librivox": return "LibriVox"
        case "libby": return "Libby"
        case "annas-archive": return "Anna’s Archive"
        case "audiobookbay": return "Audiobook Bay"
        case "soulseek": return "Soulseek"
        case "audiobookshelf": return "Audiobookshelf"
        case "librofm": return "Libro.fm"
        case "kobo": return "Kobo"
        case "downpour": return "Downpour"
        default: return id
        }
    }
}

enum LibraryProjection {
    static func normalize(_ value: String) -> String { CatalogRules().normalize(text: value) }
    static func authors(_ credits: String) -> [String] {
        let roles = #"\s*(?:[-–—:]\s*|[(\[]\s*)(?:translator|translated by|narrator|narrated by|introduction(?: and notes)? by|foreword by|afterword by|editor|edited by|illustrator|illustrated by)\.?\s*[)\]]?\s*$"#
        let authorRole = #"\s*(?:[-–—:]\s*|[(\[]\s*)author\s*[)\]]?\s*$"#
        return Array(Set(credits.components(separatedBy: CharacterSet(charactersIn: ",;"))
            .filter { $0.range(of: roles, options: [.regularExpression, .caseInsensitive]) == nil }
            .flatMap { $0.replacingOccurrences(of: #"\s*(?:&|\band\b)\s*"#, with: ",", options: [.regularExpression, .caseInsensitive]).components(separatedBy: ",") }
            .map { normalize($0.replacingOccurrences(of: authorRole, with: "", options: [.regularExpression, .caseInsensitive])) }
            .filter { !$0.isEmpty })).sorted()
    }
    static func seriesKey(series: String?, author: String, id: String) -> String? {
        let name = normalize(SearchRanking.shared.seriesName(series: series))
        guard !name.isEmpty else { return nil }
        let names = authors(author)
        return name + "|" + (names.isEmpty || names.contains("unknown author") ? "unknown:" + id : names.joined(separator: ";"))
    }
    static func position(_ series: String?) -> Double { SearchRanking.shared.seriesPosition(series: series)?.doubleValue ?? .greatestFiniteMagnitude }
}

struct LibraryProjectionItem: Hashable, Sendable {
    let id: String
    let title: String
    let author: String
    var series: String?
    let source: String
    let added: Date
    let played: Date?
    let finished: Bool
    let directory: String
    let filenames: [String]
    var started: Bool = false
    var release: String? = nil
    var duration: Double = 0
    var size: Int64 = 0
    var narrator: String? = nil
    var readStatusOnly: Bool { added == LibraryBook.readStatusDate }
}
struct LibraryProjectionRequest: Hashable, Sendable {
    let items: [LibraryProjectionItem]
    let root: URL
    let query: String
    let status: String
    let source: String
    let sort: String
    var selectedIDs: Set<String>? = nil
    var cloudIDs: Set<String> = []
    var descending: Bool? = nil
}
struct LibraryProjectionResult: Sendable {
    let ids: [String]
    let keys: [String]
    let shelves: [String: [String]]
    let audioIDs: Set<String>
    let continueIDs: [String]
    let cloudIDs: Set<String>
    var continueID: String? { continueIDs.first }
    let allSeriesMembers: [String: [String]]
    let seriesTitles: [String: String]
    let sourceCounts: [String: Int]
}
extension LibraryProjection {
    static func prepare(_ request: LibraryProjectionRequest) -> LibraryProjectionResult {
        func safe(_ component: String) -> Bool { !component.isEmpty && component != "." && component != ".." && !component.contains("/") && !component.contains("\\") }
        let root = request.root.standardizedFileURL.resolvingSymlinksInPath()
        // Series actions include filtered-out volumes only inside the current list. Resolve
        // series after scoping so even inferred membership cannot cross the list boundary.
        let listBooks = request.items.filter { request.selectedIDs?.contains($0.id) != false }
        let sourceCounts = listBooks.reduce(into: [String: Int]()) { counts, book in
            if !NativeSourceProviders.isHidden(book.source) { counts[book.source, default: 0] += 1 }
        }
        let audio = Set(listBooks.filter { book in
            guard safe(book.directory), !book.filenames.isEmpty else { return false }
            let directory = root.appendingPathComponent(book.directory).standardizedFileURL
            guard directory.resolvingSymlinksInPath().pathComponents == directory.pathComponents else { return false }
            return book.filenames.allSatisfy { name in
                guard safe(name) else { return false }
                let url = directory.appendingPathComponent(name)
                guard url.resolvingSymlinksInPath().pathComponents == url.pathComponents,
                      let values = try? url.resourceValues(forKeys: [.isRegularFileKey, .fileSizeKey]) else { return false }
                return values.isRegularFile == true && (values.fileSize ?? 0) > 0
            }
        }.map(\.id))
        let resolvedItems = LibrarySeriesRecovery.resolve(listBooks)
        let terms = normalize(request.query).split(separator: " ").map(String.init)
        let excluded = Set(request.source.dropFirst(10).split(separator: "|").map(String.init))
        let recent = request.sort == "played" || request.sort == "recent"
        let visible = resolvedItems.filter { book in
            guard request.source == "all" || (request.source.hasPrefix("__exclude:") ? !excluded.contains(book.source) : book.source == request.source)
            else { return false }
            if !terms.isEmpty {
                let haystack = normalize([book.title, book.author, book.series ?? "", book.narrator ?? ""].joined(separator: " "))
                guard terms.allSatisfy({ haystack.contains($0) }) else { return false }
            }
            switch request.status {
            case "notStarted": return !book.finished && !book.started && book.played == nil
            case "finished": return book.finished
            case "unfinished": return !book.finished
            case "progress": return !book.finished && book.started
            case "downloaded": return audio.contains(book.id)
            case "cloud": return request.cloudIDs.contains(book.id)
            case "missing": return !book.readStatusOnly && !audio.contains(book.id) && !request.cloudIDs.contains(book.id)
            default: return true
            }
        }
        let items = visible.filter { !recent || ($0.played?.timeIntervalSince1970 ?? 0) > 0 }.sorted { a, b in
            if a.readStatusOnly != b.readStatusOnly { return !a.readStatusOnly }
            func row(_ value: LibraryProjectionItem) -> LibraryProjectionRow {
                LibraryProjectionRow(id: value.id, title: value.title, author: value.author, searchable: "", source: value.source,
                    finished: value.finished, audio: audio.contains(value.id), added: value.added, played: value.played ?? .distantPast,
                    seriesKey: "", seriesPosition: 0, release: value.release, duration: value.duration, size: value.size,
                    narrator: value.narrator)
            }
            return PreparedLibraryProjection.compare(row(a), row(b), sort: request.sort, descending: request.descending)
        }
        var keys: [String] = [], shelves: [String: [LibraryProjectionItem]] = [:]
        for item in items {
            let key = item.readStatusOnly ? "read-status" : (seriesKey(series: item.series, author: item.author, id: item.id) ?? "standalone")
            if shelves[key] == nil { keys.append(key) }
            shelves[key, default: []].append(item)
        }
        let ordered = shelves.mapValues { entries in
            guard let first = entries.first, !first.readStatusOnly, seriesKey(series: first.series, author: first.author, id: first.id) != nil else { return entries.map(\.id) }
            return entries.enumerated().sorted { a, b in
                let ap = position(a.element.series), bp = position(b.element.series)
                return ap == bp ? a.offset < b.offset : ap < bp
            }.map { $0.element.id }
        }
        let resume = visible.filter { !$0.finished && $0.started && (audio.contains($0.id) || request.cloudIDs.contains($0.id)) }
            .sorted { a, b in
                if a.played == b.played { return a.id < b.id }
                return (a.played ?? .distantPast) > (b.played ?? .distantPast)
            }.map(\.id)
        let allMembers = Dictionary(grouping: resolvedItems, by: { seriesKey(series: $0.series, author: $0.author, id: $0.id) ?? "standalone" }).mapValues { $0.map(\.id) }
        let seriesTitles = Dictionary(resolvedItems.compactMap { item -> (String, String)? in
            guard let key = seriesKey(series: item.series, author: item.author, id: item.id) else { return nil }
            return (key, SearchRanking.shared.seriesName(series: item.series))
        }, uniquingKeysWith: { first, _ in first })
        return LibraryProjectionResult(ids: items.map(\.id), keys: keys, shelves: ordered, audioIDs: audio, continueIDs: resume,
            cloudIDs: request.cloudIDs, allSeriesMembers: allMembers, seriesTitles: seriesTitles, sourceCounts: sourceCounts)
    }
}
