import Foundation
import SharedCore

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
}
struct LibraryProjectionRequest: Hashable, Sendable {
    let items: [LibraryProjectionItem]
    let root: URL
    let query: String
    let status: String
    let source: String
    let sort: String
}
struct LibraryProjectionResult: Sendable {
    let ids: [String]
    let keys: [String]
    let shelves: [String: [String]]
    let audioIDs: Set<String>
    let continueID: String?
    let allSeriesMembers: [String: [String]]
    let seriesTitles: [String: String]
}
extension LibraryProjection {
    static func prepare(_ request: LibraryProjectionRequest) -> LibraryProjectionResult {
        func safe(_ component: String) -> Bool { !component.isEmpty && component != "." && component != ".." && !component.contains("/") && !component.contains("\\") }
        let root = request.root.standardizedFileURL.resolvingSymlinksInPath()
        let audio = Set(request.items.filter { book in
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
        let resolvedItems = LibrarySeriesRecovery.resolve(request.items)
        let query = normalize(request.query)
        let excluded = Set(request.source.dropFirst(10).split(separator: "|").map(String.init))
        let items = resolvedItems.filter { book in
            (query.isEmpty || normalize(book.title + " " + book.author + " " + (book.series ?? "")).contains(query)) &&
            (request.source == "all" || (request.source.hasPrefix("__exclude:") ? !excluded.contains(book.source) : book.source == request.source)) &&
            (request.status == "all" || (request.status == "notStarted" && !book.finished && !book.started && book.played == nil) || (request.status == "finished" && book.finished) || (request.status == "unfinished" && !book.finished) || (request.status == "progress" && !book.finished && book.played != nil) || (request.status == "downloaded" && audio.contains(book.id)) || (request.status == "missing" && !audio.contains(book.id)))
        }.sorted { a, b in
            func row(_ value: LibraryProjectionItem) -> LibraryProjectionRow {
                LibraryProjectionRow(id: value.id, title: value.title, author: value.author, searchable: "", source: value.source,
                    finished: value.finished, audio: audio.contains(value.id), added: value.added, played: value.played ?? .distantPast,
                    seriesKey: "", seriesPosition: 0, release: value.release, duration: value.duration, size: value.size)
            }
            return PreparedLibraryProjection.compare(row(a), row(b), sort: request.sort == "recent" ? "played" : request.sort)
        }
        var keys: [String] = [], shelves: [String: [LibraryProjectionItem]] = [:]
        for item in items {
            let key = seriesKey(series: item.series, author: item.author, id: item.id) ?? "standalone"
            if shelves[key] == nil { keys.append(key) }
            shelves[key, default: []].append(item)
        }
        let ordered = shelves.mapValues { entries in
            guard let first = entries.first, seriesKey(series: first.series, author: first.author, id: first.id) != nil else { return entries.map(\.id) }
            return entries.enumerated().sorted { a, b in
                let ap = position(a.element.series), bp = position(b.element.series)
                return ap == bp ? a.offset < b.offset : ap < bp
            }.map { $0.element.id }
        }
        let resume = request.items.filter { !$0.finished && $0.played != nil && audio.contains($0.id) }.max { ($0.played ?? .distantPast) < ($1.played ?? .distantPast) }?.id
        let allMembers = Dictionary(grouping: resolvedItems, by: { seriesKey(series: $0.series, author: $0.author, id: $0.id) ?? "standalone" }).mapValues { $0.map(\.id) }
        let seriesTitles = Dictionary(resolvedItems.compactMap { item -> (String, String)? in
            guard let key = seriesKey(series: item.series, author: item.author, id: item.id) else { return nil }
            return (key, SearchRanking.shared.seriesName(series: item.series))
        }, uniquingKeysWith: { first, _ in first })
        return LibraryProjectionResult(ids: items.map(\.id), keys: keys, shelves: ordered, audioIDs: audio, continueID: resume, allSeriesMembers: allMembers, seriesTitles: seriesTitles)
    }
}
