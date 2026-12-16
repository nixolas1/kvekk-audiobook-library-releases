import CryptoKit
import Foundation
import ImageIO
import SwiftData

/// Only public, query-free provider artwork is cached. Local cover choices
/// remain a separate, higher-priority layer in UserCoverStore.
actor KoboCoverCache {
    static let shared = KoboCoverCache(root: URL.applicationSupportDirectory.appending(path: "KoboArtwork", directoryHint: .isDirectory))
    private let root: URL

    init(root: URL) { self.root = root.standardizedFileURL.resolvingSymlinksInPath() }

    private nonisolated func file(for url: URL) -> URL? {
        guard url.host?.lowercased() == "cdn.kobo.com", KoboURL.valid(url, host: "cdn.kobo.com"), url.query == nil,
              url.path(percentEncoded: true).range(of: #"^/book-images/[A-Za-z0-9_-]{1,120}/600/600/False/image\.jpg$"#, options: .regularExpression) != nil else { return nil }
        let digest = SHA256.hash(data: Data(url.absoluteString.utf8)).map { String(format: "%02x", $0) }.joined()
        let candidate = root.appending(path: digest + ".image")
        guard candidate.resolvingSymlinksInPath().pathComponents == candidate.pathComponents else { return nil }
        return candidate
    }

    nonisolated func data(for url: URL) -> Data? {
        guard let file = file(for: url),
              let info = try? file.resourceValues(forKeys: [.fileSizeKey, .isRegularFileKey]),
              info.isRegularFile == true, let size = info.fileSize, (1...BookArtworkLoader.maximumBytes).contains(size) else { return nil }
        return try? Data(contentsOf: file)
    }

    func cache(_ url: URL, transport: any KoboTransport) async throws {
        guard let file = file(for: url) else { throw KoboError.invalid }
        if let data = data(for: url), Self.validImage(data) { return }
        let response = try await transport.send(URLRequest(url: url), limit: BookArtworkLoader.maximumBytes)
        let data = try response.checked()
        try Task.checkCancellation()
        guard Self.validImage(data) else { throw KoboError.invalid }
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        var folder = root, values = URLResourceValues()
        values.isExcludedFromBackup = true
        try folder.setResourceValues(values)
        try data.write(to: file, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
    }

    private static func validImage(_ data: Data) -> Bool {
        guard !data.isEmpty, data.count <= BookArtworkLoader.maximumBytes,
              let source = CGImageSourceCreateWithData(data as CFData, nil),
              let properties = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any],
              let width = properties[kCGImagePropertyPixelWidth] as? Int, let height = properties[kCGImagePropertyPixelHeight] as? Int,
              (1...8192).contains(width), (1...8192).contains(height), width * height <= 20_000_000 else { return false }
        return CGImageSourceCreateThumbnailAtIndex(source, 0, [kCGImageSourceCreateThumbnailFromImageAlways: true,
                                                               kCGImageSourceThumbnailMaxPixelSize: 64] as CFDictionary) != nil
    }
}

enum KoboMetadata {
    static func mayUpdateCover(_ value: String?) -> Bool {
        guard let value, !value.isEmpty else { return true }
        guard let url = URL(string: value) else { return false }
        return KoboURL.valid(url, host: "cdn.kobo.com") && url.query == nil
    }

    static func needsTitleRepair(_ tracks: [AudioTrack]) -> Bool {
        tracks.contains { technicalLabel($0.title) != nil }
    }

    private static func technicalLabel(_ raw: String) -> String? {
        let stem = raw.replacingOccurrences(of: #"(?i)\.(mp3|m4a|m4b|aac|ogg|flac|wav)$"#, with: "", options: .regularExpression)
        let numbered = stem.koboCapture(#"^[0-9]{3,}\s*-\s*(.+)$"#)
        let content = numbered ?? stem
        if content.range(of: #"(?i)^([0-9]{5}|Chapter\s*[0-9]+)$"#, options: .regularExpression) != nil { return "" }
        return numbered
    }

    static func repair(_ tracks: [AudioTrack], names: [String]?) -> [AudioTrack] {
        tracks.enumerated().map { index, track in
            guard let fallback = technicalLabel(track.title) else { return track }
            var updated = track
            if let names, names.count == tracks.count, !names[index].isEmpty { updated.title = names[index] }
            else { updated.title = fallback.isEmpty ? "Chapter \(index + 1)" : fallback }
            return updated
        }
    }

    /// The caller verifies the current entitlement and record after network work.
    /// Mutate only the two repairable fields, retaining portable track data and progress.
    @MainActor static func apply(to book: LibraryBook, store: LibraryStore, cover: String?, names: [String]?, repairTitles: Bool = true) throws {
        guard !store.context.hasChanges, !store.isImporting,
              store.books.contains(where: { $0.persistentModelID == book.persistentModelID }) else { return }
        let original = book.tracks
        let repaired = repairTitles ? repair(original, names: names) : original
        let newCover = mayUpdateCover(book.coverURL) ? cover ?? book.coverURL : book.coverURL
        guard newCover != book.coverURL || original != repaired else { return }
        if newCover != book.coverURL { book.coverURL = newCover }
        if original != repaired { book.tracks = repaired }
        do { try store.context.save(); store.didPersistState() }
        catch { store.context.rollback(); throw error }
    }
}
