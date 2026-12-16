import Foundation
import Observation
import SwiftData
import UIKit

@MainActor @Observable final class NativeTorrentStore {
    private(set) var jobs: [NativeTorrentJob] = []
    private(set) var maximumConcurrentDownloads: Int
    @ObservationIgnored private let defaults: UserDefaults
    private static let concurrencyKey = "native.torrents.maximumConcurrentDownloads.v1"
    func setMaximumConcurrentDownloads(_ value: Int) {
        maximumConcurrentDownloads = min(3, max(1, value))
        defaults.set(maximumConcurrentDownloads, forKey: Self.concurrencyKey)
        kick()
    }
    @ObservationIgnored private var payloadOwners: [String: UUID] = [:]
    @ObservationIgnored private var automaticLocalFinalizationID: String?
    private var occupiedPayloadIDs: Set<String> {
        var ids = Set(payloadOwners.keys)
        ids.formUnion(jobs.filter { [.downloading, .checking, .saving].contains($0.state) }.map(\.id))
        if let automaticLocalFinalizationID { ids.insert(automaticLocalFinalizationID) }
        return ids
    }
    private(set) var checkingSavedPieceIDs: Set<String> = []
    private(set) var localProcessingStages: [String: String] = [:]
    func localProcessingStage(id: String) -> String? {
        guard let job = jobs.first(where: { $0.id == id }), [.checking, .saving].contains(job.state),
              !checkingSavedPieceIDs.contains(id) else { return nil }
        return localProcessingStages[id]
    }
    private(set) var discoveryStatuses: [String: NativeTorrentDiscoveryStatus] = [:]
    private(set) var errorMessage: String?
    var onReady: ((String) -> Void)?
    let root: URL
    let networkPolicy: DownloadNetworkPolicy
    @ObservationIgnored private let savedVerifier: any NativeTorrentSavedVerifying
    @ObservationIgnored private var automaticFinalizationCandidates: Set<String> = []
    @ObservationIgnored private var automaticLocalFinalization: Task<Void, Never>?
    @ObservationIgnored private var localFinalizations: [String: Task<Void, Error>] = [:]
    @ObservationIgnored private let storageChecker: any NativeTorrentStorageChecking
    @ObservationIgnored private let attachmentIsBusy: @MainActor () -> Bool
    let continuation: DownloadContinuation?
    private struct WaitingAdmission { let token: DownloadContinuationToken; let generation: UUID }
    @ObservationIgnored private var suspendedActiveIntents: [String: UUID] = [:]
    @ObservationIgnored private var foregroundPriorityID: String?
    @ObservationIgnored private var waitingAdmissions: [String: WaitingAdmission] = [:]
    @ObservationIgnored private var admissions: [String: DownloadContinuationToken] = [:]
    @ObservationIgnored private let library: LibraryStore
    @ObservationIgnored private let engineFactory: @Sendable () -> any NativeTorrentEngineProtocol
    @ObservationIgnored private var engines: [String: any NativeTorrentEngineProtocol] = [:]
    @ObservationIgnored private var work: [String: Task<Void, Never>] = [:]
    @ObservationIgnored private var stopping: [String: Task<Void, Never>] = [:]
    @ObservationIgnored private var available = true
    @ObservationIgnored private var lastSave = Date.distantPast
    @ObservationIgnored private var transferTiming: [String: DownloadRemainingTimeEstimator] = [:]
    private let isForeground: @MainActor () -> Bool
    private let progressClock: () -> TimeInterval
    @ObservationIgnored private var networkObserver: UUID?
    @ObservationIgnored private var activationObserver: NSObjectProtocol?
    @ObservationIgnored private var suspensionObserver: NSObjectProtocol?

