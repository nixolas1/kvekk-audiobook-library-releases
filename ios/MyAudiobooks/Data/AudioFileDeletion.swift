import Foundation
import Darwin
import CryptoKit

struct AudioDeletionStamp: Equatable, Sendable {
    let device: Int32; let inode: UInt64; let bytes: Int64; let seconds: Int64; let nanos: Int64
}
struct AudioDeletionItem: Identifiable, Sendable {
    let id = UUID()
    let url: URL
    let managed: Bool
    let stamp: AudioDeletionStamp?
    let references: [String: [String]]
    let recordIdentities: [String: String]
    let blocked: String?
}
struct AudioDeletionOutcome: Identifiable { let id: UUID; let name: String; let removed: Bool; let message: String }
@MainActor enum AudioFileDeletion {
    static func confirmation(_ items: [AudioDeletionItem]) -> String {
        let copies = items.filter(\.managed).count
        let originals = items.count - copies
        let scope: String
        if items.count == 1, let file = items.first {
            let name = file.url.lastPathComponent
            scope = file.managed
                ? "Only the app copy of “\(name)” will be deleted. The original will stay."
                : "The original “\(name)” selected in Files will be deleted. The app copy will stay."
        } else if originals == 0 {
            scope = "Only the \(copies) app copies will be deleted. The originals will stay."
        } else if copies == 0 {
            scope = "The \(originals) originals selected in Files will be deleted. App copies will stay."
        } else {
            let local = copies == 1 ? "1 app copy" : "\(copies) app copies"
            let external = originals == 1 ? "1 original" : "\(originals) originals"
            scope = "This will delete \(local) and \(external) selected in Files."
        }
        return scope + " Your listening position will stay. This can’t be undone."
    }

