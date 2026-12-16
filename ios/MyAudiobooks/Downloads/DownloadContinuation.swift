import BackgroundTasks
import Foundation
import Observation
import UIKit

@MainActor protocol ContinuedDownloadTask: AnyObject {
    var onExpiration: (() -> Void)? { get set }
    func update(title: String, subtitle: String, completed: Int64, total: Int64)
    func complete(success: Bool)
}
@MainActor protocol ContinuedDownloadScheduling {
    func submit(identifier: String, title: String, launched: @escaping @MainActor (any ContinuedDownloadTask) -> Void) throws
    func submit(identifier: String, title: String, launched: @escaping @MainActor (any ContinuedDownloadTask) -> Void, rejected: @escaping @MainActor (Int) -> Void) throws
    func cancel(identifier: String)
}
extension ContinuedDownloadScheduling {
    func submit(identifier: String, title: String, launched: @escaping @MainActor (any ContinuedDownloadTask) -> Void, rejected: @escaping @MainActor (Int) -> Void) throws {
        try submit(identifier: identifier, title: title, launched: launched)
    }
}
@MainActor protocol ContinuedDownloadBackgroundLease: AnyObject {
    var isActive: Bool { get }
    func end()
}
@MainActor protocol ContinuedDownloadBackgroundLeasing {
    func begin() -> any ContinuedDownloadBackgroundLease
}

struct DownloadContinuationToken: Equatable, Sendable { fileprivate let generation: UUID }

enum DownloadContinuationStatus: String {
    case requested, admitted, foregroundOnly
    var label: String {
        switch self {
        case .requested: return "Requesting background continuation"
        case .admitted: return "Background continuation admitted; the system can pause it"
        case .foregroundOnly: return "Keep the app open to continue this transfer."
        }
    }
}

/// Admission is requested only in direct response to Download/Resume. No relaunch auto-start.
@MainActor @Observable final class DownloadContinuation {
    private(set) var statuses: [String: DownloadContinuationStatus] = [:]
    let allowsQueuedAdmission: Bool
    private(set) var failureCodes: [String: Int] = [:]
    private let scheduler: any ContinuedDownloadScheduling
    private let backgroundLeases: any ContinuedDownloadBackgroundLeasing
    private let admissionGrace: Duration
    private struct ProgressSnapshot { let title: String; let subtitle: String; let completed: Int64; let total: Int64 }
    private var progress: [String: ProgressSnapshot] = [:]
    private let isForeground: @MainActor () -> Bool
    private var identifiers: [String: String] = [:]
    private var tasks: [String: any ContinuedDownloadTask] = [:]
    private var tokens: [String: DownloadContinuationToken] = [:]
    var onExpiration: ((String) -> Void)?
    var onAdmission: ((String) -> Void)?
    var onSubmissionFailure: ((String, DownloadContinuationToken) -> Void)?
    var onAsyncExpiration: ((String, DownloadContinuationToken) async -> Void)?

