import Foundation
import CoreFoundation
import CryptoKit

private typealias KoboObject = [String: Any]

private extension Dictionary where Key == String, Value == Any {
    func text(_ field: String) -> String? {
        guard let raw = self[field] as? String else { return nil }
        let value = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        return value.isEmpty ? nil : value
    }
    func label(_ field: String, limit: Int = 500) -> String? {
        guard let text = text(field), !text.contains("://") else { return nil }
        let value = sourceText(text.replacingOccurrences(of: #"\p{Cc}"#, with: " ", options: .regularExpression), limit: limit)
        return value.isEmpty ? nil : value
    }
    func flagged(_ key: String) -> Bool {
        guard let value = self[key] else { return false }
        if let value = value as? Bool { return value }
        return (value as? String)?.lowercased() != "false"
    }
    var unprotected: Bool {
        !["ContentKeys", "Encryption", "Key"].contains { self[$0] != nil } &&
        ["DRMType", "DrmType"].allSatisfy { self[$0] == nil || text($0)?.lowercased() == "none" }
    }
    var fullAudio: Bool {
        let format = [text("Format"), text("UrlFormat")].compactMap { $0 }.joined().lowercased()
        return unprotected && !format.contains("sample") && !format.contains("preview") &&
            !flagged("IsSample") && !flagged("IsPreview")
    }
    func partID(_ key: String) -> Int? {
        let raw: String
        if let value = self[key] as? NSNumber, CFGetTypeID(value) != CFBooleanGetTypeID() { raw = value.stringValue }
        else if let value = text(key) { raw = value }
        else { return nil }
        guard raw.range(of: #"^[0-9]{1,5}$"#, options: .regularExpression) != nil else { return nil }
        return Int(raw)
    }
}

/// A signed manifest is deliberately separate from the Codable catalog value.
struct KoboRecording: Sendable, CustomStringConvertible {
    let book: SourceBook
    let manifest: URL
    var description: String { "KoboRecording(redacted)" }

    /// The saved request holds an opaque account binding and the revision, never
    /// signed URLs, cover links, access tokens, or a public storefront slug.
    func queueReference(scope: String) -> SourceBook {
        SourceBook(sourceID: "kobo", bookID: book.bookID, title: book.title, author: book.author, summary: "",
                   coverURL: nil, series: nil, narrator: book.narrator, releaseDate: nil, durationSeconds: 0,
                   sizeBytes: 0, price: nil, availability: nil, tags: [], sourceMarketplace: scope)
    }
}

/// Replay events in server order across all pages. A revocation may use a
/// cross-revision ID or entitlement ID instead of the downloadable revision.
struct KoboShelf: Sendable {
    private var records: [String: KoboRecording] = [:]
    private var aliases: [String: String] = [:]
    var recordings: [KoboRecording] {
        records.values.sorted {
            let order = $0.book.title.localizedCaseInsensitiveCompare($1.book.title)
            return order == .orderedSame ? $0.book.bookID < $1.book.bookID : order == .orderedAscending
        }
    }

    mutating func apply(_ data: Data) throws {
        guard let events = (try? JSONSerialization.jsonObject(with: data)) as? [KoboObject] else { throw KoboError.invalid }
        for event in events {
            try Task.checkCancellation()
            guard let kind = ["DeletedEntitlement", "ChangedEntitlement", "NewEntitlement"].first(where: { event[$0] != nil }) else { continue }
            let item = event[kind] as? KoboObject ?? [:]
            let metadata = item["AudiobookMetadata"] as? KoboObject ?? [:]
            let rights = (item["AudiobookEntitlement"] ?? item["BookEntitlement"]) as? KoboObject ?? [:]
            var ids = [metadata, rights, item].flatMap { row in ["RevisionId", "CrossRevisionId", "Id"].compactMap { row.text($0) } }
            if let deleted = event.text(kind) { ids.append(deleted) }
            for id in ids { records[aliases[id] ?? id] = nil }
            guard kind != "DeletedEntitlement", item["BookSubscriptionEntitlement"] == nil,
                  item["AudiobookSubscriptionEntitlement"] == nil, rights.text("Accessibility") == "Full",
                  !["IsRemoved", "IsBorrowed", "IsSubscription", "IsLocked", "IsExpired"].contains(where: rights.flagged),
                  metadata.fullAudio, rights.fullAudio,
                  let revision = metadata.text("RevisionId") ?? metadata.text("Id"),
                  revision.range(of: #"^[A-Za-z0-9._-]{1,120}$"#, options: .regularExpression) != nil,
                  let title = metadata.label("Title", limit: 1000),
                  let entries = (metadata["DownloadUrls"] ?? metadata["ContentUrls"]) as? [KoboObject] else { continue }
            let manifest = entries.lazy.compactMap { entry -> URL? in
                guard entry.fullAudio, let raw = entry.text("DownloadUrl") ?? entry.text("Url"),
                      let url = URL(string: raw, encodingInvalidCharacters: false), KoboURL.delivery(url) else { return nil }
                return url
            }.first
            guard let manifest else { continue }
            let roles = metadata["ContributorRoles"] as? [KoboObject] ?? []
            func names(_ role: String) -> String? {
                let names = roles.filter { $0.text("Role") == role }.prefix(20).compactMap { $0.label("Name", limit: 200) }
                return names.isEmpty ? nil : names.joined(separator: ", ")
            }
            let cover = (metadata.text("CoverImageId") ?? metadata.text("ImageId")).flatMap { id -> String? in
                guard id.range(of: #"^[A-Za-z0-9_-]{1,120}$"#, options: .regularExpression) != nil else { return nil }
                return "https://cdn.kobo.com/book-images/\(id)/600/600/False/image.jpg"
            }
            let book = SourceBook(sourceID: "kobo", bookID: revision, title: title, author: names("Author") ?? "Unknown author",
                                  summary: "", coverURL: cover, series: nil, narrator: names("Narrator"), releaseDate: nil,
                                  durationSeconds: 0, sizeBytes: 0, price: nil, availability: nil, tags: [])
            records[revision] = KoboRecording(book: book, manifest: manifest)
            for id in ids { aliases[id] = revision }
        }
    }
}

struct KoboChapter: Sendable, CustomStringConvertible {
    let id: Int
    let title: String
    let url: URL
    let fileExtension: String
    var description: String { "KoboChapter(\(id))" }

    static func parse(_ data: Data) throws -> [KoboChapter] {
        guard data.count <= 4 * 1024 * 1024,
              let root = (try? JSONSerialization.jsonObject(with: data)) as? KoboObject,
              root.fullAudio, let spine = root["Spine"] as? [KoboObject], (1...10_000).contains(spine.count) else { throw KoboError.unsupported }
        let navigation = root["Navigation"] as? [KoboObject] ?? []
        guard navigation.count <= 20_000 else { throw KoboError.tooLarge }
        var labels: [Int: String] = [:], seen = Set<Int>()
        for row in navigation {
            guard let id = row.partID("PartId") else { continue }
            // Internal chapters sharing a file are not names for that file.
            guard seen.insert(id).inserted, let offset = row["Offset"] as? NSNumber,
                  CFGetTypeID(offset) != CFBooleanGetTypeID(), offset.doubleValue == 0 else {
                labels[id] = nil
                continue
            }
            labels[id] = row.label("Title")
        }
        var ids = Set<Int>(), urls = Set<URL>()
        var parts: [(id: Int, title: String?, url: URL, ext: String)] = []
        for part in spine {
            try Task.checkCancellation()
            guard part.fullAudio, let id = part.partID("Id"), ids.insert(id).inserted,
                  let ext = part.text("FileExtension")?.lowercased(), ["mp3", "m4a", "m4b", "aac", "ogg", "flac", "wav"].contains(ext),
                  let raw = part.text("Url"), let url = URL(string: raw, encodingInvalidCharacters: false),
                  KoboURL.delivery(url), urls.insert(url).inserted else { throw KoboError.unsupported }
            let title = part.label("Title") ?? part.label("Name") ?? part.label("Label") ?? labels[id]
            parts.append((id, title, url, ext))
        }
        return parts.sorted { $0.id < $1.id }.enumerated().map { index, part in
            KoboChapter(id: part.id, title: part.title ?? "Chapter \(index + 1)", url: part.url, fileExtension: part.ext)
        }
    }

    static func plan(_ chapters: [Self], revision: String, accessToken: String) throws -> DownloadPlan {
        guard (1...500).contains(chapters.count),
              revision.range(of: #"^[A-Za-z0-9._-]{1,120}\z"#, options: .regularExpression) != nil else { throw KoboError.unsupported }
        let files = try chapters.enumerated().map { index, chapter in
            let auth = try KoboDownloadAuthorization(url: chapter.url, accessToken: accessToken)
            // Link signatures rotate on every refresh. Only the same revision,
            // spine entry and audio representation can reuse a complete file.
            let key = "kobo:\(revision):\(chapter.id):\(chapter.fileExtension)"
            let identity = SHA256.hash(data: Data(key.utf8)).map { String(format: "%02x", $0) }.joined()
            return DownloadFile(url: chapter.url, filename: String(format: "%05d", index + 1) + "." + chapter.fileExtension,
                                title: chapter.title, stableIdentity: identity, redirectPolicy: .kobo(auth))
        }
        return DownloadPlan(files: files, allowedHosts: Set(files.compactMap { $0.url.host?.lowercased() }))
    }
}
