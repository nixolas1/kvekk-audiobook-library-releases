import Foundation
import Observation
import SwiftData

struct SoulseekJob: Codable, Identifiable, Sendable {
    let id: UUID
    let bookID: String
    let recordID: PersistentIdentifier
    let targetIdentity: String
    let accountID: String
    let title: String
    let offer: SoulseekOffer
    var generation = UUID()
    var state: DownloadState = .queued
    var index = 0
    var received: Int64 = 0
    var message: String?
    var savedDirectory: String?

    var valid: Bool {
        !bookID.isEmpty && !targetIdentity.isEmpty && !title.isEmpty &&
            accountID.range(of: #"^[a-f0-9]{32}$"#, options: .regularExpression) != nil &&
            offer.valid && offer.files.indices.contains(index) && (0...offer.bytes).contains(received)
    }
    @MainActor func target(in library: LibraryStore) -> LibraryBook? {
        library.books.first {
            $0.id == bookID && $0.persistentModelID == recordID &&
                AcquisitionStatusIndex.identity($0.sourceSeed) == targetIdentity
        }
    }
    @MainActor func playable(in library: LibraryStore) -> LibraryBook? {
        guard state == .ready, let book = target(in: library), let savedDirectory,
              book.audioDirectory == savedDirectory, library.hasAudio(book) else { return nil }
        return book
    }
}

@MainActor @Observable final class SoulseekTransferStore {
    private(set) var jobs: [SoulseekJob] = []
    private(set) var errorMessage: String?
    private(set) var bytesPerSecond: Int64?
    private(set) var queuePosition: UInt32?
    private(set) var activeID: UUID?
    private let library: LibraryStore
    private let policy: DownloadNetworkPolicy
    private let runner: SoulseekTransferRunner
    private let credentials: @MainActor () throws -> SoulseekCredentials
    private let ready: @MainActor (String) -> Void
    private var available = true
    private var lastSave = ContinuousClock.now
    private var removalGeneration: UUID
    @ObservationIgnored private var running: Task<Void, Never>?
    @ObservationIgnored private var observer: UUID?
    private static let maxLedger: Int64 = 16 * 1024 * 1024

    init(library: LibraryStore, policy: DownloadNetworkPolicy, runner: SoulseekTransferRunner,
         credentials: @escaping @MainActor () throws -> SoulseekCredentials,
         ready: @escaping @MainActor (String) -> Void = { _ in }) {
        self.library = library
        self.policy = policy
        self.runner = runner
        self.credentials = credentials
        self.ready = ready
        removalGeneration = library.removalGeneration
        do { try restore() }
        catch {
            available = false
            jobs = []
            errorMessage = SoulseekError.ledger.localizedDescription
        }
        observer = policy.observeBlockedChange { [weak self] in
            guard let self else { return }
            self.pauseAll(reason: self.policy.blockReason ?? "The download network changed. Resume to use the new setting.")
        }
        watchLibrary()
    }
    deinit {
        running?.cancel()
        if let observer { Task { @MainActor [policy] in policy.removeObserver(observer) } }
    }

    private func watchLibrary() {
        withObservationTracking {
            _ = library.stateRevision
            _ = library.books
        } onChange: { [weak self] in
            Task { @MainActor in
                guard let self else { return }
                self.reconcile()
                self.watchLibrary()
            }
        }
    }
    private func reconcile() {
        let cleared = removalGeneration != library.removalGeneration
        removalGeneration = library.removalGeneration
        let stale = jobs.filter { job in
            cleared || !library.books.contains(where: { $0.id == job.bookID && $0.persistentModelID == job.recordID })
        }
        for job in stale { remove(job.id) }
    }

