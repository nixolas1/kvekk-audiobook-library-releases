import Foundation
import SwiftData

struct LibraryFollow: Codable, Equatable, Identifiable {
    let kind: String
    let name: String
    var id: String { kind + "\u{0}" + name }
}

struct StoredLibraryState: Codable {
    var portable: [String: JSONValue] = [:]
    var history: [PlaybackHistoryEvent] = []
    var historyJournalVersion = 1
    var discoveryLocal: Data? = nil
    // Installation-local ownership journal; never part of the portable envelope.
    var ownedAudioDirectories: [String: [String]] = [:]
    // A directory is journaled before copying and removed atomically with attachment.
    var pendingAudioImports: [String: String] = [:]

    enum CodingKeys: String, CodingKey { case portable, history, historyJournalVersion, discoveryLocal, ownedAudioDirectories, pendingAudioImports }
    init() {}
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        discoveryLocal = try c.decodeIfPresent(Data.self, forKey: .discoveryLocal)
        portable = try c.decodeIfPresent([String: JSONValue].self, forKey: .portable) ?? [:]
        history = try c.decodeIfPresent([PlaybackHistoryEvent].self, forKey: .history) ?? []
        // Legacy arrays were stored newest-first. Preserve their displayed order,
        // then use append order for all future actions even if wall time changes.
        if (try c.decodeIfPresent(Int.self, forKey: .historyJournalVersion) ?? 0) < 1 { history.reverse() }
        ownedAudioDirectories = try c.decodeIfPresent([String: [String]].self, forKey: .ownedAudioDirectories) ?? [:]
        pendingAudioImports = try c.decodeIfPresent([String: String].self, forKey: .pendingAudioImports) ?? [:]
    }
}

