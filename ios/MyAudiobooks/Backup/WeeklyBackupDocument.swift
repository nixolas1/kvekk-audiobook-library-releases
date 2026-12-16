import CryptoKit
import Foundation

/// Installation-local access only. Neither the bookmark nor the file name belongs to PortableBackup.
struct WeeklyBackupDestination: Codable, Equatable, Sendable {
    let bookmark: Data
    let name: String
    let digest: Data
}

enum WeeklyBackupWrite: Sendable {
    // Files moved the validated snapshot to this URL. Never overwrite anything on this path.
    case created(URL)
    case replaceConfirmed(URL)
    case update(WeeklyBackupDestination)
}

enum WeeklyBackupError: LocalizedError, Equatable {
    case access, changed, verification, recovery, tooLarge, localStorage

    var errorDescription: String? {
        switch self {
        case .access: "Can’t access this file. Check it in Files, then retry or choose it again."
        case .changed: "The file changed outside Kvekk. Choose it again to confirm replacement, or create a new file."
        case .verification: "Kvekk couldn’t verify the new backup. Check the file in Files and try again."
        case .recovery: "A previous save was interrupted. Save the previous file before trying again."
        case .tooLarge: "The selected file is larger than 32 MB. Choose a different file."
        case .localStorage: "Kvekk couldn’t prepare the backup. Check available storage and try again."
        }
    }
}

/// File-provider coordination can block for network access. Keep it off the main actor.
actor WeeklyBackupDocument {
    typealias Writer = @Sendable (Data, URL) throws -> Void
    nonisolated let recoveryURL: URL
    private let writer: Writer

    init(directory: URL, writer: @escaping Writer = { try $0.write(to: $1, options: .atomic) }) {
        recoveryURL = directory.appending(path: "previous.json")
        self.writer = writer
    }

    nonisolated var hasRecovery: Bool { FileManager.default.fileExists(atPath: recoveryURL.path) }

    /// A move from this private directory lets Files return an editable security-scoped URL.
    func prepareForPicker(_ snapshot: Data) throws -> URL {
        _ = try PortableBackup.decode(snapshot)
        let directory = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString, directoryHint: .isDirectory)
        let file = directory.appending(path: "Kvekk weekly backup.json")
        do {
            try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: false)
            try snapshot.write(to: file, options: [.atomic, .completeFileProtection])
            return file
        } catch {
            try? FileManager.default.removeItem(at: directory)
            throw WeeklyBackupError.localStorage
        }
    }

    func save(_ snapshot: Data, to request: WeeklyBackupWrite) async throws -> WeeklyBackupDestination {
        _ = try PortableBackup.decode(snapshot)
        try Task.checkCancellation()
        guard !hasRecovery else { throw WeeklyBackupError.recovery }
        let url: URL
        switch request {
        case .created(let picked), .replaceConfirmed(let picked): url = picked
        case .update(let destination):
            var stale = false
            // iOS bookmarks inherit the security scope of the opened URL. Renew it after each save,
            // including after a provider move, a stale resolution or an atomic replacement.
            do {
                url = try URL(resolvingBookmarkData: destination.bookmark, options: [.withoutUI, .withoutImplicitStartAccessing],
                              relativeTo: nil, bookmarkDataIsStale: &stale)
            } catch { throw WeeklyBackupError.access }
        }
        guard url.isFileURL else { throw WeeklyBackupError.access }
        let granted = url.startAccessingSecurityScopedResource()
        defer { if granted { url.stopAccessingSecurityScopedResource() } }

        let coordinator = NSFileCoordinator(filePresenter: nil)
        let writer = self.writer, recoveryURL = self.recoveryURL
        return try await withTaskCancellationHandler {
            var failure: NSError?
            var result: Result<WeeklyBackupDestination, Error>?
            // Ask open editors to save before checking the fingerprint. Check and update under one claim.
            coordinator.coordinate(writingItemAt: url, options: .forMerging, error: &failure) { file in
                result = Result {
                    try Task.checkCancellation()
                    let prior = try Self.read(file)
                    switch request {
                    case .created:
                        guard prior == snapshot else { throw WeeklyBackupError.verification }
                    case .update(let target):
                        guard Self.digest(prior) == target.digest else { throw WeeklyBackupError.changed }
                    case .replaceConfirmed: break
                    }
                    let digest = Self.digest(snapshot)
                    let destination = try Self.destination(file, digest: digest)
                    if prior == snapshot { return destination }
                    do {
                        var directory = recoveryURL.deletingLastPathComponent()
                        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
                        var attributes = URLResourceValues()
                        attributes.isExcludedFromBackup = true
                        try directory.setResourceValues(attributes)
                        try prior.write(to: recoveryURL, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
                    } catch { throw WeeklyBackupError.localStorage }
                    do {
                        // Once writing starts always verify or roll back, even if the background task expires.
                        try Task.checkCancellation()
                        try writer(snapshot, file)
                        guard try Self.read(file) == snapshot else { throw WeeklyBackupError.verification }
                        let renewed = try Self.destination(file, digest: digest)
                        try FileManager.default.removeItem(at: recoveryURL)
                        return renewed
                    } catch {
                        let originalError = error
                        do {
                            if (try? Self.read(file)) != prior {
                                try writer(prior, file)
                                guard try Self.read(file) == prior else { throw WeeklyBackupError.recovery }
                            }
                            try FileManager.default.removeItem(at: recoveryURL)
                        } catch { throw WeeklyBackupError.recovery }
                        throw originalError
                    }
                }
            }
            guard let result else {
                try Task.checkCancellation()
                throw WeeklyBackupError.access
            }
            do { return try result.get() }
            catch let error as WeeklyBackupError { throw error }
            catch is CancellationError { throw CancellationError() }
            catch { throw WeeklyBackupError.access }
        } onCancel: {
            coordinator.cancel()
        }
    }

    private static func destination(_ url: URL, digest: Data) throws -> WeeklyBackupDestination {
        guard try url.resourceValues(forKeys: [.isWritableKey]).isWritable != false else { throw WeeklyBackupError.access }
        let bookmark = try url.bookmarkData(options: .minimalBookmark, includingResourceValuesForKeys: nil, relativeTo: nil)
        // Check that the provider can issue a usable bookmark before touching an existing document.
        var stale = false
        let resolved = try URL(resolvingBookmarkData: bookmark, options: [.withoutUI, .withoutImplicitStartAccessing],
                               relativeTo: nil, bookmarkDataIsStale: &stale)
        guard resolved.isFileURL, !stale else { throw WeeklyBackupError.access }
        return WeeklyBackupDestination(bookmark: bookmark, name: url.lastPathComponent, digest: digest)
    }

    private static func digest(_ data: Data) -> Data { Data(SHA256.hash(data: data)) }

    static func read(_ file: URL) throws -> Data {
        let info = try file.resourceValues(forKeys: [.isRegularFileKey, .isSymbolicLinkKey, .fileSizeKey])
        guard info.isRegularFile == true, info.isSymbolicLink != true else { throw WeeklyBackupError.access }
        guard (info.fileSize ?? 0) <= PortableBackup.maximumBytes else { throw WeeklyBackupError.tooLarge }
        let handle = try FileHandle(forReadingFrom: file)
        defer { try? handle.close() }
        var data = Data()
        while let chunk = try handle.read(upToCount: min(64 * 1024, PortableBackup.maximumBytes + 1 - data.count)),
              !chunk.isEmpty {
            data.append(chunk)
            guard data.count <= PortableBackup.maximumBytes else { throw WeeklyBackupError.tooLarge }
        }
        return data
    }
}
