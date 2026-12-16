import Foundation
import SharedCore

/// Candidates carry only display information. No recording or account fields are copied on selection.
struct CoverCandidate: Identifiable, Equatable, Sendable {
    let image: URL
    let sourceID: String
    let provider: String
    let page: URL?
    let title: String
    let author: String
    let exactEdition: Bool
    let thumbnail: Bool
    var id: URL { image }

    init?(seed: SourceBook, book: SourceBook, provider: String, thumbnail: Bool = false) {
        let isbn = seed.isbn.flatMap(LibraryThingProtocol.isbn)
        exactEdition = isbn != nil && isbn == book.isbn.flatMap(LibraryThingProtocol.isbn)
        if !exactEdition {
            if CoverSearch.author(seed) == nil {
                let title = CatalogRules().normalize(text: seed.title)
                guard !title.isEmpty, title == CatalogRules().normalize(text: book.title) else { return nil }
            } else {
                guard seed.matchesDetailOffer(book) else { return nil }
            }
        }
        guard let image = Self.artwork(book.coverURL) else { return nil }
        self.image = image
        self.provider = provider
        self.sourceID = book.sourceID
        self.title = book.title
        self.author = book.author
        self.thumbnail = thumbnail
        if let url = BookArtworkLoader.address(book.sourceURL) {
            page = url
        } else if book.sourceID == "org.openlibrary.metadata",
                  book.bookID.range(of: #"^/?works/OL[0-9]+W$"#, options: .regularExpression) != nil {
            page = URL(string: "https://openlibrary.org/" + String(book.bookID.drop(while: { $0 == "/" })))
        } else { page = nil }
    }

    private static func artwork(_ raw: String?) -> URL? {
        guard let url = BookArtworkLoader.address(raw) else { return nil }
        guard url.host == "covers.openlibrary.org",
              var parts = URLComponents(url: url, resolvingAgainstBaseURL: false),
              parts.percentEncodedPath.range(of: #"^/b/(id|isbn|olid)/[A-Za-z0-9]+-[SML]\.jpg$"#, options: .regularExpression) != nil
        else { return url }
        parts.percentEncodedPath = String(parts.percentEncodedPath.dropLast(5)) + "L.jpg"
        parts.queryItems = (parts.queryItems ?? []).filter { $0.name != "default" } + [URLQueryItem(name: "default", value: "false")]
        return parts.url
    }
}

enum CoverSearch {
    struct Provider: Sendable {
        let name: String
        let search: @Sendable (SourceBook) async throws -> [CoverCandidate]
    }
    struct Result: Sendable {
        var candidates: [CoverCandidate] = []
        var unavailable: [String] = []
        var completed = 0
        var total = 0
        var searching: Bool { completed < total }
    }
    static func author(_ seed: SourceBook) -> String? {
        ["", "unknown", "unknown author"].contains(CatalogRules().normalize(text: seed.author)) ? nil : seed.author
    }

    /// Keep this independent from search state in Explore and never contact opt-in peer searches.
    @MainActor static func providers(catalog: SourceCatalog, archive: InternetArchiveCovers = InternetArchiveCovers()) -> [Provider] {
        let catalogs = catalog.enabledPackages.map { source in
            Provider(name: source.name) { seed in
                let title = seed.detailSearchTitle
                guard !title.isEmpty else { return [] }
                let full = [title, author(seed)].compactMap { $0 }.joined(separator: " ")
                let terms = full != title && full.count <= 200 ? [full, title] : [title]
                for term in terms {
                    try Task.checkCancellation()
                    let matches = try await catalog.searchBooks(term, sourceID: source.id)
                    let covers = matches.filter { $0.sourceID == source.id }.compactMap {
                        CoverCandidate(seed: seed, book: $0, provider: source.name)
                    }
                    if !covers.isEmpty { return covers }
                }
                return []
            }
        }
        return catalogs + [Provider(name: "Internet Archive") { seed in try await archive.search(seed) }]
    }

    static func rankedMatches(_ batches: [[CoverCandidate]]) -> [CoverCandidate] {
        let ranked = batches.joined().sorted {
            if $0.exactEdition != $1.exactEdition { return $0.exactEdition }
            return !$0.thumbnail && $1.thumbnail
        }
        // A lazy collection can evaluate its predicate again while computing slice
        // bounds. Deduplicate exactly once per candidate before applying the limit.
        var seen = Set<URL>(), matches: [CoverCandidate] = []
        for candidate in ranked where seen.insert(candidate.image).inserted {
            matches.append(candidate)
            if matches.count == 60 { break }
        }
        return matches
    }