    private func restore() throws {
        let files = runner.files
        guard let length = try SoulseekFiles.size(files.ledger) else { return }
        guard length <= Self.maxLedger else { throw SoulseekError.ledger }
        let decoded = try JSONDecoder().decode([SoulseekJob].self, from: Data(contentsOf: files.ledger))
        guard decoded.count <= 250, Set(decoded.map(\.id)).count == decoded.count, decoded.allSatisfy(\.valid) else {
            throw SoulseekError.ledger
        }
        var cleanup: [UUID] = []
        for var job in decoded {
            guard let book = library.books.first(where: { $0.id == job.bookID && $0.persistentModelID == job.recordID }) else {
                cleanup.append(job.id)
                continue
            }
            guard AcquisitionStatusIndex.identity(book.sourceSeed) == job.targetIdentity else {
                job.state = .failed
                job.message = SoulseekError.missingTarget.localizedDescription
                jobs.append(job)
                continue
            }
            // A crash can occur after SwiftData commits but before our ledger does.
            if job.state == .saving, library.acquisitionSourceID(for: job.bookID) == "soulseek",
               book.tracks.map(\.originalFilename) == job.offer.files.map({ Optional($0.filename) }),
               book.tracks.map(\.sizeBytes) == job.offer.files.map(\.size), library.hasAudio(book) {
                job.state = .ready
                job.savedDirectory = book.audioDirectory
                job.received = job.offer.bytes
            }
            if job.state == .ready {
                cleanup.append(job.id)
                guard job.playable(in: library) != nil else { continue }
            } else {
                if job.state.isActive || job.state == .queued {
                    job.state = .paused
                    job.message = "Interrupted. Resume to continue from the saved files."
                }
                do {
                    let progress = try files.progress(job.id, offer: job.offer)
                    job.received = progress.received
                    job.index = min(progress.complete, job.offer.files.count - 1)
                } catch {
                    job.state = .failed
                    job.message = SoulseekError.unsafeFile.localizedDescription
                }
            }
            jobs.append(job)
        }
        try persist()
        for id in cleanup { try? files.remove(id) }
    }

