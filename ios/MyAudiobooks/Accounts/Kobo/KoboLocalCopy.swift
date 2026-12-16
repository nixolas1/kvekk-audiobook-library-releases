import AVFoundation
import Darwin
import Foundation
import SwiftData

enum KoboCopyError: LocalizedError, Equatable {
    case unavailable, storage

    var errorDescription: String? {
        switch self {
        case .unavailable: "The downloaded Kobo audio changed or can’t be verified. Check the recording in Downloads."
        case .storage: "Kvekk couldn’t prepare a copy. Check available storage and try again."
        }
    }
}

/// A snapshot of the current local attachment. No provider link, title,
/// credential, user artwork, or downloaded folder is handed to Files.
struct KoboLocalCopy: Equatable, Sendable {
    private struct Part: Equatable, Sendable {
        let source: URL
        let name: String
        let stamp: AudioDeletionStamp
    }

    private let parts: [Part]
    private let recordID: PersistentIdentifier
    private let receiptID: String
    private let removal: UUID
    private let account: UUID

    /// Keep the visible action and the export check in agreement without
    /// inspecting file contents or the private directory ledger on every redraw.
    static func eligibleTracks(_ tracks: [AudioTrack], descriptors: [DownloadDescriptor]) -> Bool {
        guard (1...500).contains(tracks.count), tracks.count == descriptors.count else { return false }
        var identities = Set<String>()
        for (index, track) in tracks.enumerated() {
            let descriptor = descriptors[index]
            let ext = (track.filename as NSString).pathExtension.lowercased()
            let original = String(format: "%05d", index + 1) + "." + ext
            guard descriptor.protectionKind == nil, descriptor.streamRole == nil,
                  let identity = descriptor.identity, !identity.isEmpty, identities.insert(identity).inserted,
                  descriptor.filename == original, track.originalFilename == original,
                  ["mp3", "m4a", "m4b", "aac", "ogg", "flac", "wav"].contains(ext),
                  track.filename == String(format: "%04d", index) + "." + ext,
                  track.sizeBytes > 0, track.sizeBytes == descriptor.completedBytes else { return false }
        }
        return true
    }

    @MainActor init(job: DownloadJob, saved: LibraryBook, library: LibraryStore, accountGeneration: UUID) throws {
        let tracks = try saved.decodedAudioReferences()
        let urls = library.urls(for: saved)
        guard job.state == .ready, job.sourceID == "kobo", job.bookID == saved.id,
              job.libraryRecordID == saved.persistentModelID, job.targetRecordingIdentity == saved.sourceSeed.recordingID,
              !library.isImporting, library.acquisitionSourceID(for: saved.id) == "kobo",
              let folder = saved.audioDirectory, UUID(uuidString: folder) != nil,
              try library.readState().ownedAudioDirectories[saved.id]?.contains(folder) == true,
              !library.books.contains(where: { $0.id != saved.id && ($0.audioDirectory ?? $0.id) == folder }),
              Self.eligibleTracks(tracks, descriptors: job.descriptors),
              urls.count == tracks.count else { throw KoboCopyError.unavailable }
        let root = library.audioRoot.standardizedFileURL.resolvingSymlinksInPath()
        let directory = root.appending(path: folder, directoryHint: .isDirectory)
        parts = try tracks.indices.map { index in
            let source = urls[index], track = tracks[index]
            guard source.deletingLastPathComponent().pathComponents == directory.pathComponents,
                  source.lastPathComponent == track.filename else { throw KoboCopyError.unavailable }
            let stamp = try AudioFileDeletion.stamp(source)
            guard stamp.bytes == track.sizeBytes else { throw KoboCopyError.unavailable }
            return Part(source: source, name: job.descriptors[index].filename, stamp: stamp)
        }
        recordID = saved.persistentModelID
        receiptID = job.id
        removal = library.removalGeneration
        account = accountGeneration
    }

