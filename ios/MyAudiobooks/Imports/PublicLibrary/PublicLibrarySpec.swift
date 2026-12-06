import Foundation

struct PublicShelfEntry: Identifiable, Sendable, Equatable {
    let book: SourceBook
    let shelves: Set<String>
    let userRating: Int?
    let averageRating: Double?
    let goodreadsURL: URL?
    var id: String { book.id }
}
struct PublicShelfLoadResult: Sendable {
    let entries: [PublicShelfEntry]
    let complete: Bool
    let warning: String?
}
struct PublicLibrarySpec: Sendable {
    let sourceID: String
    let sourceName: String
    let hosts: Set<String>
    let shelves: [String]
    let fields: [String: String]
    private let feedTemplate: SourceURLTemplate
    private let bookTemplate: SourceURLTemplate?
    static let maxPageBooks = 100
    static let maxPages = 50
    static let maxBytes = 2 * 1024 * 1024

    init(package: SourcePackage) throws {
        try self.init(sourceID: package.id, sourceName: package.name, manifest: package.raw, hosts: package.hosts)
    }
    init(sourceID: String, sourceName: String, manifest: SourceJSON, hosts: Set<String>) throws {
        let block = manifest["publicLibrary"]
        guard manifest["capabilities"].strings.contains("library.public"), block["format"].text == "rss",
              let base = manifest["baseUrl"].text.flatMap(URL.init(string:)), let baseHost = base.host,
              let template = block["url"].text,
              Self.variables(template) == ["profileId", "shelf", "page"],
              Set(block.object.keys).isSubset(of: ["format", "url", "shelves", "fields", "goodreadsUrlTemplate"]) else {
            throw SourceError.invalid("The source has an invalid public shelf declaration.")
        }
        _ = try SourceURLPolicy.validate(base, hosts: hosts)
        let feed = try SourceURLTemplate(template, hosts: hosts, variables: ["profileId", "shelf", "page"])
        guard try feed.expand(["profileId": "1", "shelf": "read", "page": "1"]).host == baseHost else {
            throw SourceError.invalid("Public shelf requests must use the source’s base host.")
        }
        guard case .array(let shelfValues) = block["shelves"], shelfValues.allSatisfy({ if case .string = $0 { return true }; return false }) else {
            throw SourceError.invalid("Public shelf names must be strings.")
        }
        let shelves = shelfValues.compactMap(\.text)
        guard (1...20).contains(shelves.count), Set(shelves).count == shelves.count,
              shelves.allSatisfy({ $0.range(of: "^[A-Za-z0-9][A-Za-z0-9_-]{0,63}$", options: .regularExpression) != nil }) else {
            throw SourceError.invalid("The source has invalid public shelf names.")
        }
        var fields: [String: String] = [:]
        let allowed: Set<String> = ["id", "title", "author", "cover", "description", "shelves", "userRating", "avgRating"]
        for (key, value) in block["fields"].object {
            guard allowed.contains(key), case .string(let tag) = value,
                  tag.range(of: "^[A-Za-z_][A-Za-z0-9_.-]{0,63}$", options: .regularExpression) != nil else {
                throw SourceError.invalid("Public shelf fields must use direct XML tag names.")
            }
            fields[key] = tag
        }
        guard ["id", "title", "author"].allSatisfy({ fields[$0] != nil }) else { throw SourceError.invalid("The public shelf must map ID, title and author.") }
        let bookTemplate: SourceURLTemplate?
        if block.object["goodreadsUrlTemplate"] != nil {
            guard let url = block["goodreadsUrlTemplate"].text else { throw SourceError.invalid("Public shelf book links must be URL templates.") }
            guard Self.variables(url) == ["id"] else { throw SourceError.invalid("Public shelf book links must use only the book ID.") }
            bookTemplate = try SourceURLTemplate(url, hosts: hosts, variables: ["id"])
        } else { bookTemplate = nil }
        self.sourceID = sourceID; self.sourceName = sourceName; self.hosts = hosts
        self.shelves = shelves; self.fields = fields; feedTemplate = feed; self.bookTemplate = bookTemplate
    }
    private static func variables(_ value: String) -> Set<String> {
        let regex = try! NSRegularExpression(pattern: "\\{([A-Za-z][A-Za-z0-9_]{0,31})\\}")
        let ns = value as NSString
        return Set(regex.matches(in: value, range: NSRange(location: 0, length: ns.length)).map { ns.substring(with: $0.range(at: 1)) })
    }
    func url(profileID: String, shelf: String, page: Int) throws -> URL {
        guard Self.profileID(profileID) == profileID, shelves.contains(shelf), (1...Self.maxPages).contains(page) else {
            throw SourceError.invalid("Choose a valid public profile and one of this source’s shelves.")
        }
        return try feedTemplate.expand(["profileId": profileID, "shelf": shelf, "page": String(page)])
    }
    static func profileID(_ input: String) -> String? {
        let input = input.trimmingCharacters(in: .whitespacesAndNewlines)
        let numeric = "^[1-9][0-9]{0,19}$"
        if input.range(of: numeric, options: .regularExpression) != nil { return input }
        guard let c = URLComponents(string: input), c.scheme == "https", ["goodreads.com", "www.goodreads.com"].contains(c.host?.lowercased() ?? ""),
              c.user == nil, c.password == nil, c.fragment == nil, c.port == nil || c.port == 443 else { return nil }
        let regex = try! NSRegularExpression(pattern: "^/user/show/([1-9][0-9]{0,19})(?:[-.][^/]*)?/?$")
        let path = c.percentEncodedPath as NSString
        guard let match = regex.firstMatch(in: c.percentEncodedPath, range: NSRange(location: 0, length: path.length)) else { return nil }
        return path.substring(with: match.range(at: 1))
    }
    func entry(_ values: [String: String], shelf: String) throws -> PublicShelfEntry {
        func text(_ field: String, limit: Int = 20000) -> String { sourceText(values[fields[field] ?? ""] ?? "", limit: limit) }
        let id = text("id", limit: 200), title = text("title", limit: 500)
        guard !id.isEmpty, !title.isEmpty else { throw SourceError.invalid("A public shelf book is missing its ID or title.") }
        let cover = URL(string: text("cover")).flatMap { try? SourceURLPolicy.validate($0, hosts: hosts) }
        let listed = Set(text("shelves").split(separator: ",").map { sourceText(String($0), limit: 64) }.filter { !$0.isEmpty })
        let rating = Int(text("userRating")).flatMap { (1...5).contains($0) ? $0 : nil }
        let average = Double(text("avgRating")).flatMap { $0.isFinite && (0...5).contains($0) ? $0 : nil }
        let book = SourceBook(sourceID: sourceID, bookID: id, title: title, author: text("author", limit: 500), summary: text("description"),
            coverURL: cover?.absoluteString, series: nil, narrator: nil, releaseDate: nil, durationSeconds: 0, sizeBytes: 0,
            price: nil, availability: nil, tags: [])
        return PublicShelfEntry(book: book, shelves: listed.union([shelf]), userRating: rating, averageRating: average,
            goodreadsURL: try bookTemplate?.expand(["id": id]))
    }
}
