import Foundation
import Observation

/// The exact attempt stays separate from newer output ticks until both position and session
/// have been acknowledged. Retrying a lost response must use the original session identifier.
struct AudiobookshelfProgressAttempt: Codable, Sendable {
    let id: UUID
    let sequence: UInt64
    let target: AudiobookshelfRemoteProgress
    let listened: Double
    let startedAt: Date
    let updatedAt: Date
    let startPosition: Double
}

struct AudiobookshelfPendingProgress: Codable, Sendable, Identifiable {
    let id: UUID
    let mappingID: UUID
    let connectionID: UUID
    let userID: String
    let itemID: String
    let bookID: String
    let revision: String
    var startedAt: Date
    var startPosition: Double
    var sequence: UInt64
    var updatedAt: Date
    var position: Double
    var duration: Double
    var listened: Double
    var finished: Bool
    var baseline: AudiobookshelfRemoteProgress?
    var conflict: AudiobookshelfRemoteProgress?
    var uncertain: Bool = false
    var missingRemote: Bool?
    var attempt: AudiobookshelfProgressAttempt?
    var subsequentStart: Double?
    var subsequentDate: Date?

    func snapshot() -> AudiobookshelfProgressAttempt {
        AudiobookshelfProgressAttempt(id: uncertain ? id : UUID(), sequence: sequence,
            target: AudiobookshelfRemoteProgress(position: position, duration: duration, finished: finished, updatedAt: nil),
            listened: listened, startedAt: startedAt, updatedAt: updatedAt, startPosition: startPosition)
    }
}

@MainActor @Observable final class AudiobookshelfProgressOutbox {
    private(set) var pending: [AudiobookshelfPendingProgress] = []
    private(set) var error: String?
    private(set) var syncing = false
    private let service: AudiobookshelfService
    private let file: URL
    private let device: UUID
    private let wait: @Sendable (Duration) async throws -> Void
    private let uptime: () -> TimeInterval
    private var valid = true
    @ObservationIgnored private var active = true
    @ObservationIgnored private var dirty = false
    @ObservationIgnored private var lastSave: TimeInterval?
    @ObservationIgnored private var checkpointTask: Task<Void, Never>?
    @ObservationIgnored private var retryTask: Task<Void, Never>?
    @ObservationIgnored private var automaticSync: Task<Void, Never>?
    @ObservationIgnored private(set) var retrySeconds = 15
    var waitingToRetry: Bool { retryTask != nil }
    var waitingToSave: Bool { checkpointTask != nil }
    private static let checkpointInterval: TimeInterval = 20
    private static let maxBytes = 4 * 1024 * 1024

    init(service: AudiobookshelfService, defaults: UserDefaults,
         uptime: @escaping () -> TimeInterval = { ProcessInfo.processInfo.systemUptime },
         wait: @escaping @Sendable (Duration) async throws -> Void = { try await Task.sleep(for: $0) }) {
        self.service = service
        self.wait = wait; self.uptime = uptime
        file = service.root.appending(path: "progress-outbox.json")
        device = defaults.string(forKey: "abs.device.id.v1").flatMap(UUID.init(uuidString:)) ?? UUID()
        defaults.set(device.uuidString, forKey: "abs.device.id.v1")
        if FileManager.default.fileExists(atPath: file.path) {
            do {
                let data = try Data(contentsOf: file, options: .mappedIfSafe)
                guard data.count <= Self.maxBytes else { throw AudiobookshelfError.invalidResponse }
                pending = try JSONDecoder().decode([AudiobookshelfPendingProgress].self, from: data)
            } catch {
                valid = false
                self.error = "Saved server progress could not be opened. Existing data was kept."
            }
        }
        service.progressOutbox = self
        scheduleIfNeeded()
    }

    private func currentMapping(_ entry: AudiobookshelfPendingProgress) -> AudiobookshelfMapping? {
        guard let mapping = service.mapping(bookID: entry.bookID),
              mapping.connectionID == entry.connectionID, mapping.userID == entry.userID,
              mapping.id == entry.mappingID, mapping.itemID == entry.itemID,
              mapping.revision == entry.revision, !mapping.tracks.isEmpty else { return nil }
        return mapping
    }

