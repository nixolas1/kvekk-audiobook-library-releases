import CryptoKit
import Foundation
import Observation
import SwiftData

@MainActor @Observable final class LibbyDownloadCoordinator {
    typealias NativeResolver = @MainActor (LibbyPlaybackAuthorization) async throws -> LibbyResolvedPlayer
    typealias WebResolver = @MainActor (LibbyLoan, LibbyDeviceIdentity) async throws -> LibbyResolvedPlayer
    private(set) var jobs: [LibbyDownloadJob] = []
    private(set) var recoveryError: String?
    private(set) var browser: LibbyBrowserSession?
    private(set) var rates: [UUID: Double] = [:]
    private var ledgerAvailable = true
    private let root: URL
    private let account: LibbyAccountService
    private let library: LibraryStore
    let continuation: DownloadContinuation
    private let client: LibbyClient
    private let defaults: UserDefaults
    private let resolvePlayer: NativeResolver
    private let resolveWeb: WebResolver?
    private let fetch: LibbyPartFetch
    @ObservationIgnored private var progress: [UUID: LibbyTransferProgress] = [:]
    @ObservationIgnored private var admissions: [UUID: DownloadContinuationToken] = [:]
    @ObservationIgnored private var stopping: [UUID: Task<Void, Never>] = [:]
    @ObservationIgnored private var tasks: [UUID: Task<Void, Never>] = [:]

    private struct Attempt: Sendable {
        let id: UUID
        let token: UUID
        let loan: LibbyLoan
        let fingerprint: String
        let libraryEpoch: UUID
        let target: PersistentIdentifier
        let destination: LibbyLoanDestination
        let recoveringPublication: Bool
    }

    init(account: LibbyAccountService, library: LibraryStore, root: URL,
         client: LibbyClient = LibbyClient(), continuation: DownloadContinuation? = nil,
         resolvePlayer: NativeResolver? = nil, defaults: UserDefaults = .standard,
         resolveWeb: WebResolver? = nil, fetch: @escaping LibbyPartFetch = { part, player, destination, limit, progress in
             try await LibbyDownloadTransfer.fetch(part, player: player, destination: destination, limit: limit, progress: progress)
         }) {
        self.account = account
        self.library = library
        self.root = root.deletingLastPathComponent().standardizedFileURL.resolvingSymlinksInPath()
            .appending(path: root.lastPathComponent, directoryHint: .isDirectory)
        self.continuation = continuation ?? DownloadContinuation(allowQueuedAdmission: false)
        self.client = client
        self.defaults = defaults
        self.resolvePlayer = resolvePlayer ?? { try await LibbyPlayerResolver().resolve($0) }
        self.resolveWeb = resolveWeb
        self.fetch = fetch
        do { try restore() }
        catch {
            ledgerAvailable = false
            recoveryError = "Saved Libby transfers could not be opened. Their records and audio were kept. Restore access before starting another transfer."
        }
        self.continuation.onAsyncExpiration = { [weak self] id, token in
            guard let self, let id = UUID(uuidString: id), self.admissions[id] == token else { return }
            self.pause(id: id)
            await self.stopping[id]?.value
        }
    }

