import AVFoundation
import Darwin
import Foundation
import Observation
import SwiftData

@MainActor @Observable final class LibraryStore {
    let context: ModelContext
    let audioRoot: URL
    let frogRewards: FrogRewards?
    private(set) var books: [LibraryBook] = []
    var listInventory = LibraryListInventory()
    private(set) var listAliases: [String: String] = [:]
    private(set) var libraryCompanions: [String: LibraryBook] = [:]
    private var acquisitionSources: [String: String] = [:]
    func acquisitionSourceID(for bookID: String) -> String? { acquisitionSources[bookID] }
    /// A restored or re-imported row may reuse a public ID. Never read an invalidated
    /// SwiftData row or let a stale screen operate on its replacement.
    func requireCurrent(_ book: LibraryBook) throws {
        guard books.contains(where: { $0 === book }) else { throw LibraryError.missingBook }
    }
    private(set) var isImporting = false
    private(set) var stateRevision: UInt64 = 0
    @ObservationIgnored private(set) var removalGeneration = UUID()
    func didPersistState() { stateRevision &+= 1 }
    func didRemoveLibraryData() {
        removalGeneration = UUID()
        didPersistState()
    }
    var errorMessage: String?

    init(container: ModelContainer, audioRoot: URL? = nil, frogRewards: FrogRewards? = nil) throws {
        self.frogRewards = frogRewards
        context = ModelContext(container)
        context.autosaveEnabled = false
        self.audioRoot = audioRoot ?? URL.applicationSupportDirectory.appending(path: "Audio", directoryHint: .isDirectory)
        try FileManager.default.createDirectory(at: self.audioRoot, withIntermediateDirectories: true)
        try reload()
        try recoverPendingAudioImports()
    }

