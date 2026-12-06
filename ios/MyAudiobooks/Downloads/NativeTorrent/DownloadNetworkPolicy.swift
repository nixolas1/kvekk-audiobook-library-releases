import Foundation
import Network
import Observation

enum DownloadNetworkMode: String, CaseIterable { case any, unmetered }
struct DownloadNetworkSnapshot: Equatable, Sendable {
    var satisfied: Bool
    var expensive: Bool
    var constrained: Bool
    var observed: Bool = true
}
@MainActor protocol DownloadNetworkWatching: AnyObject {
    var snapshot: DownloadNetworkSnapshot { get }
    var onChange: ((DownloadNetworkSnapshot) -> Void)? { get set }
}
@MainActor @Observable final class DownloadNetworkPolicy {
    private(set) var mode: DownloadNetworkMode
    private(set) var snapshot: DownloadNetworkSnapshot
    @ObservationIgnored private let read: () -> Bool
    @ObservationIgnored private let write: (Bool) throws -> Void
    @ObservationIgnored private let watcher: any DownloadNetworkWatching
    var onBlockedChange: (() -> Void)?
    @ObservationIgnored private var observers: [UUID: () -> Void] = [:]
    @discardableResult func observeBlockedChange(_ callback: @escaping () -> Void) -> UUID {
        let token = UUID(); observers[token] = callback; return token
    }
    func removeObserver(_ token: UUID) { observers[token] = nil }
    private func notify() { onBlockedChange?(); for callback in Array(observers.values) { callback() } }
    var blockReason: String? {
        guard mode == .unmetered else { return nil }
        guard snapshot.observed else { return "Waiting to check the download connection. Tap Resume after a network is available." }
        guard snapshot.satisfied else { return "No connection is available for downloads. Connect, then tap Resume." }
        return snapshot.expensive ? "Downloads use unmetered networks only. Switch networks or change Download network, then tap Resume." : nil
    }
    convenience init(library: LibraryStore, watcher: (any DownloadNetworkWatching)? = nil) {
        self.init(read: { library.portableUnmeteredOnly }, write: { try library.updatePortablePreferences(unmeteredOnly: $0) }, watcher: watcher ?? NativeDownloadNetworkWatcher())
    }
    init(read: @escaping () -> Bool, write: @escaping (Bool) throws -> Void, watcher: any DownloadNetworkWatching) {
        self.read = read; self.write = write; self.watcher = watcher
        mode = read() ? .unmetered : .any; snapshot = watcher.snapshot
        watcher.onChange = { [weak self] value in
            guard let self else { return }; let previous = self.blockReason
            self.snapshot = value
            if previous != self.blockReason { self.notify() }
        }
    }
    func requireTransferAllowed() throws { if let reason = blockReason { throw DownloadFailure.invalid(reason) } }
    func setMode(_ value: DownloadNetworkMode) throws {
        try write(value == .unmetered) // Persist portable bool first; failure must not advance the UI.
        refreshFromPortableSettings()
    }
    func refreshFromPortableSettings() {
        let previous = blockReason, previousMode = mode; mode = read() ? .unmetered : .any
        if previous != blockReason || previousMode != mode { notify() }
    }
}
@MainActor private final class NativeDownloadNetworkWatcher: DownloadNetworkWatching {
    private let monitor = NWPathMonitor()
    var snapshot = DownloadNetworkSnapshot(satisfied: false, expensive: false, constrained: false, observed: false)
    var onChange: ((DownloadNetworkSnapshot) -> Void)?
    init() {
        monitor.pathUpdateHandler = { [weak self] path in
            let value = DownloadNetworkSnapshot(satisfied: path.status == .satisfied, expensive: path.isExpensive, constrained: path.isConstrained)
            Task { @MainActor [weak self] in self?.snapshot = value; self?.onChange?(value) }
        }
        monitor.start(queue: DispatchQueue(label: "app.mybooks.download-network"))
    }
    deinit { monitor.cancel() }
}