    private func restore() throws {
        try LibbyDownloadStaging.check(root)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true,
            attributes: [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication])
        let ledger = root.appending(path: "jobs.json")
        try LibbyDownloadStaging.check(ledger)
        guard FileManager.default.fileExists(atPath: ledger.path) else { return }
        let values = try ledger.resourceValues(forKeys: [.fileSizeKey, .isRegularFileKey])
        guard values.isRegularFile == true, let size = values.fileSize, size <= 2 * 1_024 * 1_024 else { throw LibbyError.invalidResponse }
        let saved = try JSONDecoder().decode([LibbyDownloadJob].self, from: Data(contentsOf: ledger))
        guard saved.count <= 100, Set(saved.map(\.id)).count == saved.count,
              saved.allSatisfy({ (0...1_000).contains($0.totalParts) && (0...$0.totalParts).contains($0.completedParts) &&
                  (0...OfflineAudioBudget.maximum).contains($0.receivedBytes) }) else { throw LibbyError.invalidResponse }
        jobs = saved
        var changed = false
        for i in jobs.indices {
            // A protected or offline volume may be unreadable at launch. Keep
            // finished records intact; the row checks current files before Play.
            if jobs[i].state.isActive {
                if jobs[i].isLegacy && jobs[i].state == .saving { jobs[i].phase = .publish }
                // A crash may land between the atomic receipt write and the
                // phase checkpoint. Resume locally and verify the receipt first.
                if jobs[i].state == .downloading, jobs[i].totalParts > 0, jobs[i].totalParts == jobs[i].completedParts,
                   let revision = jobs[i].planRevision, let stage = try? LibbyDownloadStaging(root: root,
                        jobID: jobs[i].id, revision: revision), stage.hasPublication {
                    jobs[i].phase = jobs[i].output == .singleM4B ? .convert : .publish
                }
                jobs[i].state = jobs[i].needsWeb ? .waitingForWeb : .paused
                jobs[i].error = jobs[i].needsWeb ? LibbyTransferError.browserExpired.localizedDescription :
                    "Interrupted. Resume to continue from the saved audio."
                changed = true
            }
        }
        if changed { try persist() }
    }

    func isPlayable(_ job: LibbyDownloadJob) -> Bool {
        guard job.state == .ready, let book = book(for: job), library.hasAudio(book) else { return false }
        return (job.savedDirectory == nil || job.savedDirectory == book.audioDirectory) &&
            (job.savedFileCount == nil || job.savedFileCount == book.tracks.count)
    }

    private func book(for job: LibbyDownloadJob) -> LibraryBook? {
        library.books.first { book in
            book.id == job.bookID && (job.targetIdentifier == nil || job.targetIdentifier == book.persistentModelID)
        }
    }

    func matchingLoan(for job: LibbyDownloadJob) -> LibbyLoan? {
        account.loans.first { loan in
            guard loan.id == job.loanID, job.confirmedLoan?.matches(loan) != false,
                  (loan.dueAt.map { $0 > Date() } ?? true),
                  let fingerprint = account.accountFingerprint(for: loan) else { return false }
            if job.accountFingerprint == nil || job.accountFingerprint == fingerprint { return true }
            guard job.isLegacy, let identity = try? account.authorizedIdentity(for: loan, generation: account.accountGeneration) else { return false }
            return job.accountFingerprint == Self.legacyFingerprint(identity)
        }
    }

    func accountChanged() {
        for job in jobs where tasks[job.id] != nil && matchingLoan(for: job) == nil { pause(id: job.id) }
    }

    func handleBackground() {
        for job in jobs where tasks[job.id] != nil {
            guard browser?.jobID != job.id, let admission = admissions[job.id] else { pause(id: job.id); continue }
            Task { @MainActor [weak self] in
                guard let self else { return }
                await self.continuation.settleForBackground(id: job.id.uuidString, token: admission,
                    isCurrent: { [weak self] in self?.jobs.contains { $0.id == job.id && $0.generation == job.generation } == true },
                    pauseAndCheckpoint: { [weak self] in self?.pause(id: job.id); await self?.stopping[job.id]?.value })
            }
        }
    }

    @discardableResult func start(loan: LibbyLoan, bookID: String) throws -> UUID {
        guard ledgerAvailable else { throw LibbyError.unavailable }
        let identity = try account.authorizedIdentity(for: loan, generation: account.accountGeneration)
        guard let fingerprint = account.accountFingerprint(for: loan), identity.fingerprint == fingerprint else { throw LibbyError.staleOperation }
        if let existing = jobs.first(where: { $0.loanID == loan.id && $0.bookID == bookID && $0.state != .cancelled }) {
            guard matchingLoan(for: existing) != nil else { throw LibbyError.staleOperation }
            if existing.state == .ready && !isPlayable(existing), let i = jobs.firstIndex(where: { $0.id == existing.id }) {
                guard book(for: existing)?.canReceiveNewAudio == true else { throw LibbyTransferError.changedAudio }
                jobs[i].phase = .transfer
                jobs[i].state = .paused
            }
            resume(id: existing.id, loan: loan)
            return existing.id
        }
        var job = LibbyDownloadJob(id: UUID(), loanID: loan.id, bookID: bookID, title: loan.title,
            generation: UUID(), state: .paused, accountFingerprint: fingerprint,
            preferences: .read(from: defaults), confirmedLoan: LibbyDownloadLoan(loan))
        guard let target = book(for: job), LibbyLoanAcquisition.accepts(book: target, loan: loan), !jobs.contains(where: {
            $0.state != .cancelled && $0.state != .ready && ($0.bookID == bookID || $0.loanID == loan.id)
        }) else { throw LibbyError.staleOperation }
        guard target.canReceiveNewAudio else { throw LibbyTransferError.changedAudio }
        guard jobs.count < 100 else { throw LibbyError.unavailable }
        job.targetIdentifier = target.persistentModelID
        jobs.insert(job, at: 0)
        do { try persist() } catch { jobs.removeFirst(); throw error }
        resume(id: job.id, loan: loan)
        return job.id
    }

    func pause(id: UUID, cancel: Bool = false) {
        guard let i = jobs.firstIndex(where: { $0.id == id }), ![.ready, .cancelled].contains(jobs[i].state) else { return }
        if let counts = progress[id] { jobs[i].receivedBytes = counts.verifiedBytes }
        jobs[i].generation = UUID()
        jobs[i].state = cancel ? .cancelled : (jobs[i].needsWeb ? .waitingForWeb : .paused)
        jobs[i].error = cancel ? nil : (jobs[i].needsWeb ? LibbyTransferError.browserExpired.localizedDescription : nil)
        let work = tasks.removeValue(forKey: id)
        work?.cancel()
        if browser?.jobID == id { browser?.invalidate(); browser = nil }
        rates[id] = nil
        progress[id] = nil
        let admission = admissions.removeValue(forKey: id)
        let previous = stopping[id]
        stopping[id] = Task { @MainActor [weak self] in
            await previous?.value
            await work?.value
            if let admission { self?.continuation.finish(id: id.uuidString, success: false, token: admission) }
        }
        checkpoint()
    }

    func removeFinished(id: UUID) {
        guard let i = jobs.firstIndex(where: { $0.id == id }), tasks[id] == nil,
              jobs[i].state == .cancelled || (jobs[i].state == .ready && jobs[i].error == nil) else { return }
        let job = jobs.remove(at: i)
        do { try persist() }
        catch {
            jobs.insert(job, at: i)
            recoveryError = "Couldn’t remove this transfer. Its audio was kept."
            return
        }
        let previous = stopping.removeValue(forKey: id)
        let root = root
        Task {
            await previous?.value
            if job.state == .cancelled, let revision = job.planRevision,
               let stage = try? LibbyDownloadStaging(root: root, jobID: id, revision: revision) {
                stage.discardAfterPublication()
            }
        }
    }

    func resume(id: UUID, loan: LibbyLoan) {
        guard ledgerAvailable, tasks[id] == nil, let i = jobs.firstIndex(where: { $0.id == id }),
              jobs[i].canRetry, jobs[i].loanID == loan.id else { return }
        do {
            let identity = try account.authorizedIdentity(for: loan, generation: account.accountGeneration)
            guard let fingerprint = account.accountFingerprint(for: loan), identity.fingerprint == fingerprint,
                  matchingLoan(for: jobs[i]) == loan, let book = book(for: jobs[i]),
                  LibbyLoanAcquisition.accepts(book: book, loan: loan) else { throw LibbyError.staleOperation }
            guard book.canReceiveNewAudio || (jobs[i].phase == .publish && library.hasAudio(book)) else {
                throw LibbyTransferError.changedAudio
            }
            let attempt = Attempt(id: id, token: UUID(), loan: loan, fingerprint: fingerprint,
                                  libraryEpoch: library.removalGeneration, target: book.persistentModelID,
                                  destination: LibbyLoanDestination(store: library, targetBookID: book.id),
                                  recoveringPublication: jobs[i].phase == .publish)
            jobs[i].targetIdentifier = book.persistentModelID
            jobs[i].generation = attempt.token
            jobs[i].accountFingerprint = fingerprint
            jobs[i].confirmedLoan = LibbyDownloadLoan(loan)
            jobs[i].state = .authorizing
            jobs[i].error = nil
            try persist()
            let previous = stopping.removeValue(forKey: id)
            tasks[id] = Task { [weak self] in
                await previous?.value
                guard let self, !Task.isCancelled else { return }
                await self.run(attempt)
            }
        } catch {
            jobs[i].state = .failed
            jobs[i].error = (error as? LibbyTransferError)?.localizedDescription ??
                (error as? LibbyError)?.localizedDescription ?? "This transfer could not be saved. Existing audio was kept."
            checkpoint()
        }
    }

    private func run(_ attempt: Attempt) async {
        let id = attempt.id
        var success = false
        defer {
            if jobs.contains(where: { $0.id == id && $0.generation == attempt.token }) {
                if let admission = admissions.removeValue(forKey: id) {
                    continuation.finish(id: id.uuidString, success: success, token: admission)
                }
                tasks[id] = nil
                rates[id] = nil
                progress[id] = nil
            }
        }
        do {
            let job = try current(attempt)
            admissions[id] = continuation.beginWithToken(id: id.uuidString, title: job.title)
            report(job, "Checking Libby loan")
            let stage: LibbyDownloadStaging
            var publication: LibbyPublication
            if let phase = job.phase, phase != .transfer {
                (stage, publication) = try await recover(job, phase: phase, attempt: attempt)
            } else {
                (stage, publication) = try await download(job, attempt: attempt)
            }
            if job.output == .singleM4B && publication.converted == nil {
                try change(attempt) { $0.state = .preparing; $0.phase = .convert }
                report(try current(attempt), "Preparing chaptered M4B")
                publication.converted = try await LibbyDownloadConversion.convert(publication, stage: stage,
                    preparingFallback: { [weak self] in
                        guard let self else { throw CancellationError() }
                        try await self.preparingAAC(attempt)
                    }, checking: { [weak self] in
                        guard let self else { throw CancellationError() }
                        try await self.checkingOutput(attempt)
                    })
                _ = try current(attempt)
                try stage.store(publication)
            }
            try await publish(publication, stage: stage, attempt: attempt)
            success = true
            stage.discardAfterPublication()
        } catch {
            guard let i = jobs.firstIndex(where: { $0.id == id && $0.generation == attempt.token }) else { return }
            if let counts = progress[id] { jobs[i].receivedBytes = counts.verifiedBytes }
            let web = jobs[i].needsWeb
            let denied: Bool
            if case LibbyError.denied = error { denied = true } else { denied = false }
            if error is CancellationError {
                jobs[i].state = web ? .waitingForWeb : .paused
            } else if web && ((error as? LibbyTransferError) == .browserExpired || denied) {
                jobs[i].state = .waitingForWeb
                jobs[i].error = LibbyTransferError.browserExpired.localizedDescription
            } else {
                jobs[i].state = .failed
                jobs[i].error = (error as? LibbyTransferError)?.localizedDescription ?? (error as? LibbyError)?.localizedDescription
                    ?? (jobs[i].phase == .publish ? "Couldn’t save to Library. Retry to use the saved audio."
                        : "Couldn’t prepare this audio. Saved parts were kept. Try again.")
            }
            checkpoint()
        }
    }

    private func download(_ job: LibbyDownloadJob, attempt: Attempt) async throws -> (LibbyDownloadStaging, LibbyPublication) {
        let player = try await resolve(job, attempt: attempt)
        _ = try current(attempt)
        let revision = player.plan.revision
        let stage = try LibbyDownloadStaging(root: root, jobID: job.id, revision: revision)
        let expected = try LibbyPartBatch.expectedBytes(player.plan.parts)
        try change(attempt) { job in
            job.planRevision = revision
            job.phase = .transfer
            job.state = .downloading
            job.totalParts = player.plan.parts.count
            job.expectedBytes = expected
            job.completedParts = 0
            job.receivedBytes = 0
        }
        progress[job.id] = LibbyTransferProgress()
        let parts = try await LibbyPartBatch.receive(player, stage: stage, fetch: fetch) { [weak self] update in
            guard let self else { throw CancellationError() }
            try await self.receive(update, attempt: attempt)
        }
        _ = try current(attempt)
        let publication = LibbyPublication(stage: stage, parts: parts, chapters: player.plan.chapters)
        try stage.store(publication)
        try change(attempt) { $0.phase = $0.output == .singleM4B ? .convert : .publish }
        rates[job.id] = nil
        progress[job.id] = nil
        return (stage, publication)
    }

    private func resolve(_ job: LibbyDownloadJob, attempt: Attempt) async throws -> LibbyResolvedPlayer {
        let identity = try identity(for: attempt)
        switch job.method {
        case .native:
            let authorization = try await client.authorize(loan: attempt.loan, identity: identity)
            _ = try current(attempt)
            guard LibbyDownloadOrigin.player(authorization.web) else { throw LibbyError.unsafeURL }
            var player = try await resolvePlayer(authorization)
            player.web = authorization.web
            return player
        case .web:
            guard attempt.loan.titleURL != nil else { throw LibbyTransferError.browserRequired }
            guard browser == nil else { throw LibbyTransferError.browserBusy }
            try LibbyDownloadLoan.confirm(attempt.loan, in: await client.loans(identity: identity))
            _ = try current(attempt)
            if let resolveWeb { return try await resolveWeb(attempt.loan, identity) }
            guard browser == nil else { throw LibbyTransferError.browserBusy }
            let session = LibbyBrowserSession(jobID: job.id, loan: attempt.loan, cancel: { [weak self] in
                guard self?.jobs.contains(where: { $0.id == job.id && $0.generation == attempt.token }) == true else { return }
                self?.pause(id: job.id)
            })
            browser = session
            defer { session.invalidate(); if browser === session { browser = nil } }
            return try await session.resolve(client: client) { [weak self] in
                guard let self else { throw CancellationError() }
                return try self.identity(for: attempt)
            }
        }
    }

    private func recover(_ job: LibbyDownloadJob, phase: LibbyDownloadJob.Phase, attempt: Attempt) async throws
        -> (LibbyDownloadStaging, LibbyPublication) {
        try change(attempt) { $0.state = .checking }
        do {
            guard let revision = job.planRevision else { throw LibbyTransferError.stagingLost }
            let stage = try LibbyDownloadStaging(root: root, jobID: job.id, revision: revision)
            if job.isLegacy, phase == .publish, job.totalParts > 0, job.completedParts == job.totalParts,
               !stage.hasPublication {
                // Older builds persisted .saving only after fully checking their single M4B.
                let output = try await LibbyAudioReceipt.inspect(stage.book, kind: .m4b, expectedBytes: nil, duration: nil)
                var publication = LibbyPublication(stage: stage, parts: [output], chapters: [])
                publication.converted = output
                return (stage, publication)
            }
            var publication = try stage.load()
            guard publication.parts.count == job.totalParts else { throw LibbyTransferError.stagingLost }
            // A completed conversion receipt can precede its ledger checkpoint.
            let verifyPhase: LibbyDownloadJob.Phase = publication.converted != nil ? .publish : phase
            do { try await publication.verify(stage, output: job.output, phase: verifyPhase) }
            catch {
                try Task.checkCancellation()
                guard verifyPhase == .publish, job.output == .singleM4B else { throw error }
                // A missing converted file need not send the listener back to the browser.
                try await publication.verify(stage, output: job.output, phase: .convert)
                publication.converted = nil
            }
            _ = try current(attempt)
            return (stage, publication)
        } catch {
            try Task.checkCancellation()
            try change(attempt) { $0.phase = .transfer }
            throw LibbyTransferError.stagingLost
        }
    }

    private func publish(_ publication: LibbyPublication, stage: LibbyDownloadStaging, attempt: Attempt) async throws {
        try change(attempt) { $0.phase = .publish; $0.state = .saving }
        let job = try current(attempt)
        report(job, "Saving audio to Library")
        let files = try publication.files(stage: stage, output: job.output, title: job.title)
        let receipts = job.output == .singleM4B ? [publication.converted].compactMap { $0 } : publication.parts
        var total: Int64 = 0
        for receipt in receipts {
            guard receipt.bytes > 0, receipt.bytes <= OfflineAudioBudget.maximum - total else { throw LibbyTransferError.invalidOutput }
            total += receipt.bytes
        }
        while library.isImporting {
            try await Task.sleep(for: .milliseconds(120))
            _ = try current(attempt)
        }
        guard let target = book(for: job) else { throw LibbyError.staleOperation }
        guard attempt.destination.isCurrent(in: library) else { throw LibbyTransferError.changedAudio }
        if library.hasAudio(target) {
            // A crash between Library commit and checkpoint must not relink an
            // unrelated recording or reset listening progress on every retry.
            let urls = library.urls(for: target)
            guard attempt.recoveringPublication, urls.count == receipts.count else { throw LibbyTransferError.changedAudio }
            let directory = target.audioDirectory
            for (receipt, url) in zip(receipts, urls) {
                do { try await receipt.verify(url) }
                catch is CancellationError { throw CancellationError() }
                catch { throw LibbyTransferError.changedAudio }
            }
            guard target.audioDirectory == directory, attempt.destination.isCurrent(in: library) else { throw LibbyTransferError.changedAudio }
        } else {
            guard target.canReceiveNewAudio else { throw LibbyTransferError.changedAudio }
            guard try stage.availableBytes() >= total else { throw LibbyTransferError.insufficientSpace }
            try await library.attachDownloadedAudio(files, to: job.bookID) { [weak self] in
                guard let self, (try? self.current(attempt)) != nil, let target = self.book(for: job) else { return false }
                return target.canReceiveNewAudio && attempt.destination.isCurrent(in: self.library)
            }
        }
        _ = try current(attempt)
        guard let saved = book(for: job), library.hasAudio(saved), saved.tracks.count == files.count else {
            throw LibbyTransferError.invalidOutput
        }
        var warning: String?
        do { try library.recordLibbyAudio(loan: attempt.loan, bookID: job.bookID) }
        catch { warning = "Audio saved. Retry linking this loan to show it as downloaded in Libby." }
        try change(attempt) {
            $0.state = .ready
            $0.savedFileCount = files.count
            $0.savedBytes = total
            $0.savedDirectory = saved.audioDirectory
            $0.error = warning
        }
        report(try current(attempt), "Saved to Library")
    }

    func retryLoanLink(id: UUID) {
        guard let i = jobs.firstIndex(where: { $0.id == id }), isPlayable(jobs[i]),
              let loan = matchingLoan(for: jobs[i]), let book = book(for: jobs[i]),
              LibbyLoanAcquisition.accepts(book: book, loan: loan) else { return }
        do {
            try library.recordLibbyAudio(loan: loan, bookID: book.id)
            jobs[i].error = nil
            checkpoint()
        } catch { jobs[i].error = "Audio saved. Refresh your loans and try linking again." }
    }

    private static func legacyFingerprint(_ identity: LibbyDeviceIdentity) -> String {
        SHA256.hash(data: Data((identity.identity + "\u{0}" + identity.chip).utf8)).map { String(format: "%02x", $0) }.joined()
    }

    private func identity(for attempt: Attempt) throws -> LibbyDeviceIdentity {
        try Task.checkCancellation()
        guard let job = jobs.first(where: { $0.id == attempt.id && $0.generation == attempt.token }),
              library.removalGeneration == attempt.libraryEpoch, let book = book(for: job),
              book.persistentModelID == attempt.target, LibbyLoanAcquisition.accepts(book: book, loan: attempt.loan),
              job.accountFingerprint == attempt.fingerprint, let loan = matchingLoan(for: job),
              account.accountFingerprint(for: loan) == attempt.fingerprint else { throw LibbyError.staleOperation }
        // Pairing/disconnecting another account changes the global generation.
        // Resolve the latest identity only after checking this specific loan's owner.
        return try account.authorizedIdentity(for: loan, generation: account.accountGeneration)
    }

    private func current(_ attempt: Attempt) throws -> LibbyDownloadJob {
        _ = try identity(for: attempt)
        guard let job = jobs.first(where: { $0.id == attempt.id && $0.generation == attempt.token }) else { throw LibbyError.staleOperation }
        return job
    }

    private func checkingOutput(_ attempt: Attempt) throws {
        try change(attempt) { $0.state = .checking }
        report(try current(attempt), "Checking finished audio")
    }

    private func preparingAAC(_ attempt: Attempt) throws {
        try change(attempt) { $0.state = .preparing }
        report(try current(attempt), "Preparing compatible AAC audio")
    }

    private func receive(_ update: LibbyPartProgress, attempt: Attempt) throws {
        guard let i = jobs.firstIndex(where: { $0.id == attempt.id && $0.generation == attempt.token }),
              jobs[i].state == .downloading, var counts = progress[attempt.id] else { throw CancellationError() }
        do { _ = try current(attempt) }
        catch {
            // Incremental URLSession progress also reaches this check between
            // parts. Cancel the transfer immediately if its owner or target changed.
            if !Task.isCancelled { pause(id: attempt.id) }
            throw error
        }
        guard counts.apply(update) else { return }
        progress[attempt.id] = counts
        rates[attempt.id] = counts.rate
        jobs[i].receivedBytes = counts.bytes
        jobs[i].completedParts = counts.completed
        if update.complete { try persist() }
        report(jobs[i], "Downloaded \(counts.completed) of \(jobs[i].totalParts) parts")
    }

    private func report(_ job: LibbyDownloadJob, _ subtitle: String) {
        guard let token = admissions[job.id] else { return }
        let transferring = job.state == .downloading
        continuation.update(id: job.id.uuidString, title: job.title, subtitle: subtitle,
            completed: transferring ? job.receivedBytes : (job.state == .ready ? 1 : 0),
            total: transferring ? (job.expectedBytes ?? -1) : (job.state == .ready ? 1 : -1), token: token)
    }

    private func change(_ attempt: Attempt, _ edit: (inout LibbyDownloadJob) -> Void) throws {
        _ = try current(attempt)
        guard let i = jobs.firstIndex(where: { $0.id == attempt.id && $0.generation == attempt.token }) else { throw LibbyError.staleOperation }
        edit(&jobs[i])
        try persist()
    }

    private func checkpoint() {
        do { try persist() }
        catch { recoveryError = "The latest Libby transfer state could not be saved. Check available storage before retrying." }
    }

    private func persist() throws {
        guard ledgerAvailable else { throw LibbyError.unavailable }
        let ledger = root.appending(path: "jobs.json")
        try LibbyDownloadStaging.check(ledger)
        let data = try JSONEncoder().encode(jobs)
        guard data.count <= 2 * 1_024 * 1_024 else { throw LibbyError.invalidResponse }
        try data.write(to: ledger, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
    }
}

