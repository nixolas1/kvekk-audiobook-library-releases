import Foundation
import Observation
import CryptoKit

@MainActor @Observable final class FolderImportService {
    private(set) var folders: [SavedAudioFolder] = []
    private(set) var candidates: [FolderImportCandidate] = []
    private(set) var activeFolderID: String?
    private(set) var isWorking = false
    private(set) var message: String?
    private(set) var errorMessage: String?
    private(set) var warnings: [String] = []
    var selected = Set<String>()
    private let library: LibraryStore
    private let registry: FolderLibraryRegistry
    private let scanner = FolderScanner()
    private let verifyCopies: @Sendable ([URL]) async throws -> [String]
    private var available = true
    private var scannedRoot: URL?
    private var scannedGeneration: UUID?
    private var content = FolderContentCache()
    private var contentHashes: [String: String] = [:]
    private var contentURL: URL { library.audioRoot.deletingLastPathComponent().appendingPathComponent("FolderLibrary/content-index.json") }
    init(library: LibraryStore, registryURL: URL? = nil,
         verifyCopies: @escaping @Sendable ([URL]) async throws -> [String] = { files in
             try files.map { try FolderContentFingerprint.fingerprint([$0]) }
         }) {
        self.library = library
        self.verifyCopies = verifyCopies
        registry = FolderLibraryRegistry(url: registryURL ?? library.audioRoot.deletingLastPathComponent().appendingPathComponent("FolderLibrary/registry.json"))
        do { folders = try registry.load() }
        catch { available = false; errorMessage = FolderLibraryError.invalidRegistry.localizedDescription }
    }
    func choose(_ url: URL, replacing savedID: String? = nil) async {
        guard !isWorking, available else { return }
        errorMessage = nil
        let accessing = url.startAccessingSecurityScopedResource(); defer { if accessing { url.stopAccessingSecurityScopedResource() } }
        do {
            guard (try url.resourceValues(forKeys: [.isDirectoryKey, .isSymbolicLinkKey])).isDirectory == true,
                  (try url.resourceValues(forKeys: [.isSymbolicLinkKey])).isSymbolicLink != true else { throw FolderLibraryError.invalidFolder }
            let bookmark = try url.bookmarkData(options: .minimalBookmark, includingResourceValuesForKeys: [.fileResourceIdentifierKey], relativeTo: nil)
            var matchingID = savedID
            if matchingID == nil {
                let identity = try url.resourceValues(forKeys: [.fileResourceIdentifierKey, .volumeIdentifierKey])
                let resource = identity.fileResourceIdentifier as? NSObject
                let volume = identity.volumeIdentifier as? NSObject
                for folder in folders {
                    guard let existing = try? resolved(folder) else { continue }
                    let scope = existing.startAccessingSecurityScopedResource(); defer { if scope { existing.stopAccessingSecurityScopedResource() } }
                    let otherIdentity = try? existing.resourceValues(forKeys: [.fileResourceIdentifierKey, .volumeIdentifierKey])
                    let other = otherIdentity?.fileResourceIdentifier as? NSObject
                    let otherVolume = otherIdentity?.volumeIdentifier as? NSObject
                    if let resource, let other, let volume, let otherVolume, resource.isEqual(other), volume.isEqual(otherVolume) { matchingID = folder.id; break }
                    if existing.standardizedFileURL == url.standardizedFileURL {
                        throw SourceError.invalid("Choose the saved folder’s Choose again action to renew its access without duplicating books.")
                    }
                }
            }
            var next = folders
            if let matchingID {
                guard let index = next.firstIndex(where: { $0.id == matchingID }) else { throw FolderLibraryError.invalidRegistry }
                var chosen = next.remove(at: index)
                chosen.bookmark = bookmark; chosen.name = url.lastPathComponent
                next.insert(chosen, at: 0)
            } else {
                matchingID = UUID().uuidString
                next.insert(SavedAudioFolder(id: matchingID!, name: url.lastPathComponent, bookmark: bookmark), at: 0)
            }
            try registry.save(next); folders = next
            if let matchingID { await scan(id: matchingID) }
        } catch { errorMessage = error.localizedDescription }
    }
    func scan(id: String) async {
        guard !isWorking, available, let folder = folders.first(where: { $0.id == id }) else { return }
        let generation = library.removalGeneration
        isWorking = true; defer { isWorking = false }
        activeFolderID = id; scannedRoot = nil; scannedGeneration = nil
        candidates = []; selected = []; errorMessage = nil; warnings = []
        do {
            let root = try resolveAndRenew(folder)
            let access = root.startAccessingSecurityScopedResource(); defer { if access { root.stopAccessingSecurityScopedResource() } }
            let canonical = root.standardizedFileURL.resolvingSymlinksInPath()
            let result = try await scanner.scan(root: root, excluding: library.audioRoot)
            try Task.checkCancellation()
            guard generation == library.removalGeneration else { throw CancellationError() }
            guard let folderIndex = folders.firstIndex(where: { $0.id == id }) else { throw FolderLibraryError.invalidRegistry }
            var recovered = folders
            var repaired = false
            for (key, entry) in recovered[folderIndex].groups where !entry.committed && library.books.contains(where: { $0.id == entry.bookID }) {
                recovered[folderIndex].groups[key]?.committed = true; repaired = true
            }
            if repaired { try registry.save(recovered); folders = recovered }
            let latest = folders[folderIndex]
            let known = Set(library.books.map(\.id)), file = contentURL
            let managed = library.books.compactMap { book -> (String, String, URL)? in
                guard let directory = library.urls(for: book).first?.deletingLastPathComponent() else { return nil }
                return (book.id, SHA256.hash(data: book.tracksData).map { String(format: "%02x", $0) }.joined(), directory)
            }
            let worker = Task.detached { () throws -> (FolderContentCache, [String: String]) in
                var content = FolderContentCache.load(file), hashes: [String: String] = [:]
                content.receipts = content.receipts.filter { known.contains($0.value) }
                content.indexes = content.indexes.filter { known.contains($0.key) }
                for (bookID, signature, directory) in managed where content.indexes[bookID] != signature {
                    try Task.checkCancellation()
                    guard let files = try? FileManager.default.contentsOfDirectory(at: directory, includingPropertiesForKeys: [.isRegularFileKey, .isSymbolicLinkKey], options: [.skipsHiddenFiles]) else { continue }
                    for url in files where ["mp3", "m4b", "m4a", "aac", "flac", "wav", "opus", "ogg", "oga", "aif", "aiff", "caf"].contains(url.pathExtension.lowercased()) {
                        let values = try url.resourceValues(forKeys: [.isRegularFileKey, .isSymbolicLinkKey])
                        guard values.isRegularFile == true, values.isSymbolicLink != true else { continue }
                        content.receipts[try FolderContentFingerprint.fingerprint([url])] = bookID
                    }
                    content.indexes[bookID] = signature
                }
                for group in result.groups {
                    for entry in group.files {
                        try Task.checkCancellation()
                        hashes[entry.relativePath] = try FolderContentFingerprint.fingerprint([FolderScanner.fileURL(entry, root: root)])
                    }
                }
                return (content, hashes)
            }
            let checked = try await withTaskCancellationHandler { try await worker.value } onCancel: { worker.cancel() }
            try Task.checkCancellation()
            guard generation == library.removalGeneration else { throw CancellationError() }
            content = checked.0; contentHashes = checked.1
            content.receipts = content.receipts.filter { entry in library.books.contains { $0.id == entry.value } }
            try content.save(file)
            candidates = result.groups.map { original in
                var group = original
                if latest.groups[group.id] == nil {
                    let fresh = group.files.filter { entry in contentHashes[entry.relativePath].flatMap { content.receipts[$0] } == nil }
                    // A partial overlap must never turn a chapter folder into a fragmentary new book.
                    if fresh.count != group.files.count, let entry = group.files.first(where: { contentHashes[$0.relativePath].flatMap { content.receipts[$0] } != nil }), let hash = contentHashes[entry.relativePath], let bookID = content.receipts[hash] {
                        return FolderImportCandidate(group: group, state: .unchanged, bookID: bookID)
                    }
                    group = FolderAudioGroup(relativeDirectory: group.relativeDirectory, title: group.title, files: fresh)
                }
                guard let saved = latest.groups[group.id] else { return FolderImportCandidate(group: group, state: .new, bookID: nil) }
                guard let book = library.books.first(where: { $0.id == saved.bookID }) else { return FolderImportCandidate(group: group, state: .removed, bookID: saved.bookID) }
                if saved.files != group.files { return FolderImportCandidate(group: group, state: .changed, bookID: book.id) }
                return FolderImportCandidate(group: group, state: library.hasAudio(book) ? .unchanged : .missingCopy, bookID: book.id)
            }
            scannedRoot = canonical
            scannedGeneration = generation
            selected = Set(candidates.filter { $0.state == .new }.map(\.id))
            warnings = result.warnings
            message = "Found \(candidates.count) audiobook folders; \(result.skipped) items skipped. Existing books are kept."
        } catch is CancellationError { message = "Scan cancelled. Existing books are kept." }
        catch { errorMessage = error.localizedDescription }
    }
    func importSelected() async {
        guard !isWorking, available, let id = activeFolderID, let folder = folders.first(where: { $0.id == id }) else { return }
        let generation = library.removalGeneration
        func checkCurrent() throws {
            try Task.checkCancellation()
            guard generation == library.removalGeneration, scannedGeneration == generation else { throw CancellationError() }
        }
        isWorking = true; defer { isWorking = false }
        var report = FolderImportReport(); errorMessage = nil
        var rootValidated = false
        do {
            try checkCurrent()
            let root = try resolveAndRenew(folder)
            let access = root.startAccessingSecurityScopedResource(); defer { if access { root.stopAccessingSecurityScopedResource() } }
            let canonical = try currentScanRoot(root)
            rootValidated = true
            for candidate in candidates where selected.contains(candidate.id) && [.new, .removed].contains(candidate.state) {
                try checkCurrent()
                do {
                    let urls = try verifiedURLs(candidate.group, root: root)
                    guard let folderIndex = folders.firstIndex(where: { $0.id == id }) else { throw FolderLibraryError.invalidRegistry }
                    let previous = folders[folderIndex].groups[candidate.id]
                    // A committed but explicitly removed book is only reimported after explicit selection.
                    let bookID = previous?.committed == false ? previous!.bookID : UUID().uuidString
                    if let previous, library.books.contains(where: { $0.id == previous.bookID }) { report.unchanged += 1; continue }
                    var next = folders
                    next[folderIndex].groups[candidate.id] = SavedFolderGroup(bookID: bookID, files: candidate.group.files)
                    try checkCurrent()
                    try registry.save(next); folders = next
                    try await library.importFolderAudio(urls, title: candidate.group.title, importBookID: bookID, expectedRoot: canonical)
                    try checkCurrent()
                    if let saved = library.books.first(where: { $0.id == bookID }) {
                        let directory = library.audioRoot.appendingPathComponent(saved.audioDirectory ?? saved.id)
                        let expected = candidate.group.files.map { contentHashes[$0.relativePath] }
                        let originals = urls.enumerated().map { index, url in directory.appendingPathComponent(String(format: "%04d", index) + "." + url.pathExtension.lowercased()) }
                        let verify = verifyCopies
                        let checker = Task.detached { try await verify(originals) }
                        let actual = try await withTaskCancellationHandler { try await checker.value } onCancel: { checker.cancel() }
                        try checkCurrent()
                        for (index, hash) in actual.enumerated() where expected.indices.contains(index) && expected[index] == hash { content.receipts[hash] = bookID }
                        try content.save(contentURL)
                    }
                    next = folders; next[folderIndex].groups[candidate.id]?.committed = true
                    try checkCurrent()
                    try registry.save(next); folders = next; report.added += 1
                } catch is CancellationError { throw CancellationError() }
                catch { try checkCurrent(); report.failed += 1; warnings.append("\(candidate.group.title): \(error.localizedDescription)") }
            }
            selected = []; message = report.text
        } catch is CancellationError { message = report.text + " Import cancelled." }
        catch { errorMessage = error.localizedDescription; message = report.text }
        guard generation == library.removalGeneration, scannedGeneration == generation else {
            selected = []; candidates = []; scannedRoot = nil; scannedGeneration = nil
            return
        }
        guard rootValidated else { return }
        let importWarnings = warnings, importError = errorMessage, importMessage = message
        isWorking = false
        await scan(id: id)
        warnings = importWarnings + warnings
        if let importError { errorMessage = importError }
        message = importMessage ?? report.text
    }
    func relink(_ candidate: FolderImportCandidate, prepare: (String) -> Void) async {
        guard !isWorking, let bookID = candidate.bookID, library.books.contains(where: { $0.id == bookID }),
              let id = activeFolderID, let folder = folders.first(where: { $0.id == id }) else { return }
        isWorking = true; defer { isWorking = false }
        do {
            let root = try resolveAndRenew(folder)
            let access = root.startAccessingSecurityScopedResource(); defer { if access { root.stopAccessingSecurityScopedResource() } }
            let canonical = try currentScanRoot(root)
            let urls = try verifiedURLs(candidate.group, root: root)
            prepare(bookID)
            try await library.relinkFolderAudio(urls, bookID: bookID, expectedRoot: canonical)
            if let index = folders.firstIndex(where: { $0.id == id }) {
                var next = folders; next[index].groups[candidate.id] = SavedFolderGroup(bookID: bookID, files: candidate.group.files, committed: true)
                try registry.save(next); folders = next
            }
            message = "Audio relinked. Existing listening position and original files were kept."
        } catch { errorMessage = error.localizedDescription }
    }
    private func currentScanRoot(_ root: URL) throws -> URL {
        let values = try root.resourceValues(forKeys: [.isDirectoryKey, .isSymbolicLinkKey])
        guard let scannedRoot, values.isDirectory == true, values.isSymbolicLink != true,
              root.standardizedFileURL.resolvingSymlinksInPath() == scannedRoot else {
            throw SourceError.invalid("The selected folder changed since this scan. Choose or rescan it before importing.")
        }
        return scannedRoot
    }
    private func verifiedURLs(_ group: FolderAudioGroup, root: URL) throws -> [URL] {
        try group.files.map { file in
            let url = try FolderScanner.fileURL(file, root: root)
            let values = try url.resourceValues(forKeys: [.fileSizeKey, .contentModificationDateKey])
            guard Int64(values.fileSize ?? 0) == file.bytes, (values.contentModificationDate?.timeIntervalSince1970 ?? 0) == file.modified else {
                throw SourceError.invalid("Files changed since this scan. Rescan before importing.")
            }
            return url
        }
    }
    private func resolved(_ folder: SavedAudioFolder) throws -> URL {
        var stale = false
        return try URL(resolvingBookmarkData: folder.bookmark, options: [.withoutUI], relativeTo: nil, bookmarkDataIsStale: &stale)
    }
    private func resolveAndRenew(_ folder: SavedAudioFolder) throws -> URL {
        var stale = false
        let url: URL
        do { url = try URL(resolvingBookmarkData: folder.bookmark, options: [.withoutUI], relativeTo: nil, bookmarkDataIsStale: &stale) }
        catch { throw FolderLibraryError.lostAccess }
        if stale, let index = folders.firstIndex(where: { $0.id == folder.id }) {
            let access = url.startAccessingSecurityScopedResource(); defer { if access { url.stopAccessingSecurityScopedResource() } }
            var next = folders; next[index].bookmark = try url.bookmarkData(options: .minimalBookmark, includingResourceValuesForKeys: [.fileResourceIdentifierKey], relativeTo: nil)
            try registry.save(next); folders = next
        }
        return url
    }
}
