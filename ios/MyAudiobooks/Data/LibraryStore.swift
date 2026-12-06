import AVFoundation
import Foundation
import Observation
import SwiftData

@MainActor @Observable final class LibraryStore {
    let context: ModelContext
    let audioRoot: URL
    private(set) var books: [LibraryBook] = []
    private(set) var isImporting = false
    private(set) var stateRevision: UInt64 = 0
    func didPersistState() { stateRevision &+= 1 }
    var errorMessage: String?

    init(container: ModelContainer, audioRoot: URL? = nil) throws {
        context = ModelContext(container)
        context.autosaveEnabled = false
        self.audioRoot = audioRoot ?? URL.applicationSupportDirectory.appending(path: "Audio", directoryHint: .isDirectory)
        try FileManager.default.createDirectory(at: self.audioRoot, withIntermediateDirectories: true)
        try reload()
        try recoverPendingAudioImports()
    }

    func reload() throws {
        books = try context.fetch(FetchDescriptor<LibraryBook>(sortBy: [SortDescriptor(\LibraryBook.addedAt, order: .reverse)]))
    }
    private func managedDirectory(for id: String) throws -> URL {
        guard Self.safeComponent(id) else { throw LibraryError.unsafePath }
        let root = audioRoot.standardizedFileURL.resolvingSymlinksInPath()
        let directory = root.appending(path: id, directoryHint: .isDirectory).standardizedFileURL
        // URL identity includes directory hints/trailing slashes. Compare canonical path
        // components instead, while still rejecting a symlink to any other directory.
        guard directory.deletingLastPathComponent().pathComponents == root.pathComponents,
              directory.resolvingSymlinksInPath().pathComponents == directory.pathComponents else { throw LibraryError.unsafePath }
        return directory
    }

    private static func safeComponent(_ value: String) -> Bool {
        !value.isEmpty && value != "." && value != ".." && !value.contains("/") && !value.contains("\\")
    }

    func urls(for book: LibraryBook) -> [URL] {
        guard let directory = try? managedDirectory(for: book.audioDirectory ?? book.id) else { return [] }
        return book.tracks.compactMap { track in
            guard Self.safeComponent(track.filename) else { return nil }
            let url = directory.appending(path: track.filename).standardizedFileURL
            guard url.deletingLastPathComponent().pathComponents == directory.pathComponents,
                  url.resolvingSymlinksInPath().pathComponents == url.pathComponents else { return nil }
            return url
        }
    }
    func hasAudio(_ book: LibraryBook) -> Bool {
        let files = urls(for: book)
        return !files.isEmpty && files.count == book.tracks.count && files.allSatisfy {
            guard let resource = try? $0.resourceValues(forKeys: [.isRegularFileKey, .fileSizeKey]) else { return false }
            return resource.isRegularFile == true && (resource.fileSize ?? 0) > 0
        }
    }

    @discardableResult
    func importAudio(_ selected: [URL], relinkBookID: String? = nil, titleOverride: String? = nil) async -> String? {
        errorMessage = nil
        do { return try await attachAudio(selected, relinkBookID: relinkBookID, newBookTitle: titleOverride) }
        catch { errorMessage = "Import failed: \(error.localizedDescription)"; return nil }
    }

    func attachDownloadedAudio(_ files: [DownloadedAudioFile], to bookID: String, acquisitionBook: SourceBook? = nil,
                               stillCurrent: @escaping @MainActor () -> Bool) async throws {
        try await attachAudio(files.map(\.url), relinkBookID: bookID, ordered: true,
            titles: files.map(\.title), originalNames: files.map(\.filename), allowReplacement: true, acquisitionBook: acquisitionBook, stillCurrent: stillCurrent)
    }

    /// A durable folder registry reserves this identity before copying begins.
    func importFolderAudio(_ selected: [URL], title: String, importBookID: String, expectedRoot: URL? = nil) async throws {
        guard UUID(uuidString: importBookID) != nil, !books.contains(where: { $0.id == importBookID }) else { throw LibraryError.staleAttachment }
        try await attachAudio(selected, relinkBookID: nil, newBookID: importBookID, newBookTitle: title, expectedRoot: expectedRoot?.standardizedFileURL)
    }
    func relinkFolderAudio(_ selected: [URL], bookID: String, expectedRoot: URL? = nil) async throws {
        try await attachAudio(selected, relinkBookID: bookID, expectedRoot: expectedRoot?.standardizedFileURL)
    }

