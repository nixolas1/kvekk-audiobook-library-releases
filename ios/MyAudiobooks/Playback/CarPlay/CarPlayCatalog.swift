import AVFoundation
import Foundation
import SwiftData

/// Value snapshots only. No SwiftData object crosses into the audio probe or a row handler.
struct CarPlayBook: Sendable {
    let id: String
    let recordID: PersistentIdentifier
    let files: [URL]
    let tracks: [AudioTrack]
    let title: String
    let author: String
    let series: String
    let artwork: URL?
    let addedAt: Date
    let lastPlayedAt: Date?
    let finished: Bool
    let unstarted: Bool
    let progress: Double?
    fileprivate var verifiedFiles: [FileIdentity] = []

    @MainActor init?(_ book: LibraryBook, store: LibraryStore) {
        let tracks = book.tracks
        guard !tracks.isEmpty else { return nil }
        let files = store.urls(for: book)
        guard files.count == tracks.count, files.allSatisfy(\.isFileURL) else { return nil }
        self.id = book.id
        self.recordID = book.persistentModelID
        self.files = files
        self.tracks = tracks
        let cleanedTitle = PlaybackTimeline.cleanTitle(book.title)
        title = cleanedTitle.isEmpty ? "Untitled audiobook" : cleanedTitle
        let name = PlaybackTimeline.cleanTitle(book.author)
        author = name.localizedCaseInsensitiveCompare("Unknown author") == .orderedSame ? "" : name
        series = PlaybackTimeline.cleanTitle(book.series ?? "")
        artwork = BookArtworkLoader.address(book.coverURL)
        addedAt = book.addedAt
        lastPlayedAt = book.lastPlayedAt
        finished = store.libraryFinished(book)
        unstarted = !finished && book.lastPlayedAt == nil && book.trackIndex == 0 && book.positionSeconds == 0
        var durations = tracks.map(\.duration)
        if durations.count == 1, durations[0] <= 0 { durations[0] = book.recordingDurationSeconds }
        progress = finished ? 1 : Self.fraction(track: book.trackIndex, seconds: book.positionSeconds, durations: durations)
    }

    static func fraction(track: Int, seconds: Double, durations: [Double]) -> Double? {
        guard let elapsed = PlaybackTimeline.absolute(track: track, seconds: seconds, durations: durations) else { return nil }
        let total = durations.reduce(0, +)
        guard total.isFinite, total > 0 else { return nil }
        return min(1, max(0, elapsed / total))
    }

    var subtitle: String { subtitle(progress: progress) }

    func subtitle(progress: Double?) -> String {
        var parts = author.isEmpty ? [] : [author]
        if finished { parts.append("Finished") }
        else if let progress, !unstarted || progress > 0 { parts.append("\(Int(progress * 100))% listened") }
        return parts.joined(separator: " · ")
    }

    /// Re-resolve the managed paths on every selection. A relink preserves the book ID.
    @MainActor func resolve(in store: LibraryStore) -> LibraryBook? {
        guard let book = store.books.first(where: { $0.id == id }), book.persistentModelID == recordID,
              book.tracks == tracks, store.urls(for: book) == files, verifiedFiles.count == files.count,
              zip(files, verifiedFiles).allSatisfy({ url, expected in FileIdentity(url) == expected }) else { return nil }
        return book
    }

    fileprivate struct FileIdentity: Equatable, Sendable {
        let number: UInt64
        let modified: Date
        let bytes: Int64

        init?(_ url: URL) {
            guard url.isFileURL, FileManager.default.isReadableFile(atPath: url.path),
                  let attributes = try? FileManager.default.attributesOfItem(atPath: url.path),
                  attributes[.type] as? FileAttributeType == .typeRegular,
                  let number = attributes[.systemFileNumber] as? NSNumber,
                  let modified = attributes[.modificationDate] as? Date,
                  let size = attributes[.size] as? NSNumber, size.int64Value > 0 else { return nil }
            self.number = number.uint64Value
            self.modified = modified
            bytes = size.int64Value
        }
    }
}

struct CarPlayCatalog {
    let downloaded: [CarPlayBook]
    let featured: [CarPlayBook]
    let recent: [CarPlayBook]
    var featuredTitle: String { featured.first?.lastPlayedAt == nil ? "Start listening" : "Continue listening" }

    init(readable books: [CarPlayBook]) {
        downloaded = books.sorted {
            let order = $0.title.localizedStandardCompare($1.title)
            return order == .orderedSame ? $0.id < $1.id : order == .orderedAscending
        }
        let byDate = books.sorted { $0.addedAt == $1.addedAt ? $0.id < $1.id : $0.addedAt > $1.addedAt }
        let continuing = books.filter { !$0.finished && $0.lastPlayedAt != nil }.sorted {
            if $0.lastPlayedAt == $1.lastPlayedAt { return $0.id < $1.id }
            return ($0.lastPlayedAt ?? .distantPast) > ($1.lastPlayedAt ?? .distantPast)
        }
        featured = continuing.isEmpty ? Array(byDate.filter(\.unstarted).prefix(3)) : Array(continuing.prefix(8))
        let visible = Set(featured.map(\.id))
        recent = Array(byDate.filter { !visible.contains($0.id) }.prefix(20))
    }
}

enum CarPlayPage {
    /// Chapter pages start near the current chapter. Pages on either side must
    /// meet at that same origin, even when a vehicle permits only a few rows.
    static func range(count: Int, index: Int, origin: Int, limit: Int) -> Range<Int> {
        guard count > 0, limit > 0 else { return 0..<0 }
        let item = min(count - 1, max(0, index))
        let first = count <= min(limit, 5) ? 0 : min(count - 1, max(0, origin))
        if item < first {
            let end = first - (first - 1 - item) / limit * limit
            return max(0, end - limit)..<end
        }
        let start = first + (item - first) / limit * limit
        return start..<(start + min(count - start, limit))
    }
}

/// Opening an AVAudioFile per part can be expensive. Keep it serial and off the main actor.
actor CarPlayAudioProbe {
    private var verified: [URL: CarPlayBook.FileIdentity] = [:]

    func catalog(_ candidates: [CarPlayBook]) -> CarPlayCatalog {
        var readable: [CarPlayBook] = []
        var next: [URL: CarPlayBook.FileIdentity] = [:]
        for var book in candidates {
            if Task.isCancelled { break }
            for (url, track) in zip(book.files, book.tracks) {
                guard !Task.isCancelled, let identity = CarPlayBook.FileIdentity(url),
                      track.sizeBytes <= 0 || identity.bytes == track.sizeBytes else { break }
                // Changes to progress, cover art, or listening order need no new decoder.
                if verified[url] != identity {
                    guard let audio = try? AVAudioFile(forReading: url), audio.length > 0,
                          audio.processingFormat.sampleRate.isFinite, audio.processingFormat.sampleRate > 0 else { break }
                }
                next[url] = identity
                book.verifiedFiles.append(identity)
            }
            if book.verifiedFiles.count == book.files.count { readable.append(book) }
        }
        if !Task.isCancelled { verified = next }
        return CarPlayCatalog(readable: readable)
    }
}