    /// Stage only the numbered audio in a private, newly created directory.
    /// Reading the checked descriptor prevents a path swap during the copy.
    func prepare(progress: @escaping @MainActor @Sendable (Int, Int) -> Void) async throws -> KoboCopyDraft {
        try Task.checkCancellation()
        let worker = Task.detached(priority: .userInitiated) {
            try Task.checkCancellation()
            let draft = try KoboCopyDraft()
            do {
                for (index, part) in parts.enumerated() {
                    try Task.checkCancellation()
                    await progress(index + 1, parts.count)
                    let target = draft.folder.appending(path: part.name)
                    try Self.copy(part, to: target)
                    let asset = AVURLAsset(url: target)
                    let protected = try await asset.load(.hasProtectedContent)
                    guard !protected, try AVAudioFile(forReading: target).length > 0 else {
                        throw KoboCopyError.unavailable
                    }
                }
                try Task.checkCancellation()
                return draft
            } catch {
                draft.discard()
                throw error
            }
        }
        return try await withTaskCancellationHandler { try await worker.value } onCancel: { worker.cancel() }
    }

    private static func copy(_ part: Part, to target: URL) throws {
        let fd = Darwin.open(part.source.path, O_RDONLY | O_CLOEXEC | O_NOFOLLOW_ANY | O_NONBLOCK)
        guard fd >= 0 else { throw KoboCopyError.unavailable }
        let source = FileHandle(fileDescriptor: fd, closeOnDealloc: true)
        defer { try? source.close() }
        func matches() -> Bool {
            var info = stat()
            guard fstat(fd, &info) == 0, (info.st_mode & S_IFMT) == S_IFREG, info.st_nlink == 1 else { return false }
            return part.stamp == AudioDeletionStamp(device: info.st_dev, inode: info.st_ino, bytes: info.st_size,
                seconds: Int64(info.st_mtimespec.tv_sec), nanos: Int64(info.st_mtimespec.tv_nsec))
        }
        guard matches() else { throw KoboCopyError.unavailable }
        let out = Darwin.open(target.path, O_WRONLY | O_CREAT | O_EXCL | O_CLOEXEC | O_NOFOLLOW_ANY, S_IRUSR | S_IWUSR)
        guard out >= 0 else { throw KoboCopyError.storage }
        let output = FileHandle(fileDescriptor: out, closeOnDealloc: true)
        defer { try? output.close() }
        try FileManager.default.setAttributes([.protectionKey: FileProtectionType.complete], ofItemAtPath: target.path)
        var remaining = part.stamp.bytes
        while remaining > 0 {
            try Task.checkCancellation()
            guard let data = try source.read(upToCount: Int(min(remaining, 1_048_576))), !data.isEmpty else {
                throw KoboCopyError.unavailable
            }
            try output.write(contentsOf: data)
            remaining -= Int64(data.count)
        }
        try output.synchronize()
        guard matches(), try output.offset() == UInt64(part.stamp.bytes) else { throw KoboCopyError.unavailable }
    }
}

final class KoboCopyDraft: Sendable {
    let folder: URL
    private let device: Int32
    private let inode: UInt64

    fileprivate init() throws {
        let name = "Kobo Audiobook " + String(UUID().uuidString.prefix(12))
        let folder = URL.temporaryDirectory.resolvingSymlinksInPath().appending(path: name, directoryHint: .isDirectory)
        guard Darwin.mkdir(folder.path, S_IRWXU) == 0 else { throw KoboCopyError.storage }
        var info = stat()
        guard lstat(folder.path, &info) == 0, (info.st_mode & S_IFMT) == S_IFDIR else {
            throw KoboCopyError.storage
        }
        self.folder = folder
        device = info.st_dev
        inode = info.st_ino
    }

    // The initiating row can disappear while Files is open. Never remove a
    // replacement directory if the original staging folder has already gone.
    deinit { discard() }

    func discard() {
        var info = stat()
        guard lstat(folder.path, &info) == 0, (info.st_mode & S_IFMT) == S_IFDIR,
              info.st_dev == device, info.st_ino == inode else { return }
        try? FileManager.default.removeItem(at: folder)
    }
}