    @discardableResult
    private func attachAudio(_ selected: [URL], relinkBookID: String?, ordered: Bool = false,
                             titles: [String]? = nil, originalNames: [String]? = nil,
                             allowReplacement: Bool = false, newBookID: String? = nil, newBookTitle: String? = nil, expectedRoot: URL? = nil, acquisitionBook: SourceBook? = nil,
                             stillCurrent: @escaping @MainActor () -> Bool = { true }) async throws -> String {
        guard !isImporting else { throw LibraryError.importBusy }
        guard !selected.isEmpty, selected.allSatisfy(\.isFileURL) else { throw LibraryError.unsupportedAudio }
        guard stillCurrent() else { throw LibraryError.staleAttachment }
        isImporting = true
        defer { isImporting = false }
        let id = relinkBookID ?? newBookID ?? UUID().uuidString
        let directoryName = relinkBookID == nil ? id : UUID().uuidString
        var importedDirectory: URL?
        var committed = false
        do {
            if let relinkBookID {
                guard let target = books.first(where: { $0.id == relinkBookID }) else { throw LibraryError.missingBook }
                if !allowReplacement && !target.tracks.isEmpty {
                    let actual = selected.sorted { $0.lastPathComponent.localizedStandardCompare($1.lastPathComponent) == .orderedAscending }
                    guard target.tracks.count == actual.count,
                          zip(target.tracks, actual).allSatisfy({ track, url in
                              if let original = track.originalFilename { return original == url.lastPathComponent }
                              return track.title == url.deletingPathExtension().lastPathComponent
                          }) else { throw LibraryError.relinkMismatch }
                }
            }
            let directory = try managedDirectory(for: directoryName)
            var pendingState = try readState()
            pendingState.pendingAudioImports[directoryName] = id
            try writeState(pendingState)
            importedDirectory = directory
            // Only Sendable values cross this boundary; SwiftData remains on the main actor.
            let imported = try await AudioImportWorker.shared.prepare(selected, directory: directory, ordered: ordered,
                titles: titles, originalNames: originalNames, expectedRoot: expectedRoot)
            try Task.checkCancellation()
            guard stillCurrent() else { throw LibraryError.staleAttachment }
            var state = try readState()
            var ownedDirectories = Set(state.ownedAudioDirectories[id] ?? [])
            ownedDirectories.insert(directoryName)
            let book: LibraryBook
            if relinkBookID != nil {
                guard let existing = books.first(where: { $0.id == id }) else { throw LibraryError.missingBook }
                book = existing
                ownedDirectories.insert(existing.audioDirectory ?? existing.id)
                var tracks = imported.tracks
                for index in tracks.indices where existing.tracks.indices.contains(index) {
                    if !allowReplacement || existing.tracks[index].originalFilename == tracks[index].originalFilename {
                        tracks[index].portableData = existing.tracks[index].portableData
                    }
                }
                book.tracks = tracks
                book.audioDirectory = directoryName
                book.trackIndex = min(max(0, book.trackIndex), max(0, tracks.count - 1))
                let duration = tracks[book.trackIndex].duration
                book.positionSeconds = min(max(0, book.positionSeconds.isFinite ? book.positionSeconds : 0), duration)
            } else {
                book = LibraryBook(id: id, title: newBookTitle?.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty == false ? newBookTitle! : imported.title, author: imported.author, tracks: imported.tracks)
                context.insert(book)
            }
            if let acquisitionBook, book.sourceID == acquisitionBook.sourceID, book.sourceBookID == acquisitionBook.bookID,
               acquisitionBook.sourceMarketplace == nil || book.sourceMarketplace == acquisitionBook.sourceMarketplace {
                var fields = book.portableFields
                if let value = acquisitionBook.sourceURL { fields["sourceUrl"] = .string(value) }
                if let value = acquisitionBook.language { fields["language"] = .string(value) }
                if let value = acquisitionBook.uploadDate { fields["uploadDate"] = .string(value) }
                if let value = acquisitionBook.seeders { fields["seeders"] = .integer(Int64(value)) }
                fields["tags"] = .array(acquisitionBook.tags.map(JSONValue.string))
                book.portableFields = fields
            }
            book.recordingDurationSeconds = imported.tracks.reduce(0) { $0 + $1.duration }
            book.recordingSizeBytes = imported.tracks.reduce(0) { $0 + $1.sizeBytes }
            state.ownedAudioDirectories[id] = ownedDirectories.sorted()
            state.pendingAudioImports.removeValue(forKey: directoryName)
            do { try writeState(state, save: false); try context.save(); didPersistState() }
            catch { context.rollback(); throw error }
            committed = true
            try reload()
            return id
        } catch {
            // A reload error after a successful save must never delete a persisted book's audio.
            if !committed, let directory = importedDirectory {
                await AudioImportWorker.shared.removePartialImport(directory)
                // Failure to clear a journal is safe: next startup retries only this owned path.
                if !FileManager.default.fileExists(atPath: directory.path) {
                    do {
                        var state = try readState()
                        state.pendingAudioImports.removeValue(forKey: directoryName)
                        try writeState(state)
                    } catch { /* Preserve the original import error and durable recovery entry. */ }
                }
            }
            throw error
        }
    }

