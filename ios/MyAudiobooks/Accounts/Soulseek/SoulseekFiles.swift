import Darwin
import Foundation

/// Only generated UUIDs, indices and allowlisted extensions reach the filesystem.
/// Resuming a peer's path by name could otherwise write outside this job or mix
/// files with identical basenames from different discs.
struct SoulseekFiles: Sendable {
    let root: URL
    var ledger: URL { root.appending(path: "jobs.json") }

    init(downloadRoot: URL) throws {
        guard downloadRoot.isFileURL else { throw SoulseekError.unsafeFile }
        let parent = downloadRoot.standardizedFileURL.resolvingSymlinksInPath()
        var directory = parent.appending(path: "Soulseek", directoryHint: .isDirectory)
        try Self.directory(directory)
        var flags = URLResourceValues()
        flags.isExcludedFromBackup = true
        try directory.setResourceValues(flags)
        root = directory
    }

    private static func directory(_ url: URL) throws {
        guard url.standardizedFileURL.pathComponents == url.resolvingSymlinksInPath().pathComponents else {
            throw SoulseekError.unsafeFile
        }
        try FileManager.default.createDirectory(at: url, withIntermediateDirectories: true,
            attributes: [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication])
        var info = stat()
        guard lstat(url.path, &info) == 0, (info.st_mode & S_IFMT) == S_IFDIR,
              url.pathComponents == url.resolvingSymlinksInPath().pathComponents else { throw SoulseekError.unsafeFile }
    }
    func directory(_ id: UUID) throws -> URL {
        let directory = root.appending(path: id.uuidString, directoryHint: .isDirectory)
        try Self.directory(directory)
        return directory
    }
    func track(_ id: UUID, index: Int, file: SoulseekFile, partial: Bool) throws -> URL {
        guard (0..<1000).contains(index), file.valid else { throw SoulseekError.unsafeFile }
        return Self.track(in: try directory(id), index: index, file: file, partial: partial)
    }
    private static func track(in directory: URL, index: Int, file: SoulseekFile, partial: Bool) -> URL {
        let suffix = partial ? "part" : file.ext
        return directory.appending(path: String(format: "track-%04d.", index) + suffix)
    }

    static func size(_ url: URL) throws -> Int64? {
        guard url.isFileURL, url.pathComponents == url.resolvingSymlinksInPath().pathComponents else {
            throw SoulseekError.unsafeFile
        }
        var info = stat()
        if lstat(url.path, &info) != 0 {
            if errno == ENOENT { return nil }
            throw SoulseekError.unsafeFile
        }
        guard (info.st_mode & S_IFMT) == S_IFREG, info.st_nlink == 1, info.st_size >= 0 else {
            throw SoulseekError.unsafeFile
        }
        return info.st_size
    }
    func progress(_ id: UUID, offer: SoulseekOffer) throws -> (received: Int64, complete: Int) {
        guard offer.valid else { throw SoulseekError.unsafeFile }
        let directory = try self.directory(id)
        var received: Int64 = 0, complete = 0
        for (index, file) in offer.files.enumerated() {
            let done = Self.track(in: directory, index: index, file: file, partial: false)
            let part = Self.track(in: directory, index: index, file: file, partial: true)
            if try Self.size(done) == file.size {
                received += file.size
                complete += 1
            } else if let size = try Self.size(part), size <= file.size {
                received += size
            }
        }
        return (received, complete)
    }
    func remove(_ id: UUID) throws {
        let directory = root.appending(path: id.uuidString, directoryHint: .isDirectory)
        guard directory.pathComponents == directory.resolvingSymlinksInPath().pathComponents else {
            throw SoulseekError.unsafeFile
        }
        if FileManager.default.fileExists(atPath: directory.path) {
            try FileManager.default.removeItem(at: directory)
        }
    }

    static func matchesAudio(_ data: Data, ext: String) -> Bool {
        let bytes = Array(data.prefix(128))
        guard bytes.count >= 12 else { return false }
        func matches(_ signature: String, at index: Int = 0) -> Bool {
            bytes.dropFirst(index).starts(with: signature.utf8)
        }
        switch ext {
        case "mp3":
            if matches("ID3") {
                return (2...4).contains(bytes[3]) && bytes[4] != 0xff && bytes[6...9].allSatisfy { $0 < 128 }
            }
            return bytes[0] == 0xff && bytes[1] & 0xe0 == 0xe0 && bytes[1] & 0x06 == 0x02 &&
                bytes[1] & 0x18 != 0x08 && bytes[2] & 0xf0 != 0xf0 && bytes[2] & 0x0c != 0x0c
        case "m4a", "m4b": return matches("ftyp", at: 4)
        case "flac": return matches("fLaC")
        case "aac": return bytes[0] == 0xff && bytes[1] & 0xf6 == 0xf0
        case "wav": return matches("RIFF") && matches("WAVE", at: 8)
        case "ogg", "oga", "opus":
            guard matches("OggS"), bytes.count > 27, bytes[4] == 0 else { return false }
            let offset = 27 + Int(bytes[26])
            return matches("OpusHead", at: offset) || (ext != "opus" && matches("\u{1}vorbis", at: offset))
        default: return false
        }
    }
    static func requireAudio(_ url: URL, file: SoulseekFile) throws {
        guard try size(url) == file.size else { throw SoulseekError.changed }
        let handle = try FileHandle(forReadingFrom: url)
        defer { try? handle.close() }
        let header = try handle.read(upToCount: 128) ?? Data()
        guard matchesAudio(header, ext: file.ext) else { throw SoulseekError.invalidAudio }
    }
}