    private func persist() throws {
        guard available else { throw SoulseekError.ledger }
        do {
            let data = try JSONEncoder().encode(jobs)
            guard data.count <= Self.maxLedger else { throw SoulseekError.ledger }
            _ = try SoulseekFiles.size(runner.files.ledger)
            try data.write(to: runner.files.ledger, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
            lastSave = .now
            errorMessage = nil
        } catch {
            errorMessage = SoulseekError.ledger.localizedDescription
            throw SoulseekError.ledger
        }
    }

    @discardableResult func enqueue(_ offer: SoulseekOffer, for book: LibraryBook) throws -> UUID {
        reconcile()
        let account = try credentials()
        guard available, jobs.count < 250 else { throw SoulseekError.ledger }
        guard offer.valid else { throw SoulseekError.expired }
        guard library.books.contains(where: { $0.persistentModelID == book.persistentModelID && $0.id == book.id }) else {
            throw SoulseekError.missingTarget
        }
        guard book.canReceiveNewAudio else { throw SoulseekError.alreadySaved }
        guard book.matchesRedownload(offer.book) else { throw SoulseekError.missingTarget }
        if let previous = jobs.first(where: { $0.recordID == book.persistentModelID && $0.state != .ready }) {
            guard previous.offer.id == offer.id else { throw SoulseekError.existingTransfer }
            guard previous.accountID == account.accountID else { throw SoulseekError.differentAccount }
            if !previous.state.isActive && previous.state != .queued { try retry(previous.id) }
            return previous.id
        }
        var job = SoulseekJob(id: UUID(), bookID: book.id, recordID: book.persistentModelID,
                              targetIdentity: AcquisitionStatusIndex.identity(book.sourceSeed),
                              accountID: account.accountID, title: book.title, offer: offer)
        if let reason = policy.blockReason { job.state = .paused; job.message = reason }
        jobs.insert(job, at: 0)
        do { try persist() }
        catch { jobs.removeAll { $0.id == job.id }; throw error }
        startNext()
        return job.id
    }

    func retry(_ id: UUID) throws {
        guard let index = index(id), !jobs[index].state.isActive, jobs[index].state != .ready,
              jobs[index].state != .queued, activeID != id else { return }
        let previous = jobs[index]
        guard try credentials().accountID == previous.accountID else { throw SoulseekError.differentAccount }
        try policy.requireTransferAllowed()
        try checkTarget(previous, epoch: removalGeneration)
        jobs[index].generation = UUID()
        jobs[index].state = .queued
        jobs[index].message = nil
        do { try persist() } catch { jobs[index] = previous; throw error }
        startNext()
    }

    func pause(_ id: UUID, reason: String? = nil, cancelled: Bool = false) {
        guard let index = index(id), jobs[index].state.isActive || jobs[index].state == .queued else { return }
        if activeID == id { running?.cancel() }
        jobs[index].state = cancelled ? .cancelled : .paused
        jobs[index].message = reason
        try? persist()
    }
    func pauseAll(reason: String) {
        let pending = jobs.indices.filter { jobs[$0].state.isActive || jobs[$0].state == .queued }
        guard !pending.isEmpty else { return }
        running?.cancel()
        for index in pending {
            jobs[index].state = .paused
            jobs[index].message = reason
        }
        try? persist()
    }
    func cancelForBook(_ bookID: String) {
        for job in jobs where job.bookID == bookID { remove(job.id) }
    }
    func remove(_ id: UUID) {
        guard let index = index(id) else { return }
        if activeID == id { running?.cancel() }
        let previous = jobs.remove(at: index)
        do { try persist() }
        catch {
            var failed = previous
            if failed.state != .ready { failed.state = .failed; failed.message = SoulseekError.ledger.localizedDescription }
            jobs.insert(failed, at: index)
            return
        }
        if activeID != id { cleanup(id) }
    }
    private func cleanup(_ id: UUID) {
        do { try runner.files.remove(id) }
        catch { errorMessage = "The transfer stopped, but its temporary files could not be removed." }
    }

    private func index(_ id: UUID) -> Int? { jobs.firstIndex(where: { $0.id == id }) }
    private func checkTarget(_ job: SoulseekJob, epoch: UUID) throws {
        guard epoch == library.removalGeneration, let target = job.target(in: library) else { throw SoulseekError.missingTarget }
        guard target.canReceiveNewAudio else { throw SoulseekError.alreadySaved }
        guard target.matchesRedownload(job.offer.book) else { throw SoulseekError.missingTarget }
    }
    private func startNext() {
        guard running == nil, let job = jobs.last(where: { $0.state == .queued }) else { return }
        let epoch = removalGeneration
        activeID = job.id
        running = Task { [weak self] in await self?.execute(job, epoch: epoch) }
    }

    private func update(_ id: UUID, epoch: UUID, event: SoulseekProgress) throws {
        try Task.checkCancellation()
        guard activeID == id, let index = index(id), jobs[index].state.isActive,
              library.removalGeneration == epoch else { throw CancellationError() }
        try policy.requireTransferAllowed()
        jobs[index].state = event.state
        jobs[index].received = event.bytes
        jobs[index].index = event.index
        bytesPerSecond = event.bytesPerSecond
        queuePosition = event.queue
        if lastSave.duration(to: .now) >= .seconds(1) { try persist() }
    }

    private func canAttach(_ job: SoulseekJob, epoch: UUID) -> Bool {
        guard !Task.isCancelled, activeID == job.id, let index = index(job.id), jobs[index].state == .saving,
              policy.blockReason == nil, (try? credentials().accountID) == job.accountID else { return false }
        do { try checkTarget(job, epoch: epoch); return true } catch { return false }
    }

    private func execute(_ job: SoulseekJob, epoch: UUID) async {
        defer {
            // Only the owner of the running task may release its folder or allow a
            // retry. A late cancelled callback must never append to a new writer.
            if index(job.id) == nil { cleanup(job.id) }
            activeID = nil
            running = nil
            bytesPerSecond = nil
            queuePosition = nil
            startNext()
        }
        do {
            try Task.checkCancellation()
            guard let row = index(job.id), jobs[row].state == .queued else { return }
            let credentials = try self.credentials()
            guard credentials.accountID == job.accountID else { throw SoulseekError.differentAccount }
            try policy.requireTransferAllowed()
            try checkTarget(job, epoch: epoch)
            jobs[row].state = .resolving
            try persist()
            let files = try await runner.run(id: job.id, offer: job.offer, credentials: credentials,
                unmetered: policy.mode == .unmetered, audioRoot: library.audioRoot) { [weak self] event in
                guard let self else { throw CancellationError() }
                try await self.update(job.id, epoch: epoch, event: event)
            }
            try Task.checkCancellation()
            try checkTarget(job, epoch: epoch)
            try update(job.id, epoch: epoch, event: .init(state: .saving, index: files.count - 1, bytes: job.offer.bytes))
            try persist()
            try await library.attachDownloadedAudio(files, to: job.bookID, acquisitionSourceID: "soulseek") { [weak self] in
                self?.canAttach(job, epoch: epoch) == true
            }
            guard let current = index(job.id), let target = job.target(in: library), library.hasAudio(target),
                  epoch == library.removalGeneration else { throw SoulseekError.missingTarget }
            jobs[current].state = .ready
            jobs[current].savedDirectory = target.audioDirectory
            jobs[current].message = nil
            try? persist()
            cleanup(job.id)
            ready(job.bookID)
        } catch {
            guard let row = index(job.id) else { return }
            if let progress = try? runner.files.progress(job.id, offer: job.offer) {
                jobs[row].received = progress.received
                jobs[row].index = min(progress.complete, job.offer.files.count - 1)
            }
            if jobs[row].state.isActive || jobs[row].state == .queued {
                jobs[row].state = error is CancellationError ? .paused : .failed
                jobs[row].message = policy.blockReason ?? (error as? SoulseekError)?.localizedDescription ??
                    "The download couldn’t finish. Check your connection and storage, then retry."
            }
            try? persist()
        }
    }
}