    var activePending: [AudiobookshelfPendingProgress] {
        pending.filter { currentMapping($0) != nil }
    }

    func setActive(_ enabled: Bool) {
        active = enabled
        if !enabled {
            cancelRetry()
            flush()
        } else {
            if dirty { flush() }
            scheduleIfNeeded()
        }
    }

    func scopeChanged() {
        cancelRetry()
        retrySeconds = 15
        if valid { error = nil }
        flush()
        scheduleIfNeeded()
    }

    private func cancelRetry() {
        retryTask?.cancel(); retryTask = nil
        automaticSync?.cancel(); automaticSync = nil
    }

    /// One deadline per eligible selection. Position ticks do not create tasks or postpone it.
    func scheduleIfNeeded() {
        guard valid, active, !syncing else { return }
        guard let scope = service.scope, pending.contains(where: { $0.conflict == nil && currentMapping($0) != nil }) else {
            retryTask?.cancel(); retryTask = nil; retrySeconds = 15
            return
        }
        guard retryTask == nil else { return }
        let delay = retrySeconds, wait = self.wait
        retryTask = Task { [weak self] in
            do { try await wait(.seconds(delay)); try Task.checkCancellation() } catch { return }
            guard let self else { return }
            self.automaticSync = self.retryTask; self.retryTask = nil
            guard self.service.scope == scope, self.active else {
                self.automaticSync = nil; self.scheduleIfNeeded()
                return
            }
            await self.sync()
            self.automaticSync = nil
        }
    }

    private func scheduleCheckpoint(in seconds: TimeInterval) {
        guard checkpointTask == nil else { return }
        let wait = self.wait
        checkpointTask = Task { [weak self] in
            do { try await wait(.seconds(seconds)); try Task.checkCancellation() } catch { return }
            guard let self else { return }
            self.checkpointTask = nil
            self.flush()
        }
    }