struct LibbyTransferProgress {
    private var entries: [Int: LibbyPartProgress] = [:]
    private var lastSample = Date()
    private var networkBytes: Int64 = 0
    private(set) var bytes: Int64 = 0
    private(set) var verifiedBytes: Int64 = 0
    private(set) var completed = 0
    private(set) var rate: Double?

    mutating func apply(_ update: LibbyPartProgress, now: Date = Date()) -> Bool {
        let previous = entries[update.index]
        guard (0...OfflineAudioBudget.maximum).contains(update.bytes), previous?.complete != true,
              update.attempt >= (previous?.attempt ?? 0),
              update.attempt != previous?.attempt || update.bytes >= (previous?.bytes ?? 0) else { return false }
        let old = previous?.bytes ?? 0
        let delta = update.bytes - old
        guard bytes + delta <= OfflineAudioBudget.maximum else { return false }
        bytes += delta
        if update.complete { completed += 1; verifiedBytes += update.bytes }
        if !update.reused {
            networkBytes += previous?.attempt == update.attempt ? delta : update.bytes
            let elapsed = now.timeIntervalSince(lastSample)
            if elapsed >= 0.5 {
                rate = Double(networkBytes) / elapsed
                networkBytes = 0
                lastSample = now
            }
        }
        entries[update.index] = update
        return true
    }
}
