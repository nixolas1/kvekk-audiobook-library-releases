import Foundation
import SwiftData

enum AudiobookshelfArchiveError: Error, LocalizedError {
    case notPortable, notFinished, changed, duplicate, incomplete, ambiguous, wrongDestination, pendingScan, unconfirmed, playing, cleanup
    var errorDescription: String? {
        switch self {
        case .notPortable: "Choose a complete, unprotected recording saved on this phone."
        case .notFinished: "Finish this book before removing its local audio."
        case .changed: "The book, files or their ownership changed. Review the local audio again."
        case .duplicate: "A possible match is already on the server. Check the server copy before uploading."
        case .incomplete: "The complete server audio didn’t match. All local files were kept."
        case .ambiguous: "More than one recording could match. Check the server library. Local audio was kept."
        case .wrongDestination: "Choose the original server library and folder to check this upload."
        case .pendingScan: "The server hasn’t indexed this upload yet. Check again after scanning. Local audio was kept."
        case .unconfirmed: "Check the server copy first. Kvekk won’t resend an upload that may have arrived."
        case .playing: "Pause this book before removing its local audio."
        case .cleanup: "The server copy was verified, but local cleanup couldn’t finish. Review the files before retrying."
        }
    }
}

struct AudiobookshelfUploadFile: Codable, Equatable, Sendable {
    let filename: String
    let bytes: Int64
    let sha256: Data
}

struct AudiobookshelfUploadReceipt: Codable, Equatable, Identifiable, Sendable {
    enum Status: String, Codable, Sendable { case uncertain, accepted, blockedDuplicate, verified, removed }
    let id: UUID
    let connectionID: UUID
    let userID: String
    let libraryID: String
    let folderID: String
    let bookID: String
    let addedAt: Date
    let title: String
    let files: [AudiobookshelfUploadFile]
    var status: Status
    var itemID: String?
    var stagingDirectory: String?

    var message: String {
        switch status {
        case .uncertain: "The upload may have arrived. Check the server copy before trying again."
        case .accepted: "Upload accepted. Check the server copy once scanning finishes."
        case .blockedDuplicate: "A possible match was found. Nothing was uploaded."
        case .verified: "Server audio verified. Local audio kept."
        case .removed: "Server audio verified. Local audio removed. Your book and listening history are saved."
        }
    }
}

/// Snapshot taken when the review opens. Never reconstruct an authorization from a later book
/// with the same ID or from the contents of a folder the listener did not review.
struct AudiobookshelfArchivePlan: Identifiable, Sendable {
    let id = UUID()
    let scope: AudiobookshelfScope
    let bookID: String
    let recordIdentity: String
    let addedAt: Date
    let title: String
    let author: String
    let series: String?
    let finished: Bool
    let tracks: [AudioTrack]
    let files: [AudiobookshelfUploadInput]
    let stamps: [AudioDeletionStamp]
    let prior: AudiobookshelfUploadReceipt?
    var bytes: Int64 { stamps.reduce(0) { $0 + $1.bytes } }

    private static let audioTypes = [
        "mp3": "audio/mpeg", "m4b": "audio/mp4", "m4a": "audio/mp4", "aac": "audio/aac",
        "flac": "audio/flac", "ogg": "audio/ogg", "opus": "audio/opus", "wav": "audio/wav"
    ]
    @MainActor static func isPortable(_ book: LibraryBook, library: LibraryStore) -> Bool {
        let tracks = book.tracks
        return !tracks.isEmpty && tracks.count <= 1000 && tracks.allSatisfy { track in
            guard audioTypes[(track.filename as NSString).pathExtension.lowercased()] != nil else { return false }
            guard let data = track.portableData else { return true }
            guard let fields = try? JSONDecoder().decode([String: JSONValue].self, from: data) else { return false }
            return fields["offlinePackage"]?.bool != true
        } && library.hasAudio(book)
    }

