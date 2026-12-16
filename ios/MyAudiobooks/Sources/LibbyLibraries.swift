import Foundation

struct LibbyLibrary: Codable, Equatable, Identifiable, Sendable {
    let key: String
    let name: String
    var location: String = ""
    var id: String { key }
    static let deichman = LibbyLibrary(key: "deichman", name: "Deichman", location: "Oslo, Norway")
    static func validKey(_ value: String) -> Bool {
        value != "null" && value.range(of: #"^[a-zA-Z0-9][a-zA-Z0-9_-]{0,99}\z"#, options: .regularExpression) != nil
    }
    var valid: Bool {
        Self.validKey(key) && LibbyProtocol.text(name) != nil && location.count <= 200 &&
            !location.unicodeScalars.contains(where: CharacterSet.controlCharacters.contains)
    }

    private static let legacyKey = "libby.library.v1"
    private static let selectionKey = "libby.libraries.v2"
    private struct Selection: Codable, Equatable {
        var active: [LibbyLibrary]
        var removed: Set<String> = []
    }
    static func distinct(_ libraries: [Self]) -> [Self] {
        var seen = Set<String>()
        return libraries.filter { $0.valid && seen.insert($0.key).inserted }
    }
    private static func selection(in defaults: UserDefaults) -> Selection {
        if let data = defaults.data(forKey: selectionKey),
           let saved = try? JSONDecoder().decode(Selection.self, from: data) {
            let libraries = distinct(saved.active)
            if !libraries.isEmpty { return Selection(active: libraries, removed: saved.removed) }
        }
        if let data = defaults.data(forKey: legacyKey),
           let library = try? JSONDecoder().decode(Self.self, from: data), library.valid {
            return Selection(active: [library])
        }
        return Selection(active: [.deichman])
    }
    static func selectedLibraries(in defaults: UserDefaults) -> [Self] { selection(in: defaults).active }
    static func selected(in defaults: UserDefaults) -> Self { selectedLibraries(in: defaults).first ?? .deichman }

    private static func persist(_ value: Selection, in defaults: UserDefaults) throws {
        guard let first = value.active.first, value.active.allSatisfy(\.valid) else {
            throw SourceError.invalid("Choose a valid library.")
        }
        let selection = try JSONEncoder().encode(value)
        let primary = try JSONEncoder().encode(first)
        defaults.set(selection, forKey: selectionKey)
        defaults.set(primary, forKey: legacyKey)
        NotificationCenter.default.post(name: UserDefaults.didChangeNotification, object: defaults)
    }

    /// A legacy single-library choice still selects the primary library without losing other choices.
    func save(in defaults: UserDefaults) throws {
        var value = Self.selection(in: defaults)
        if defaults.object(forKey: Self.selectionKey) == nil && defaults.object(forKey: Self.legacyKey) == nil {
            value.active = []
        }
        value.active.removeAll { $0.key == key }
        value.active.insert(self, at: 0)
        value.removed.remove(key)
        try Self.persist(value, in: defaults)
    }
    func add(in defaults: UserDefaults, replacing candidateKey: String? = nil) throws {
        var value = Self.selection(in: defaults)
        if let candidateKey, candidateKey != key {
            value.active.removeAll { $0.key == candidateKey }
            value.removed.remove(candidateKey)
        }
        if let index = value.active.firstIndex(where: { $0.key == key }) { value.active[index] = self }
        else { value.active.append(self) }
        value.removed.remove(key)
        try Self.persist(value, in: defaults)
    }
    func remove(in defaults: UserDefaults) throws {
        var value = Self.selection(in: defaults)
        guard value.active.count > 1, value.active.contains(where: { $0.key == key }) else { return }
        value.active.removeAll { $0.key == key }
        value.removed.insert(key)
        try Self.persist(value, in: defaults)
    }
    static func merge(cards: [LibbyCard], in defaults: UserDefaults) throws {
        let current = selection(in: defaults)
        var value = current
        let untouched = defaults.object(forKey: selectionKey) == nil && defaults.object(forKey: legacyKey) == nil
        if untouched && !cards.contains(where: { $0.libraryKeys.contains(deichman.key) }) { value.active = [] }
        for card in cards {
            guard let key = card.libraryKey, card.libraryKeys.isDisjoint(with: value.removed) else { continue }
            if let index = value.active.firstIndex(where: { card.libraryKeys.contains($0.key) }) {
                let previous = value.active[index]
                if previous.name == previous.key, let name = card.libraryName {
                    value.active[index] = Self(key: previous.key, name: name, location: previous.location)
                }
            } else {
                value.active.append(Self(key: key, name: card.libraryName ?? key))
            }
        }
        guard !value.active.isEmpty, value != current || (untouched && !cards.isEmpty) else { return }
        try persist(value, in: defaults)
    }
}

struct LibbyTitleReference: Hashable, Sendable, Identifiable {
    let libraryKey: String
    let titleID: String
    var id: String { libraryKey + ":" + titleID }
    init?(libraryKey: String, titleID: String) {
        guard LibbyLibrary.validKey(libraryKey), LibbyProtocol.validTitleID(titleID) else { return nil }
        self.libraryKey = libraryKey
        self.titleID = titleID
    }
    init?(_ book: SourceBook, allowLegacy: Bool = false) {
        guard book.sourceID == "no.deichman.libby" else { return nil }
        let parts = book.bookID.split(separator: ":", maxSplits: 1, omittingEmptySubsequences: false)
        guard parts.count == 2 || (allowLegacy && parts.count == 1) else { return nil }
        self.init(libraryKey: parts.count == 2 ? String(parts[0]) : LibbyLibrary.deichman.key,
                  titleID: String(parts[parts.count - 1]))
    }
    var url: URL {
        URL(string: "https://libbyapp.com/library/\(libraryKey)/everything/page-1/\(titleID)")!
    }
}

struct LibbyLibraryDirectory {
    var transport: any SourceTransport = URLSessionSourceTransport()
    func search(_ query: String) async throws -> [LibbyLibrary] {
        let query = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard query.count >= 2 else { return [] }
        guard query.count <= 100, query.unicodeScalars.allSatisfy({ !CharacterSet.controlCharacters.contains($0) }) else { throw SourceError.invalid("Enter a shorter library name or city.") }
        let encoded = query.addingPercentEncoding(withAllowedCharacters: .alphanumerics)!
        let data = try await transport.fetch(URL(string: "https://locate.libbyapp.com/autocomplete/" + encoded)!, hosts: ["locate.libbyapp.com"])
        return try Self.parse(data)
    }
    func resolve(_ library: LibbyLibrary) async throws -> LibbyLibrary {
        guard library.valid else { throw SourceError.invalid("Invalid library.") }
        let data = try await transport.fetch(URL(string: "https://thunder.api.overdrive.com/v2/libraries/" + library.key)!, hosts: ["thunder.api.overdrive.com"])
        guard let root = try JSONSerialization.jsonObject(with: data) as? [String: Any], let key = root["preferredKey"] as? String else { throw SourceError.invalid("The library could not be verified.") }
        let selected = LibbyLibrary(key: key, name: root["name"] as? String ?? library.name, location: library.location)
        guard selected.valid else { throw SourceError.invalid("The library returned invalid metadata.") }
        return selected
    }
    static func parse(_ data: Data) throws -> [LibbyLibrary] {
        guard data.count <= 4 * 1024 * 1024, let root = try JSONSerialization.jsonObject(with: data) as? [String: Any], root["systems"] is [Any] || root["branches"] is [Any] else { throw SourceError.invalid("The library directory response changed.") }
        var found: [LibbyLibrary] = []
        func add(_ systems: [[String: Any]], location: String) {
            for system in systems {
                guard let key = system["fulfillmentId"] as? String, let name = system["name"] as? String else { continue }
                let library = LibbyLibrary(key: key, name: name.trimmingCharacters(in: .whitespacesAndNewlines), location: String(location.prefix(200)))
                if library.valid && !found.contains(where: { $0.key == key }) { found.append(library) }
            }
        }
        add(root["systems"] as? [[String: Any]] ?? [], location: "")
        for branch in root["branches"] as? [[String: Any]] ?? [] {
            let location = [branch["city"] as? String, branch["country"] as? String].compactMap { $0 }.joined(separator: ", ")
            add(branch["systems"] as? [[String: Any]] ?? [], location: location)
        }
        return Array(found.prefix(50))
    }
}

enum LibbyCatalogAdapter {
    static func applies(_ package: SourcePackage) -> Bool {
        package.id == "no.deichman.libby" && package.raw["search"]["url"].text == "https://thunder.api.overdrive.com/v2/libraries/deichman/media?mediaTypes=audiobook&perPage=24&query={query}"
    }

