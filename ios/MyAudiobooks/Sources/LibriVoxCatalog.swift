import Foundation

/// Official volunteer catalog. Recordings remain explicit ordered section-file selections.
enum LibriVoxCatalog {
    static let sourceID = "org.librivox.official"
    static let hosts: Set<String> = ["librivox.org", "www.librivox.org", "archive.org", "www.archive.org"]
    static func applies(_ package: SourcePackage) -> Bool {
        package.isNativeDeclaration && package.id == sourceID && package.hosts == hosts && package.raw["nativeAdapter"].text == "librivox-v1"
    }
    static func package() throws -> SourcePackage {
        let raw: [String: Any] = [
            "id": sourceID, "name": "LibriVox (official)", "version": "1.0.0", "protocolVersion": 1,
            "description": "Free public-domain recordings from the official LibriVox volunteer catalog. Choose MP3 sections hosted by Internet Archive.",
            "execution": "declarative-json", "nativeAdapter": "librivox-v1", "domains": hosts.sorted(), "baseUrl": "https://librivox.org/", "authentication": ["type": "none"],
            "capabilities": ["catalog.search", "catalog.details", "acquisition.resolve"],
            "search": ["url": "https://librivox.org/api/feed/audiobooks?title={query}&format=json&limit=25&coverart=1", "resultsPath": "books", "fields": ["id": "id", "title": "title"]],
            "details": ["url": "https://librivox.org/api/feed/audiobooks?id={id}&format=json&extended=1&coverart=1", "fields": ["id": "id", "title": "title"]],
            "acquisition": ["type": "files", "filesPath": "books[0].sections", "fileFields": ["name": "title"], "fileUrl": "https://archive.org/download/{id}/{name:path}", "sort": "document", "maxFiles": 500]
        ]
        return try SourcePackage(data: JSONSerialization.data(withJSONObject: raw, options: [.sortedKeys]), nativeDeclaration: true)
    }
    static func search(_ query: String, transport: any SourceTransport) async throws -> [SourceBook] {
        let query = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !query.isEmpty else { return [] }
        guard query.count <= 300 else { throw SourceError.invalid("Enter a shorter LibriVox search.") }
        do { return try books(await fetch(parameters: ["title": query, "limit": "25", "coverart": "1"], transport: transport)) }
        catch SourceError.response(404) { return [] }
    }
    static func details(_ book: SourceBook, transport: any SourceTransport) async throws -> SourceBook {
        let data = try await recording(book, transport: transport)
        guard let found = try books(data).first(where: { $0.bookID == book.bookID }) else { throw SourceError.invalid("This LibriVox recording is no longer available.") }
        return found
    }
    static func resolve(_ book: SourceBook, transport: any SourceTransport) async throws -> SourceAcquisition {
        try files(recording: book, data: await recording(book, transport: transport))
    }
    private static func recording(_ book: SourceBook, transport: any SourceTransport) async throws -> Data {
        guard book.sourceID == sourceID, validID(book.bookID) else { throw SourceError.invalid("Invalid LibriVox recording identity.") }
        return try await fetch(parameters: ["id": book.bookID, "extended": "1", "coverart": "1", "limit": "1"], transport: transport)
    }
    private static func fetch(parameters: [String: String], transport: any SourceTransport) async throws -> Data {
        var components = URLComponents(string: "https://librivox.org/api/feed/audiobooks")!
        components.queryItems = (["format": "json"].merging(parameters) { _, new in new }).sorted { $0.key < $1.key }.map { URLQueryItem(name: $0.key, value: $0.value) }
        let data = try await transport.fetch(components.url!, hosts: hosts)
        try Task.checkCancellation()
        guard data.count <= 8 * 1024 * 1024 else { throw SourceError.tooLarge }
        return data
    }
    private static func records(_ data: Data) throws -> [[String: Any]] {
        guard data.count <= 8 * 1024 * 1024, let root = try JSONSerialization.jsonObject(with: data) as? [String: Any], let records = root["books"] as? [[String: Any]] else { throw SourceError.invalid("The LibriVox catalog returned an unreadable response.") }
        return records
    }
    static func books(_ data: Data) throws -> [SourceBook] {
        try records(data).prefix(25).compactMap { row in
            try Task.checkCancellation()
            guard let id = string(row["id"]), validID(id), let title = string(row["title"]), !title.isEmpty else { return nil }
            let authors = (row["authors"] as? [[String: Any]] ?? []).prefix(20).map { [string($0["first_name"]), string($0["last_name"])].compactMap { $0 }.joined(separator: " ") }.filter { !$0.isEmpty }
            let sections = row["sections"] as? [[String: Any]] ?? []
            var readers = [String]()
            for section in sections.prefix(500) {
                for reader in (section["readers"] as? [[String: Any]] ?? []).prefix(20) {
                    if let name = string(reader["display_name"]), !readers.contains(name), readers.count < 20 { readers.append(name) }
                }
            }
            let duration = Double(string(row["totaltimesecs"]) ?? "") ?? 0
            return SourceBook(sourceID: sourceID, bookID: id, title: sourceText(title, limit: 1000), author: authors.isEmpty ? "Unknown author" : authors.joined(separator: ", "), summary: sourceText(string(row["description"]) ?? "", limit: 20000), coverURL: safeURL(string(row["coverart_jpg"]) ?? string(row["coverart_thumbnail"]))?.absoluteString, series: nil, narrator: readers.isEmpty ? nil : readers.joined(separator: ", "), releaseDate: nil, durationSeconds: duration.isFinite && duration > 0 && duration <= 7 * 86400 ? duration : 0, sizeBytes: 0, price: "Free", availability: "Public-domain audio", tags: (row["genres"] as? [[String: Any]] ?? []).prefix(20).compactMap { string($0["name"]) }, sourceURL: safeURL(string(row["url_librivox"]))?.absoluteString, language: string(row["language"]))
        }
    }
    static func files(recording book: SourceBook, data: Data) throws -> SourceAcquisition {
        guard book.sourceID == sourceID, validID(book.bookID), let row = try records(data).first(where: { string($0["id"]) == book.bookID }), let sections = row["sections"] as? [[String: Any]], (1...500).contains(sections.count) else { throw SourceError.invalid("This LibriVox recording has no bounded audio section list.") }
        var found = [(Int, Int, SourceFile)](); var seen = Set<URL>()
        for (index, section) in sections.enumerated() {
            try Task.checkCancellation()
            guard let raw = string(section["listen_url"]), let url = safeURL(raw), url.host == "archive.org", url.path.hasPrefix("/download/"), url.pathExtension.lowercased() == "mp3", let ordinal = string(section["section_number"]).flatMap(Int.init), (1...100000).contains(ordinal) else { throw SourceError.invalid("LibriVox returned an invalid MP3 section.") }
            guard seen.insert(url).inserted else { continue }
            let title = sourceText(string(section["title"]) ?? "Section \(ordinal)", limit: 300)
            let readers = (section["readers"] as? [[String: Any]] ?? []).prefix(10).compactMap { string($0["display_name"]) }.joined(separator: ", ")
            found.append((ordinal, index, SourceFile(url: url, title: "\(ordinal). \(title)" + (readers.isEmpty ? "" : " — \(readers)"), expectedBytes: nil)))
        }
        guard !found.isEmpty else { throw SourceError.invalid("This LibriVox recording has no downloadable MP3 sections.") }
        return .files(found.sorted { ($0.0, $0.1) < ($1.0, $1.1) }.map { $0.2 })
    }
    private static func validID(_ id: String) -> Bool { id.count <= 14 && id.range(of: "^[0-9]+$", options: .regularExpression) != nil }
    private static func string(_ value: Any?) -> String? {
        if let value = value as? String { let clean = value.trimmingCharacters(in: .whitespacesAndNewlines); return clean.isEmpty ? nil : clean }
        if let value = value as? NSNumber { return value.stringValue }
        return nil
    }
    private static func safeURL(_ raw: String?) -> URL? {
        guard let raw, var parts = URLComponents(string: raw) else { return nil }
        if parts.host == "www.archive.org" { parts.host = "archive.org" }
        guard let url = parts.url, !url.pathComponents.contains("..") else { return nil }
        return try? SourceURLPolicy.validate(url, hosts: hosts)
    }
}
