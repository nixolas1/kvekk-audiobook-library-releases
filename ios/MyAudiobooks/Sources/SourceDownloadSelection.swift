import Foundation

/// Refresh signed links without silently expanding a user's selected chapter set.
enum SourceDownloadSelection {
    static func refresh(_ files: [SourceFile], selectedFilenames: [String]) throws -> [SourceFile] {
        let wanted = Set(selectedFilenames)
        guard !wanted.isEmpty, wanted.count == selectedFilenames.count else { throw DownloadFailure.invalid("The selected source files are invalid. Review the recording again.") }
        let selected = files.filter { wanted.contains($0.url.lastPathComponent) }
        guard selected.count == wanted.count, Set(selected.map { $0.url.lastPathComponent }) == wanted else { throw DownloadFailure.invalid("The selected source files are no longer available. Review the recording again.") }
        return selected // Current manifest order, never selection-tap order.
    }
}