    @MainActor init(book: LibraryBook, service: AudiobookshelfService) throws {
        guard let current = service.scope, service.library.books.contains(where: { $0 === book }) else {
            throw AudiobookshelfError.staleAccount
        }
        let library = service.library, urls = library.urls(for: book)
        guard !library.isImporting, Self.isPortable(book, library: library),
              book.title.contains(where: { $0.isLetter || $0.isNumber }),
              urls.count == book.tracks.count, Set(urls).count == urls.count else { throw AudiobookshelfArchiveError.notPortable }
        let values = try urls.map(AudioFileDeletion.stamp)
        var size: Int64 = 0
        for (track, stamp) in zip(book.tracks, values) {
            guard stamp.bytes > 0, stamp.bytes <= (16 * 1024 * 1024 * 1024) - size,
                  track.sizeBytes <= 0 || track.sizeBytes == stamp.bytes else { throw AudiobookshelfArchiveError.changed }
            size += stamp.bytes
        }
        scope = current; bookID = book.id; recordIdentity = String(describing: book.persistentModelID)
        addedAt = book.addedAt; title = book.title; author = book.author; series = book.series
        finished = book.finished; tracks = book.tracks; stamps = values
        files = try urls.map { url in
            guard let mime = Self.audioTypes[url.pathExtension.lowercased()] else { throw AudiobookshelfArchiveError.notPortable }
            return AudiobookshelfUploadInput(url: url, filename: url.lastPathComponent, mimeType: mime)
        }
        prior = service.receipt(bookID: book.id)
    }

    @MainActor @discardableResult func validate(_ service: AudiobookshelfService, removing: Bool) throws -> LibraryBook {
        try service.requireCurrent(scope)
        let library = service.library
        guard !library.isImporting, let book = library.books.first(where: { $0.id == bookID }),
              String(describing: book.persistentModelID) == recordIdentity, book.addedAt == addedAt,
              book.title == title, book.tracks == tracks,
              library.urls(for: book) == files.map(\.url),
              try files.map({ try AudioFileDeletion.stamp($0.url) }) == stamps else { throw AudiobookshelfArchiveError.changed }
        if removing {
            guard finished, book.finished else { throw AudiobookshelfArchiveError.notFinished }
            try requireExclusiveDirectory(book: book, library: library)
        }
        return book
    }

    @MainActor private func requireExclusiveDirectory(book: LibraryBook, library: LibraryStore) throws {
        let name = book.audioDirectory ?? book.id
        let state = try library.readState()
        let root = library.audioRoot.standardizedFileURL.resolvingSymlinksInPath()
        let fm = FileManager.default
        guard let directory = files.first?.url.deletingLastPathComponent(),
              directory.lastPathComponent == name, directory.deletingLastPathComponent().pathComponents == root.pathComponents,
              !library.books.contains(where: { $0.id != book.id && ($0.audioDirectory ?? $0.id) == name }),
              !state.ownedAudioDirectories.contains(where: { $0.key != book.id && $0.value.contains(name) }),
              state.pendingAudioImports[name] == nil,
              Set(try fm.contentsOfDirectory(atPath: directory.path)) == Set(files.map(\.filename)),
              files.allSatisfy({ fm.isDeletableFile(atPath: $0.url.path) }) else { throw AudiobookshelfArchiveError.changed }
    }

    /// Verify the current originals against the actual multipart bytes, including rechecks after relaunch.
    func compareLocal(with receipt: AudiobookshelfUploadReceipt) async throws {
        guard receipt.files.count == files.count else { throw AudiobookshelfArchiveError.changed }
        let worker = Task.detached(priority: .utility) {
            for (index, file) in files.enumerated() {
                try Task.checkCancellation()
                let expected = receipt.files[index]
                guard expected.filename == file.filename, expected.bytes == stamps[index].bytes,
                      try AudioFileDeletion.stamp(file.url) == stamps[index],
                      try AudioFileDeletion.hash(file.url) == expected.sha256,
                      try AudioFileDeletion.stamp(file.url) == stamps[index] else { throw AudiobookshelfArchiveError.changed }
            }
        }
        try await withTaskCancellationHandler { try await worker.value } onCancel: { worker.cancel() }
    }

    /// One private app directory is moved as a unit. Never call the general "delete all owned
    /// audio" path: that can include old attachments, companion originals or other unreviewed files.
    @MainActor func removeVerifiedAudio(service: AudiobookshelfService, receipt: AudiobookshelfUploadReceipt) throws {
        let book = try validate(service, removing: true)
        guard receipt.status == .verified, receipt == service.receipt(bookID: bookID),
              let mapping = service.mapping(bookID: bookID), mapping.itemID == receipt.itemID,
              mapping.tracks.count == files.count, let directory = files.first?.url.deletingLastPathComponent(),
              receipt.stagingDirectory == directory.lastPathComponent else { throw AudiobookshelfArchiveError.unconfirmed }
        try service.requireDurableArchive(receipt, mapping: mapping)
        let fm = FileManager.default
        let retired = directory.deletingLastPathComponent().appending(path: ".abs-archive-" + receipt.id.uuidString)
        try Task.checkCancellation()
        try fm.moveItem(at: directory, to: retired)
        do {
            // A swap just before rename must not authorize deletion of the replacement directory.
            guard Set(try fm.contentsOfDirectory(atPath: retired.path)) == Set(files.map(\.filename)),
                  try files.map({ try AudioFileDeletion.stamp(retired.appending(path: $0.filename)) }) == stamps else {
                throw AudiobookshelfArchiveError.changed
            }
            try service.requireCurrent(scope)
            book.tracks = tracks.map { track in var saved = track; saved.filename = ""; return saved }
            try service.library.context.save()
            service.library.didPersistState()
        } catch {
            service.library.context.rollback()
            try fm.moveItem(at: retired, to: directory)
            throw error
        }
        do {
            try fm.removeItem(at: retired)
            var completed = receipt
            completed.status = .removed; completed.stagingDirectory = nil
            try service.storeReceipt(completed, scope: scope)
        } catch { throw AudiobookshelfArchiveError.cleanup }
    }
}

