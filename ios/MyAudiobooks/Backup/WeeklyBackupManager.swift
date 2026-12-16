import BackgroundTasks
import Foundation
import Observation

struct WeeklyBackupSchedule: Codable, Equatable {
    static let interval: TimeInterval = 7 * 24 * 60 * 60
    static let retryDelay: TimeInterval = 6 * 60 * 60

    let destination: WeeklyBackupDestination
    let lastSuccess: Date
    var lastFailure: Date?
    var error: String?

    func nextAttempt(now: Date) -> Date {
        let due = lastSuccess > now ? now : lastSuccess.addingTimeInterval(Self.interval)
        guard let lastFailure, lastFailure <= now else { return due }
        return max(due, lastFailure.addingTimeInterval(Self.retryDelay))
    }
}

@MainActor protocol WeeklyBackupScheduling {
    func register(_ perform: @escaping @MainActor () async -> Bool) -> Bool
    func schedule(earliest: Date) throws
    func cancel()
}

@MainActor private struct WeeklyBackupScheduler: WeeklyBackupScheduling {
    let identifier = BackgroundTaskPermissions.current.weeklyBackupID

    func register(_ perform: @escaping @MainActor () async -> Bool) -> Bool {
        guard let identifier else { return false }
        return BGTaskScheduler.shared.register(forTaskWithIdentifier: identifier, using: .main) { item in
            guard let job = item as? BGProcessingTask else { item.setTaskCompleted(success: false); return }
            let work = Task { @MainActor in
                let saved = await perform()
                job.expirationHandler = nil
                job.setTaskCompleted(success: saved)
            }
            job.expirationHandler = { work.cancel() }
        }
    }

    func schedule(earliest: Date) throws {
        guard let identifier else { throw BackgroundTaskPermissions.Unavailable() }
        let request = BGProcessingTaskRequest(identifier: identifier)
        request.earliestBeginDate = earliest
        request.requiresExternalPower = false
        request.requiresNetworkConnectivity = false
        try BGTaskScheduler.shared.submit(request)
    }

    func cancel() {
        guard let identifier else { return }
        BGTaskScheduler.shared.cancel(taskRequestWithIdentifier: identifier)
    }
}

@MainActor @Observable final class WeeklyBackupManager {
    private static let key = "backup.weekly.document.v1"
    let defaults: UserDefaults
    private let document: WeeklyBackupDocument
    private let scheduler: (any WeeklyBackupScheduling)?
    private let now: () -> Date
    private let snapshot: () throws -> Data
    private var registered = false
    private var draft: (url: URL, data: Data)?
    private var selectionError: String?
    private(set) var schedule: WeeklyBackupSchedule?
    private(set) var foregroundOnly = false
    private(set) var isRunning = false
    private(set) var isChoosing = false
    private(set) var hasRecovery: Bool

    var enabled: Bool { schedule != nil }
    var busy: Bool { isRunning || isChoosing }
    var draftURL: URL? { draft?.url }
    var errorMessage: String? {
        if hasRecovery { return WeeklyBackupError.recovery.localizedDescription }
        return selectionError ?? schedule?.error
    }

    convenience init(store: LibraryStore, player: PlaybackService, defaults: UserDefaults, backgroundEnabled: Bool) {
        let directory = store.audioRoot.deletingLastPathComponent().appending(path: "WeeklyBackup", directoryHint: .isDirectory)
        self.init(defaults: defaults, document: WeeklyBackupDocument(directory: directory),
                  scheduler: backgroundEnabled ? WeeklyBackupScheduler() : nil) {
            player.checkpointProgress()
            try BackupPreferencesAdapter.capture(store: store, player: player,
                appearance: defaults.string(forKey: "appearance") ?? "system", defaults: defaults)
            return try store.exportBackup()
        }
    }

    init(defaults: UserDefaults, document: WeeklyBackupDocument, scheduler: (any WeeklyBackupScheduling)?,
         now: @escaping () -> Date = Date.init, snapshot: @escaping () throws -> Data) {
        self.defaults = defaults
        self.document = document
        self.scheduler = scheduler
        self.now = now
        self.snapshot = snapshot
        self.hasRecovery = document.hasRecovery
        if let data = defaults.data(forKey: Self.key) {
            do { schedule = try JSONDecoder().decode(WeeklyBackupSchedule.self, from: data) }
            catch { selectionError = "Choose the weekly backup file again to restore access." }
        }
        // Called once by App.init, before iOS finishes launching. Registration alone schedules no work.
        registered = scheduler?.register { [weak self] in
            guard let self else { return false }
            return await self.runIfDue()
        } == true
        scheduleNext()
    }