    func reload() throws {
        let fetched = try context.fetch(FetchDescriptor<LibraryBook>(sortBy: [SortDescriptor(\LibraryBook.addedAt, order: .reverse)]))
        let state = try readState()
        let inventory = try LibraryListInventory(portable: state.portable, bookIDs: Set(fetched.map(\.id)), local: state.listLayout)
        books = fetched
        listInventory = inventory
        if !inventory.lists.isEmpty { frogRewards?.earn(.firstList) }
        if state.portable["bookmarks"]?.array?.isEmpty == false { frogRewards?.earn(.firstBookmark) }
        acquisitionSources = state.acquisitionSources
        let aliases = LibraryListIdentity.aliases(for: fetched)
        listAliases = aliases
        libraryCompanions = aliases.isEmpty ? [:] : Dictionary(uniqueKeysWithValues: fetched.compactMap { book in
            aliases[book.id].map { ($0, book) }
        })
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

    /// A public book ID alone is not evidence that its similarly named directory is ours.
    /// Legacy recordings may use that location only while their file references are verifiable.
    private func verifiedAudioDirectory(_ book: LibraryBook, tracks: [AudioTrack], owned: Set<String>) -> String? {
        let count = tracks.filter { !$0.filename.isEmpty }.count
        guard count > 0 else { return nil }
        let files = urls(for: book)
        guard files.count == count, files.allSatisfy({ file in
            guard let values = try? file.resourceValues(forKeys: [.isRegularFileKey, .isSymbolicLinkKey]) else { return false }
            return values.isRegularFile == true && values.isSymbolicLink == false
        }) else { return nil }
        let name = book.audioDirectory ?? book.id
        if !owned.contains(name) {
            // A pre-journal book proves ownership of its referenced files only. Do
            // not adopt a mixed folder on relink or recursively delete its siblings.
            guard let directory = try? managedDirectory(for: name),
                  let entries = try? FileManager.default.contentsOfDirectory(atPath: directory.path),
                  Set(entries) == Set(files.map(\.lastPathComponent)) else { return nil }
        }
        return name
    }

    private func managedDirectoryExists(_ url: URL) throws -> Bool {
        var info = stat()
        if lstat(url.path, &info) == 0 {
            guard (info.st_mode & S_IFMT) == S_IFDIR else { throw LibraryError.unsafePath }
            return true
        }
        guard errno == ENOENT else { throw LibraryError.unsafePath }
        return false
    }

    @discardableResult
    func importAudio(_ selected: [URL], relinkBookID: String? = nil, titleOverride: String? = nil) async -> String? {
        errorMessage = nil
        do { return try await attachAudio(selected, relinkBookID: relinkBookID, newBookTitle: titleOverride) }
        catch { errorMessage = "Import failed: \(error.localizedDescription)"; return nil }
    }

    func attachDownloadedAudio(_ files: [DownloadedAudioFile], to bookID: String, acquisitionBook: SourceBook? = nil,
                               acquisitionSourceID: String? = nil, stillCurrent: @escaping @MainActor () -> Bool) async throws {
        try await attachAudio(files.map(\.url), relinkBookID: bookID, ordered: true,
            titles: files.map(\.title), originalNames: files.map(\.filename), allowReplacement: true, acquisitionBook: acquisitionBook,
            acquisitionSourceID: acquisitionSourceID ?? acquisitionBook?.sourceID, stillCurrent: stillCurrent)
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
                             acquisitionSourceID: String? = nil, stillCurrent: @escaping @MainActor () -> Bool = { true }) async throws -> String {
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
            let target = relinkBookID.flatMap { id in books.first { $0.id == id } }
            let targetRecord = target?.persistentModelID
            let targetEdition = target?.sourceSeed.recordingID
            let priorDirectory = target?.audioDirectory
            let priorData = target?.tracksData
            let priorTracks = try target?.decodedAudioReferences() ?? []
            if relinkBookID != nil {
                guard let target else { throw LibraryError.missingBook }
                if let acquisitionBook, !target.matchesRedownload(acquisitionBook) { throw LibraryError.staleAttachment }
                if !allowReplacement && !priorTracks.isEmpty {
                    let actual = selected.sorted { $0.lastPathComponent.localizedStandardCompare($1.lastPathComponent) == .orderedAscending }
                    guard priorTracks.count == actual.count,
                          zip(priorTracks, actual).allSatisfy({ track, url in
                              if let original = track.originalFilename { return original == url.lastPathComponent }
                              return track.title == url.deletingPathExtension().lastPathComponent
                          }) else { throw LibraryError.relinkMismatch }
                }
            }
            let directory = try managedDirectory(for: directoryName)
            // A reserved folder-import ID may outlive its library row. Never journal an
            // existing directory as a new import or erase it as a failed partial copy.
            guard try managedDirectoryExists(directory) == false else { throw LibraryError.unsafePath }
            var pendingState = try readState()
            guard pendingState.pendingAudioImports[directoryName] == nil,
                  !(try protectedAudioDirectories(pendingState)).contains(directoryName) else { throw LibraryError.unsafePath }
            pendingState.pendingAudioImports[directoryName] = id
            try writeState(pendingState)
            importedDirectory = directory
            // Only Sendable values cross this boundary; SwiftData remains on the main actor.
            let imported = try await AudioImportWorker.shared.prepare(selected, directory: directory, ordered: ordered,
                titles: titles, originalNames: originalNames, expectedRoot: expectedRoot)
            try Task.checkCancellation()
            guard stillCurrent() else { throw LibraryError.staleAttachment }
            var state = try readState()
            guard state.pendingAudioImports[directoryName] == id else { throw LibraryError.staleAttachment }
            var ownedDirectories = Set(state.ownedAudioDirectories[id] ?? [])
            ownedDirectories.insert(directoryName)
            let book: LibraryBook
            if relinkBookID != nil {
                guard let existing = books.first(where: { $0.id == id }) else { throw LibraryError.missingBook }
                guard existing.persistentModelID == targetRecord, existing.sourceSeed.recordingID == targetEdition,
                      existing.tracksData == priorData, existing.audioDirectory == priorDirectory else { throw LibraryError.staleAttachment }
                if let acquisitionBook, !existing.matchesRedownload(acquisitionBook) { throw LibraryError.staleAttachment }
                book = existing
                if let verified = verifiedAudioDirectory(existing, tracks: priorTracks, owned: ownedDirectories) {
                    ownedDirectories.insert(verified)
                }
                var tracks = imported.tracks
                for index in tracks.indices where priorTracks.indices.contains(index) {
                    if !allowReplacement || priorTracks[index].originalFilename == tracks[index].originalFilename {
                        tracks[index].portableData = priorTracks[index].portableData
                    }
                }
                if existing.canReceiveNewAudio, !priorTracks.isEmpty, priorTracks.count != tracks.count {
                    try restorePositions(of: book, from: priorTracks, to: tracks, state: &state)
                }
                book.tracks = tracks
                book.audioDirectory = directoryName
                book.trackIndex = min(max(0, book.trackIndex), max(0, tracks.count - 1))
                let duration = tracks[book.trackIndex].duration
                book.positionSeconds = min(max(0, book.positionSeconds.isFinite ? book.positionSeconds : 0), duration)
            } else {
                guard !books.contains(where: { $0.id == id }) else { throw LibraryError.staleAttachment }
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
                if !acquisitionBook.tags.isEmpty { fields["tags"] = .array(acquisitionBook.tags.map(JSONValue.string)) }
                book.portableFields = fields
            }
            book.promoteToLibrary()
            book.recordingDurationSeconds = imported.tracks.reduce(0) { $0 + $1.duration }
            book.recordingSizeBytes = imported.tracks.reduce(0) { $0 + $1.sizeBytes }
            state.acquisitionSources[id] = acquisitionSourceID
            state.ownedAudioDirectories[id] = ownedDirectories.sorted()
            state.pendingAudioImports.removeValue(forKey: directoryName)
            do { try writeState(state, save: false); try context.save(); didPersistState() }
            catch { context.rollback(); throw error }
            committed = true
            try reload()
            return id
        } catch {
            // A reload error after a successful save must never delete a persisted book's audio.
            if !committed, let directory = importedDirectory, let state = try? readState(),
               state.pendingAudioImports[directoryName] == id,
               let protected = try? protectedAudioDirectories(state), !protected.contains(directoryName) {
                await AudioImportWorker.shared.removePartialImport(directory)
                // Failure to clear a journal is safe: next startup retries only this owned path.
                if (try? managedDirectoryExists(directory)) == false {
                    do {
                        var state = try readState()
                        if state.pendingAudioImports[directoryName] == id {
                            state.pendingAudioImports.removeValue(forKey: directoryName)
                            try writeState(state)
                        }
                    } catch { /* Preserve the original import error and durable recovery entry. */ }
                }
            }
            throw error
        }
    }

