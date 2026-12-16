import Foundation
import SwiftData
import SharedCore

struct LibraryList: Equatable, Hashable, Identifiable, Sendable {
    static let unfiled = LibraryList(id: "default", name: "Default", createdAt: 0)
    let id: String
    var name: String
    let createdAt: Int64

    static func normalizedName(_ input: String) throws -> String {
        let name = input.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !["default", "all lists"].contains(name.lowercased()) else {
            throw BackupError.invalid("Choose a name other than Default or All lists.")
        }
        guard (1...80).contains(name.utf16.count),
              !name.unicodeScalars.contains(where: { $0.value < 32 || (127...159).contains($0.value) }),
              PortableBackup.sanitize(.string(name)) == .string(name) else {
            throw BackupError.invalid("Use a list name between 1 and 80 characters, without private links or paths.")
        }
        return name
    }
}

/// The display order and current filter belong to this local library, never to a portable backup.
struct LibraryListLayout: Codable, Equatable, Sendable {
    var selection: String?
    var rows: [String] = []
    var books: [String: [String]] = [:]

    /// Only the visible slots change. Filtering out a book must not send it to the end of its shelf.
    static func mergedOrder(saved: [String], all: [String], visible: [String]) -> [String] {
        let available = Set(all)
        var seen = Set<String>()
        let complete = (saved + all).filter { available.contains($0) && seen.insert($0).inserted }
        var replacing = Set<String>()
        var replacements = visible.filter { available.contains($0) && replacing.insert($0).inserted }.makeIterator()
        return complete.map { replacing.contains($0) ? (replacements.next() ?? $0) : $0 }
    }
}

struct LibraryListInventory: Equatable, Sendable {
    var lists: [LibraryList] = []
    var memberships: [String: Set<String>] = [:]
    var layout = LibraryListLayout()

    init() {}

    /// Android v1 has two optional arrays. Check all references before changing any book.
    init(portable: [String: JSONValue], bookIDs: Set<String>, local: LibraryListLayout? = nil,
         restoring: Bool = false) throws {
        func rows(_ key: String, limit: Int) throws -> [JSONValue] {
            guard let field = portable[key] else { return [] }
            guard let values = field.array, values.count <= limit else {
                throw BackupError.invalid("This backup has invalid or too many list records.")
            }
            return values
        }
        var listIDs = Set<String>()
        for value in try rows("lists", limit: 20_000) {
            guard let row = value.object, let id = row["id"]?.string,
                  id != LibraryList.unfiled.id, id != ".", id != "..",
                  id.range(of: #"^[a-zA-Z0-9._-]{1,200}\z"#, options: .regularExpression) != nil,
                  listIDs.insert(id).inserted, let name = row["name"]?.string,
                  try LibraryList.normalizedName(name) == name,
                  row["createdAt"] == nil || row["createdAt"]?.int64 != nil else {
                throw BackupError.invalid("This backup has an invalid or duplicate list.")
            }
            lists.append(LibraryList(id: id, name: name, createdAt: row.integer("createdAt")))
        }
        lists.sort { ($0.createdAt, $0.id) < ($1.createdAt, $1.id) }
        for value in try rows("listMemberships", limit: 100_000) {
            guard let row = value.object, let id = row["listId"]?.string, let book = row["bookId"]?.string,
                  listIDs.contains(id) else { throw BackupError.invalid("This backup has invalid list membership.") }
            // Older iOS versions passed unknown arrays through unchanged after removing a book.
            if !restoring && !bookIDs.contains(book) { continue }
            guard bookIDs.contains(book), memberships[book, default: []].insert(id).inserted else {
                throw BackupError.invalid("This backup has missing or duplicate list membership.")
            }
        }
        layout = local ?? LibraryListLayout()
        listIDs.insert(LibraryList.unfiled.id)
        if let id = layout.selection, !listIDs.contains(id) { layout.selection = nil }
        layout.rows = layout.rows.filter { listIDs.contains($0) }
        layout.books = layout.books.filter { listIDs.contains($0.key) }.mapValues { $0.filter(bookIDs.contains) }
    }

    func write(to portable: inout [String: JSONValue]) throws {
        guard lists.count <= 20_000, memberships.values.reduce(0, { $0 + $1.count }) <= 100_000 else {
            throw BackupError.invalid("The library has too many lists or memberships to back up.")
        }
        portable["lists"] = .array(lists.map {
            .object(["id": .string($0.id), "name": .string($0.name), "createdAt": .integer($0.createdAt)])
        })
        portable["listMemberships"] = .array(memberships.keys.sorted().flatMap { book in
            (memberships[book] ?? []).sorted().map { id in
                JSONValue.object(["listId": .string(id), "bookId": .string(book)])
            }
        })
    }

    mutating func merge(_ incoming: LibraryListInventory, idMap: [String: String]) throws {
        var known = Set(lists.map(\.id))
        lists += incoming.lists.filter { known.insert($0.id).inserted }
        lists.sort { ($0.createdAt, $0.id) < ($1.createdAt, $1.id) }
        for (book, ids) in incoming.memberships {
            guard let target = idMap[book] else { throw BackupError.invalid("A list refers to a missing book.") }
            memberships[target, default: []].formUnion(ids)
        }
    }

    func ids(for bookID: String, aliases: [String: String]) -> Set<String> {
        var selected = memberships[bookID] ?? []
        if let other = aliases[bookID], let extra = memberships[other] { selected.formUnion(extra) }
        return selected
    }

    func contains(bookID: String, in listID: String?, aliases: [String: String]) -> Bool {
        guard let listID else { return true }
        let membership = ids(for: bookID, aliases: aliases)
        return listID == LibraryList.unfiled.id ? membership.isEmpty : membership.contains(listID)
    }

    mutating func removeBook(_ id: String) {
        memberships[id] = nil
        for key in Array(layout.books.keys) { layout.books[key]?.removeAll { $0 == id } }
    }
}

extension LibraryBook {
    // Preserve zero and all real historical dates. Android reserves only -1 millisecond.
    static var readStatusDate: Date { Date(timeIntervalSince1970: -0.001) }
    var isReadStatusOnly: Bool { addedAt == Self.readStatusDate }
    func promoteToLibrary() {
        if isReadStatusOnly { addedAt = Date() }
    }
}

/// The old Audible save + AudiobookBay download pair is the only alias. Never use fuzzy title
/// matching alone, combine two acquired recordings, or change their IDs, audio or metadata.
enum LibraryListIdentity {
    static func aliases(for books: [LibraryBook]) -> [String: String] {
        let abb = books.filter { $0.sourceID == "audiobookbay" }
        guard !abb.isEmpty else { return [:] }
        func authorKey(_ book: LibraryBook) -> String? {
            let key = book.sourceSeed.workKey
            return key.hasPrefix("work:") ? key.split(separator: "|").last.map(String.init) : nil
        }
        let byAuthor = Dictionary(grouping: abb, by: authorKey)
        var matches: [String: [String]] = [:]
        for saved in books where saved.sourceID == "audible" || saved.sourceID == "audible.owned" {
            guard let author = authorKey(saved), let candidates = byAuthor[author] else { continue }
            for candidate in candidates where !acquired(saved) || !acquired(candidate) {
                guard compatible(saved.sourceSeed, candidate.sourceSeed) else { continue }
                matches[saved.id, default: []].append(candidate.id)
                matches[candidate.id, default: []].append(saved.id)
            }
        }
        var result: [String: String] = [:]
        for (id, others) in matches where others.count == 1 && matches[others[0]]?.count == 1 {
            result[id] = others[0]
        }
        return result
    }

