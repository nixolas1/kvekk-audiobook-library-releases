import Foundation

struct FolderAudioFile: Codable, Equatable, Sendable {
    let relativePath: String
    let bytes: Int64
    let modified: Double
}
struct FolderAudioGroup: Identifiable, Sendable {
    let relativeDirectory: String
    let title: String
    let files: [FolderAudioFile]
    var id: String { relativeDirectory }
}
struct FolderScanResult: Sendable {
    let groups: [FolderAudioGroup]
    let visited: Int
    let skipped: Int
    let warnings: [String]
}
struct SavedFolderGroup: Codable, Sendable {
    var bookID: String
    var files: [FolderAudioFile]
    var committed = false
}
struct SavedAudioFolder: Codable, Identifiable, Sendable {
    let id: String
    var name: String
    var bookmark: Data
    var groups: [String: SavedFolderGroup] = [:]
}
struct FolderImportReport {
    var added = 0
    var unchanged = 0
    var failed = 0
    var text: String { "Added \(added), kept \(unchanged), failed \(failed). Original files are kept." }
}
enum FolderCandidateState: String { case new, unchanged, changed, missingCopy, removed }
struct FolderImportCandidate: Identifiable {
    let group: FolderAudioGroup
    let state: FolderCandidateState
    let bookID: String?
    var id: String { group.id }
}
enum FolderLibraryError: LocalizedError {
    case invalidFolder, lostAccess, oversized, invalidRegistry, unsafePath
    var errorDescription: String? {
        switch self {
        case .invalidFolder: return "Choose a readable audiobook folder in Files."
        case .lostAccess: return "Folder access was lost. Choose this saved folder again. Existing books are kept."
        case .oversized: return "This folder exceeds the scan limits. Choose a smaller folder."
        case .invalidRegistry: return "Saved folder records could not be opened. They were preserved."
        case .unsafePath: return "This folder contains an unsafe file path. It was not imported."
        }
    }
}