    static func search(_ query: String, package: SourcePackage, client: SourceClient, library: LibbyLibrary) async throws -> [SourceBook] {
        guard applies(package), library.valid else { throw SourceError.invalid("Invalid Libby configuration.") }
        let template = "https://thunder.api.overdrive.com/v2/libraries/\(library.key)/media?mediaTypes=audiobook&perPage=24&query={query}"
        let url = try package.template(.string(template), variables: ["query"]).expand(["query": query])
        let data = try await client.transport.fetch(url, hosts: package.hosts)
        try Task.checkCancellation()
        guard data.count <= 8 * 1024 * 1024 else { throw SourceError.tooLarge }
        let root = try JSONDecoder().decode(SourceJSON.self, from: data)
        guard case .array(let rows) = root["items"] else { throw SourceError.invalid("Libby search results changed.") }
        return try rows.prefix(300).compactMap { row in
            try Task.checkCancellation()
            guard let book = try package.map(row, block: package.raw["search"]),
                  LibbyProtocol.validTitleID(book.bookID) else { return nil }
            let subjects = row["subjects"].array.prefix(100).compactMap { LibbyProtocol.text($0["name"].text) }
            var availability = [book.availability, library.name].compactMap { $0 }
            if case .bool(false) = row["isAvailable"] {
                if let count = row["holdsCount"].text.flatMap(Int.init), count >= 0 { availability.append("\(count) waiting") }
                if let days = row["estimatedWaitDays"].text.flatMap(Int.init), days > 0 {
                    availability.append(days == 1 ? "About 1 day" : "About \(days) days")
                }
            }
            return scoped(book, id: library.key + ":" + book.bookID, availability: availability.joined(separator: " · "),
                          tags: subjects.isEmpty ? book.tags : subjects)
        }
    }

