import Foundation

struct FolderLibraryRegistry {
    let url: URL
    func load() throws -> [SavedAudioFolder] {
        guard FileManager.default.fileExists(atPath: url.path) else { return [] }
        let data = try Data(contentsOf: url)
        guard data.count <= 8_000_000 else { throw FolderLibraryError.invalidRegistry }
        let folders = try JSONDecoder().decode([SavedAudioFolder].self, from: data)
        guard folders.count <= 32, Set(folders.map(\.id)).count == folders.count,
              folders.allSatisfy({ UUID(uuidString: $0.id) != nil && $0.bookmark.count <= 256_000 && $0.groups.count <= 2_000 && $0.groups.values.allSatisfy { UUID(uuidString: $0.bookID) != nil && $0.files.count <= 1_000 } }) else { throw FolderLibraryError.invalidRegistry }
        return folders
    }
    func save(_ folders: [SavedAudioFolder]) throws {
        let data = try JSONEncoder().encode(folders)
        guard folders.count <= 32, data.count <= 8_000_000 else { throw FolderLibraryError.oversized }
        try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
        try data.write(to: url, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
    }
}