    init(scheduler: (any ContinuedDownloadScheduling)? = nil,
         allowQueuedAdmission: Bool = false,
         backgroundLeases: (any ContinuedDownloadBackgroundLeasing)? = nil,
         admissionGrace: Duration = .seconds(2),
         isForeground: @escaping @MainActor () -> Bool = { UIApplication.shared.applicationState == .active }) {
        self.allowsQueuedAdmission = allowQueuedAdmission
        self.scheduler = scheduler ?? NativeContinuedDownloadScheduler(queueIfBusy: allowQueuedAdmission); self.isForeground = isForeground
        self.backgroundLeases = backgroundLeases ?? NativeContinuedDownloadBackgroundLeasing()
        self.admissionGrace = admissionGrace
    }
    func begin(id: String, title: String) { _ = beginWithToken(id: id, title: title) }
    @discardableResult
    func beginWithToken(id: String, title: String) -> DownloadContinuationToken {
        finish(id: id, success: false)
        let token = DownloadContinuationToken(generation: UUID()); tokens[id] = token
        progress[id] = ProgressSnapshot(title: title, subtitle: "Preparing download", completed: 0, total: -1)
        guard isForeground() else { statuses[id] = .foregroundOnly; return token }
        let identifier = (Bundle.main.bundleIdentifier ?? "app.mybooks.ios") + ".download." + UUID().uuidString
        identifiers[id] = identifier; statuses[id] = .requested
        do {
            try scheduler.submit(identifier: identifier, title: title, launched: { [weak self] task in
                guard let self, self.identifiers[id] == identifier, self.tokens[id] == token else { task.complete(success: false); return }
                self.tasks[id] = task; self.statuses[id] = .admitted
                task.onExpiration = { [weak self] in self?.expire(id: id, identifier: identifier) }
                if let snapshot = self.progress[id] {
                    task.update(title: snapshot.title, subtitle: snapshot.subtitle, completed: snapshot.completed, total: snapshot.total)
                }
                self.onAdmission?(id)
            }, rejected: { [weak self] code in
                self?.reject(id: id, identifier: identifier, token: token, code: code)
            })
        } catch {
            failureCodes[id] = (error as NSError).code
            identifiers[id] = nil; statuses[id] = .foregroundOnly
        }
        return token
    }
    private func reject(id: String, identifier: String, token: DownloadContinuationToken, code: Int) {
        guard identifiers[id] == identifier, tokens[id] == token, tasks[id] == nil else { return }
        failureCodes[id] = code
        identifiers[id] = nil; statuses[id] = .foregroundOnly
        onSubmissionFailure?(id, token)
    }
    func isAdmitted(id: String) -> Bool { statuses[id] == .admitted && tasks[id] != nil }
    func update(_ job: DownloadJob) {
        guard let token = tokens[job.id] else { return }
        // Known byte totals include every selected chapter. Otherwise report actual bytes
        // with an indeterminate total, rather than fabricate a whole-book percentage.
        if job.state == .preparing {
            let fraction = job.preparationProgress ?? 0
            update(id: job.id, title: job.title, subtitle: job.stageLabel, completed: Int64(min(1, max(0, fraction)) * 10000), total: 10000, token: token)
            return
        }
        let counts = job.descriptors.map(\.expectedBytes)
        let total: Int64 = counts.allSatisfy { $0 != nil } ? DownloadJob.safeByteTotal(counts.compactMap { $0 }) : -1
        update(id: job.id, title: job.title, subtitle: job.stageLabel, completed: job.downloadedBytes, total: total, token: token)
    }
    func isCurrent(id: String, token: DownloadContinuationToken) -> Bool { tokens[id] == token }
    func update(id: String, title: String, subtitle: String, completed: Int64, total: Int64, token: DownloadContinuationToken) {
        guard isCurrent(id: id, token: token) else { return }
        progress[id] = ProgressSnapshot(title: title, subtitle: subtitle, completed: max(0, completed), total: total)
        tasks[id]?.update(title: title, subtitle: subtitle, completed: max(0, completed), total: total)
    }
    func finish(id: String, success: Bool, token: DownloadContinuationToken) {
        guard isCurrent(id: id, token: token) else { return }
        finish(id: id, success: success)
    }
    func finish(id: String, success: Bool) {
        tokens[id] = nil
        failureCodes[id] = nil
        progress[id] = nil
        let task = tasks.removeValue(forKey: id)
        let identifier = identifiers.removeValue(forKey: id)
        statuses[id] = nil
        if let task {
            task.onExpiration = nil
            task.complete(success: success)
        } else if let identifier {
            // Cancel queued requests only. An admitted task ends through its own
            // completion API; cancelling its request isn't part of successful work.
            scheduler.cancel(identifier: identifier)
        }
    }
    /// Gives an already-requested system continuation a bounded chance to arrive at lock.
    /// The cleanup lease also remains held until the caller's durable checkpoint finishes.
    func settleForBackground(id: String, token: DownloadContinuationToken? = nil,
                             isCurrent: @escaping @MainActor () -> Bool,
                             waitForAdmission: (@MainActor () async -> Void)? = nil,
                             pauseAndCheckpoint: @escaping @MainActor () async -> Void) async {
        let captured = token ?? tokens[id]
        func current() -> Bool { !Task.isCancelled && tokens[id] == captured && isCurrent() }
        guard current() else { return }
        let lease = backgroundLeases.begin()
        defer { lease.end() }
        let deadline = ContinuousClock.now.advanced(by: admissionGrace)
        while current(), !isForeground(), lease.isActive, statuses[id] == .requested, ContinuousClock.now < deadline {
            do { try await Task.sleep(for: .milliseconds(20)) } catch { return }
        }
        guard current() else { return }
        if isForeground() || isAdmitted(id: id) { return }
        if allowsQueuedAdmission, statuses[id] == .requested, let waitForAdmission {
            await waitForAdmission()
        } else { await pauseAndCheckpoint() }
    }