    static func scoped(_ book: SourceBook, id: String, availability: String, tags: [String]) -> SourceBook {
        SourceBook(sourceID: book.sourceID, bookID: id, title: book.title, author: book.author, summary: book.summary,
                   coverURL: book.coverURL, series: book.series, narrator: book.narrator, releaseDate: book.releaseDate,
                   durationSeconds: book.durationSeconds, sizeBytes: book.sizeBytes, price: book.price,
                   availability: availability, tags: tags, language: book.language, isbn: book.isbn)
    }

    static func search(_ query: String, package: SourcePackage, client: SourceClient, library: [LibbyLibrary]) async throws -> [SourceBook] {
        let libraries = LibbyLibrary.distinct(library)
        guard applies(package), !libraries.isEmpty else { throw SourceError.invalid("Choose a valid Libby library.") }
        let results: [SourceBook] = try await collect(libraries) { selected in
            try await search(query, package: package, client: client, library: selected)
        }
        var seen = Set<String>()
        return Array(results.filter { seen.insert($0.id).inserted }.prefix(50))
    }

    private typealias IndexedResult<Element> = (Int, Result<[Element], Error>)

    /// Preserve selection order and successful libraries even when a sibling request fails.
    static func collect<Value: Sendable>(_ libraries: [LibbyLibrary],
        operation: @escaping @Sendable (LibbyLibrary) async throws -> [Value]) async throws -> [Value] {
        let results: [Result<[Value], Error>] = try await withThrowingTaskGroup(of: IndexedResult<Value>.self) { group in
            var next = 0
            var values: [Int: Result<[Value], Error>] = [:]
            while next < libraries.count || !group.isEmpty {
                while next < libraries.count && next - values.count < 4 {
                    let index = next, selected = libraries[index]
                    next += 1
                    group.addTask {
                        do { return (index, .success(try await operation(selected))) }
                        catch is CancellationError { throw CancellationError() }
                        catch { return (index, .failure(error)) }
                    }
                }
                try Task.checkCancellation()
                if let (index, result) = try await group.next() { values[index] = result }
            }
            return libraries.indices.compactMap { values[$0] }
        }
        try Task.checkCancellation()
        let successes = results.compactMap { try? $0.get() }
        if successes.isEmpty, case .failure(let error)? = results.first { throw error }
        return successes.flatMap { $0 }
    }

    static func resolve(_ book: SourceBook) throws -> SourceAcquisition {
        guard let reference = LibbyTitleReference(book, allowLegacy: true) else { throw SourceError.invalid("Invalid Libby title reference.") }
        return .external(reference.url, label: "Open in Libby")
    }
}

extension SourceTopicDirectory {
    func topics(package: SourcePackage, market: AudibleMarket, library: [LibbyLibrary], force: Bool = false) async throws -> [SourceTopicReference] {
        guard LibbyCatalogAdapter.applies(package) else {
            return try await topics(package: package, market: market, library: library.first ?? .deichman, force: force)
        }
        let active = Array(LibbyLibrary.distinct(library).prefix(3))
        guard !active.isEmpty else { throw SourceError.invalid("Choose a valid Libby library.") }
        let subjects: [SourceTopicReference] = try await LibbyCatalogAdapter.collect(active) { selected in
            try await self.topics(package: package, market: market, library: selected, force: force)
        }
        var seen = Set<String>()
        return subjects.filter { seen.insert($0.label.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()).inserted }
    }

    func books(topic: SourceTopicReference, package: SourcePackage, market: AudibleMarket,
               library: [LibbyLibrary]) async throws -> [SourceBook] {
        guard LibbyCatalogAdapter.applies(package) else {
            return try await books(topic: topic, package: package, market: market, library: library.first ?? .deichman)
        }
        guard let selected = library.first(where: { $0.valid && topic.value.hasPrefix($0.key + ":") }) else {
            throw SourceError.invalid("Library changed. Choose a subject again.")
        }
        let books = try await self.books(topic: topic, package: package, market: market, library: selected)
        return books.compactMap { book in
            guard LibbyTitleReference(book)?.libraryKey == selected.key else { return nil }
            let availability = [book.availability, selected.name].compactMap { $0 }.joined(separator: " · ")
            return LibbyCatalogAdapter.scoped(book, id: book.bookID, availability: availability, tags: book.tags)
        }
    }
}