    static func search(seed: SourceBook, providers: [Provider], update: @MainActor @Sendable (Result) -> Void) async {
        var result = Result(total: providers.count)
        await update(result)
        await withTaskGroup(of: (Int, [CoverCandidate]?).self) { group in
            var batches = Array(repeating: [CoverCandidate](), count: providers.count)
            var next = 0
            func schedule() {
                guard next < providers.count, !Task.isCancelled else { return }
                let index = next, provider = providers[index]
                next += 1
                group.addTask {
                    do { return (index, try await provider.search(seed)) }
                    catch { return (index, nil) }
                }
            }
            for _ in 0..<min(4, providers.count) { schedule() }
            for await (index, candidates) in group {
                guard !Task.isCancelled else { group.cancelAll(); return }
                if let candidates { batches[index] = candidates }
                else { result.unavailable.append(providers[index].name) }
                result.candidates = rankedMatches(batches)
                result.completed += 1
                await update(result)
                schedule()
            }
        }
    }
}

/// Public metadata and thumbnails only. Queries contain a title, optional author and verified ISBN.
struct InternetArchiveCovers: Sendable {
    var transport: any SourceTransport = URLSessionSourceTransport(maximumBytes: 1_048_576)

    static func queryURL(for seed: SourceBook) -> URL? {
        func words(_ value: String) -> [String] {
            Array(String(value.prefix(512)).components(separatedBy: CharacterSet.alphanumerics.inverted)
                .filter { !$0.isEmpty }.prefix(32))
        }
        let title = words(seed.detailSearchTitle).joined(separator: " ")
        guard !title.isEmpty else { return nil }
        let authors = words(CoverSearch.author(seed) ?? "")
        var terms = "title:\"\(title)\""
        if !authors.isEmpty { terms += " AND creator:(\(authors.joined(separator: " AND ")))" }
        if let isbn = seed.isbn.flatMap(LibraryThingProtocol.isbn) { terms = "((\(terms)) OR isbn:\"\(isbn)\")" }
        var parts = URLComponents(string: "https://archive.org/advancedsearch.php")!
        var parameters = [URLQueryItem(name: "q", value: "mediatype:texts AND \(terms)")]
        parameters += ["title", "creator", "identifier", "isbn"].map { URLQueryItem(name: "fl[]", value: $0) }
        parameters += [URLQueryItem(name: "rows", value: "24"), URLQueryItem(name: "output", value: "json")]
        parts.queryItems = parameters
        return parts.url
    }

    func search(_ seed: SourceBook) async throws -> [CoverCandidate] {
        guard let url = Self.queryURL(for: seed) else { return [] }
        let data = try await SourceOperationDeadline.run(seconds: 15) {
            try await transport.fetch(url, hosts: ["archive.org"])
        }
        let root = try JSONDecoder().decode(SourceJSON.self, from: data)
        guard case .array(let docs) = root["response"]["docs"] else { throw SourceError.invalid("Internet Archive returned unreadable results.") }
        let isbn = seed.isbn.flatMap(LibraryThingProtocol.isbn)
        return docs.prefix(24).compactMap { entry in
            guard let id = entry["identifier"].strings.first,
                  id.range(of: #"^[A-Za-z0-9][A-Za-z0-9._-]{0,199}$"#, options: .regularExpression) != nil,
                  let title = entry["title"].strings.first, !title.isEmpty else { return nil }
            let authors = entry["creator"].strings.map { value in
                let parts = value.components(separatedBy: ",").map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
                if parts.count > 1, parts[1].first?.isLetter == true { return parts[1] + " " + parts[0] }
                return parts[0]
            }
            var book = SourceBook(sourceID: "archive.org", bookID: id, title: sourceText(title, limit: 500),
                author: sourceText(authors.joined(separator: ", "), limit: 500), summary: "",
                coverURL: "https://archive.org/services/img/\(id)", series: nil, narrator: nil, releaseDate: nil,
                durationSeconds: 0, sizeBytes: 0, price: nil, availability: nil, tags: [],
                sourceURL: "https://archive.org/details/\(id)")
            if let isbn, entry["isbn"].strings.compactMap(LibraryThingProtocol.isbn).contains(isbn) { book.isbn = isbn }
            return CoverCandidate(seed: seed, book: book, provider: "Internet Archive", thumbnail: true)
        }
    }
}
