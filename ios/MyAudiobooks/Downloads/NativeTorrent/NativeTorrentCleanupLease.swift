import UIKit

/// Best-effort finite time to checkpoint and join a native session after admission
/// denial. This is not permission to keep transferring indefinitely in background.
@MainActor final class NativeTorrentCleanupLease {
    private var identifier: UIBackgroundTaskIdentifier = .invalid
    private var timeout: Task<Void, Never>?
    init() {
        identifier = UIApplication.shared.beginBackgroundTask(withName: "Checkpoint native torrent") { [weak self] in
            Task { @MainActor in self?.end() }
        }
        timeout = Task { @MainActor [weak self] in
            try? await Task.sleep(for: .seconds(20))
            guard !Task.isCancelled else { return }
            self?.end()
        }
    }
    func end() {
        timeout?.cancel(); timeout = nil
        guard identifier != .invalid else { return }
        let previous = identifier; identifier = .invalid
        UIApplication.shared.endBackgroundTask(previous)
    }
}
