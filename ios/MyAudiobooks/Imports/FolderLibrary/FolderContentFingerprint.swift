import Foundation
import CryptoKit

enum FolderContentFingerprint {
    static func fingerprint(_ files: [URL], progress: @Sendable (Int64) -> Void = { _ in }) throws -> String {
        var hashes: [String] = []
        for file in files {
            try Task.checkCancellation()
            let before = try file.resourceValues(forKeys: [.fileSizeKey, .contentModificationDateKey, .isSymbolicLinkKey])
            guard before.isSymbolicLink != true else { throw LibraryError.unsafePath }
            let handle = try FileHandle(forReadingFrom: file)
            defer { try? handle.close() }
            var hash = SHA256(), size: Int64 = 0
            while let bytes = try handle.read(upToCount: 1024 * 1024), !bytes.isEmpty {
                try Task.checkCancellation(); hash.update(data: bytes); size += Int64(bytes.count); progress(size)
            }
            let after = try file.resourceValues(forKeys: [.fileSizeKey, .contentModificationDateKey])
            guard before.fileSize == after.fileSize, before.contentModificationDate == after.contentModificationDate, size == Int64(before.fileSize ?? -1) else { throw SourceError.invalid("An audio file changed while checking it. Scan the folder again.") }
            hashes.append(String(size) + ":" + hash.finalize().map { String(format: "%02x", $0) }.joined())
        }
        return SHA256.hash(data: Data(hashes.sorted().joined(separator: "|").utf8)).map { String(format: "%02x", $0) }.joined()
    }

}

struct FolderContentCache: Codable, Sendable {
    var receipts: [String: String] = [:]
    var indexes: [String: String] = [:]
    static func load(_ file: URL) -> Self {
        guard file.standardizedFileURL == file.standardizedFileURL.resolvingSymlinksInPath(),
              let size = try? file.resourceValues(forKeys: [.fileSizeKey]).fileSize, size <= 2 * 1024 * 1024,
              let bytes = try? Data(contentsOf: file), let value = try? JSONDecoder().decode(Self.self, from: bytes), value.receipts.count <= 30_000 else { return Self() }
        return value
    }
    func save(_ file: URL) throws {
        let data = try JSONEncoder().encode(self)
        guard data.count <= 2 * 1024 * 1024 else { throw SourceError.tooLarge }
        try FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
        try data.write(to: file, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
    }
}