    // Recover only explicitly journaled paths. An interrupted post-commit cleanup must
    // never remove an attachment or an older copy still owned by any live record.
    private func recoverPendingAudioImports() throws {
        var state = try readState()
        guard !state.pendingAudioImports.isEmpty else { return }
        let live = try context.fetch(FetchDescriptor<LibraryBook>())
        var protected = Set(live.map { $0.audioDirectory ?? $0.id })
        for book in live { protected.formUnion(state.ownedAudioDirectories[book.id] ?? []) }
        for name in state.pendingAudioImports.keys.sorted() {
            let directory = try managedDirectory(for: name)
            if !protected.contains(name), FileManager.default.fileExists(atPath: directory.path) {
                try FileManager.default.removeItem(at: directory)
            }
            state.pendingAudioImports.removeValue(forKey: name)
        }
        try writeState(state)
    }

    func checkpoint(bookID: String, trackIndex: Int, position: Double) {
        guard let book = books.first(where: { $0.id == bookID }), position.isFinite else { return }
        let index = min(max(0, trackIndex), max(0, book.tracks.count - 1))
        book.trackIndex = index
        let duration = book.tracks.indices.contains(index) ? book.tracks[index].duration : 0
        book.positionSeconds = duration.isFinite && duration > 0 ? min(max(0, position), duration) : max(0, position)
        do { try context.save() } catch { context.rollback(); errorMessage = "Could not save listening progress: \(error.localizedDescription)" }
    }
    func markPlayed(bookID: String) {
        guard let book = books.first(where: { $0.id == bookID }) else { return }
        book.lastPlayedAt = Date()
        do { try context.save() }
        catch { context.rollback(); errorMessage = "Could not save listening activity: \(error.localizedDescription)" }
    }

    func setFinished(_ book: LibraryBook, _ finished: Bool) {
        do { try protectRatingRecord(book, completion: true) }
        catch { context.rollback(); errorMessage = error.localizedDescription; return }
        book.finished = finished
        do { try context.save(); didPersistState() } catch { context.rollback(); errorMessage = error.localizedDescription }
    }
    func remove(_ book: LibraryBook, deleteAudio: Bool) throws {
        if deleteAudio {
            var state = try readState()
            let names = Set((state.ownedAudioDirectories[book.id] ?? []) + [book.audioDirectory ?? book.id])
            // Validate every path before deleting any copy. Never delete a directory another live
            // book uses, even if an old ownership journal also associates it with this record.
            let directories = try names.sorted().map { ($0, try managedDirectory(for: $0)) }
            let liveBooks = try context.fetch(FetchDescriptor<LibraryBook>())
            let shared = directories.contains { name, _ in
                liveBooks.contains { other in
                    other.id != book.id && ((other.audioDirectory ?? other.id) == name ||
                        (state.ownedAudioDirectories[other.id] ?? []).contains(name))
                }
            }
            guard !shared else { throw LibraryError.sharedAudio }
            for (_, directory) in directories {
                if FileManager.default.fileExists(atPath: directory.path) { try FileManager.default.removeItem(at: directory) }
            }
            state.ownedAudioDirectories.removeValue(forKey: book.id)
            try writeState(state, save: false)
            // Keep chapter/duration metadata and progress so deleted audio can be relinked later.
        } else {
            // Removing a record never grants permission to delete imported originals or managed files.
            var state = try readState()
            state.history.removeAll { $0.bookID == book.id }
            state.ownedAudioDirectories.removeValue(forKey: book.id)
            state.portable["bookmarks"] = .array((state.portable["bookmarks"]?.array ?? []).filter { $0.object?.text("bookId") != book.id })
            try writeState(state, save: false)
            context.delete(book)
        }
        do { try context.save(); didPersistState(); try reload() } catch { context.rollback(); throw error }
    }
}

