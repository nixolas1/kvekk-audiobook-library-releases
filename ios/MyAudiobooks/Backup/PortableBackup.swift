import Foundation

struct RestoreResult: Equatable { let added: Int; let kept: Int }

enum BackupError: LocalizedError {
    case invalid(String)
    var errorDescription: String? { if case .invalid(let message) = self { return message }; return nil }
}

struct PortableBackup {
    static let maximumBytes = 32 * 1024 * 1024
    var root: [String: JSONValue]
    var books: [[String: JSONValue]] { root["books"]?.array?.compactMap(\.object) ?? [] }
    var bookmarks: [[String: JSONValue]] { root["bookmarks"]?.array?.compactMap(\.object) ?? [] }
    var follows: [[String: JSONValue]] { root["follows"]?.array?.compactMap(\.object) ?? [] }
    var feedback: [[String: JSONValue]] { root["feedback"]?.array?.compactMap(\.object) ?? [] }

    /// Match Android's depth limit before the recursive decoder sees any untrusted JSON.
    /// The portable format is UTF-8. An unescaped NUL cannot occur in a valid JSON text.
    private static func checkNesting(_ data: Data) throws {
        var depth = 0, quoted = false, escaped = false
        for byte in data {
            guard byte != 0 else { throw BackupError.invalid("This backup is not a UTF-8 document.") }
            if quoted {
                if escaped { escaped = false }
                else if byte == 92 { escaped = true }
                else if byte == 34 { quoted = false }
            } else {
                switch byte {
                case 34: quoted = true
                case 91, 123:
                    depth += 1
                    guard depth <= 64 else { throw BackupError.invalid("This backup is nested too deeply.") }
                case 93, 125: depth -= 1
                default: break
                }
            }
        }
    }