    init(library: LibraryStore, defaults: UserDefaults, rootURL: URL? = nil, observeSuspension: Bool = true, continuation: DownloadContinuation? = nil, networkPolicy: DownloadNetworkPolicy? = nil,
         storageChecker: any NativeTorrentStorageChecking = NativeTorrentStorageChecker(),
         savedVerifier: any NativeTorrentSavedVerifying = NativeTorrentSavedVerifier(),
         attachmentIsBusy: (@MainActor () -> Bool)? = nil,
         isForeground: (@MainActor () -> Bool)? = nil,
         progressClock: @escaping () -> TimeInterval = { ProcessInfo.processInfo.systemUptime },
         engineFactory: @escaping @Sendable () -> any NativeTorrentEngineProtocol) {
        self.defaults = defaults
        self.maximumConcurrentDownloads = defaults.object(forKey: Self.concurrencyKey) == nil ? 2 : min(3, max(1, defaults.integer(forKey: Self.concurrencyKey)))
        self.savedVerifier = savedVerifier
        self.attachmentIsBusy = attachmentIsBusy ?? { library.isImporting }
        self.isForeground = isForeground ?? { !observeSuspension || UIApplication.shared.applicationState == .active }
        self.library = library; self.engineFactory = engineFactory; self.progressClock = progressClock
        self.networkPolicy = networkPolicy ?? DownloadNetworkPolicy(library: library); self.storageChecker = storageChecker
        self.continuation = continuation ?? (observeSuspension ? DownloadContinuation(allowQueuedAdmission: true) : nil)
        let key = "native.torrents.scope.v1", saved = defaults.string(forKey: "native.torrents.scope.v1")
        let scope = saved.flatMap(UUID.init(uuidString:)) ?? UUID()
        root = (rootURL ?? URL.applicationSupportDirectory.appending(path: "NativeTorrents", directoryHint: .isDirectory)
            .appending(path: scope.uuidString, directoryHint: .isDirectory)).standardizedFileURL.resolvingSymlinksInPath()
        do {
            guard saved == nil || UUID(uuidString: saved!) != nil else { throw NativeTorrentError.storage }
            if saved == nil { defaults.set(scope.uuidString, forKey: key) }
            try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true, attributes: [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication])
            try FileManager.default.setAttributes([.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication], ofItemAtPath: root.path)
            let ledger = root.appending(path: "jobs.json")
            if FileManager.default.fileExists(atPath: ledger.path) {
                let data = try Data(contentsOf: ledger)
                guard data.count <= 32 * 1024 * 1024 else { throw NativeTorrentError.storage }
                jobs = try JSONDecoder().decode([NativeTorrentJob].self, from: data)
                guard jobs.count <= 100, Set(jobs.map(\.id)).count == jobs.count else { throw NativeTorrentError.storage }
                for index in jobs.indices {
                    guard UUID(uuidString: jobs[index].id) != nil, try NativeTorrentMagnet.infoHash(jobs[index].magnet) == jobs[index].infoHash else { throw NativeTorrentError.invalidMetadata }
                    if let metadata = jobs[index].metadata { try validate(metadata, expectedHash: jobs[index].infoHash) }
                    guard jobs[index].selectedIndices.isSubset(of: Set(jobs[index].metadata?.files.map(\.index) ?? [])) else { throw NativeTorrentError.invalidMetadata }
                    if jobs[index].state.isActive || jobs[index].state == .queued || jobs[index].pauseReason == .waitingForBackground {
                        jobs[index].generation = UUID(); jobs[index].state = .paused
                        jobs[index].pauseReason = .interrupted; jobs[index].errorMessage = NativeTorrentPauseReason.interrupted.message
                    }
                }
                try persist()
                for job in jobs where job.state == .ready {
                    Task { @MainActor [weak self] in await self?.cleanupReadyPayload(id: job.id) }
                }
            }
        } catch { available = false; jobs = []; errorMessage = "Native torrents could not open. Existing records and files were kept." }
        self.networkObserver = self.networkPolicy.observeBlockedChange { [weak self] in self?.enforceNetworkPolicy() }
        self.continuation?.onAsyncExpiration = { [weak self] id, token in
            guard let self, self.admissions[id] == token else { return }
            self.pause(id: id, reason: .backgroundTaskEnded)
            await self.stopping[id]?.value
        }
        self.continuation?.onSubmissionFailure = { [weak self] id, token in self?.submissionFailed(id: id, token: token) }
        self.continuation?.onAdmission = { [weak self] id in self?.resumeWaitingAdmission(id: id) }
        if observeSuspension {
            activationObserver = NotificationCenter.default.addObserver(forName: UIApplication.didBecomeActiveNotification, object: nil, queue: .main) { [weak self] _ in
                Task { @MainActor [weak self] in self?.handleForegroundReturn() }
            }
            suspensionObserver = NotificationCenter.default.addObserver(forName: UIApplication.didEnterBackgroundNotification, object: nil, queue: .main) { [weak self] _ in
                Task { @MainActor [weak self] in
                    guard let self else { return }
                    self.handleSuspension()
                }
            }
        }
        Task { @MainActor [weak self] in self?.enqueueAutomaticLocalFinalizations() }
    }
    deinit {
        if let activationObserver { NotificationCenter.default.removeObserver(activationObserver) }
        if let suspensionObserver { NotificationCenter.default.removeObserver(suspensionObserver) }
        if let token = networkObserver { let policy = networkPolicy; Task { @MainActor in policy.removeObserver(token) } }
    }
    func estimatedRemainingSeconds(id: String) -> Int? {
        guard let job = jobs.first(where: { $0.id == id }), job.state == .downloading, job.selectedBytes > 0 else { return nil }
        return transferTiming[id]?.remainingSeconds
    }
    /// A hash identifies a payload, not the book the listener chose to save it to.
    /// A finished job relinquishes the hash only after a verified detach. A missing
    /// file on disk never authorizes a replacement or a second attachment.
    private func retainedJob(infoHash: String, excluding id: String? = nil) -> NativeTorrentJob? {
        let hash = infoHash.lowercased()
        return jobs.first { job in
            guard job.id != id, job.infoHash == hash, job.state != .cancelled,
                  let book = record(for: job) else { return false }
            return job.state != .ready || !book.canReceiveNewAudio
        }
    }
    func existingJob(infoHash: String) -> NativeTorrentJob? {
        guard let job = retainedJob(infoHash: infoHash), validBook(job),
              job.state != .ready || attachedBook(for: job) != nil else { return nil }
        return job
    }
    /// Check before creating a local placeholder or promoting a source result.
    func reusableJob(infoHash: String, targetBookID: String?, acquisitionBook: SourceBook?) throws -> NativeTorrentJob? {
        guard let job = retainedJob(infoHash: infoHash) else { return nil }
        guard let book = record(for: job), validBook(job),
              targetBookID.map({ $0 == job.bookID }) ?? (acquisitionBook != nil) else {
            throw NativeTorrentError.conflictingDestination
        }
        if let offer = acquisitionBook {
            guard job.acquisitionBook?.recordingID == offer.recordingID, book.matchesTorrentOffer(offer) else {
                throw NativeTorrentError.conflictingDestination
            }
        }
        guard job.state != .ready || attachedBook(for: job) != nil else { throw NativeTorrentError.audioAlreadyAttached }
        return job
    }
    @discardableResult
    func startManual(book: LibraryBook?, title: String, magnet: String) async throws -> String {
        try Task.checkCancellation()
        guard available else { throw NativeTorrentError.storage }
        let hash = try NativeTorrentMagnet.infoHash(magnet)
        if let book {
            guard library.books.contains(where: { $0.persistentModelID == book.persistentModelID }) else { throw NativeTorrentError.staleBook }
            return try await start(bookID: book.id, title: book.title, magnet: magnet, awaitMetadata: false)
        }
        // Without a selected destination an existing job is a conflict. Never
        // create an empty book just to find out that the hash was already taken.
        _ = try reusableJob(infoHash: hash, targetBookID: nil, acquisitionBook: nil)
        guard jobs.count < 100 else { throw NativeTorrentError.storage }
        let target = try library.createLocalBook(title: title)
        do {
            return try await start(bookID: target.id, title: target.title, magnet: magnet, awaitMetadata: false)
        } catch {
            if !jobs.contains(where: { $0.libraryRecordID == target.persistentModelID }),
               library.books.contains(where: { $0.persistentModelID == target.persistentModelID }), target.canReceiveNewAudio {
                try library.remove(target, deleteAudio: false)
            }
            throw error
        }
    }
    @discardableResult
    func start(bookID: String, title: String, magnet: String, awaitMetadata: Bool = true, acquisitionBook: SourceBook? = nil) async throws -> String {
        try Task.checkCancellation()
        guard available else { throw NativeTorrentError.storage }
        let hash = try NativeTorrentMagnet.infoHash(magnet)
        guard let book = library.books.first(where: { $0.id == bookID }) else { throw NativeTorrentError.staleBook }
        if let existing = try reusableJob(infoHash: hash, targetBookID: bookID, acquisitionBook: acquisitionBook) { return existing.id }
        if let acquisitionBook, !book.matchesTorrentOffer(acquisitionBook) { throw NativeTorrentError.staleBook }
        guard jobs.count < 100 else { throw NativeTorrentError.storage }
        let id = UUID().uuidString
        jobs.insert(NativeTorrentJob(id: id, bookID: bookID, libraryRecordID: book.persistentModelID, title: title,
            createdAt: Date(), magnet: magnet, infoHash: hash, generation: UUID(), state: .paused, metadata: nil, errorMessage: nil), at: 0)
        jobs[0].acquisitionBook = acquisitionBook?.torrentRecording
        jobs[0].targetRecordingID = book.sourceSeed.recordingID
        do { try persist() } catch { jobs.removeAll { $0.id == id }; throw error }
        await resume(id: id, awaitMetadata: awaitMetadata)
        return id
    }
    func select(id: String, fileIndices: Set<Int>) async throws {
        guard let index = index(id), jobs[index].state == .choosing, let metadata = jobs[index].metadata,
              validBook(jobs[index]), !fileIndices.isEmpty,
              fileIndices.isSubset(of: Set(metadata.files.filter { $0.isAudio && $0.bytes > 0 }.map(\.index))) else { throw NativeTorrentError.invalidMetadata }
        guard canReceiveAudio(for: jobs[index]) else { throw NativeTorrentError.audioAlreadyAttached }
        let generation = jobs[index].generation
        let bytes = metadata.files.filter { fileIndices.contains($0.index) }.reduce(Int64(0)) { $0 + $1.bytes }
        try await storageChecker.check(selectedBytes: bytes, stagingRoot: root, audioRoot: library.audioRoot, attachmentOnly: false)
        guard current(id, generation: generation), let index = self.index(id), jobs[index].state == .choosing else { throw NativeTorrentError.cancelled }
        guard canReceiveAudio(for: jobs[index]) else { throw NativeTorrentError.audioAlreadyAttached }
        let previous = jobs[index]
        jobs[index].selectedIndices = fileIndices
        jobs[index].selectedBytes = metadata.files.filter { fileIndices.contains($0.index) }.reduce(0) { $0 + $1.bytes }
        jobs[index].selectedCompletedBytes = 0; jobs[index].verifiedPayloadComplete = nil; jobs[index].state = .queued; jobs[index].errorMessage = nil
        do { try persist() } catch { jobs[index] = previous; throw error }
        if networkPolicy.blockReason != nil { pauseForNetwork(id: id); return }
        kick()
    }
    func canFinalizeLocally(id: String) -> Bool {
        guard let job = jobs.first(where: { $0.id == id }), validBook(job),
              [.paused, .failed, .ready, .queued].contains(job.state), job.metadata != nil,
              !job.selectedIndices.isEmpty, job.selectedBytes > 0 else { return false }
        if job.state == .ready {
            guard canReceiveAudio(for: job), FileManager.default.fileExists(atPath: root.appending(path: id + "/Payload").path) else { return false }
        }
        return job.selectedCompletedBytes == job.selectedBytes
    }
    func willAutomaticallyFinalize(id: String) -> Bool {
        guard let job = jobs.first(where: { $0.id == id }) else { return false }
        if job.state == .queued { return canFinalizeLocally(id: id) }
        guard job.state == .paused, let reason = job.pauseReason, [.backgroundTaskEnded, .backgroundUnavailable, .interrupted].contains(reason) else { return false }
        return canFinalizeLocally(id: id)
    }
    func shouldOfferManualFinalization(id: String) -> Bool { canFinalizeLocally(id: id) && !willAutomaticallyFinalize(id: id) }
    @discardableResult private func enqueueAutomaticLocalFinalizations() -> Bool {
        guard isForeground() else { return false }
        automaticFinalizationCandidates.formUnion(jobs.filter { willAutomaticallyFinalize(id: $0.id) }.map(\.id))
        return startAutomaticLocalFinalizationIfNeeded()
    }
    @discardableResult private func startAutomaticLocalFinalizationIfNeeded() -> Bool {
        if automaticLocalFinalization != nil { return true }
        // A complete queued transfer is already user-authorized local work, even
        // when a recovery transition queued it after the last foreground event.
        automaticFinalizationCandidates.formUnion(jobs.filter { $0.state == .queued && willAutomaticallyFinalize(id: $0.id) }.map(\.id))
        guard isForeground(), occupiedPayloadIDs.count < maximumConcurrentDownloads,
              let job = jobs.filter({ automaticFinalizationCandidates.contains($0.id) && willAutomaticallyFinalize(id: $0.id) }).min(by: { $0.createdAt < $1.createdAt }) else { return false }
        automaticFinalizationCandidates.remove(job.id)
        automaticLocalFinalizationID = job.id
        automaticLocalFinalization = Task { @MainActor [weak self] in
            guard let self else { return }
            guard self.isForeground() else { self.automaticLocalFinalization = nil; self.automaticLocalFinalizationID = nil; return }
            do { try await self.finalizeLocally(id: job.id, requestContinuation: false) } catch { /* Durable failed state requires explicit retry. */ }
            self.automaticLocalFinalization = nil; self.automaticLocalFinalizationID = nil; self.kick()
        }
        return true
    }
    func finalizeLocally(id: String) async throws { try await finalizeLocally(id: id, requestContinuation: true) }
    private func finalizeLocally(id: String, requestContinuation: Bool) async throws {
        guard canFinalizeLocally(id: id), localFinalizations[id] == nil, let original = jobs.first(where: { $0.id == id }) else { throw NativeTorrentError.invalidMetadata }
        await stopping[id]?.value
        guard current(id, generation: original.generation), canFinalizeLocally(id: id), let index = index(id) else { throw NativeTorrentError.staleBook }
        waitingAdmissions[id] = nil; suspendedActiveIntents[id] = nil; automaticFinalizationCandidates.remove(id)
        if foregroundPriorityID == id { foregroundPriorityID = nil }
        stopping[id] = nil
        let generation = UUID(); jobs[index].generation = generation; jobs[index].state = .checking
        jobs[index].pauseReason = nil; jobs[index].errorMessage = nil
        if requestContinuation && isForeground() { admit(id: id) }
        let admission = admissions[id]
        try persist()
        let task = Task { @MainActor in try await self.attachSavedPayload(id: id, generation: generation) }
        localFinalizations[id] = task
        do {
            try await task.value
            if current(id, generation: generation) { await cleanupReadyPayload(id: id) }
            finishAdmission(id: id, token: admission, success: true)
            if jobs.first(where: { $0.id == id })?.generation == generation { localFinalizations[id] = nil }
            kick()
        } catch {
            if current(id, generation: generation) { fail(id, error) }
            finishAdmission(id: id, token: admission, success: false)
            if jobs.first(where: { $0.id == id })?.generation == generation { localFinalizations[id] = nil }
            kick()
            throw error
        }
    }
    func downloadAgain(id: String) async throws {
        guard let job = jobs.first(where: { $0.id == id }), validBook(job), !job.state.isActive,
              canReceiveAudio(for: job) else { throw NativeTorrentError.invalidMetadata }
        await stopping[id]?.value
        guard current(id, generation: job.generation), let index = index(id), canReceiveAudio(for: jobs[index]) else { throw NativeTorrentError.staleBook }
        jobs[index].generation = UUID(); jobs[index].state = .paused
        jobs[index].savedAudioDirectory = nil
        jobs[index].verifiedPayloadComplete = nil; jobs[index].selectedCompletedBytes = 0; jobs[index].errorMessage = nil
        try persist(); await resume(id: id)
    }
    private func localPhase(id: String, title: String, completed: Int64) {
        localProcessingStages[id] = title
        guard let job = jobs.first(where: { $0.id == id }), let token = admissions[id] else { return }
        let budget = NativeTorrentWorkBudget(selectedBytes: job.selectedBytes)
        continuation?.update(id: id, title: job.title, subtitle: title, completed: budget.phaseCompleted(completed), total: budget.total, token: token)
    }
    private func attachSavedPayload(id: String, generation: UUID) async throws {
        guard current(id, generation: generation), let job = jobs.first(where: { $0.id == id }), let metadata = job.metadata else { throw NativeTorrentError.staleBook }
        if attachedBook(for: job) != nil {
            jobs[index(id)!].state = .ready; jobs[index(id)!].errorMessage = nil
            try persist(); localPhase(id: id, title: "Audio saved to Library", completed: 10000)
            finishAdmission(id: id, token: admissions[id], success: true)
            onReady?(job.bookID); return
        }
        guard canReceiveAudio(for: job) else { throw NativeTorrentError.audioAlreadyAttached }
        let directory = try jobDirectory(id), payload = directory.appending(path: "Payload")
        let selected = NativeTorrentOrdering.sorted(metadata.files.filter { job.selectedIndices.contains($0.index) })
        guard selected.count == job.selectedIndices.count,
              selected.reduce(Int64(0), { $0 + $1.bytes }) == job.selectedBytes else { throw NativeTorrentError.invalidMetadata }
        for file in selected {
            let url = try payloadURL(file.path, root: payload)
            guard let attributes = try? url.resourceValues(forKeys: [.isRegularFileKey, .fileSizeKey]), attributes.isRegularFile == true,
                  Int64(attributes.fileSize ?? -1) == file.bytes else { throw NativeTorrentSavedAudioError.unavailable }
        }
        localPhase(id: id, title: "Verifying saved pieces", completed: 8000)
        if job.verifiedPayloadComplete != true {
            try await savedVerifier.verify(metadata: metadata, magnet: job.magnet, directory: payload,
                resumeURL: directory.appending(path: "resume.bin"), selected: job.selectedIndices)
            try Task.checkCancellation(); guard current(id, generation: generation), let index = index(id) else { throw NativeTorrentError.staleBook }
            jobs[index].verifiedPayloadComplete = true; jobs[index].selectedCompletedBytes = job.selectedBytes; try persist()
        }
        jobs[index(id)!].state = .checking; transferTiming[id] = nil; checkingSavedPieceIDs.remove(id)
        var attachments: [DownloadedAudioFile] = []
        for (offset, file) in selected.enumerated() {
            let url = try payloadURL(file.path, root: payload)
            localPhase(id: id, title: "Checking audio playback (\(offset + 1) of \(selected.count))", completed: 8000 + Int64(offset * 1000 / selected.count))
            _ = try await DownloadAudioValidator.shared.validate(url, expectedBytes: file.bytes, mode: .hashVerifiedTorrent)
            try Task.checkCancellation(); guard current(id, generation: generation) else { throw NativeTorrentError.staleBook }
            attachments.append(DownloadedAudioFile(url: url, title: URL(fileURLWithPath: file.path).deletingPathExtension().lastPathComponent, filename: URL(fileURLWithPath: file.path).lastPathComponent))
            localPhase(id: id, title: "Validating downloaded audio", completed: 8000 + Int64((offset + 1) * 1000 / selected.count))
        }
        try await storageChecker.check(selectedBytes: job.selectedBytes, stagingRoot: root, audioRoot: library.audioRoot, attachmentOnly: true)
        try Task.checkCancellation(); guard current(id, generation: generation), let index = index(id) else { throw NativeTorrentError.staleBook }
        jobs[index].state = .saving; saveOrReport(); localPhase(id: id, title: "Saving audio to Library", completed: 9000)
        // Downloads may finish together, but the Library intentionally serializes
        // its import transaction. Wait for that resource without failing a transfer.
        while true {
            try Task.checkCancellation()
            guard current(id, generation: generation) else { throw NativeTorrentError.staleBook }
            if attachmentIsBusy() {
                localPhase(id: id, title: "Waiting to save audio to Library", completed: 9000)
                try await Task.sleep(for: .milliseconds(100))
                continue
            }
            do {
                guard canReceiveAudio(for: job) else { throw NativeTorrentError.audioAlreadyAttached }
                localPhase(id: id, title: "Saving audio to Library", completed: 9000)
                try await library.attachDownloadedAudio(attachments, to: job.bookID, acquisitionBook: job.acquisitionBook) { [weak self] in
                    guard let self else { return false }
                    return self.current(id, generation: generation) && self.canReceiveAudio(for: job)
                }
                break
            } catch LibraryError.importBusy {
                // Another import can claim the slot at an asynchronous call boundary.
                try await Task.sleep(for: .milliseconds(100))
            }
        }
        try Task.checkCancellation()
        guard current(id, generation: generation), let index = self.index(id),
              let directory = record(for: job)?.audioDirectory else { throw NativeTorrentError.staleBook }
        jobs[index].savedAudioDirectory = directory
        jobs[index].state = .ready; jobs[index].selectedCompletedBytes = job.selectedBytes; jobs[index].errorMessage = nil
        try persist(); localPhase(id: id, title: "Audio saved to Library", completed: 10000)
        // The task's promised work is durably complete. Finish on this actor turn,
        // before cleanup can suspend and a late expiration reports a false failure.
        finishAdmission(id: id, token: admissions[id], success: true)
        onReady?(job.bookID)
    }
    func pause(id: String, reason: NativeTorrentPauseReason = .manual) { stop(id: id, state: .paused, reason: reason) }
    func cancel(id: String) { stop(id: id, state: .cancelled) }
    func cancelForBook(_ bookID: String) { for job in jobs where job.bookID == bookID && job.state != .ready { cancel(id: job.id) } }
    func resume(id: String, awaitMetadata: Bool = true) async {
        guard !Task.isCancelled else { return }
        guard let index = index(id), !jobs[index].state.isActive, jobs[index].state != .ready else { return }
        let generation = jobs[index].generation
        await stopping[id]?.value
        guard !Task.isCancelled, let index = self.index(id), jobs[index].generation == generation else { return }
        guard validBook(jobs[index]) else { fail(id, NativeTorrentError.staleBook); return }
        if retainedJob(infoHash: jobs[index].infoHash, excluding: id) != nil {
            errorMessage = NativeTorrentError.conflictingDestination.localizedDescription
            return
        }
        if !jobs[index].selectedIndices.isEmpty && !canReceiveAudio(for: jobs[index]) && attachedBook(for: jobs[index]) == nil {
            fail(id, NativeTorrentError.audioAlreadyAttached)
            return
        }
        if canFinalizeLocally(id: id) {
            do { try await finalizeLocally(id: id) } catch { /* Failure is retained with explicit recovery/redownload actions. */ }
            return
        }
        if networkPolicy.blockReason != nil { pauseForNetwork(id: id); return }
        if !jobs[index].selectedIndices.isEmpty {
            do {
                try await storageChecker.check(selectedBytes: jobs[index].selectedBytes, stagingRoot: root, audioRoot: library.audioRoot, attachmentOnly: false)
            } catch {
                if current(id, generation: generation), let currentIndex = self.index(id) {
                    suspendedActiveIntents[id] = nil; if foregroundPriorityID == id { foregroundPriorityID = nil }
                    jobs[currentIndex].state = .paused; jobs[currentIndex].pauseReason = .storage; jobs[currentIndex].errorMessage = error.localizedDescription; saveOrReport()
                }
                return
            }
        }
        guard !Task.isCancelled, current(id, generation: generation), let index = self.index(id) else { return }
        if networkPolicy.blockReason != nil { pauseForNetwork(id: id); return }
        stopping[id] = nil
        suspendedActiveIntents[id] = nil
        if let waiting = waitingAdmissions.removeValue(forKey: id) { finishAdmission(id: id, token: waiting.token, success: false) }
        if jobs[index].metadata == nil {
            guard isForeground() || continuation?.isAdmitted(id: id) == true else {
                pause(id: id, reason: .backgroundUnavailable); return
            }
            admit(id: id)
        }
        if jobs[index].metadata == nil { await loadMetadata(id: id, awaitMetadata: awaitMetadata) }
        else if jobs[index].selectedIndices.isEmpty { jobs[index].state = .choosing; saveOrReport() }
        else { jobs[index].state = .queued; jobs[index].pauseReason = nil; jobs[index].errorMessage = nil; saveOrReport(); kick() }
    }
    func remove(id: String) async throws {
        stop(id: id, state: .cancelled)
        await stopping[id]?.value
        guard index(id) != nil else { return }
        let directory = try jobDirectory(id)
        try FileManager.default.removeItem(at: directory)
        jobs.removeAll { $0.id == id }; stopping[id] = nil; try persist(); kick()
    }
    private func loadMetadata(id: String, awaitMetadata: Bool = true) async {
        guard !Task.isCancelled else { return }
        guard let index = index(id), validBook(jobs[index]) else { return }
        if networkPolicy.blockReason != nil { pauseForNetwork(id: id); return }
        let generation = UUID(); jobs[index].generation = generation; jobs[index].state = .metadata; jobs[index].pauseReason = nil; jobs[index].errorMessage = nil
        discoveryStatuses[id] = nil
        let job = jobs[index], engine = engineFactory(), admission = admissions[id]; engines[id] = engine
        do { try persist() } catch { fail(id, NativeTorrentError.storage); engines[id] = nil; finishAdmission(id: id, token: admission, success: false); return }
        let task = Task { @MainActor [weak self] in
            guard let self else { return }
            let diagnostics = Task { @MainActor [weak self] in
                guard let reporter = engine as? any NativeTorrentDiscoveryReporting else { return }
                while !Task.isCancelled {
                    guard let self, self.current(id, generation: generation), self.jobs.first(where: { $0.id == id })?.state == .metadata else { return }
                    if let status = await reporter.discoveryStatus(), self.current(id, generation: generation) {
                        self.discoveryStatuses[id] = status
                    }
                    do { try await Task.sleep(for: .seconds(1)) } catch { return }
                }
            }
            defer { diagnostics.cancel() }
            do {
                let metadata = try await engine.fetchMetadata(magnet: job.magnet, directory: self.jobDirectory(id), timeoutSeconds: 90)
                try Task.checkCancellation()
                guard self.current(id, generation: generation) else { throw CancellationError() }
                try self.validate(metadata, expectedHash: job.infoHash)
                let current = self.index(id)!
                self.jobs[current].metadata = metadata; self.jobs[current].totalBytes = metadata.totalBytes; self.jobs[current].state = .choosing
                try self.persist()
            } catch {
                if self.current(id, generation: generation) { self.fail(id, error) }
                else if self.jobs.first(where: { $0.id == id })?.generation == generation { self.fail(id, NativeTorrentError.staleBook) }
            }
            await engine.cancel()
            self.finishAdmission(id: id, token: admission, success: self.jobs.first(where: { $0.id == id })?.state == .choosing)
            if self.jobs.first(where: { $0.id == id })?.generation == generation { self.engines[id] = nil; self.work[id] = nil }
        }
        work[id] = task
        // Source handoff exposes the persisted job immediately. Its existing store-owned
        // task remains cancellable from the transfer detail, independent of the source view.
        if awaitMetadata {
            await withTaskCancellationHandler { await task.value } onCancel: { task.cancel() }
        }
    }
    private func kick() {
        guard occupiedPayloadIDs.count < maximumConcurrentDownloads else { return }
        // Disk-only completion must not wait for unrelated network admission/policy.
        _ = startAutomaticLocalFinalizationIfNeeded()
        guard occupiedPayloadIDs.count < maximumConcurrentDownloads else { return }
        if networkPolicy.blockReason != nil { enforceNetworkPolicy(); return }
        let queued = jobs.filter {
            $0.state == .queued && payloadOwners[$0.id] == nil && waitingAdmissions[$0.id] == nil
                && $0.id != automaticLocalFinalizationID
                && (isForeground() || continuation?.isAdmitted(id: $0.id) == true)
        }
        let next: NativeTorrentJob?
        if let priority = foregroundPriorityID {
            // Preserve recovery priority while the interrupted active job joins its
            // writer and checks storage. A later queued book cannot overtake it.
            if let preferred = queued.first(where: { $0.id == priority }) { next = preferred }
            else if suspendedActiveIntents[priority] != nil || waitingAdmissions[priority] != nil { return }
            else { foregroundPriorityID = nil; next = queued.min(by: { $0.createdAt < $1.createdAt }) }
        } else { next = queued.min(by: { $0.createdAt < $1.createdAt }) }
        guard let job = next else { return }
        guard validBook(job) else { fail(job.id, NativeTorrentError.staleBook); kick(); return }
        guard canReceiveAudio(for: job) else { fail(job.id, NativeTorrentError.audioAlreadyAttached); kick(); return }
        // Queued user intent is not a running task: request one system slot only
        // when the bounded queue can actually start this payload engine.
        if !isForeground() && continuation?.isAdmitted(id: job.id) != true { return }
        if admissions[job.id] == nil { admit(id: job.id) }
        if foregroundPriorityID == job.id { foregroundPriorityID = nil }
        let id = job.id, generation = UUID(), engine = engineFactory(), admission = admissions[job.id]
        let index = self.index(id)!
        transferTiming[id] = DownloadRemainingTimeEstimator(clock: progressClock)
        jobs[index].generation = generation; jobs[index].state = .downloading; jobs[index].pauseReason = nil; engines[id] = engine
        payloadOwners[id] = generation
        do { try persist() } catch { fail(id, NativeTorrentError.storage); engines[id] = nil; payloadOwners[id] = nil; finishAdmission(id: id, token: admission, success: false); return }
        work[id] = Task { @MainActor [weak self] in
            guard let self else { return }
            do {
                guard let metadata = job.metadata else { throw NativeTorrentError.invalidMetadata }
                try await self.storageChecker.check(selectedBytes: job.selectedBytes, stagingRoot: self.root, audioRoot: self.library.audioRoot, attachmentOnly: false)
                guard self.current(id, generation: generation) else { throw CancellationError() }
                if self.networkPolicy.blockReason != nil { self.pauseForNetwork(id: id); throw CancellationError() }
                let directory = try self.jobDirectory(id), payload = directory.appending(path: "Payload", directoryHint: .isDirectory)
                guard payload.resolvingSymlinksInPath().pathComponents == payload.standardizedFileURL.pathComponents else { throw NativeTorrentError.unsafePath }
                try FileManager.default.createDirectory(at: payload, withIntermediateDirectories: true, attributes: [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication])
                try FileManager.default.setAttributes([.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication], ofItemAtPath: payload.path)
                // Upgrade only this validated private job's known existing files; never traverse other library data or follow symlinks.
                let protectionPaths = try metadata.files.map { try self.payloadURL($0.path, root: payload) }
                try await Task.detached(priority: .utility) {
                    for url in protectionPaths {
                        try Task.checkCancellation()
                        guard url.resolvingSymlinksInPath().pathComponents == url.pathComponents else { throw NativeTorrentError.unsafePath }
                        if FileManager.default.fileExists(atPath: url.path) {
                            try FileManager.default.setAttributes([.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication], ofItemAtPath: url.path)
                        }
                    }
                }.value
                try Task.checkCancellation()
                guard self.current(id, generation: generation) else { throw CancellationError() }
                guard self.canReceiveAudio(for: job) else { throw NativeTorrentError.audioAlreadyAttached }
                let selected = NativeTorrentOrdering.sorted(metadata.files.filter { job.selectedIndices.contains($0.index) })
                let result = try await engine.download(metadata: metadata, magnet: job.magnet, infoHash: job.infoHash, directory: payload,
                    resumeURL: directory.appending(path: "resume.bin"), selected: job.selectedIndices, generation: generation) { [weak self] progress in
                    Task { @MainActor [weak self] in self?.update(id, generation: generation, progress: progress) }
                }
                try Task.checkCancellation()
                guard self.current(id, generation: generation) else { throw CancellationError() }
                guard result.count == selected.count, Set(result.map(\.index)) == job.selectedIndices,
                      selected.allSatisfy({ result.contains($0) }) else { throw NativeTorrentError.invalidMetadata }
                // download() returns only after verified completion and a joined
                // native checkpoint. Persist authoritative proof before local work.
                self.jobs[self.index(id)!].selectedCompletedBytes = job.selectedBytes
                self.jobs[self.index(id)!].verifiedPayloadComplete = true
                try self.persist()
                try await self.attachSavedPayload(id: id, generation: generation)

            } catch {
                if self.current(id, generation: generation) {
                    if error is NativeTorrentStorageError, let index = self.index(id) {
                        self.jobs[index].state = .paused; self.jobs[index].pauseReason = .storage; self.jobs[index].errorMessage = error.localizedDescription; self.saveOrReport()
                    } else { self.fail(id, error) }
                } else if self.jobs.first(where: { $0.id == id })?.generation == generation { self.fail(id, NativeTorrentError.staleBook) }
            }
            await engine.cancel()
            if self.payloadOwners[id] == generation { self.payloadOwners[id] = nil }
            if self.jobs.first(where: { $0.id == id })?.generation == generation {
                await self.cleanupReadyPayload(id: id)
            }
            self.finishAdmission(id: id, token: admission, success: self.jobs.first(where: { $0.id == id })?.state == .ready)
            if self.jobs.first(where: { $0.id == id })?.generation == generation { self.engines[id] = nil; self.work[id] = nil }
            self.kick()
        }
        // Starting a job reserves its slot synchronously, so recursion can only
        // fill the remaining bounded slots; metadata never consumes this budget.
        kick()
    }
    private func stop(id: String, state: NativeTorrentState, reason: NativeTorrentPauseReason? = nil) {
        transferTiming[id] = nil
        waitingAdmissions[id] = nil; suspendedActiveIntents[id] = nil; automaticFinalizationCandidates.remove(id)
        if foregroundPriorityID == id { foregroundPriorityID = nil }
        guard let index = index(id), jobs[index].state != .ready else { return }
        checkingSavedPieceIDs.remove(id)
        jobs[index].generation = UUID(); jobs[index].state = state
        jobs[index].pauseReason = state == .paused ? (reason ?? .manual) : nil
        jobs[index].errorMessage = state == .paused ? jobs[index].pauseReason?.message : "Cancelled. Library audio and original files were kept."
        if reason == .backgroundUnavailable, let code = continuation?.failureCodes[id] {
            jobs[index].errorMessage = (jobs[index].errorMessage ?? "") + " Background scheduling error \(code)."
        }
        let local = localFinalizations.removeValue(forKey: id); local?.cancel()
        let oldWork = work.removeValue(forKey: id), oldEngine = engines.removeValue(forKey: id)
        oldWork?.cancel()
        let priorStop = stopping[id]
        let admission = admissions[id]
        stopping[id] = Task { @MainActor [weak self] in
            await priorStop?.value; await oldEngine?.cancel(); await oldWork?.value; _ = try? await local?.value
            self?.finishAdmission(id: id, token: admission, success: false)
        }
        saveOrReport(); kick()
    }
    private func update(_ id: String, generation: UUID, progress: NativeTorrentProgress) {
        guard current(id, generation: generation), let index = index(id),
              jobs[index].state == .downloading || (jobs[index].state == .checking && checkingSavedPieceIDs.contains(id)) else { return }
        if networkPolicy.blockReason != nil { pauseForNetwork(id: id); return }
        jobs[index].downloadedBytes = max(jobs[index].downloadedBytes, max(0, progress.downloadedBytes))
        if progress.checkingSavedPieces {
            checkingSavedPieceIDs.insert(id); jobs[index].state = .checking
            transferTiming[id] = nil
            // Keep the last verified checkpoint visible as historical progress while
            // libtorrent rehashes it. Never present it as newly verified or received.
        } else {
            if checkingSavedPieceIDs.remove(id) != nil {
                jobs[index].state = .downloading
                transferTiming[id] = DownloadRemainingTimeEstimator(clock: progressClock)
            }
            // Recheck may discover damaged pieces. Its final actual count wins,
            // even when lower than the historical checkpoint.
            jobs[index].selectedCompletedBytes = min(jobs[index].selectedBytes, max(0, progress.selectedCompletedBytes))
            transferTiming[id]?.update(done: jobs[index].selectedCompletedBytes, total: jobs[index].selectedBytes)
        }
        if let token = admissions[id] {
            let received = jobs[index].downloadedBytes
            let verified = jobs[index].selectedCompletedBytes
            let receivedLabel = ByteCountFormatter.string(fromByteCount: received, countStyle: .file)
            let verifiedLabel = ByteCountFormatter.string(fromByteCount: verified, countStyle: .file)
            let budget = NativeTorrentWorkBudget(selectedBytes: jobs[index].selectedBytes)
            continuation?.update(id: id, title: jobs[index].title,
                subtitle: progress.checkingSavedPieces ? "Checking saved pieces" : "Received \(receivedLabel) · verified \(verifiedLabel)",
                // Determinate wanted-byte progress includes partial blocks. Keep
                // selected-file hash verification separate in the app interface.
                completed: budget.networkCompleted(done: progress.checkingSavedPieces ? verified : progress.systemProgress.completed,
                    total: progress.checkingSavedPieces ? max(1, jobs[index].selectedBytes) : progress.systemProgress.total),
                total: budget.total, token: token)
        }
        if Date().timeIntervalSince(lastSave) >= 30 { saveOrReport() }
    }
    private func pauseForNetwork(id: String) {
        guard let reason = networkPolicy.blockReason, let index = index(id) else { return }
        // Stop first invalidates generation. Preserve local checking/saving operations.
        guard [.metadata, .choosing, .queued, .downloading, .paused].contains(jobs[index].state) || checkingSavedPieceIDs.contains(id) || waitingAdmissions[id] != nil else { return }
        stop(id: id, state: .paused, reason: .network)
        if let index = self.index(id) { jobs[index].errorMessage = reason; saveOrReport() }
    }
    private func enforceNetworkPolicy() {
        guard networkPolicy.blockReason != nil else { return } // Allowance never auto-resumes.
        for job in jobs where [.metadata, .queued, .downloading].contains(job.state) || checkingSavedPieceIDs.contains(job.id) || waitingAdmissions[job.id] != nil || suspendedActiveIntents[job.id] != nil {
            if job.state == .queued && canFinalizeLocally(id: job.id) { continue }
            pauseForNetwork(id: job.id)
        }
    }
    func handleSuspension() {
        for job in jobs where job.state.isActive || job.state == .queued {
            let id = job.id, generation = job.generation, token = admissions[job.id]
            if job.state == .queued && token == nil { continue } // No running engine/claim to checkpoint.
            guard let continuation else {
                let lease = NativeTorrentCleanupLease(); pauseForUnavailableBackground(id: id, generation: generation)
                let stop = stopping[id]
                Task { @MainActor in await stop?.value; lease.end() }
                continue
            }
            Task { @MainActor [weak self] in
                guard let self else { return }
                await continuation.settleForBackground(id: id, token: token, isCurrent: { [weak self] in
                    guard let self, let current = self.jobs.first(where: { $0.id == id }) else { return false }
                    return current.generation == generation && (current.state.isActive || current.state == .queued)
                }, waitForAdmission: { [weak self] in
                    await self?.checkpointForQueuedAdmission(id: id, generation: generation, token: token)
                }, pauseAndCheckpoint: { [weak self] in
                    guard let self else { return }
                    self.pauseForUnavailableBackground(id: id, generation: generation)
                    await self.stopping[id]?.value
                })
            }
        }
    }
    func handleForegroundReturn() {
        guard isForeground() else { return }
        _ = enqueueAutomaticLocalFinalizations()
        // Only in-process background-waiting intent can recover automatically.
        // Explicit pauses, system/user expiration and cold ledger records never enter here.
        for id in Array(waitingAdmissions.keys) { resumeWaitingAdmission(id: id) }
        let suspended = jobs.filter { suspendedActiveIntents[$0.id] == $0.generation }.sorted { $0.createdAt < $1.createdAt }
        for job in suspended {
            guard work[job.id] == nil else { continue }
            if !job.selectedIndices.isEmpty && foregroundPriorityID == nil { foregroundPriorityID = job.id }
            resumeSuspendedActive(id: job.id, generation: job.generation)
        }
        kick()
    }
    private func submissionFailed(id: String, token: DownloadContinuationToken) {
        guard let continuation, admissions[id] == token,
              continuation.isCurrent(id: id, token: token), !continuation.isAdmitted(id: id),
              let index = index(id), validBook(jobs[index]) else { return }
        if let waiting = waitingAdmissions[id], waiting.token == token,
           current(id, generation: waiting.generation), jobs[index].pauseReason == .waitingForBackground {
            // The rejected claim no longer exists, but its already-started checkpoint
            // must still join before foreground recovery can use these files.
            waitingAdmissions[id] = nil
            work.removeValue(forKey: id)?.cancel()
            jobs[index].pauseReason = .backgroundUnavailable
            jobs[index].errorMessage = NativeTorrentPauseReason.backgroundUnavailable.message
            if let code = continuation.failureCodes[id] { jobs[index].errorMessage = NativeTorrentPauseReason.backgroundUnavailable.message + " Background scheduling error \(code)." }
            suspendedActiveIntents[id] = waiting.generation
            finishAdmission(id: id, token: token, success: false)
            saveOrReport()
            if isForeground() { handleForegroundReturn() }
        } else if !isForeground(), jobs[index].state.isActive {
            // Failure before settlement starts takes the ordinary durable suspension
            // path. A foreground rejection does not interrupt foreground networking.
            pauseForUnavailableBackground(id: id, generation: jobs[index].generation)
        }
    }
    private func pauseForUnavailableBackground(id: String, generation: UUID) {
        guard current(id, generation: generation), let index = index(id), jobs[index].state.isActive else { return }
        pause(id: id, reason: .backgroundUnavailable)
        guard let index = self.index(id) else { return }
        if automaticLocalFinalization == nil { suspendedActiveIntents[id] = jobs[index].generation }
    }
    private func resumeSuspendedActive(id: String, generation: UUID) {
        let checkpoint = stopping[id]
        work[id] = Task { @MainActor [weak self] in
            await checkpoint?.value
            guard let self else { return }
            defer {
                if self.suspendedActiveIntents[id] == generation, self.jobs.first(where: { $0.id == id })?.generation == generation { self.work[id] = nil }
            }
            guard !Task.isCancelled, self.isForeground(),
                  self.suspendedActiveIntents[id] == generation, self.current(id, generation: generation),
                  let index = self.index(id), self.jobs[index].state == .paused,
                  self.jobs[index].pauseReason == .backgroundUnavailable else { return }
            if self.networkPolicy.blockReason != nil { self.pauseForNetwork(id: id); return }
            self.work[id] = nil
            if self.canFinalizeLocally(id: id) { try? await self.finalizeLocally(id: id, requestContinuation: false) }
            else { await self.resume(id: id) }
        }
    }
    private func checkpointForQueuedAdmission(id: String, generation: UUID, token: DownloadContinuationToken?) async {
        guard let token, let continuation, continuation.allowsQueuedAdmission,
              continuation.isCurrent(id: id, token: token), admissions[id] == token,
              current(id, generation: generation), let index = index(id) else { return }
        let waitingGeneration = UUID()
        waitingAdmissions[id] = WaitingAdmission(token: token, generation: waitingGeneration)
        jobs[index].generation = waitingGeneration; jobs[index].state = .paused
        jobs[index].pauseReason = .waitingForBackground; jobs[index].errorMessage = NativeTorrentPauseReason.waitingForBackground.message
        checkingSavedPieceIDs.remove(id); transferTiming[id] = nil
        let oldWork = work.removeValue(forKey: id), oldEngine = engines.removeValue(forKey: id)
        oldWork?.cancel()
        let priorStop = stopping[id]
        let checkpoint = Task { @MainActor [weak self] in
            await priorStop?.value; await oldEngine?.cancel(); await oldWork?.value
            self?.resumeWaitingAdmission(id: id)
        }
        stopping[id] = checkpoint; saveOrReport()
        await checkpoint.value
    }
    private func resumeWaitingAdmission(id: String) {
        guard work[id] == nil else { return }
        guard let waiting = waitingAdmissions[id], let continuation,
              continuation.isCurrent(id: id, token: waiting.token), isForeground() || continuation.isAdmitted(id: id),
              admissions[id] == waiting.token, current(id, generation: waiting.generation),
              let index = index(id), jobs[index].pauseReason == .waitingForBackground else { return }
        // Admission can arrive before the writer has joined. The restart stays tracked
        // and revalidates both user intent and generation after that barrier.
        let checkpoint = stopping[id]
        work[id] = Task { @MainActor [weak self] in
            await checkpoint?.value
            guard let self, self.waitingAdmissions[id]?.token == waiting.token,
                  self.current(id, generation: waiting.generation), let index = self.index(id),
                  self.jobs[index].pauseReason == .waitingForBackground,
                  continuation.isCurrent(id: id, token: waiting.token) else { return }
            guard self.isForeground() || continuation.isAdmitted(id: id) else { self.work[id] = nil; return }
            if self.networkPolicy.blockReason != nil { self.pauseForNetwork(id: id); return }
            self.waitingAdmissions[id] = nil; self.stopping[id] = nil
            if self.isForeground() && !continuation.isAdmitted(id: id) {
                // An already admitted claim still represents this same user task.
                // Replacing it with failed completion would show a spurious system
                // failure while the download is continuing normally.
                self.finishAdmission(id: id, token: waiting.token, success: false)
                self.work[id] = nil
                await self.resume(id: id)
                return
            }
            self.jobs[index].pauseReason = nil; self.jobs[index].errorMessage = nil
            if self.jobs[index].metadata == nil { await self.loadMetadata(id: id) }
            else if self.jobs[index].selectedIndices.isEmpty {
                self.jobs[index].state = .choosing; self.saveOrReport()
                self.finishAdmission(id: id, token: waiting.token, success: true)
            } else { self.jobs[index].state = .queued; self.saveOrReport(); self.kick() }
        }
    }
    private func admit(id: String) {
        guard let job = jobs.first(where: { $0.id == id }), let continuation else { return }
        let token = continuation.beginWithToken(id: id, title: job.title)
        admissions[id] = token
        let findingMetadata = job.metadata == nil
        continuation.update(id: id, title: job.title,
            subtitle: findingMetadata ? "Finding Peers and File Information" : "Preparing Selected Audio",
            completed: 0, total: findingMetadata ? -1 : NativeTorrentWorkBudget(selectedBytes: job.selectedBytes).total, token: token)
    }
    private func finishAdmission(id: String, token: DownloadContinuationToken?, success: Bool) {
        guard let token else { return }
        if waitingAdmissions[id]?.token == token { return }
        continuation?.finish(id: id, success: success, token: token)
        if admissions[id] == token { admissions[id] = nil }
    }
    /// Only a durably completed job reaches this path, after its engine has joined.
    /// Retain the ledger/metadata for history; paused data is never eligible.
    private func cleanupReadyPayload(id: String) async {
        guard let job = jobs.first(where: { $0.id == id }), job.state == .ready,
              attachedBook(for: job) != nil else { return }
        let ownedRoot = root
        do {
            try await Task.detached(priority: .utility) {
                guard UUID(uuidString: id) != nil else { throw NativeTorrentError.unsafePath }
                let root = ownedRoot
                let directory = root.appending(path: id, directoryHint: .isDirectory).standardizedFileURL
                guard directory.pathComponents.starts(with: root.pathComponents),
                      directory.resolvingSymlinksInPath().pathComponents == directory.pathComponents else { throw NativeTorrentError.unsafePath }
                for name in ["Payload", "resume.bin", "resume.bin.tmp", "metadata.resume", "metadata.resume.tmp"] {
                    let owned = directory.appending(path: name).standardizedFileURL
                    guard owned.resolvingSymlinksInPath().pathComponents == owned.pathComponents else { throw NativeTorrentError.unsafePath }
                    if FileManager.default.fileExists(atPath: owned.path) { try FileManager.default.removeItem(at: owned) }
                }
            }.value
        } catch {
            guard jobs.contains(where: { $0.id == id && $0.state == .ready }) else { return }
            // The durable attachment is already safe; retry these exact paths on next launch.
            errorMessage = "The audio is ready, but temporary torrent files could not be removed. Cleanup will retry next launch."
        }
    }
    private func index(_ id: String) -> Int? { jobs.firstIndex { $0.id == id } }
    private func record(for job: NativeTorrentJob) -> LibraryBook? {
        library.books.first { $0.id == job.bookID && $0.persistentModelID == job.libraryRecordID }
    }
    private func validBook(_ job: NativeTorrentJob) -> Bool {
        guard let book = record(for: job) else { return false }
        if let identity = job.targetRecordingID { return book.sourceSeed.recordingID == identity }
        return job.acquisitionBook.map { book.matchesTorrentOffer($0) } ?? true
    }
    func canReceiveAudio(for job: NativeTorrentJob) -> Bool {
        guard let book = record(for: job), validBook(job), book.canReceiveNewAudio,
              retainedJob(infoHash: job.infoHash, excluding: job.id) == nil else { return false }
        return job.acquisitionBook.map { book.matchesTorrentOffer($0) } ?? true
    }
    /// List projections check ownership here without doing file I/O. Playback and
    /// staging cleanup also verify the referenced files via attachedBook(for:).
    func isCurrentTransfer(_ job: NativeTorrentJob) -> Bool {
        guard job.state != .cancelled, validBook(job), let book = record(for: job) else { return false }
        return job.state != .ready || ownsAttachment(job, book: book)
    }
    func attachedBook(for job: NativeTorrentJob) -> LibraryBook? {
        guard let book = record(for: job), validBook(job), ownsAttachment(job, book: book), library.hasAudio(book) else { return nil }
        return book
    }
    private func ownsAttachment(_ job: NativeTorrentJob, book: LibraryBook) -> Bool {
        if let directory = job.savedAudioDirectory {
            return book.audioDirectory == directory
        }
        // Old ledgers did not store an attachment directory. Only a durable Ready
        // entry with the complete, ordered original files can identify that audio.
        guard job.state == .ready, job.targetRecordingID == nil, let metadata = job.metadata else { return false }
        let files = NativeTorrentOrdering.sorted(metadata.files.filter { job.selectedIndices.contains($0.index) })
        let tracks = book.tracks
        guard !files.isEmpty, files.count == job.selectedIndices.count, tracks.count == files.count,
              zip(files, tracks).allSatisfy({ file, track in
                  !track.filename.isEmpty && track.originalFilename == URL(fileURLWithPath: file.path).lastPathComponent && track.sizeBytes == file.bytes
              }) else { return false }
        return true
    }
    private func current(_ id: String, generation: UUID) -> Bool { guard let index = index(id) else { return false }; return jobs[index].generation == generation && validBook(jobs[index]) }
    private func fail(_ id: String, _ error: Error) {
        automaticFinalizationCandidates.remove(id)
        suspendedActiveIntents[id] = nil
        if foregroundPriorityID == id { foregroundPriorityID = nil }
        checkingSavedPieceIDs.remove(id)
        transferTiming[id] = nil
        guard let index = index(id) else { return }
        jobs[index].state = .failed
        jobs[index].errorMessage = (error as? DownloadAudioValidationError)?.localizedDescription ?? (error as? NativeTorrentError)?.localizedDescription ?? (error as? NativeTorrentDiscoveryTimeout)?.localizedDescription ?? (error as? NativeTorrentBridgeFailure)?.localizedDescription ?? (error as? NativeTorrentSavedAudioError)?.localizedDescription ?? (error as? NativeTorrentSavedVerificationError)?.localizedDescription ?? "The torrent could not finish. Existing library audio was kept."
        saveOrReport()
    }
    private func validate(_ metadata: NativeTorrentMetadata, expectedHash: String) throws {
        guard metadata.infoHash.lowercased() == expectedHash, !metadata.torrentData.isEmpty, metadata.torrentData.count <= 16 * 1024 * 1024,
              !metadata.files.isEmpty, metadata.files.count <= 10_000, Set(metadata.files.map(\.index)).count == metadata.files.count,
              Set(metadata.files.map(\.path)).count == metadata.files.count, metadata.files.allSatisfy({ $0.index >= 0 && $0.index <= Int(Int32.max) && $0.bytes >= 0 && $0.bytes <= 17_179_869_184 }),
              metadata.totalBytes < Int64.max, metadata.peerHints.count <= 1024 else { throw NativeTorrentError.invalidMetadata }
        for file in metadata.files { try validatePath(file.path) }
    }
    private func validatePath(_ path: String) throws {
        let parts = path.split(separator: "/", omittingEmptySubsequences: false)
        guard !path.isEmpty, path.utf8.count <= 4096, !path.hasPrefix("/"), !path.contains("\\"),
              !path.unicodeScalars.contains(where: CharacterSet.controlCharacters.contains),
              !parts.contains(where: { $0.isEmpty || $0 == "." || $0 == ".." }),
              path.range(of: "^[A-Za-z]:", options: .regularExpression) == nil else { throw NativeTorrentError.unsafePath }
    }
    private func jobDirectory(_ id: String) throws -> URL {
        guard UUID(uuidString: id) != nil else { throw NativeTorrentError.unsafePath }
        let directory = root.appending(path: id, directoryHint: .isDirectory).standardizedFileURL
        guard directory.resolvingSymlinksInPath().pathComponents == directory.pathComponents else { throw NativeTorrentError.unsafePath }
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true, attributes: [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication])
        try FileManager.default.setAttributes([.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication], ofItemAtPath: directory.path)
        for name in ["resume.bin", "resume.bin.tmp", "metadata.resume", "metadata.resume.tmp"] {
            let file = directory.appending(path: name)
            guard file.resolvingSymlinksInPath().pathComponents == file.pathComponents else { throw NativeTorrentError.unsafePath }
            if FileManager.default.fileExists(atPath: file.path) {
                try FileManager.default.setAttributes([.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication], ofItemAtPath: file.path)
            }
        }
        return directory
    }
    private func payloadURL(_ path: String, root: URL) throws -> URL {
        try validatePath(path)
        let canonical = root.standardizedFileURL.resolvingSymlinksInPath(), file = root.appending(path: path).standardizedFileURL
        guard file.pathComponents.starts(with: canonical.pathComponents), file.resolvingSymlinksInPath().pathComponents == file.pathComponents else { throw NativeTorrentError.unsafePath }
        return file
    }
    private func persist() throws {
        guard available else { throw NativeTorrentError.storage }
        let data = try JSONEncoder().encode(jobs)
        guard data.count <= 32 * 1024 * 1024 else { throw NativeTorrentError.storage }
        try data.write(to: root.appending(path: "jobs.json"), options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication]); lastSave = Date()
    }
    private func saveOrReport() { do { try persist() } catch { errorMessage = "The torrent record could not be saved. Existing files were kept." } }
}

private enum NativeTorrentSavedAudioError: LocalizedError {
    case unavailable
    var errorDescription: String? { "Saved audio files are unavailable or incomplete. Download again to retrieve them. Existing library data was kept." }
}