    private func expire(id: String, identifier: String) {
        guard identifiers[id] == identifier else { return }
        if let onAsyncExpiration, let token = tokens[id] {
            Task { @MainActor [weak self] in
                guard let self, self.isCurrent(id: id, token: token), self.identifiers[id] == identifier else { return }
                await onAsyncExpiration(id, token)
                self.finish(id: id, success: false, token: token)
            }
        } else {
            // Keep the existing synchronous HTTP callback contract unchanged.
            finish(id: id, success: false)
            onExpiration?(id)
        }
    }
}

@MainActor private final class NativeContinuedDownloadTask: ContinuedDownloadTask {
    let task: BGContinuedProcessingTask
    var onExpiration: (() -> Void)?
    init(_ task: BGContinuedProcessingTask) {
        self.task = task
        task.expirationHandler = { [weak self] in Task { @MainActor in self?.onExpiration?() } }
    }
    func update(title: String, subtitle: String, completed: Int64, total: Int64) {
        task.updateTitle(title, subtitle: subtitle)
        task.progress.totalUnitCount = total
        task.progress.completedUnitCount = max(0, completed)
    }
    func complete(success: Bool) { task.setTaskCompleted(success: success) }
}
@MainActor private struct NativeContinuedDownloadScheduler: ContinuedDownloadScheduling {
    var queueIfBusy = false
    func submit(identifier: String, title: String, launched: @escaping @MainActor (any ContinuedDownloadTask) -> Void) throws {
        try submit(identifier: identifier, title: title, launched: launched, rejected: { _ in })
    }
    func submit(identifier: String, title: String, launched: @escaping @MainActor (any ContinuedDownloadTask) -> Void, rejected: @escaping @MainActor (Int) -> Void) throws {
        guard BackgroundTaskPermissions.current.allowsDownload(identifier) else { throw BackgroundTaskPermissions.Unavailable() }
        guard BGTaskScheduler.shared.register(forTaskWithIdentifier: identifier, using: .main, launchHandler: { task in
            guard let continued = task as? BGContinuedProcessingTask else { task.setTaskCompleted(success: false); return }
            Task { @MainActor in launched(NativeContinuedDownloadTask(continued)) }
        }) else { throw DownloadFailure.invalid("Background continuation is unavailable.") }
        let request = BGContinuedProcessingTaskRequest(identifier: identifier, title: title, subtitle: "Preparing download")
        request.strategy = queueIfBusy ? .queue : .fail
        // iOS 26's supported API reports admission failure synchronously.
        try BGTaskScheduler.shared.submit(request)
    }
    func cancel(identifier: String) {
        guard BackgroundTaskPermissions.current.allowsDownload(identifier) else { return }
        BGTaskScheduler.shared.cancel(taskRequestWithIdentifier: identifier)
    }
}



@MainActor private struct NativeContinuedDownloadBackgroundLeasing: ContinuedDownloadBackgroundLeasing {
    func begin() -> any ContinuedDownloadBackgroundLease { NativeContinuedDownloadBackgroundLease() }
}
@MainActor private final class NativeContinuedDownloadBackgroundLease: ContinuedDownloadBackgroundLease {
    private var identifier: UIBackgroundTaskIdentifier = .invalid
    private var timeout: Task<Void, Never>?
    var isActive: Bool { identifier != .invalid }
    init() {
        identifier = UIApplication.shared.beginBackgroundTask(withName: "Checkpoint download") { [weak self] in
            Task { @MainActor in self?.end() }
        }
        timeout = Task { @MainActor [weak self] in
            do { try await Task.sleep(for: .seconds(20)) } catch { return }
            self?.end()
        }
    }
    func end() {
        timeout?.cancel(); timeout = nil
        guard identifier != .invalid else { return }
        let old = identifier; identifier = .invalid
        UIApplication.shared.endBackgroundTask(old)
    }
}