    static func decode(_ data: Data) throws -> Self {
        guard data.count <= maximumBytes else { throw BackupError.invalid("Choose a backup smaller than 32 MB.") }
        try checkNesting(data)
        let value: JSONValue
        do { value = try JSONDecoder().decode(JSONValue.self, from: data) }
        catch { throw BackupError.invalid("This file is not a readable Kvekk backup.") }
        guard var root = value.object, root["format"]?.string == "my-audiobooks-backup", root["version"]?.int64 == 1 else {
            throw BackupError.invalid("This backup format or version is not supported.")
        }
        func records(_ key: String, limit: Int, optional: Bool = false) throws -> [[String: JSONValue]] {
            if root[key] == nil && optional { return [] }
            guard let values = root[key]?.array, values.count <= limit, values.allSatisfy({ $0.object != nil }) else {
                throw BackupError.invalid("This backup has invalid or too many \(key) records.")
            }
            return values.compactMap(\.object)
        }
        let books = try records("books", limit: 20_000)
        let marks = try records("bookmarks", limit: 100_000, optional: true)
        let follows = try records("follows", limit: 20_000)
        let feedback = try records("feedback", limit: 20_000)
        var ids = Set<String>(), markIDs = Set<String>()
        for book in books {
            let id = book.text("id"), title = book.text("title")
            try validateFields(book, strings: ["author", "description"], nullableStrings: ["coverUrl", "sourceId", "sourceBookId", "sourceMarketplace", "series", "acquisitionId", "acquisitionUri", "acquisitionKind", "releaseDate", "narrator"], integers: ["addedAt", "lastPlayedAt"], bools: ["finished"])
            let tracks = book["tracks"]?.array ?? []
            guard validID(id), ids.insert(id).inserted, !title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
                  title.count <= 10_000, (book["tracks"] == nil || book["tracks"]?.array != nil), tracks.count <= 5_000,
                  nonnegativeInteger(book, "positionMs"), nonnegativeInteger(book, "trackIndex"),
                  nonnegativeInteger(book, "durationMs"), nonnegativeInteger(book, "sizeBytes") else {
                throw BackupError.invalid("This backup has an invalid or duplicate book record.")
            }
            for track in tracks {
                guard let t = track.object, t["uri"]?.string != nil, t["name"]?.string != nil,
                      nonnegativeInteger(t, "durationMs"), nonnegativeInteger(t, "sizeBytes") else {
                    throw BackupError.invalid("This backup has an invalid audio track.")
                }
                try validateFields(t, bools: ["managed", "offlinePackage"])
            }
        }
        _ = try LibraryListInventory(portable: root, bookIDs: ids, restoring: true)
        for mark in marks {
            try validateFields(mark, strings: ["note"], integers: ["createdAt"])
            guard let id = mark["id"]?.string, !id.isEmpty, markIDs.insert(id).inserted,
                  ids.contains(mark.text("bookId")), nonnegativeInteger(mark, "trackIndex", required: true),
                  nonnegativeInteger(mark, "positionMs", required: true), mark["title"]?.string != nil,
                  mark.text("title").count <= 10_000, mark.text("note").count <= 100_000 else {
                throw BackupError.invalid("This backup has an invalid or duplicate bookmark.")
            }
        }
        guard follows.allSatisfy({ ["author", "series"].contains($0.text("kind")) && !$0.text("name").trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }),
              feedback.allSatisfy({ $0["workKey"]?.string != nil && $0["bookJson"]?.string != nil && $0["verdict"]?.string != nil && $0["updatedAt"]?.int64 != nil }) else {
            throw BackupError.invalid("This backup has invalid follows or discovery feedback.")
        }
        for row in feedback { try checkNesting(Data(row.text("bookJson").utf8)) }
        for key in ["settings", "sound"] {
            if let value = root[key], value.object == nil { throw BackupError.invalid("This backup has invalid \(key).") }
        }
        if let settings = root["settings"]?.object {
            try validateFields(settings, strings: ["folderName", "theme", "librarySort", "leftTime", "middleTime", "rightTime"], nullableStrings: ["folder"],
                integers: ["sleepHour", "sleepMinutes", "sleepFadeSeconds"],
                bools: ["autoSleep", "autoSleepOnlyWhileCharging", "shakeSnooze", "useTorBox", "torrentChoiceMade", "remainingAtPlaybackSpeed", "sleepMode", "sleepSnoozeSound", "nighttimeBlackTheme", "hideNowPlayingMetadata", "playerArtworkGradient"],
                numbers: ["sleepSpeed", "sleepPitch", "playbackSpeed"])
        }
        if let sound = root["sound"]?.object {
            try validateFields(sound, integers: ["loudnessLevel"], bools: ["enabled"], numbers: ["pitchSemitones", "balance"])
            if let gains = sound["gainsDb"], gains.array == nil || !(gains.array ?? []).allSatisfy({ $0.double != nil }) {
                throw BackupError.invalid("This backup has invalid sound bands.")
            }
        }
        try validateFields(root, integers: ["createdAt", "rewindSeconds"], bools: ["unmeteredOnly"])
        for key in ["rewindProfile", "seekIntervals"] {
            guard let field = root[key], field != .null else { continue }
            guard let value = field.object else { throw BackupError.invalid("This backup has invalid playback settings.") }
            if key == "rewindProfile" {
                try validateFields(value, integers: ["maxSeconds", "maxPauseMinutes"], bools: ["enabled"])
            } else {
                try validateFields(value, integers: ["backSeconds", "forwardSeconds"])
            }
        }
        // Shortlist entries are catalog JSON strings copied as an unknown root key; strip locators here.
        if let entries = root["interestedBooks"]?.array {
            for entry in entries { if let text = entry.string { try checkNesting(Data(text.utf8)) } }
            root["interestedBooks"] = .array(entries.map { sanitizedJSONString($0) ?? $0 })
        }
        return Self(root: root)
    }
    private static func validateFields(_ fields: [String: JSONValue], strings: [String] = [], nullableStrings: [String] = [], integers: [String] = [], bools: [String] = [], numbers: [String] = []) throws {
        let badString = strings.contains { fields[$0] != nil && fields[$0]?.string == nil }
        let badNullable = nullableStrings.contains { fields[$0] != nil && fields[$0] != .null && fields[$0]?.string == nil }
        let badInteger = integers.contains { fields[$0] != nil && fields[$0]?.int64 == nil }
        let badBool = bools.contains { fields[$0] != nil && fields[$0]?.bool == nil }
        let badNumber = numbers.contains { fields[$0] != nil && fields[$0]?.double == nil }
        guard !badString && !badNullable && !badInteger && !badBool && !badNumber else { throw BackupError.invalid("This backup has an invalid field type.") }
    }
    private static func validID(_ value: String) -> Bool {
        value != "." && value != ".." && value.range(of: "^[a-zA-Z0-9._-]{1,200}$", options: .regularExpression) != nil
    }
    private static func nonnegativeInteger(_ fields: [String: JSONValue], _ key: String, required: Bool = false) -> Bool {
        guard let value = fields[key] else { return !required }
        guard let integer = value.int64 else { return false }
        return integer >= 0
    }
    func encoded() throws -> Data {
        let encoder = JSONEncoder(); encoder.outputFormatting = [.sortedKeys]
        let data = try encoder.encode(JSONValue.object(root))
        guard data.count <= Self.maximumBytes else { throw BackupError.invalid("This backup is larger than 32 MB.") }
        return data
    }