    func sceneBecameActive() {
        guard enabled, !busy else { return }
        Task { await runIfDue() }
    }

    @discardableResult func runIfDue() async -> Bool {
        guard let schedule else { return true }
        guard !busy, !hasRecovery, !Task.isCancelled else {
            scheduleNext(retry: true)
            return false
        }
        let date = now()
        guard schedule.nextAttempt(now: date) <= date else {
            scheduleNext()
            return true
        }
        // A delivered BGProcessing request is consumed. Leave a fallback if the process is killed.
        scheduleNext(retry: true)
        return await runNow()
    }

    @discardableResult func runNow() async -> Bool {
        guard let schedule, !busy, !hasRecovery else { return false }
        return await save(to: .update(schedule.destination))
    }

    func beginSelection(create: Bool) async -> Bool {
        guard !busy, !hasRecovery else { return false }
        selectionError = nil
        isChoosing = true
        guard create else { return true }
        isRunning = true
        defer { isRunning = false }
        do {
            let data = try snapshot()
            let url = try await document.prepareForPicker(data)
            draft = (url, data)
            return true
        } catch {
            isChoosing = false
            selectionError = Self.message(error)
            return false
        }
    }

    func cancelSelection() {
        if let draft { try? FileManager.default.removeItem(at: draft.url.deletingLastPathComponent()) }
        draft = nil
        isChoosing = false
    }

    @discardableResult func finishSelection(_ url: URL, overwriteConfirmed: Bool = false) async -> Bool {
        guard isChoosing, !isRunning else { return false }
        defer { cancelSelection() }
        if let draft {
            return await save(to: .created(url), prepared: draft.data)
        }
        guard overwriteConfirmed else { return false }
        return await save(to: .replaceConfirmed(url))
    }

    func disable() {
        guard !busy else { return }
        schedule = nil
        selectionError = nil
        defaults.removeObject(forKey: Self.key)
        scheduler?.cancel()
        foregroundOnly = false
    }

    func recoveryData() throws -> Data { try WeeklyBackupDocument.read(document.recoveryURL) }

    func didExportRecovery(_ data: Data) throws {
        guard !busy, try recoveryData() == data else { throw WeeklyBackupError.recovery }
        try FileManager.default.removeItem(at: document.recoveryURL)
        hasRecovery = false
        selectionError = nil
        scheduleNext()
    }

    private func save(to target: WeeklyBackupWrite, prepared: Data? = nil) async -> Bool {
        isRunning = true
        selectionError = nil
        defer {
            isRunning = false
            hasRecovery = document.hasRecovery
            scheduleNext()
        }
        do {
            try Task.checkCancellation()
            let data = try prepared ?? snapshot()
            let destination = try await document.save(data, to: target)
            try persist(WeeklyBackupSchedule(destination: destination, lastSuccess: now()))
            return true
        } catch {
            let message = Self.message(error)
            if case .update = target, var state = schedule {
                state.error = message
                state.lastFailure = now()
                do { try persist(state) } catch { selectionError = WeeklyBackupError.localStorage.localizedDescription }
            } else {
                // The prior destination stays enabled until the new file has been verified.
                selectionError = enabled ? "Weekly backup still uses the previous file. \(message)" : message
            }
            return false
        }
    }

    private func persist(_ state: WeeklyBackupSchedule) throws {
        let data = try JSONEncoder().encode(state)
        defaults.set(data, forKey: Self.key)
        schedule = state
    }

    private func scheduleNext(retry: Bool = false) {
        guard let schedule, !hasRecovery else { return }
        guard registered, let scheduler else { foregroundOnly = true; return }
        let date = now()
        let earliest = retry ? date.addingTimeInterval(WeeklyBackupSchedule.retryDelay) : schedule.nextAttempt(now: date)
        do { try scheduler.schedule(earliest: earliest); foregroundOnly = false }
        catch { foregroundOnly = true }
    }

    private static func message(_ error: Error) -> String {
        if error is CancellationError { return "iOS interrupted the backup. Try again while Kvekk is open." }
        if let error = error as? WeeklyBackupError { return error.localizedDescription }
        if let error = error as? BackupError { return error.localizedDescription }
        return WeeklyBackupError.localStorage.localizedDescription
    }
}