    nonisolated static func stamp(_ url: URL) throws -> AudioDeletionStamp {
        guard url.isFileURL, url.standardizedFileURL.path == url.resolvingSymlinksInPath().standardizedFileURL.path else { throw LibraryError.unsafePath }
        var value = stat()
        guard lstat(url.path, &value) == 0, (value.st_mode & S_IFMT) == S_IFREG, value.st_nlink == 1 else { throw LibraryError.unsafePath }
        return .init(device: value.st_dev, inode: value.st_ino, bytes: value.st_size, seconds: Int64(value.st_mtimespec.tv_sec), nanos: Int64(value.st_mtimespec.tv_nsec))
    }
    static func preview(bookID: String, library: LibraryStore) -> [AudioDeletionItem] { preview(bookIDs: [bookID], library: library) }
    static func preview(bookIDs: Set<String>, library: LibraryStore) -> [AudioDeletionItem] {
        var seen = Set<URL>()
        return library.books.filter { bookIDs.contains($0.id) }.flatMap { library.urls(for: $0) }.filter { seen.insert($0.standardizedFileURL).inserted }.map { url in
            let references = Dictionary(uniqueKeysWithValues: library.books.compactMap { other -> (String, [String])? in
                let names = library.urls(for: other).filter { $0.standardizedFileURL == url.standardizedFileURL }.map(\.lastPathComponent)
                return names.isEmpty ? nil : (other.id, names)
            })
            let value = try? stamp(url)
            let reason = references.keys.contains(where: { !bookIDs.contains($0) }) ? "Shared with another book; kept." : value == nil ? "Missing, linked or unsupported file; review again." : nil
            return AudioDeletionItem(url: url, managed: true, stamp: value, references: references, recordIdentities: Dictionary(uniqueKeysWithValues: library.books.filter { references[$0.id] != nil }.map { ($0.id, String(describing: $0.persistentModelID)) }), blocked: reason)
        }
    }
    nonisolated static func hash(_ url: URL) throws -> Data {
        let handle = try FileHandle(forReadingFrom: url); defer { try? handle.close() }
        var digest = SHA256()
        while let chunk = try handle.read(upToCount: 1024 * 1024), !chunk.isEmpty { try Task.checkCancellation(); digest.update(data: chunk) }
        return Data(digest.finalize())
    }
    /// Picker authority is explicit; content equality proves which original is being reviewed.
    static func original(_ url: URL, matching managed: [AudioDeletionItem], granted: Bool) async throws -> AudioDeletionItem {
        guard granted else { throw LibraryError.unsafePath }
        let before = try stamp(url)
        let candidates = managed.filter { $0.stamp?.bytes == before.bytes && $0.blocked == nil }
        guard !candidates.isEmpty else { throw LibraryError.unsupportedAudio }
        let worker = Task.detached(priority: .userInitiated) {
            let original = try hash(url)
            return try candidates.filter { candidate in
                guard let expected = candidate.stamp, try stamp(candidate.url) == expected else { return false }
                let same = try hash(candidate.url) == original
                let unchanged = try stamp(candidate.url) == expected
                return same && unchanged
            }
        }
        let match = try await withTaskCancellationHandler { try await worker.value } onCancel: { worker.cancel() }
        guard try stamp(url) == before, match.count == 1 else { throw LibraryError.staleAttachment }
        return AudioDeletionItem(url: url, managed: false, stamp: before, references: [:], recordIdentities: [:], blocked: nil)
    }
    static func execute(_ item: AudioDeletionItem, bookID: String, library: LibraryStore, originals: Set<URL> = [], selectedBookIDs: Set<String>? = nil) -> AudioDeletionOutcome {
        let bookIDs = selectedBookIDs ?? [bookID]
        func result(_ removed: Bool, _ message: String) -> AudioDeletionOutcome { .init(id: item.id, name: item.url.lastPathComponent, removed: removed, message: message) }
        guard !Task.isCancelled, !library.isImporting, item.blocked == nil, let expected = item.stamp else { return result(false, "Kept. Cancelled, busy or not authorized.") }
        do {
            let root = library.audioRoot.standardizedFileURL.resolvingSymlinksInPath()
            let inside = item.url.pathComponents.starts(with: root.pathComponents) && item.url.pathComponents.count > root.pathComponents.count
            guard item.managed ? inside : originals.contains(item.url) else { return result(false, "Choose this original in Files to grant access.") }
            guard try stamp(item.url) == expected else { return result(false, "File changed after review; kept.") }
            if item.managed {
                let current = preview(bookIDs: bookIDs, library: library)
                guard let same = current.first(where: { $0.url == item.url }), same.blocked == nil, same.references == item.references, same.recordIdentities == item.recordIdentities else { return result(false, "Library references changed; kept.") }
            }
            guard FileManager.default.isDeletableFile(atPath: item.url.path) else { return result(false, "Write access is unavailable. Choose the file again in Files.") }
            guard unlink(item.url.path) == 0 else { throw NSError(domain: NSPOSIXErrorDomain, code: Int(errno)) }
            var after = stat()
            guard lstat(item.url.path, &after) != 0, errno == ENOENT else { return result(false, "Deletion could not be verified. Review again.") }
            if item.managed {
                do {
                    for book in library.books {
                        guard let removed = item.references[book.id] else { continue }
                        let tracks = try book.decodedAudioReferences().map { track in
                            var copy = track
                            if removed.contains(track.filename) { copy.filename = "" }
                            return copy
                        }
                        book.tracks = tracks
                        // Keep prior ownership entries. Detaching must never claim an ID-named
                        // folder or authorize deletion of other files in the reviewed directory.
                        if !tracks.isEmpty && tracks.allSatisfy({ $0.filename.isEmpty }) { book.audioDirectory = nil }
                    }
                    var state = try library.readState()
                    for id in item.references.keys { state.acquisitionSources[id] = nil }
                    try library.writeState(state, save: false)
                    try library.context.save()
                    library.didPersistState()
                    try library.reload()
                }
                catch { library.context.rollback(); return result(true, "File deleted, but library update failed. Audio is missing; review again before retrying.") }
            }
            return result(true, item.managed ? "App copy deleted. Metadata and progress kept." : "Original deleted. App copy kept.")
        } catch { return result(false, "File kept: \(error.localizedDescription)") }
    }
}