// Serial non-main executor for potentially large coordinated copies and audio probing.
private actor AudioImportWorker {
    static let shared = AudioImportWorker()

    struct PreparedBook: Sendable {
        let title: String
        let author: String
        let tracks: [AudioTrack]
    }

    func removePartialImport(_ directory: URL) {
        try? FileManager.default.removeItem(at: directory)
    }

    func prepare(_ selected: [URL], directory: URL, ordered: Bool = false,
                 titles: [String]? = nil, originalNames: [String]? = nil, expectedRoot: URL? = nil) async throws -> PreparedBook {
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true,
            attributes: [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication])
        let files = ordered ? selected : selected.sorted { $0.lastPathComponent.localizedStandardCompare($1.lastPathComponent) == .orderedAscending }
        var tracks: [AudioTrack] = []
        for (index, source) in files.enumerated() {
            try Task.checkCancellation()
            let accessing = source.startAccessingSecurityScopedResource()
            defer { if accessing { source.stopAccessingSecurityScopedResource() } }
            let filename = String(format: "%04d", index) + "." + source.pathExtension.lowercased()
            let destination = directory.appending(path: filename)
            var coordinationError: NSError?
            var copyError: Error?
            NSFileCoordinator().coordinate(readingItemAt: source, options: [], error: &coordinationError) { coordinatedURL in
                do {
                    if let expectedRoot {
                        let values = try coordinatedURL.resourceValues(forKeys: [.isRegularFileKey, .isSymbolicLinkKey])
                        guard values.isRegularFile == true, values.isSymbolicLink != true,
                              coordinatedURL.resolvingSymlinksInPath().pathComponents.starts(with: expectedRoot.standardizedFileURL.pathComponents) else { throw FolderLibraryError.unsafePath }
                    }
                    try FileManager.default.copyItem(at: coordinatedURL, to: destination)
                }
                catch { copyError = error }
            }
            if let coordinationError { throw coordinationError }
            if let copyError { throw copyError }
            try Task.checkCancellation()
            var playable = destination
            do { _ = try AVAudioFile(forReading: destination) }
            catch {
                playable = try await OfflineAudioPreparer.vorbisCompanion(input: destination, directory: directory)
                _ = try await DownloadAudioValidator.shared.validate(playable, expectedBytes: nil)
            }
            let file = try AVAudioFile(forReading: playable)
            guard file.length > 0, file.processingFormat.sampleRate > 0 else { throw LibraryError.unsupportedAudio }
            let duration = Double(file.length) / file.processingFormat.sampleRate
            guard duration.isFinite, duration > 0 else { throw LibraryError.unsupportedAudio }
            let size = (try? playable.resourceValues(forKeys: [.fileSizeKey]).fileSize) ?? 0
            tracks.append(AudioTrack(filename: playable.lastPathComponent,
                title: titles?.indices.contains(index) == true ? titles![index] : source.deletingPathExtension().lastPathComponent,
                duration: duration,
                originalFilename: originalNames?.indices.contains(index) == true ? originalNames![index] : source.lastPathComponent,
                sizeBytes: Int64(size)))
        }
        guard let first = files.first, let track = tracks.first else { throw LibraryError.unsupportedAudio }
        let asset = AVURLAsset(url: directory.appending(path: track.filename))
        let metadata = (try? await asset.load(.commonMetadata)) ?? []
        let albumItem = AVMetadataItem.metadataItems(from: metadata, filteredByIdentifier: .commonIdentifierAlbumName).first
        let authorItem = AVMetadataItem.metadataItems(from: metadata, filteredByIdentifier: .commonIdentifierArtist).first
        let album = try? await albumItem?.load(.stringValue)
        let author = try? await authorItem?.load(.stringValue)
        return PreparedBook(title: album?.isEmpty == false ? album! : first.deletingPathExtension().lastPathComponent,
                            author: author?.isEmpty == false ? author! : "Unknown author", tracks: tracks)
    }
}

enum LibraryError: LocalizedError {
    case unsupportedAudio
    case unsafePath
    case missingBook
    case relinkMismatch
    case sharedAudio
    case importBusy
    case staleAttachment
    var errorDescription: String? {
        switch self {
        case .unsupportedAudio: return "This audio file could not be decoded. Choose an unencrypted supported audio file such as MP3, M4B, M4A, WAV or Ogg Vorbis."
        case .importBusy: return "Another audio import is running. Try again when it finishes."
        case .staleAttachment: return "This download was cancelled or its book was removed. Audio was not attached."
        case .sharedAudio: return "Another library book still uses these audio files. They have been kept."
        case .missingBook: return "This book was removed. Add it again before attaching audio."
        case .relinkMismatch: return "Choose the same audio filenames and file count to preserve this book’s listening positions."
        case .unsafePath: return "This book has an invalid audio location. Its files have been kept."
        }
    }
}
