import Foundation
import SwiftData

private struct BackupRecordingKey: Hashable {
    let source: String
    let recording: String
    let market: String?

    init?(_ source: String?, _ recording: String?, market: String?) {
        guard let source, let recording, !source.isEmpty, !recording.isEmpty else { return nil }
        self.source = source
        self.recording = recording
        self.market = ["audible", "audible.owned", "audible.catalog"].contains(source) && market?.isEmpty == false
            ? market?.lowercased() : nil
    }
}

struct LibraryFollow: Codable, Equatable, Identifiable {
    let kind: String
    let name: String
    var id: String { kind + "\u{0}" + name }
}

struct StoredLibraryState: Codable {
    var portable: [String: JSONValue] = [:]
    var history: [PlaybackHistoryEvent] = []
    var historyJournalVersion = 1
    var listLayout: LibraryListLayout?
    // Local provenance is set only when a validated attachment is published by a real job.
    var acquisitionSources: [String: String] = [:]
    var discoveryLocal: Data? = nil
    // Installation-local ownership journal; never part of the portable envelope.
    var ownedAudioDirectories: [String: [String]] = [:]
    // A directory is journaled before copying and removed atomically with attachment.
    var pendingAudioImports: [String: String] = [:]

    enum CodingKeys: String, CodingKey { case portable, history, historyJournalVersion, listLayout, acquisitionSources, discoveryLocal, ownedAudioDirectories, pendingAudioImports }
    init() {}
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        acquisitionSources = try c.decodeIfPresent([String: String].self, forKey: .acquisitionSources) ?? [:]
        listLayout = try c.decodeIfPresent(LibraryListLayout.self, forKey: .listLayout)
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
    func updatePortablePreferences(settings: [String: JSONValue]? = nil, sound: [String: JSONValue]? = nil,
                                   rewindSeconds: Int? = nil, unmeteredOnly: Bool? = nil,
                                   playback: PlaybackPreferences? = nil) throws {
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
        if let playback {
            let p = playback.sanitized()
            state.portable["rewindProfile"] = .object([
                "enabled": .bool(p.resumeRewindEnabled),
                "maxSeconds": .integer(Int64(p.resumeRewindMaxSeconds)),
                "maxPauseMinutes": .integer(Int64(p.resumeRewindMaxPauseMinutes))
            ])
            state.portable["rewindSeconds"] = .integer(Int64(p.resumeRewindEnabled ? min(30, p.resumeRewindMaxSeconds) : 0))
            state.portable["seekIntervals"] = .object([
                "backSeconds": .integer(Int64(p.backwardSeconds)),
                "forwardSeconds": .integer(Int64(p.forwardSeconds))
            ])
        } else if let rewindSeconds {
            state.portable.removeValue(forKey: "rewindProfile")
            state.portable["rewindSeconds"] = .integer(Int64(min(30, max(0, rewindSeconds))))
        }
        if let unmeteredOnly { state.portable["unmeteredOnly"] = .bool(unmeteredOnly) }
        try writeState(state)
    }
    func exportBackup() throws -> Data {
        let state = try readState()
        var root = PortableBackup.sanitize(.object(state.portable)).object ?? [:]
        root["format"] = .string("my-audiobooks-backup"); root["version"] = .integer(1)
        root["createdAt"] = .integer(Self.milliseconds(Date()))
        root["books"] = .array(books.map { .object(Self.portableBook($0)) })
        try listInventory.write(to: &root)
        root["follows"] = root["follows"] ?? .array([])
        root["feedback"] = root["feedback"] ?? .array([])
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
        var bySource: [BackupRecordingKey: [String]] = [:]
        var localByRecording: [BackupRecordingKey: [String]] = [:]
        for book in existing {
            guard let key = BackupRecordingKey(book.sourceID, book.sourceBookID, market: book.sourceMarketplace),
                  let unscoped = BackupRecordingKey(book.sourceID, book.sourceBookID, market: nil) else { continue }
            bySource[key, default: []].append(book.id)
            localByRecording[unscoped, default: []].append(book.id)
        }
        var idMap: [String: String] = [:], additions: [LibraryBook] = []
        for incoming in backup.books {
            let id = incoming.text("id")
            let key = BackupRecordingKey(incoming["sourceId"]?.string, incoming["sourceBookId"]?.string,
                                         market: incoming["sourceMarketplace"]?.string)
            if let sameID = byID[id] {
                if let incomingMarket = key?.market, let local = BackupRecordingKey(sameID.sourceID, sameID.sourceBookID, market: sameID.sourceMarketplace),
                   let localMarket = local.market, incomingMarket != localMarket {
                    throw BackupError.invalid("A saved book and this backup use the same ID for different Audible marketplaces.")
                }
                idMap[id] = sameID.id
                continue
            }
            if let key {
                // Android omits Audible marketplaces. Only a unique pre-existing recording can
                // resolve that ambiguity. Never infer a market from the input document's order.
                let matches = key.market == nil ? localByRecording[key] ?? bySource[key] : bySource[key]
                if let matches, matches.count == 1 { idMap[id] = matches[0]; continue }
            }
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
            if let key { bySource[key, default: []].append(id) }
            idMap[id] = id
        }
        var portable = state.portable
        let incomingLists = try LibraryListInventory(portable: backup.root, bookIDs: Set(idMap.keys), restoring: true)
        var combinedLists = listInventory
        try combinedLists.merge(incomingLists, idMap: idMap)
        try combinedLists.write(to: &portable)
        // A restored record is now independently owned, even if it originally came from a rating.
        try protectRatingRecords(Set(idMap.values), completion: true, state: &state)
        // Preserve unknown root data without allowing backups to overwrite local library/audio state.
        for (key, value) in backup.root where !["books", "bookmarks", "follows", "feedback", "lists", "listMemberships", "settings", "sound", "rewindSeconds", "unmeteredOnly"].contains(key) {
            guard key != "rewindProfile", key != "seekIntervals" else { continue }
            if portable[key] == nil { portable[key] = PortableBackup.sanitize(.object([key: value])).object?[key] }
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
            // Early library-only backups contain no preferences. Only replace groups they carry.
            let settings = backup.root["settings"]?.object
            if let settings { portable["settings"] = .object(PortableBackup.portableSettings(settings)) }
            if let sound = backup.root["sound"] { portable["sound"] = PortableBackup.sanitize(sound) }
            if let seconds = backup.root["rewindSeconds"] { portable["rewindSeconds"] = seconds }
            if let unmeteredOnly = backup.root["unmeteredOnly"] { portable["unmeteredOnly"] = unmeteredOnly }
            // An explicit legacy value must supersede the newer profile from a prior restore.
            if backup.root["rewindProfile"] != nil || backup.root["rewindSeconds"] != nil ||
                settings?["iosResumeRewindEnabled"] != nil || settings?["iosResumeRewindMaxSeconds"] != nil {
                portable["rewindProfile"] = backup.root["rewindProfile"]?.object.map { PortableBackup.sanitize(.object($0)) }
            }
            if backup.root["seekIntervals"] != nil || settings?["iosBackwardSeconds"] != nil || settings?["iosForwardSeconds"] != nil {
                portable["seekIntervals"] = backup.root["seekIntervals"]?.object.map { PortableBackup.sanitize(.object($0)) }
            }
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
    static func positionMilliseconds(_ seconds: Double) -> Int64 {
        guard seconds.isFinite else { return 0 }
        return Int64(max(0, min(9e15, seconds * 1000)).rounded())
    }
    static func milliseconds(_ date: Date) -> Int64 {
        let seconds = date.timeIntervalSince1970
        guard seconds.isFinite else { return 0 }
        return Int64(max(-9e15, min(9e15, seconds * 1000)).rounded())
    }
    static func portableBook(_ book: LibraryBook) -> [String: JSONValue] {
        var fields = book.portableFields
        fields["id"] = .string(book.id); fields["title"] = .string(book.title); fields["author"] = .string(book.author)
        fields["trackIndex"] = .integer(Int64(book.trackIndex)); fields["positionMs"] = .integer(positionMilliseconds(book.positionSeconds))
        fields["finished"] = .bool(book.finished); fields["addedAt"] = .integer(book.isReadStatusOnly ? -1 : milliseconds(book.addedAt))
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