    /// Disk errors retain dirty memory and retry on a separate deadline. No network write
    /// may start unless its exact payload has made it to the checkpoint.
    @discardableResult func flush() -> Bool {
        guard valid, dirty else { return valid }
        checkpointTask?.cancel(); checkpointTask = nil
        do {
            let data = try JSONEncoder().encode(pending)
            guard data.count <= Self.maxBytes else { throw AudiobookshelfError.invalidResponse }
            try data.write(to: file, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
            dirty = false; lastSave = uptime()
            if error == Self.storageError { error = nil }
            return true
        } catch {
            self.error = Self.storageError
            scheduleCheckpoint(in: 10)
            return false
        }
    }
    private static let storageError = "Couldn’t save server progress. Kvekk will try again before sending it."

    @discardableResult private func checkpoint() -> Bool {
        dirty = true
        return flush()
    }

    func record(bookID: String, trackIndex: Int, positionSeconds: Double, confirmedSeconds: Double, finished: Bool? = nil,
                now: Date = Date(), startPositionSeconds: Double? = nil, startedAt: Date? = nil) {
        guard valid, positionSeconds.isFinite, positionSeconds >= 0, confirmedSeconds.isFinite, (0...15).contains(confirmedSeconds),
              now.timeIntervalSince1970.isFinite, let mapping = service.mapping(bookID: bookID),
              mapping.tracks.indices.contains(trackIndex), let book = service.liveBook(for: mapping) else { return }
        let track = mapping.tracks[trackIndex]
        let duration = mapping.tracks.map { $0.offset + $0.duration }.max() ?? 0
        guard duration > 0, duration.isFinite else { return }
        let position = track.offset + min(track.duration, positionSeconds)
        let observed = startPositionSeconds.flatMap { $0.isFinite && $0 >= 0 ? $0 : nil } ?? positionSeconds
        let firstPosition = track.offset + min(track.duration, observed)
        let firstDate = startedAt.flatMap { $0.timeIntervalSince1970.isFinite && $0 <= now ? $0 : nil } ?? now
        let index = pending.firstIndex { $0.mappingID == mapping.id }
        if let index {
            var entry = pending[index]
            guard entry.revision == mapping.revision, entry.sequence < UInt64.max else {
                error = "Server media changed. Refresh before synchronizing progress."
                return
            }
            if confirmedSeconds > 0 {
                if entry.listened == 0 || firstDate < entry.startedAt {
                    entry.startPosition = firstPosition; entry.startedAt = firstDate
                }
                if entry.attempt != nil, entry.subsequentDate == nil {
                    entry.subsequentStart = firstPosition; entry.subsequentDate = firstDate
                }
            }
            if now >= entry.updatedAt {
                entry.position = position; entry.updatedAt = now
                if let finished { entry.finished = finished }
            }
            entry.listened += confirmedSeconds; entry.sequence += 1
            pending[index] = entry
        } else {
            pending.append(AudiobookshelfPendingProgress(id: UUID(), mappingID: mapping.id, connectionID: mapping.connectionID,
                userID: mapping.userID, itemID: mapping.itemID, bookID: bookID, revision: mapping.revision,
                startedAt: firstDate, startPosition: firstPosition, sequence: 1, updatedAt: now, position: position,
                duration: duration, listened: confirmedSeconds, finished: finished ?? book.finished, baseline: mapping.baseline))
        }
        dirty = true
        let remaining = lastSave.map { Self.checkpointInterval - max(0, uptime() - $0) } ?? 0
        if index == nil || confirmedSeconds == 0 || finished != nil { flush() }
        else if checkpointTask == nil {
            if remaining <= 0 { flush() } else { scheduleCheckpoint(in: remaining) }
        }
        if retryTask == nil { scheduleIfNeeded() }
    }

    func sync(activeBookID: String? = nil) async {
        guard valid, !syncing, let scope = service.scope, let client = service.client else { return }
        retryTask?.cancel(); retryTask = nil
        syncing = true; error = nil
        var failed = false
        defer {
            syncing = false
            if scope == service.scope, !Task.isCancelled { retrySeconds = failed ? min(retrySeconds * 2, 300) : 15 }
            scheduleIfNeeded()
        }
        guard flush() else { failed = true; return }
        for entry in activePending where entry.conflict == nil {
            do {
                try service.requireCurrent(scope)
                try await send(entry, scope: scope, client: client)
            } catch is CancellationError { return }
            catch {
                guard scope == service.scope else { return }
                failed = true
                self.error = service.safe(error)
            }
        }
    }

    private func send(_ original: AudiobookshelfPendingProgress, scope: AudiobookshelfScope, client: AudiobookshelfClient) async throws {
        func checkedIndex() throws -> Int {
            try service.requireCurrent(scope)
            guard currentMapping(original) != nil,
                  let index = pending.firstIndex(where: { $0.id == original.id && $0.conflict == nil }) else {
                throw AudiobookshelfError.staleAccount
            }
            return index
        }
        let item = try await client.item(original.itemID)
        _ = try checkedIndex()
        try service.adoptExpandedMedia(item, bookID: original.bookID)
        let remote = try await client.progress(itemID: original.itemID)
        let index = try checkedIndex()
        let entry = pending[index], attempt = entry.attempt ?? entry.snapshot()
        func matches(_ value: AudiobookshelfRemoteProgress?) -> Bool {
            guard let value else { return false }
            return abs(value.position - attempt.target.position) < 0.25 && value.finished == attempt.target.finished
        }
        let alreadyAccepted = entry.uncertain && matches(remote)
        if !alreadyAccepted && (entry.uncertain || remote != entry.baseline) {
            pending[index].missingRemote = remote == nil
            pending[index].conflict = remote ?? AudiobookshelfRemoteProgress(position: 0, duration: entry.duration, finished: false, updatedAt: nil)
            checkpoint()
            return
        }
        pending[index].attempt = attempt; pending[index].uncertain = true
        guard checkpoint() else { pending[index] = entry; throw AudiobookshelfError.uncertainWrite }
        if !alreadyAccepted {
            try await client.updateProgress(itemID: entry.itemID, progress: attempt.target)
            _ = try checkedIndex()
        }
        let confirmed = try await client.progress(itemID: entry.itemID)
        _ = try checkedIndex()
        guard let confirmed, matches(confirmed) else { throw AudiobookshelfError.uncertainWrite }
        if attempt.listened > 0 {
            try await client.localSession(id: attempt.id, itemID: entry.itemID, position: attempt.target.position,
                listened: attempt.listened, duration: attempt.target.duration, started: attempt.startedAt,
                updated: attempt.updatedAt, deviceID: device, startPosition: attempt.startPosition)
        }
        let i = try checkedIndex()
        try service.acceptBaseline(mappingID: entry.mappingID, progress: confirmed)
        if pending[i].sequence == attempt.sequence {
            pending.remove(at: i)
        } else {
            var next = pending[i]
            next.baseline = confirmed
            next.listened = max(0, next.listened - attempt.listened)
            next.startPosition = next.subsequentStart ?? next.position
            next.startedAt = next.subsequentDate ?? next.updatedAt
            next.attempt = nil; next.uncertain = false
            next.subsequentStart = nil; next.subsequentDate = nil
            pending[i] = next
        }
        checkpoint()
    }

    /// A pull is explicit. Idle automatic work only services dirty, conflict-free writes.
    func refreshIdle(activeBookID: String? = nil, currentBookID: @MainActor () -> String? = { nil }) async {
        guard valid, !syncing, let scope = service.scope else { return }
        syncing = true
        defer { syncing = false; scheduleIfNeeded() }
        let candidates = service.mappings.filter { scope.owns($0) && $0.bookID != activeBookID && $0.unavailable != true }
        for mapping in candidates.prefix(8) {
            guard scope == service.scope, !Task.isCancelled else { return }
            await refreshBeforePlayback(bookID: mapping.bookID, currentBookID: currentBookID)
        }
    }

    func refreshBeforePlayback(bookID: String, validatedItem: AudiobookshelfItem? = nil,
                               currentBookID: @MainActor () -> String? = { nil }) async {
        guard valid, currentBookID() != bookID, let scope = service.scope, let client = service.client, let mapping = service.mapping(bookID: bookID),
              !pending.contains(where: { $0.mappingID == mapping.id }) else { return }
        do {
            let item: AudiobookshelfItem
            if let validatedItem { item = validatedItem } else { item = try await client.item(mapping.itemID) }
            try service.requireCurrent(scope)
            guard currentBookID() != bookID, service.mapping(bookID: bookID)?.id == mapping.id, item.id == mapping.itemID else { return }
            try service.adoptExpandedMedia(item, bookID: bookID)
            let remote = try await client.progress(itemID: mapping.itemID)
            try service.requireCurrent(scope)
            // The player may have opened this book while the server was responding.
            guard currentBookID() != bookID, service.mapping(bookID: bookID)?.id == mapping.id,
                  !pending.contains(where: { $0.mappingID == mapping.id }) else { return }
            if let remote { try service.applyServerProgress(bookID: bookID, progress: remote) }
            try service.acceptBaseline(mappingID: mapping.id, progress: remote)
        } catch is CancellationError { }
        catch { if scope == service.scope { self.error = service.safe(error) } }
    }

    func resolve(id: UUID, usePhone: Bool) throws {
        guard let index = pending.firstIndex(where: { $0.id == id }), let remote = pending[index].conflict else { return }
        guard currentMapping(pending[index]) != nil else { throw AudiobookshelfError.staleAccount }
        let baseline = pending[index].missingRemote == true ? nil : remote
        if usePhone {
            pending[index].baseline = baseline; pending[index].conflict = nil; pending[index].missingRemote = nil
            pending[index].attempt = nil; pending[index].uncertain = false
            pending[index].subsequentStart = nil; pending[index].subsequentDate = nil
        } else {
            try service.applyServerProgress(bookID: pending[index].bookID, progress: remote)
            try service.acceptBaseline(mappingID: pending[index].mappingID, progress: baseline)
            pending.remove(at: index)
        }
        checkpoint()
        scheduleIfNeeded()
    }
}
