import Darwin
import Foundation
import zlib

enum LibraryRecoveryError: LocalizedError, Equatable {
    case missing, unsafe, changed, storage

    var errorDescription: String? {
        switch self {
        case .missing: "No library database files were found for this installation."
        case .unsafe: "Kvekk couldn’t safely read this library. Unlock your iPhone and try again."
        case .changed: "The library changed while preparing the copy. Please try again."
        case .storage: "Kvekk couldn’t prepare a recovery copy. Check available storage and try again."
        }
    }
}

/// Created only from the configuration passed to ModelContainer. Never search
/// for another store when a namespace is missing, malformed or inaccessible.
struct LibraryRecoverySource: Sendable {
    private let directory: URL
    private let database: String

    init?(storeURL: URL, namespace: String, supportDirectory: URL = .applicationSupportDirectory) {
        guard storeURL.isFileURL, supportDirectory.isFileURL,
              storeURL.query == nil, storeURL.fragment == nil else { return nil }
        let directory: URL
        let name = storeURL.lastPathComponent
        if namespace == "personal" {
            guard name.range(of: #"^[a-zA-Z0-9_-]{1,96}\.store\z"#, options: .regularExpression) != nil else { return nil }
            directory = supportDirectory
        } else {
            guard namespace.hasPrefix("qa."), let id = UUID(uuidString: String(namespace.dropFirst(3))),
                  "qa." + id.uuidString == namespace, name == "library.store" else { return nil }
            directory = supportDirectory.appending(path: "QA", directoryHint: .isDirectory)
                .appending(path: id.uuidString, directoryHint: .isDirectory)
        }
        guard storeURL.pathComponents == directory.appending(path: name).pathComponents else { return nil }
        self.directory = directory
        self.database = name
    }

    /// Only system-owned top-level aliases such as /var → /private/var can
    /// resolve. Refuse symlinks in the entire remaining path, including QA.
    private func openDirectory() throws -> Int32 {
        let parts = directory.pathComponents
        guard parts.count > 2, parts.first == "/" else { throw LibraryRecoveryError.unsafe }
        let root = URL(fileURLWithPath: "/" + parts[1], isDirectory: true).resolvingSymlinksInPath()
        let path = root.path + "/" + parts.dropFirst(2).joined(separator: "/")
        let fd = Darwin.open(path, O_RDONLY | O_DIRECTORY | O_NOFOLLOW_ANY | O_CLOEXEC)
        if fd < 0 { throw errno == ENOENT ? LibraryRecoveryError.missing : LibraryRecoveryError.unsafe }
        return fd
    }

    private struct Snapshot: Equatable {
        let name: String
        let device: dev_t
        let inode: ino_t
        let size: off_t
        let modified: timespec

        static func == (lhs: Self, rhs: Self) -> Bool {
            lhs.name == rhs.name && lhs.device == rhs.device && lhs.inode == rhs.inode && lhs.size == rhs.size &&
                lhs.modified.tv_sec == rhs.modified.tv_sec && lhs.modified.tv_nsec == rhs.modified.tv_nsec
        }
    }

    /// Open every allowed name relative to the same directory descriptor.
    /// Read the checked descriptor itself so a later rename cannot redirect it.
    private func inspect(_ folder: Int32, visit: (String, FileHandle, UInt64) throws -> Void) throws -> [Snapshot] {
        var files: [Snapshot] = []
        for suffix in ["", "-wal", "-shm", "-journal"] {
            try Task.checkCancellation()
            let name = database + suffix
            let fd = Darwin.openat(folder, name, O_RDONLY | O_NOFOLLOW | O_CLOEXEC | O_NONBLOCK)
            guard fd >= 0 else {
                if errno == ENOENT { continue }
                throw LibraryRecoveryError.unsafe
            }
            let source = FileHandle(fileDescriptor: fd, closeOnDealloc: true)
            defer { try? source.close() }
            var info = stat()
            guard fstat(fd, &info) == 0, (info.st_mode & S_IFMT) == S_IFREG,
                  info.st_nlink == 1, info.st_size >= 0 else { throw LibraryRecoveryError.unsafe }
            files.append(Snapshot(name: name, device: info.st_dev, inode: info.st_ino,
                                  size: info.st_size, modified: info.st_mtimespec))
            try visit(name, source, UInt64(info.st_size))
        }
        return files
    }

    func prepare() throws -> LibraryRecoveryCopy {
        try Task.checkCancellation()
        let folder = try openDirectory()
        defer { Darwin.close(folder) }
        let temporary = try LibraryRecoveryCopy.create()
        do {
            var archive = LibraryRecoveryZIP(output: temporary.output)
            let files = try inspect(folder) { name, input, size in
                try archive.add(name: name, input: input, size: size)
            }
            guard !files.isEmpty else { throw LibraryRecoveryError.missing }
            let after = try inspect(folder) { _, _, _ in }
            guard after == files else { throw LibraryRecoveryError.changed }
            try archive.finish()
            try temporary.output.synchronize()
            try temporary.output.close()
            try Task.checkCancellation()
            return temporary.copy
        } catch {
            try? temporary.output.close()
            temporary.copy.discard()
            if error is CancellationError || error is LibraryRecoveryError { throw error }
            throw LibraryRecoveryError.storage
        }
    }
}

struct LibraryRecoveryCopy: Sendable {
    let url: URL
    private init(url: URL) { self.url = url }