    /// Portable data is descriptive only. Never turn imported URIs or flags into deletion authority,
    /// and never let a saved catalog record carry an acquisition locator or recording link that a
    /// trusted source's download action would follow. Those come only from the package's own response.
    static func sanitizedBook(_ original: [String: JSONValue]) -> [String: JSONValue] {
        var book = sanitize(.object(original)).object ?? [:]
        for key in ["acquisitionId", "acquisitionUri", "acquisitionKind"] { book[key] = .null }
        book["tracks"] = .array((original["tracks"]?.array ?? []).enumerated().map { index, value in
            var track = sanitize(value).object ?? [:]
            track["uri"] = .string("missing://audio/\(index)")
            track["managed"] = .bool(false); track["offlinePackage"] = .bool(false)
            return .object(track)
        })
        return book
    }
    private static let deviceOnlyKeys: Set<String> = [
        "history", "downloadjobs", "plugins", "accounts", "discoverylocal", "listlayout",
        "pendingaudioimports", "ownedaudiodirectories", "_kvekkfinishedratingorigin", "_kvekkratingevent"
    ]
    private static let privateKeyParts = [
        "token", "secret", "password", "credential", "cookie", "authorization", "acquisition", "keystore", "folder",
        "deviceprofile", "outputprofile", "downloadjob", "permission", "signin", "accountsession", "audiopath",
        "audiodirectory", "audiourl", "audiokind", "sourceurl"
    ]
    private static let requiredText: Set<String> = [
        "title", "author", "description", "name", "note", "workkey", "bookjson", "verdict", "kind", "tags"
    ]

    static func sanitize(_ value: JSONValue) -> JSONValue { sanitize(value, field: "") }

    private static func sanitize(_ value: JSONValue, field: String) -> JSONValue {
        switch value {
        case .object(let object):
            var clean: [String: JSONValue] = [:]
            for (key, value) in object {
                let name = key.lowercased()
                guard !deviceOnlyKeys.contains(name), !privateKeyParts.contains(where: name.contains) else { continue }
                if name == "bookjson", let safe = sanitizedJSONString(value) { clean[key] = safe }
                // Shortlist entries are catalog JSON strings, so the same key filter must look inside them.
                else if name == "interestedbooks", case .array(let items) = value { clean[key] = .array(items.map { sanitizedJSONString($0) ?? sanitize($0) }) }
                else { clean[key] = sanitize(value, field: name) }
            }
            return .object(clean)
        case .array(let values): return .array(values.map { sanitize($0, field: field) })
        case .string(let value):
            // Listener prose such as "file: chapter two" and "content:odd" is ordinary text.
            // Redact real locators without introducing null where the codec requires a string.
            let candidate = value.trimmingCharacters(in: .whitespacesAndNewlines)
            let local = ["file:/", "content:/", "/private/", "/users/", "/var/"].contains(where: candidate.lowercased().hasPrefix)
            let components = URLComponents(string: candidate)
            let privateQuery = components?.queryItems?.contains { item in
                let key = item.name.lowercased()
                return key == "sig" || ["token", "secret", "password", "signature", "credential"].contains(where: key.contains)
            } ?? false
            if local || privateQuery || components?.user != nil || components?.password != nil {
                return requiredText.contains(field) ? .string("[Private link removed]") : .null
            }
            return .string(value)
        default: return value
        }
    }
    private static func sanitizedJSONString(_ value: JSONValue) -> JSONValue? {
        guard case .string(let text) = value else { return nil }
        let data = Data(text.utf8)
        guard (try? checkNesting(data)) != nil,
              let nested = try? JSONDecoder().decode(JSONValue.self, from: data) else { return .string("{}") }
        let safe = sanitize(nested)
        guard safe != nested else { return value }
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys]
        return (try? encoder.encode(safe)).map { .string(String(decoding: $0, as: UTF8.self)) } ?? .string("{}")
    }
    static func portableSettings(_ original: [String: JSONValue]) -> [String: JSONValue] {
        var settings = sanitize(.object(original)).object ?? [:]
        settings["folder"] = .null; settings["folderName"] = .string("No folder selected")
        settings["useTorBox"] = .bool(false); settings["torrentChoiceMade"] = .bool(false)
        return settings
    }
}