struct SoulseekProgress: Sendable {
    let state: DownloadState
    let index: Int
    let bytes: Int64
    var queue: UInt32? = nil
    var bytesPerSecond: Int64? = nil
}

private actor SoulseekWriterFile {
    private let handle: FileHandle
    private let size: Int64
    private var position: Int64
    private var lastPosition: Int64
    private var lastReport = ProcessInfo.processInfo.systemUptime

    init(url: URL, offset: Int64, size: Int64) throws {
        let descriptor = Darwin.open(url.path, O_CREAT | O_WRONLY | O_NOFOLLOW | O_CLOEXEC, S_IRUSR | S_IWUSR)
        guard descriptor >= 0 else { throw SoulseekError.unsafeFile }
        let handle = FileHandle(fileDescriptor: descriptor, closeOnDealloc: true)
        var info = stat()
        guard fstat(descriptor, &info) == 0, (info.st_mode & S_IFMT) == S_IFREG,
              info.st_nlink == 1, info.st_size == offset else { throw SoulseekError.unsafeFile }
        try handle.seek(toOffset: UInt64(offset))
        self.handle = handle
        self.size = size
        self.position = offset
        self.lastPosition = offset
    }
    func append(_ data: Data) throws -> (Int64, Int64?)? {
        try Task.checkCancellation()
        guard !data.isEmpty, data.count <= size - position else { throw SoulseekError.changed }
        try handle.write(contentsOf: data)
        position += Int64(data.count)
        let now = ProcessInfo.processInfo.systemUptime
        let elapsed = now - lastReport
        guard elapsed >= 0.35 || position == size else { return nil }
        let rate = elapsed >= 0.35 ? Int64(Double(position - lastPosition) / elapsed) : nil
        lastPosition = position
        lastReport = now
        return (position, rate)
    }
    func finish() throws {
        defer { try? handle.close() }
        try handle.synchronize()
        guard position == size else { throw SoulseekError.disconnected }
    }
    func close() { try? handle.close() }
}

struct SoulseekTransferRunner: Sendable {
    let client: any SoulseekClient
    let files: SoulseekFiles
    let storage: any NativeTorrentStorageChecking

    func run(id: UUID, offer: SoulseekOffer, credentials: SoulseekCredentials, unmetered: Bool, audioRoot: URL,
             progress: @escaping @Sendable (SoulseekProgress) async throws -> Void) async throws -> [DownloadedAudioFile] {
        try credentials.validate()
        guard offer.valid else { throw SoulseekError.unsafeFile }
        let initial = try files.progress(id, offer: offer)
        try await checkCapacity(offer.bytes, audioRoot: audioRoot, attachmentOnly: initial.received == offer.bytes)
        var saved: [DownloadedAudioFile] = []
        var completed: Int64 = 0
        for (index, file) in offer.files.enumerated() {
            try Task.checkCancellation()
            let done = try files.track(id, index: index, file: file, partial: false)
            let part = try files.track(id, index: index, file: file, partial: true)
            if let size = try SoulseekFiles.size(done), size != file.size { try FileManager.default.removeItem(at: done) }
            if try SoulseekFiles.size(done) == nil {
                var offset = try SoulseekFiles.size(part) ?? 0
                if offset > file.size {
                    try FileManager.default.removeItem(at: part)
                    offset = 0
                }
                if offset < file.size {
                    let base = completed
                    let request = SoulseekRequest(credentials: credentials, peer: offer.username, file: file,
                                                  offset: offset, unmetered: unmetered)
                    try await progress(.init(state: .resolving, index: index, bytes: base + offset))
                    let writer = try SoulseekWriterFile(url: part, offset: offset, size: file.size)
                    do {
                        try await client.download(request, queued: { position in
                            try? await progress(.init(state: .resolving, index: index, bytes: base + request.offset, queue: position))
                        }, consume: { bytes in
                            if let (position, speed) = try await writer.append(bytes) {
                                try await progress(.init(state: .downloading, index: index, bytes: base + position, bytesPerSecond: speed))
                            }
                        })
                        try await writer.finish()
                    } catch {
                        await writer.close()
                        throw error
                    }
                }
                try Task.checkCancellation()
                do { try SoulseekFiles.requireAudio(part, file: file) }
                catch SoulseekError.invalidAudio { try FileManager.default.removeItem(at: part); throw SoulseekError.invalidAudio }
                try FileManager.default.moveItem(at: part, to: done)
            }
            completed += file.size
            try await progress(.init(state: .checking, index: index, bytes: max(initial.received, completed)))
            do {
                try SoulseekFiles.requireAudio(done, file: file)
                // No trusted piece hashes exist for peer audio. Decode every frame,
                // including already-downloaded tracks recovered after a restart.
                _ = try await DownloadAudioValidator.shared.validate(done, expectedBytes: file.size)
            } catch is CancellationError { throw CancellationError() }
            catch {
                try Task.checkCancellation()
                if (try? SoulseekFiles.size(done)) != nil { try FileManager.default.removeItem(at: done) }
                throw SoulseekError.invalidAudio
            }
            saved.append(DownloadedAudioFile(url: done, title: file.stem, filename: file.filename))
        }
        try Task.checkCancellation()
        try await checkCapacity(offer.bytes, audioRoot: audioRoot, attachmentOnly: true)
        for (item, file) in zip(saved, offer.files) { try SoulseekFiles.requireAudio(item.url, file: file) }
        return saved
    }

    private func checkCapacity(_ size: Int64, audioRoot: URL, attachmentOnly: Bool) async throws {
        do { try await storage.check(selectedBytes: size, stagingRoot: files.root, audioRoot: audioRoot, attachmentOnly: attachmentOnly) }
        catch is CancellationError { throw CancellationError() }
        catch { throw SoulseekError.storage }
    }
}