    /// A provider may now deliver the same recording in a different number of parts.
    /// Keep the elapsed listening time instead of treating a former track offset as absolute.
    private func restorePositions(of book: LibraryBook, from previous: [AudioTrack], to next: [AudioTrack],
                                  state: inout StoredLibraryState) throws {
        let timeline = RedownloadTimeline(previous: previous, next: next)
        let current = PlaybackLocation(trackIndex: book.trackIndex, positionSeconds: book.positionSeconds)
        guard let restored = timeline.map(current) else { throw LibraryError.relinkMismatch }
        if let bookmarks = state.portable["bookmarks"]?.array {
            state.portable["bookmarks"] = .array(bookmarks.map { value in
                guard var mark = value.object, mark.text("bookId") == book.id,
                      let index = mark["trackIndex"]?.int64, let offset = mark["positionMs"]?.int64,
                      let moved = timeline.map(PlaybackLocation(trackIndex: Int(index), positionSeconds: Double(offset) / 1_000))
                else { return value }
                mark["trackIndex"] = .integer(Int64(moved.trackIndex))
                mark["positionMs"] = .integer(Self.positionMilliseconds(moved.positionSeconds))
                return .object(mark)
            })
        }
        for index in state.history.indices where state.history[index].bookID == book.id {
            var event = state.history[index]
            if let moved = timeline.map(event.location) { event.location = moved }
            if let before = event.before, let moved = timeline.map(before) { event.before = moved }
            state.history[index] = event
        }
        book.trackIndex = restored.trackIndex
        book.positionSeconds = restored.positionSeconds
    }