    fileprivate static func create() throws -> (copy: Self, output: FileHandle) {
        let time = Date().ISO8601Format().replacingOccurrences(of: ":", with: "")
        let name = "Kvekk-recovery-" + time + "-" + String(UUID().uuidString.prefix(8)) + ".zip"
        let url = URL.temporaryDirectory.appending(path: name)
        let fd = Darwin.open(url.path, O_CREAT | O_EXCL | O_NOFOLLOW | O_CLOEXEC | O_WRONLY, S_IRUSR | S_IWUSR)
        guard fd >= 0 else { throw LibraryRecoveryError.storage }
        let copy = Self(url: url)
        do {
            try FileManager.default.setAttributes([.protectionKey: FileProtectionType.complete], ofItemAtPath: url.path)
            return (copy, FileHandle(fileDescriptor: fd, closeOnDealloc: true))
        } catch {
            Darwin.close(fd)
            copy.discard()
            throw LibraryRecoveryError.storage
        }
    }

    /// Only this uniquely created private draft is disposable. The store and
    /// the Files destination are never accepted as cleanup targets.
    func discard() { _ = Darwin.unlink(url.path) }
}

/// Streaming ZIP (stored entries). Only fixed SQLite file names and their
/// original bytes enter the archive. No directory walk, paths or attributes.
private struct LibraryRecoveryZIP {
    let output: FileHandle
    private var directory = Data()
    private var count: UInt16 = 0

    init(output: FileHandle) { self.output = output }

    mutating func add(name: String, input: FileHandle, size: UInt64) throws {
        let offset = try output.offset()
        let filename = Data(name.utf8)
        let large = size >= UInt64(UInt32.max)
        let distant = offset >= UInt64(UInt32.max)
        let version: UInt16 = large || distant ? 45 : 20
        func header(central: Bool, crc: UInt32) -> Data {
            var fields = Data()
            if large { fields.zip64(size); fields.zip64(size) }
            if central && distant { fields.zip64(offset) }
            var data = Data()
            data.zip32(central ? 0x02014b50 : 0x04034b50)
            if central { data.zip16(version) }
            data.zip16(version)
            data.zip16(0) // flags
            data.zip16(0) // stored
            data.zip16(0)
            data.zip16(33) // ZIP epoch, never a library activity timestamp
            data.zip32(crc)
            data.zip32(UInt32(clamping: size))
            data.zip32(UInt32(clamping: size))
            data.zip16(UInt16(filename.count))
            data.zip16(fields.isEmpty ? 0 : UInt16(fields.count + 4))
            if central {
                data.zip16(0); data.zip16(0); data.zip16(0); data.zip32(0)
                data.zip32(UInt32(clamping: offset))
            }
            data.append(filename)
            if !fields.isEmpty {
                data.zip16(1); data.zip16(UInt16(fields.count)); data.append(fields)
            }
            return data
        }
        try output.write(contentsOf: header(central: false, crc: 0))
        var crc: uLong = 0, remaining = size
        while remaining > 0 {
            try Task.checkCancellation()
            guard let block = try input.read(upToCount: Int(min(remaining, 128 * 1024))), !block.isEmpty else {
                throw LibraryRecoveryError.changed
            }
            crc = block.withUnsafeBytes { raw in
                crc32(crc, raw.bindMemory(to: UInt8.self).baseAddress, uInt(raw.count))
            }
            try output.write(contentsOf: block)
            remaining -= UInt64(block.count)
        }
        let end = try output.offset()
        try output.seek(toOffset: offset + 14)
        var checksum = Data()
        checksum.zip32(UInt32(crc))
        try output.write(contentsOf: checksum)
        try output.seek(toOffset: end)
        directory.append(header(central: true, crc: UInt32(crc)))
        count += 1
    }

    func finish() throws {
        let offset = try output.offset()
        try output.write(contentsOf: directory)
        var tail = Data()
        if offset >= UInt64(UInt32.max) {
            let end = try output.offset()
            tail.zip32(0x06064b50); tail.zip64(44)
            tail.zip16(45); tail.zip16(45)
            tail.zip32(0); tail.zip32(0)
            tail.zip64(UInt64(count)); tail.zip64(UInt64(count))
            tail.zip64(UInt64(directory.count)); tail.zip64(offset)
            tail.zip32(0x07064b50); tail.zip32(0); tail.zip64(end); tail.zip32(1)
        }
        tail.zip32(0x06054b50)
        tail.zip16(0); tail.zip16(0)
        tail.zip16(count); tail.zip16(count)
        tail.zip32(UInt32(directory.count)); tail.zip32(UInt32(clamping: offset))
        tail.zip16(0)
        try output.write(contentsOf: tail)
    }
}

private extension Data {
    mutating func zip16(_ value: UInt16) { zipWord(value) }
    mutating func zip32(_ value: UInt32) { zipWord(value) }
    mutating func zip64(_ value: UInt64) { zipWord(value) }
    mutating func zipWord<T: FixedWidthInteger>(_ value: T) {
        var word = value.littleEndian
        Swift.withUnsafeBytes(of: &word) { append(contentsOf: $0) }
    }
}
