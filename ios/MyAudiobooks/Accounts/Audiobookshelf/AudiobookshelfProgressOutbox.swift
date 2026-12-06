import Foundation
import Observation

struct AudiobookshelfPendingProgress: Codable, Sendable, Identifiable {
    let id: UUID
    let mappingID: UUID
    let connectionID: UUID
    let userID: String
    let itemID: String
    let bookID: String
    let revision: String
    let startedAt: Date
    let startPosition: Double
    var sequence: UInt64
    var updatedAt: Date
    var position: Double
    var duration: Double
    var listened: Double
    var finished: Bool
    var baseline: AudiobookshelfRemoteProgress?
    var conflict: AudiobookshelfRemoteProgress?
    var uncertain: Bool = false
}
@MainActor @Observable final class AudiobookshelfProgressOutbox {
    private(set) var pending: [AudiobookshelfPendingProgress] = []
    private(set) var error: String?
    private(set) var syncing = false
    private let service: AudiobookshelfService
    private let file: URL
    private let device: UUID
    private var valid = true
    init(service: AudiobookshelfService, defaults: UserDefaults) {
        self.service = service; file = service.root.appending(path: "progress-outbox.json")
        device = defaults.string(forKey: "abs.device.id.v1").flatMap(UUID.init(uuidString:)) ?? UUID(); defaults.set(device.uuidString, forKey: "abs.device.id.v1")
        if FileManager.default.fileExists(atPath: file.path) {
            do { let data = try Data(contentsOf: file); guard data.count <= 4 * 1024 * 1024 else { throw AudiobookshelfError.invalidResponse }; pending = try JSONDecoder().decode([AudiobookshelfPendingProgress].self, from: data) }
            catch { valid = false; self.error = "Saved server progress could not be opened. Existing data was kept." }
        }
    }
    func record(bookID: String, trackIndex: Int, positionSeconds: Double, confirmedSeconds: Double, finished: Bool? = nil, now: Date = Date()) {
        guard valid, positionSeconds.isFinite, positionSeconds >= 0, confirmedSeconds.isFinite, confirmedSeconds >= 0, confirmedSeconds <= 15,
              let connection = service.connection,
              let mapping = service.mappings.first(where: { $0.bookID == bookID && $0.connectionID == connection.id && $0.userID == connection.userID }),
              mapping.tracks.indices.contains(trackIndex) else { return }
        let duration = mapping.tracks.map { $0.offset + $0.duration }.max() ?? 0
        let position = min(duration, mapping.tracks[trackIndex].offset + positionSeconds)
        if let i = pending.firstIndex(where: { $0.mappingID == mapping.id }) {
            guard pending[i].revision == mapping.revision, pending[i].sequence < UInt64.max else { error = "Server media changed. Refresh before synchronizing progress."; return }
            pending[i].position = position; pending[i].listened += confirmedSeconds; pending[i].updatedAt = now; pending[i].sequence += 1
            if let finished { pending[i].finished = finished }
        } else {
            pending.append(AudiobookshelfPendingProgress(id: UUID(), mappingID: mapping.id, connectionID: connection.id, userID: connection.userID,
                itemID: mapping.itemID, bookID: bookID, revision: mapping.revision, startedAt: now, startPosition: position,
                sequence: 1, updatedAt: now, position: position, duration: duration, listened: confirmedSeconds, finished: finished ?? false, baseline: mapping.baseline))
        }
        save()
    }
    func sync(activeBookID: String? = nil) async {
        guard valid, !syncing, let connection = service.connection, let client = service.client else { return }
        syncing = true; defer { syncing = false }; let generation = service.generation; error = nil
        for entry in pending where entry.connectionID == connection.id && entry.userID == connection.userID && entry.conflict == nil {
            do {
                try Task.checkCancellation()
                let remote = try await client.progress(itemID: entry.itemID)
                guard generation == service.generation else { throw AudiobookshelfError.staleAccount }
                guard let index = pending.firstIndex(where: { $0.id == entry.id }), pending[index].sequence == entry.sequence else { continue }
                let target = AudiobookshelfRemoteProgress(position: entry.position, duration: entry.duration, finished: entry.finished, updatedAt: nil)
                let alreadyAccepted = entry.uncertain && remote.map { abs($0.position - target.position) < 0.25 && $0.finished == target.finished } == true
                if !alreadyAccepted && remote != entry.baseline {
                    pending[index].conflict = remote ?? AudiobookshelfRemoteProgress(position: 0, duration: entry.duration, finished: false, updatedAt: nil)
                    save(); continue
                }
                pending[index].uncertain = true; save()
                guard valid else { return }
                if !alreadyAccepted { try await client.updateProgress(itemID: entry.itemID, progress: target) }
                let confirmed = try await client.progress(itemID: entry.itemID)
                guard generation == service.generation else { throw AudiobookshelfError.staleAccount }
                guard let confirmed, abs(confirmed.position - target.position) < 0.25, confirmed.finished == target.finished else { throw AudiobookshelfError.uncertainWrite }
                if entry.listened > 0 { try await client.localSession(id: entry.id, itemID: entry.itemID, position: entry.position, listened: entry.listened,
                    duration: entry.duration, started: entry.startedAt, updated: entry.updatedAt, deviceID: device, startPosition: entry.startPosition) }
                guard generation == service.generation else { throw AudiobookshelfError.staleAccount }
                try service.acceptBaseline(mappingID: entry.mappingID, progress: confirmed)
                if let i = pending.firstIndex(where: { $0.id == entry.id }) {
                    if pending[i].sequence == entry.sequence { pending.remove(at: i) }
                    else { pending[i].baseline = confirmed; pending[i].listened = max(0, pending[i].listened - entry.listened); pending[i].uncertain = false }
                }
                save()
            } catch is CancellationError { return }
            catch { self.error = service.safe(error); save(); return }
        }
    }
    /// Explicit idle refresh: never move an actively selected player's clock and
    /// never overwrite dirty phone intent. One batch is bounded to eight mappings.
    func refreshIdle(activeBookID: String? = nil) async {
        guard valid, !syncing, let connection = service.connection, let client = service.client else { return }
        syncing = true; defer { syncing = false }; let generation = service.generation
        let candidates = service.mappings.filter { $0.connectionID == connection.id && $0.userID == connection.userID && $0.bookID != activeBookID  }
        for mapping in candidates.prefix(8) {
            guard !pending.contains(where: { $0.mappingID == mapping.id }) else { continue }
            do {
                try Task.checkCancellation(); let remote = try await client.progress(itemID: mapping.itemID)
                guard generation == service.generation, !pending.contains(where: { $0.mappingID == mapping.id }) else { continue }
                if let remote { try service.applyServerProgress(bookID: mapping.bookID, progress: remote) }
                try service.acceptBaseline(mappingID: mapping.id, progress: remote)
            } catch is CancellationError { return }
            catch { self.error = service.safe(error); return }
        }
    }
    func refreshBeforePlayback(bookID: String) async {
        guard valid, !pending.contains(where: { $0.bookID == bookID }), let client = service.client,
              let connection = service.connection, let mapping = service.mappings.first(where: { $0.bookID == bookID && $0.connectionID == connection.id && $0.userID == connection.userID }) else { return }
        let generation = service.generation
        do {
            if mapping.tracks.isEmpty {
                let expanded = try await client.item(mapping.itemID)
                guard generation == service.generation else { return }
                try service.adoptExpandedMedia(expanded, bookID: bookID)
            }
            let remote = try await client.progress(itemID: mapping.itemID)
            guard generation == service.generation, !pending.contains(where: { $0.bookID == bookID }) else { return }
            if let remote { try service.applyServerProgress(bookID: bookID, progress: remote) }
            try service.acceptBaseline(mappingID: mapping.id, progress: remote)
        } catch { self.error = service.safe(error) }
    }
    func resolve(id: UUID, usePhone: Bool) throws {
        guard let index = pending.firstIndex(where: { $0.id == id }), let remote = pending[index].conflict else { return }
        if usePhone { pending[index].baseline = remote; pending[index].conflict = nil; pending[index].uncertain = false }
        else {
            try service.applyServerProgress(bookID: pending[index].bookID, progress: remote)
            try service.acceptBaseline(mappingID: pending[index].mappingID, progress: remote)
            pending.remove(at: index)
        }
        save()
    }
    private func save() { guard valid else { return }; do { try JSONEncoder().encode(pending).write(to: file, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication]) } catch { self.error = "Server progress could not be saved. No remote write should be retried until storage is available."; valid = false } }
}