    private func protectedAudioDirectories(_ state: StoredLibraryState) throws -> Set<String> {
        let live = try context.fetch(FetchDescriptor<LibraryBook>())
        var protected = Set(live.map { $0.audioDirectory ?? $0.id })
        for names in state.ownedAudioDirectories.values { protected.formUnion(names) }
        return protected
    }

    // Only generated UUID directories may be partial imports. Ambiguous ownership
    // always wins over a stale pending journal, including on the first launch.
    private func recoverPendingAudioImports() throws {
        var state = try readState()
        guard !state.pendingAudioImports.isEmpty else { return }
        let protected = try protectedAudioDirectories(state)
        for name in state.pendingAudioImports.keys.sorted() {
            if UUID(uuidString: name) != nil, !protected.contains(name) {
                let directory = try managedDirectory(for: name)
                if try managedDirectoryExists(directory) { try FileManager.default.removeItem(at: directory) }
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
        do { try setLibraryFinished(book, finished) }
        catch { errorMessage = error.localizedDescription }
    }
    func remove(_ book: LibraryBook, deleteAudio: Bool) throws {
        try requireCurrent(book)
        if deleteAudio {
            guard !isImporting else { throw LibraryError.importBusy }
            let references = try book.decodedAudioReferences()
            if book.canReceiveNewAudio { return }
            var state = try readState()
            var names = Set(state.ownedAudioDirectories[book.id] ?? [])
            guard let active = verifiedAudioDirectory(book, tracks: references, owned: names) else { throw LibraryError.unsafePath }
            names.insert(active)
            // Validate every path before deleting any copy. Never delete a directory another live
            // book uses, even if an old ownership journal also associates it with this record.
            let directories = try names.sorted().compactMap { name -> (String, URL)? in
                let directory = try managedDirectory(for: name)
                if try managedDirectoryExists(directory) { return (name, directory) }
                guard name != active else { throw LibraryError.unsafePath }
                return nil
            }
            let liveBooks = try context.fetch(FetchDescriptor<LibraryBook>())
            guard liveBooks.contains(where: { $0.persistentModelID == book.persistentModelID }) else { throw LibraryError.missingBook }
            let shared = directories.contains { name, _ in
                liveBooks.contains { other in
                    other.id != book.id && ((other.audioDirectory ?? other.id) == name ||
                        (state.ownedAudioDirectories[other.id] ?? []).contains(name))
                }
            }
            guard !shared else { throw LibraryError.sharedAudio }
            for (_, directory) in directories {
                try FileManager.default.removeItem(at: directory)
                guard try managedDirectoryExists(directory) == false else { throw LibraryError.unsafePath }
            }
            state.acquisitionSources.removeValue(forKey: book.id)
            state.ownedAudioDirectories.removeValue(forKey: book.id)
            try writeState(state, save: false)
            // Keep chapter/duration metadata and progress so deleted audio can be relinked later.
            book.tracks = references.map { item in
                var copy = item
                copy.filename = ""
                return copy
            }
            book.audioDirectory = nil
        } else {
            // Removing a record never grants permission to delete imported originals or managed files.
            var state = try readState()
            var inventory = listInventory
            inventory.removeBook(book.id)
            try inventory.write(to: &state.portable)
            state.listLayout = inventory.layout
            state.history.removeAll { $0.bookID == book.id }
            state.acquisitionSources.removeValue(forKey: book.id)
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
        case .missingBook: return "Your library changed. Review the book in your library and try again."
        case .relinkMismatch: return "Choose the same audio filenames and file count to preserve this book’s listening positions."
        case .unsafePath: return "This book has an invalid audio location. Its files have been kept."
        }
    }
}