extension AudiobookshelfService {
    func storeReceipt(_ receipt: AudiobookshelfUploadReceipt, scope: AudiobookshelfScope,
                      verifiedItem: AudiobookshelfItem? = nil) throws {
        try requireCurrent(scope)
        guard scope.owns(receipt), library.books.contains(where: { $0.id == receipt.bookID && $0.addedAt == receipt.addedAt }) else {
            throw AudiobookshelfError.staleAccount
        }
        var next = mappings
        if let item = verifiedItem {
            guard item.libraryID == scope.libraryID, item.id == receipt.itemID, !item.tracks.isEmpty,
                  item.tracks.count == receipt.files.count, receipt.status == .verified else { throw AudiobookshelfArchiveError.incomplete }
            let matches = next.filter { scope.owns($0) && ($0.bookID == receipt.bookID || $0.itemID == item.id) && liveBook(for: $0) != nil }
            if let match = matches.first {
                guard matches.count == 1, match.itemID == item.id, match.bookID == receipt.bookID,
                      match.unavailable != true, match.revision == item.mediaRevision else {
                    throw AudiobookshelfArchiveError.ambiguous
                }
            } else {
                next.removeAll { scope.owns($0) && ($0.bookID == receipt.bookID || $0.itemID == item.id) }
                next.append(AudiobookshelfMapping(id: UUID(), connectionID: scope.connectionID, userID: scope.userID,
                    libraryID: scope.libraryID, itemID: item.id, bookID: receipt.bookID,
                    revision: item.mediaRevision, tracks: item.tracks, addedAt: receipt.addedAt))
            }
        }
        let retained = uploads.filter { !(scope.owns($0) && $0.bookID == receipt.bookID && $0.addedAt == receipt.addedAt) }
        try saveRecords(next, uploads: retained + [receipt])
    }

    /// A kill between staging and metadata commit leaves the files intact. Restore the matching
    /// private directory only. Recovery never initiates or resumes a deletion.
    func recoverArchiveStaging() {
        let root = library.audioRoot.standardizedFileURL.resolvingSymlinksInPath()
        let fm = FileManager.default
        for receipt in uploads where receipt.status == .verified {
            guard let name = receipt.stagingDirectory, !name.isEmpty, ![".", ".."].contains(name),
                  !name.contains("/"), !name.contains("\\"),
                  let book = library.books.first(where: { $0.id == receipt.bookID && $0.addedAt == receipt.addedAt }),
                  (book.audioDirectory ?? book.id) == name, book.tracks.count == receipt.files.count,
                  !library.books.contains(where: { $0.id != book.id && ($0.audioDirectory ?? $0.id) == name }) else { continue }
            let original = root.appending(path: name)
            let retired = root.appending(path: ".abs-archive-" + receipt.id.uuidString)
            guard fm.fileExists(atPath: retired.path), !fm.fileExists(atPath: original.path) else { continue }
            do {
                guard retired.resolvingSymlinksInPath().pathComponents == retired.pathComponents,
                      Set(try fm.contentsOfDirectory(atPath: retired.path)) == Set(receipt.files.map(\.filename)),
                      try receipt.files.allSatisfy({ try AudioFileDeletion.stamp(retired.appending(path: $0.filename)).bytes == $0.bytes }),
                      zip(book.tracks, receipt.files).allSatisfy({ $0.0.filename.isEmpty || $0.0.filename == $0.1.filename })
                else { throw AudiobookshelfArchiveError.changed }
                try fm.moveItem(at: retired, to: original)
                book.tracks = zip(book.tracks, receipt.files).map { track, file in
                    var track = track; track.filename = file.filename; return track
                }
                try library.context.save()
                library.didPersistState()
            } catch {
                library.context.rollback()
                self.reportRecoveryProblem()
            }
        }
    }
}
