import Foundation

actor FolderScanner {
    static let maximumDepth = 10
    static let maximumDirectories = 2_000
    static let maximumEntries = 20_000
    static let maximumFilesPerBook = 1_000
    private let audio = Set(["mp3", "m4a", "m4b", "aac", "flac", "wav", "aif", "aiff", "caf", "opus", "ogg", "oga"])
    func scan(root: URL, excluding appAudioRoot: URL) throws -> FolderScanResult {
        let root = root.standardizedFileURL
        let excluded = appAudioRoot.standardizedFileURL.resolvingSymlinksInPath()
        let values = try root.resourceValues(forKeys: [.isDirectoryKey, .isSymbolicLinkKey])
        guard root.isFileURL, values.isDirectory == true, values.isSymbolicLink != true,
              !Self.isInside(root.resolvingSymlinksInPath(), excluded) else { throw FolderLibraryError.invalidFolder }
        var pending: [(URL, Int)] = [(root, 0)], groups: [FolderAudioGroup] = []
        var visited = 0, entries = 0, skipped = 0, warnings: [String] = []
        let keys: Set<URLResourceKey> = [.isDirectoryKey, .isRegularFileKey, .isSymbolicLinkKey, .fileSizeKey, .contentModificationDateKey]
        while !pending.isEmpty {
            try Task.checkCancellation()
            let (directory, depth) = pending.removeLast()
            guard depth <= Self.maximumDepth, visited < Self.maximumDirectories else { skipped += 1; continue }
            visited += 1
            let children: [URL]
            do { children = try FileManager.default.contentsOfDirectory(at: directory, includingPropertiesForKeys: Array(keys), options: [.skipsHiddenFiles]) }
            catch { skipped += 1; warnings.append("Could not read \(directory.lastPathComponent)."); continue }
            entries += children.count
            guard entries <= Self.maximumEntries else { throw FolderLibraryError.oversized }
            var files: [FolderAudioFile] = []
            for child in children.sorted(by: { $0.lastPathComponent.localizedStandardCompare($1.lastPathComponent) == .orderedAscending }) {
                try Task.checkCancellation()
                guard let values = try? child.resourceValues(forKeys: keys), values.isSymbolicLink != true,
                      Self.isInside(child.standardizedFileURL, root), !Self.isInside(child.resolvingSymlinksInPath(), excluded),
                      Self.isInside(child.resolvingSymlinksInPath(), root.resolvingSymlinksInPath()) else { skipped += 1; continue }
                if values.isDirectory == true { pending.append((child, depth + 1)) }
                else if values.isRegularFile == true && audio.contains(child.pathExtension.lowercased()) {
                    guard let bytes = values.fileSize, bytes > 0 else { skipped += 1; continue }
                    files.append(FolderAudioFile(relativePath: child.pathComponents.dropFirst(root.pathComponents.count).joined(separator: "/"), bytes: Int64(bytes), modified: values.contentModificationDate?.timeIntervalSince1970 ?? 0))
                }
            }
            guard files.count <= Self.maximumFilesPerBook else { skipped += 1; warnings.append("Too many chapters in \(directory.lastPathComponent); split it into smaller folders."); continue }
            if !files.isEmpty {
                let relative = directory.pathComponents.dropFirst(root.pathComponents.count).joined(separator: "/")
                if depth == 0 {
                    groups += files.map { FolderAudioGroup(relativeDirectory: "file:" + $0.relativePath, title: URL(fileURLWithPath: $0.relativePath).deletingPathExtension().lastPathComponent, files: [$0]) }
                } else { groups.append(FolderAudioGroup(relativeDirectory: relative, title: directory.lastPathComponent, files: files)) }
            }
        }
        if skipped > 0 { warnings.append("Scan incomplete: \(skipped) items or folders were skipped. No existing books were removed.") }
        return FolderScanResult(groups: groups.sorted { $0.relativeDirectory.localizedStandardCompare($1.relativeDirectory) == .orderedAscending }, visited: visited, skipped: skipped, warnings: warnings)
    }
    static func isInside(_ child: URL, _ parent: URL) -> Bool { child.pathComponents.starts(with: parent.pathComponents) }
    static func fileURL(_ file: FolderAudioFile, root: URL) throws -> URL {
        let parts = file.relativePath.split(separator: "/", omittingEmptySubsequences: false)
        guard !parts.isEmpty, parts.allSatisfy({ !$0.isEmpty && $0 != "." && $0 != ".." }), !file.relativePath.hasPrefix("/") else { throw FolderLibraryError.unsafePath }
        let url = root.appendingPathComponent(file.relativePath).standardizedFileURL
        let values = try url.resourceValues(forKeys: [.isRegularFileKey, .isSymbolicLinkKey])
        guard isInside(url, root.standardizedFileURL), isInside(url.resolvingSymlinksInPath(), root.standardizedFileURL.resolvingSymlinksInPath()),
              values.isSymbolicLink != true, values.isRegularFile == true else { throw FolderLibraryError.unsafePath }
        return url
    }
}
