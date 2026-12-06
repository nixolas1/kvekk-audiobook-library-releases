import Foundation

struct LibbyLibrary: Codable, Equatable, Identifiable, Sendable {
    let key: String
    let name: String
    var location: String = ""
    var id: String { key }
    static let deichman = LibbyLibrary(key: "deichman", name: "Deichman", location: "Oslo, Norway")
    var valid: Bool { key.range(of: "^[a-zA-Z0-9][a-zA-Z0-9_-]{0,99}$", options: .regularExpression) != nil && !name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && name.count <= 200 && location.count <= 200 }
    static func selected(in defaults: UserDefaults) -> LibbyLibrary {
        guard let data = defaults.data(forKey: "libby.library.v1"), let library = try? JSONDecoder().decode(Self.self, from: data), library.valid else { return .deichman }
        return library
    }
    func save(in defaults: UserDefaults) throws {
        guard valid else { throw SourceError.invalid("Choose a valid library.") }
        defaults.set(try JSONEncoder().encode(self), forKey: "libby.library.v1")
        NotificationCenter.default.post(name: UserDefaults.didChangeNotification, object: defaults)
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
    private static func jsonObject(_ value: SourceJSON) -> Any {
        switch value {
        case .object(let values): return values.mapValues(jsonObject)
        case .array(let values): return values.map(jsonObject)
        case .string(let value): return value
        case .number(let value): return value
        case .bool(let value): return value
        case .null: return NSNull()
        }
    }
    static func applies(_ package: SourcePackage) -> Bool {
        package.id == "no.deichman.libby" && package.raw["search"]["url"].text == "https://thunder.api.overdrive.com/v2/libraries/deichman/media?mediaTypes=audiobook&perPage=24&query={query}"
    }
    static func search(_ query: String, package: SourcePackage, client: SourceClient, library: LibbyLibrary) async throws -> [SourceBook] {
        guard applies(package), library.valid else { throw SourceError.invalid("Invalid Libby configuration.") }
        var root = jsonObject(package.raw) as! [String: Any]
        var search = root["search"] as! [String: Any]
        search["url"] = "https://thunder.api.overdrive.com/v2/libraries/\(library.key)/media?mediaTypes=audiobook&perPage=24&query={query}"
        root["search"] = search
        let adapted = try SourcePackage(data: JSONSerialization.data(withJSONObject: root))
        return try await client.search(query, package: adapted).map { book in
            SourceBook(sourceID: book.sourceID, bookID: library.key + ":" + book.bookID, title: book.title, author: book.author, summary: book.summary, coverURL: book.coverURL, series: book.series, narrator: book.narrator, releaseDate: book.releaseDate, durationSeconds: book.durationSeconds, sizeBytes: book.sizeBytes, price: book.price, availability: [book.availability, library.name].compactMap { $0 }.joined(separator: " · "), tags: book.tags)
        }
    }
    static func resolve(_ book: SourceBook) throws -> SourceAcquisition {
        let parts = book.bookID.split(separator: ":", maxSplits: 1).map(String.init)
        let key = parts.count == 2 ? parts[0] : LibbyLibrary.deichman.key
        let id = parts.last ?? ""
        guard LibbyLibrary(key: key, name: "Library").valid, id.range(of: "^[0-9]+$", options: .regularExpression) != nil else { throw SourceError.invalid("Invalid Libby title reference.") }
        return .external(URL(string: "https://libbyapp.com/library/\(key)/everything/page-1/\(id)")!, label: "Open in Libby")
    }
}
