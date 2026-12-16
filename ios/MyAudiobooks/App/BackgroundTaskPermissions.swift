import Foundation

/// A re-signed app may have a new bundle identifier but retain the old
/// permitted task names. Never register a task under either mismatched ID.
struct BackgroundTaskPermissions {
    struct Unavailable: Error {}
    let bundleID: String?
    let identifiers: Set<String>
    let processing: Bool

    static let current = BackgroundTaskPermissions(
        bundleID: Bundle.main.bundleIdentifier,
        identifiers: Set(Bundle.main.object(forInfoDictionaryKey: "BGTaskSchedulerPermittedIdentifiers") as? [String] ?? []),
        processing: (Bundle.main.object(forInfoDictionaryKey: "UIBackgroundModes") as? [String])?.contains("processing") == true
    )

    var weeklyBackupID: String? {
        guard processing, let bundleID, !bundleID.isEmpty else { return nil }
        let id = bundleID + ".weekly-backup"
        return identifiers.contains(id) ? id : nil
    }

    func allowsDownload(_ id: String) -> Bool {
        guard processing, let bundleID, !bundleID.isEmpty else { return false }
        let prefix = bundleID + ".download."
        guard id.hasPrefix(prefix), UUID(uuidString: String(id.dropFirst(prefix.count))) != nil else { return false }
        return identifiers.contains(prefix + "*") || identifiers.contains(id)
    }
}