extension LibraryStore {
    func readState() throws -> StoredLibraryState {
        _ = stateRevision // Register a stable observation dependency for derived follows/notes/history.
        guard let stored = try context.fetch(FetchDescriptor<LibraryState>()).first, !stored.payload.isEmpty else { return StoredLibraryState() }
        return try JSONDecoder().decode(StoredLibraryState.self, from: stored.payload)
    }
    func writeState(_ state: StoredLibraryState, save: Bool = true) throws {
        let data = try JSONEncoder().encode(state)
        let existing = try context.fetch(FetchDescriptor<LibraryState>()).first
        let record = existing ?? LibraryState()
        if existing == nil { context.insert(record) }
        record.payload = data
        if save {
            do { try context.save(); didPersistState() } catch { context.rollback(); throw error }
        }
    }
    var portableUnmeteredOnly: Bool { (try? readState().portable["unmeteredOnly"]?.bool) ?? false }
    var portableSettings: [String: JSONValue] { (try? readState().portable["settings"]?.object) ?? [:] }
    var portableSound: [String: JSONValue] { (try? readState().portable["sound"]?.object) ?? [:] }
    var portableRewindSeconds: Int {
        Int(min(30, max(0, (try? readState().portable["rewindSeconds"]?.int64) ?? 0)))
    }
    func updatePortablePreferences(settings: [String: JSONValue]? = nil, sound: [String: JSONValue]? = nil, rewindSeconds: Int? = nil, unmeteredOnly: Bool? = nil) throws {
        var state = try readState()
        if let settings {
            var merged = state.portable["settings"]?.object ?? [:]
            merged.merge(settings) { _, incoming in incoming }
            state.portable["settings"] = .object(PortableBackup.portableSettings(merged))
        }
        if let sound {
            var merged = state.portable["sound"]?.object ?? [:]
            merged.merge(sound) { _, incoming in incoming }
            state.portable["sound"] = PortableBackup.sanitize(.object(merged))
        }
        if let rewindSeconds { state.portable["rewindSeconds"] = .integer(Int64(min(30, max(0, rewindSeconds)))) }
        if let unmeteredOnly { state.portable["unmeteredOnly"] = .bool(unmeteredOnly) }
        try writeState(state)
    }
    func exportBackup() throws -> Data {
        let state = try readState()
        var root = PortableBackup.sanitize(.object(state.portable)).object ?? [:]
        root["format"] = .string("my-audiobooks-backup"); root["version"] = .integer(1)
        root["createdAt"] = .integer(Self.milliseconds(Date()))
        root["books"] = .array(books.map { .object(Self.portableBook($0)) })
        root["follows"] = root["follows"] ?? .array([])
        root["feedback"] = .array(Self.portableRatingFeedback(root["feedback"]?.array ?? []))
        root["bookmarks"] = root["bookmarks"] ?? .array([])
        root["settings"] = .object(PortableBackup.portableSettings(root["settings"]?.object ?? [:]))
        root["sound"] = root["sound"] ?? .object([:])
        root["rewindSeconds"] = root["rewindSeconds"] ?? .integer(0)
        root["unmeteredOnly"] = root["unmeteredOnly"] ?? .bool(false)
        let data = try PortableBackup(root: root).encoded()
        _ = try PortableBackup.decode(data)
        return data
    }
    func restoreBackup(_ data: Data, restoreSettings: Bool) throws -> RestoreResult {
        // Entire document and references validate before SwiftData or filesystem mutations.
        let backup = try PortableBackup.decode(data)
        var state = try readState()
        let existing = try context.fetch(FetchDescriptor<LibraryBook>())
        var byID = Dictionary(uniqueKeysWithValues: existing.map { ($0.id, $0) })
        var bySource: [String: LibraryBook] = [:]
        for book in existing { if let key = Self.sourceKey(book.sourceID, book.sourceBookID) { bySource[key] = book } }
        var idMap: [String: String] = [:], additions: [LibraryBook] = []
        for incoming in backup.books {
            let id = incoming.text("id")
            let sourceKey = Self.sourceKey(incoming["sourceId"]?.string, incoming["sourceBookId"]?.string)
            if let match = byID[id] ?? sourceKey.flatMap({ bySource[$0] }) { idMap[id] = match.id; continue }
            let fields = PortableBackup.sanitizedBook(incoming)
            let tracks = (fields["tracks"]?.array ?? []).compactMap { value -> AudioTrack? in
                guard let track = value.object else { return nil }
                return AudioTrack(filename: "", title: track.text("name", default: "Audio file"),
                    duration: Double(track.integer("durationMs")) / 1000,
                    originalFilename: track.text("name"), sizeBytes: track.integer("sizeBytes"),
                    portableData: try? JSONEncoder().encode(track))
            }
            let book = LibraryBook(id: id, title: fields.text("title"), author: fields.text("author", default: "Unknown author"), tracks: tracks)
            book.portableFields = fields
            book.trackIndex = Int(fields.integer("trackIndex"))
            book.positionSeconds = Double(fields.integer("positionMs")) / 1000
            book.finished = fields["finished"]?.bool ?? false
            if let stamp = fields["addedAt"]?.int64 { book.addedAt = Date(timeIntervalSince1970: Double(stamp) / 1000) }
            if let stamp = fields["lastPlayedAt"]?.int64, stamp > 0 { book.lastPlayedAt = Date(timeIntervalSince1970: Double(stamp) / 1000) }
            additions.append(book); byID[id] = book
            if let sourceKey { bySource[sourceKey] = book }
            idMap[id] = id
        }
        var portable = state.portable
        // Preserve unknown root data without allowing backups to overwrite local library/audio state.
        for (key, value) in backup.root where !["books", "bookmarks", "follows", "feedback", "settings", "sound", "rewindSeconds", "unmeteredOnly"].contains(key) {
            if portable[key] == nil { portable[key] = PortableBackup.sanitize(value) }
        }
        func mergeRecords(_ key: String, incoming: [[String: JSONValue]], identity: ([String: JSONValue]) -> String) {
            var rows = portable[key]?.array?.compactMap(\.object) ?? []
            var known = Set(rows.map(identity))
            for row in incoming where known.insert(identity(row)).inserted { rows.append(PortableBackup.sanitize(.object(row)).object ?? [:]) }
            portable[key] = .array(rows.map(JSONValue.object))
        }
        mergeRecords("follows", incoming: backup.follows) { $0.text("kind") + "\u{0}" + $0.text("name") }
        mergeRecords("feedback", incoming: backup.feedback) { $0.text("workKey") }
        let remapped = backup.bookmarks.map { original -> [String: JSONValue] in
            var mark = original; mark["bookId"] = .string(idMap[mark.text("bookId")]!)
            return mark
        }
        mergeRecords("bookmarks", incoming: remapped) { $0.text("id") }
        if restoreSettings {
            portable["settings"] = .object(PortableBackup.portableSettings(backup.root["settings"]?.object ?? [:]))
            portable["sound"] = PortableBackup.sanitize(backup.root["sound"] ?? .object([:]))
            portable["rewindSeconds"] = backup.root["rewindSeconds"] ?? .integer(0)
            portable["unmeteredOnly"] = backup.root["unmeteredOnly"] ?? .bool(false)
        }
        state.portable = portable
        do {
            for book in additions { context.insert(book) }
            try writeState(state, save: false)
            try context.save()
            didPersistState()
        } catch { context.rollback(); throw error }
        try reload()
        return RestoreResult(added: additions.count, kept: backup.books.count - additions.count)
    }
    static func sourceKey(_ source: String?, _ book: String?) -> String? {
        guard let source, let book, !source.isEmpty, !book.isEmpty else { return nil }
        return source + "\u{0}" + book
    }
    static func positionMilliseconds(_ seconds: Double) -> Int64 {
        guard seconds.isFinite else { return 0 }
        return Int64(max(0, min(9e15, seconds * 1000)))
    }
    static func milliseconds(_ date: Date) -> Int64 { Int64(max(-9e15, min(9e15, date.timeIntervalSince1970 * 1000))) }
    static func portableBook(_ book: LibraryBook) -> [String: JSONValue] {
        var fields = book.portableFields
        fields["id"] = .string(book.id); fields["title"] = .string(book.title); fields["author"] = .string(book.author)
        fields["trackIndex"] = .integer(Int64(book.trackIndex)); fields["positionMs"] = .integer(positionMilliseconds(book.positionSeconds))
        fields["finished"] = .bool(book.finished); fields["addedAt"] = .integer(milliseconds(book.addedAt))
        fields["lastPlayedAt"] = .integer(book.lastPlayedAt.map(milliseconds) ?? 0)
        fields["durationMs"] = .integer(positionMilliseconds(book.durationSeconds)); fields["sizeBytes"] = .integer(book.recordingSizeBytes)
        fields["tracks"] = .array(book.tracks.map { track in
            var value = track.portableData.flatMap { try? JSONDecoder().decode([String: JSONValue].self, from: $0) } ?? [:]
            value["name"] = .string(track.originalFilename ?? track.title)
            value["durationMs"] = .integer(positionMilliseconds(track.duration)); value["sizeBytes"] = .integer(track.sizeBytes)
            return .object(value)
        })
        return PortableBackup.sanitizedBook(fields)
    }
}