    private static func acquired(_ book: LibraryBook) -> Bool { !book.tracks.isEmpty || book.audioDirectory != nil }

    static func compatible(_ a: SourceBook, _ b: SourceBook) -> Bool {
        let leftKey = a.workKey, rightKey = b.workKey
        guard leftKey.hasPrefix("work:"), rightKey.hasPrefix("work:"),
              leftKey.split(separator: "|").last == rightKey.split(separator: "|").last else { return false }
        func matches(_ title: String, _ pattern: String) -> Bool {
            title.range(of: pattern, options: [.regularExpression, .caseInsensitive]) != nil
        }
        let bundle = #"\b(?:omnibus|bundle|anthology|boxset|boxed?\s+set|complete\s+series|books\s+\d+\s*[-–&]\s*\d+)\b"#
        guard !matches(a.title, bundle), !matches(b.title, bundle),
              !(matches(a.title, #"\babridged\b"#) && matches(b.title, #"\bunabridged\b"#)),
              !(matches(b.title, #"\babridged\b"#) && matches(a.title, #"\bunabridged\b"#)) else { return false }
        let left = LibraryProjection.normalize(a.narrator ?? ""), right = LibraryProjection.normalize(b.narrator ?? "")
        guard left.isEmpty || right.isEmpty || left == right else { return false }
        return a.matchesDetailOffer(b)
    }
}

@MainActor enum LibraryCloudIDs {
    static func connected(_ service: AudiobookshelfService?) -> Set<String> {
        service?.cloudBookIDs ?? []
    }
}

extension LibraryBook {
    var libraryProgress: Double? {
        guard !finished, trackIndex > 0 || positionSeconds > 0 else { return nil }
        let files = tracks
        guard files.indices.contains(trackIndex), files.allSatisfy({ $0.duration.isFinite && $0.duration > 0 }) else { return nil }
        let length = files.reduce(0) { $0 + $1.duration }
        let elapsed = files.prefix(trackIndex).reduce(positionSeconds) { $0 + $1.duration }
        guard elapsed.isFinite, length.isFinite, length > 0 else { return nil }
        return min(1, max(0, elapsed / length))
    }
}
