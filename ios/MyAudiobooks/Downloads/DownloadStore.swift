import Foundation
import CryptoKit
import Observation
import SwiftData
import UIKit

@MainActor @Observable final class DownloadStore {
    private(set) var jobs: [DownloadJob] = []
    var errorMessage: String?
    var onReady: ((String) -> Void)?
    var resolve: ((DownloadJob) async throws -> DownloadPlan)?
    let networkPolicy: DownloadNetworkPolicy
    @ObservationIgnored private var networkObserver: UUID?
    private let directSecrets: any AccountSecretStore
    private let library: LibraryStore
    let root: URL
    let inbox: URL
    @ObservationIgnored private var transferTiming: [String: DownloadRemainingTimeEstimator] = [:]
    private let progressClock: () -> TimeInterval
    private let transport: any DownloadTransferring
    private let continuation: DownloadContinuation?
    private let streamPreparer: any OfflineStreamPreparingService
    private let streamValidator: @Sendable (URL) async throws -> Int64
    private let protectedPreparer: any ProtectedAudioPreparing
    private var lastNetworkMode: DownloadNetworkMode = .any
    private var networkPaused: Set<String> = []
    private var persistenceAvailable = true
    private var plans: [String: DownloadPlan] = [:]
    private var taskIDs: [String: Int] = [:]
    private var work: [String: Task<Void, Never>] = [:]
    private var resolutionTasks: [String: Task<DownloadPlan, Error>] = [:]
    private var cancellationCheckpoints: [String: DownloadToken] = [:]
    private var pausedTokens: [String: DownloadToken] = [:]
    private var resumeData: [String: Data] = [:] // Contains request URLs: memory only, never the ledger.
    private var resumeURLs: [String: URL] = [:]
    private var lastPersist = Date.distantPast
    @ObservationIgnored private var suspensionObserver: NSObjectProtocol?

    init(library: LibraryStore, defaults: UserDefaults = .standard, rootURL: URL? = nil,
         transport injected: (any DownloadTransferring)? = nil, observeSuspension: Bool = true,
         continuation: DownloadContinuation? = nil, protectedPreparer: (any ProtectedAudioPreparing)? = nil,
         networkPolicy: DownloadNetworkPolicy? = nil, progressClock: @escaping () -> TimeInterval = { ProcessInfo.processInfo.systemUptime },
         streamPreparer: (any OfflineStreamPreparingService)? = nil,
         streamValidator: (@Sendable (URL) async throws -> Int64)? = nil, directSecrets: (any AccountSecretStore)? = nil) {
        self.library = library
        self.progressClock = progressClock
        self.networkPolicy = networkPolicy ?? DownloadNetworkPolicy(library: library)
        self.streamPreparer = streamPreparer ?? OfflineStreamPreparing()
        self.streamValidator = streamValidator ?? { try await DownloadAudioValidator.shared.validate($0, expectedBytes: nil) }
        self.continuation = continuation ?? (observeSuspension ? DownloadContinuation() : nil)
        let key = "downloads.scope.v1"
        let storedScope = defaults.string(forKey: key)
        let scope = storedScope.flatMap(UUID.init(uuidString:))?.uuidString ?? UUID().uuidString
        if storedScope == nil { defaults.set(scope, forKey: key) }
        self.directSecrets = directSecrets ?? KeychainAccountSecretStore(namespace: "direct-downloads." + scope)
        root = (rootURL ?? URL.applicationSupportDirectory.appending(path: "Downloads", directoryHint: .isDirectory)
            .appending(path: scope, directoryHint: .isDirectory)).standardizedFileURL.resolvingSymlinksInPath()
        inbox = root.appending(path: "Inbox", directoryHint: .isDirectory)
        self.transport = injected ?? GuardedDownloadTransport(inbox: inbox)
        self.protectedPreparer = protectedPreparer ?? ProtectedAudioPreparer(directory: inbox)
        do {
            guard storedScope == nil || UUID(uuidString: storedScope!) != nil else { throw DownloadFailure.invalid("Downloads could not open. Existing records have been kept.") }
            try FileManager.default.createDirectory(at: inbox, withIntermediateDirectories: true,
                attributes: [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication])
            let ledger = root.appending(path: "jobs.json")
            if FileManager.default.fileExists(atPath: ledger.path) {
                let bytes = try Data(contentsOf: ledger)
                guard bytes.count <= 32 * 1024 * 1024 else { throw DownloadFailure.invalid("The downloads record is too large to open safely.") }
                jobs = try JSONDecoder().decode([DownloadJob].self, from: bytes)
                try validateLedger()
                for index in jobs.indices {
                    jobs[index].sanitizeProviderReference()
                    let invalidReference = jobs[index].invalidProviderReference
                    guard jobs[index].state.isActive || jobs[index].state == .queued ||
                            (invalidReference != nil && jobs[index].state != .ready) else { continue }
                    jobs[index].generation = UUID().uuidString
                    jobs[index].state = .paused
                    jobs[index].receivedBytes = 0
                    jobs[index].expectedBytes = nil
                    jobs[index].preparationProgress = nil
                    jobs[index].errorMessage = invalidReference ?? "Interrupted. Resume to refresh the download links."
                }
                try persist()
            }
        } catch {
            persistenceAvailable = false
            errorMessage = "Downloads could not open. Existing records have been kept."
            jobs = []
        }
        self.continuation?.onExpiration = { [weak self] id in
            self?.suspend(id: id, state: .paused, message: "The system paused this download. Resume to continue; finished chapters are kept.")
        }
        self.continuation?.onAdmission = { [weak self] id in
            guard let self, let index = self.index(id) else { return }
            self.continuation?.update(self.jobs[index])
        }
        self.networkObserver = self.networkPolicy.observeBlockedChange { [weak self] in self?.enforceNetworkPolicy() }
        self.lastNetworkMode = self.networkPolicy.mode
        self.transport.setUnmeteredOnly(self.networkPolicy.mode == .unmetered)
        self.transport.onEvent = { [weak self] event in Task { @MainActor [weak self] in self?.receive(event) } }
        if observeSuspension {
            suspensionObserver = NotificationCenter.default.addObserver(forName: UIApplication.didEnterBackgroundNotification, object: nil, queue: .main) { [weak self] _ in
                Task { @MainActor [weak self] in self?.pauseForSuspension() }
            }
        }
    }
    deinit {
        if let suspensionObserver { NotificationCenter.default.removeObserver(suspensionObserver) }
        transport.invalidate()
        if let token = networkObserver { let policy = networkPolicy; Task { @MainActor in policy.removeObserver(token) } }
    }

    func estimatedRemainingSeconds(id: String) -> Int? {
        guard let job = jobs.first(where: { $0.id == id }), job.state == .downloading, (job.expectedBytes ?? 0) > 0 else { return nil }
        return transferTiming[id]?.remainingSeconds
    }
    func measuredBytesPerSecond(id: String) -> Int64? {
        guard jobs.first(where: { $0.id == id })?.state == .downloading else { return nil }
        return transferTiming[id]?.bytesPerSecond
    }
    func continuationStatus(id: String) -> DownloadContinuationStatus? { continuation?.statuses[id] }

    @discardableResult
    func enqueue(bookID: String, title: String, files: [DownloadFile], allowedHosts: Set<String>,
                 acquisitionBook: SourceBook? = nil, redirectPolicy: DownloadRedirectPolicy? = nil,
                 manualLocatorID: String? = nil, streamFormat: ManualStreamFormat? = nil,
                 directAcquisition: DirectDownloadAcquisition? = nil) throws -> String {
        guard persistenceAvailable else { throw DownloadFailure.invalid("Downloads are unavailable until their saved record can be opened.") }
        guard let book = library.books.first(where: { $0.id == bookID }) else { throw LibraryError.missingBook }
        if let manualLocatorID {
            guard UUID(uuidString: manualLocatorID) != nil, acquisitionBook == nil, directAcquisition == nil else { throw DownloadFailure.invalid("The private audio link has an invalid recording identity.") }
        }
        let sourceID = manualLocatorID == nil ? acquisitionBook?.sourceID ?? book.sourceID ?? "" : ManualAudioStore.sourceID
        let provider = manualLocatorID != nil ? ManualAudioStore.provider : (directAcquisition == nil ? nil : "direct")
        let native = DownloadJob.requiresProviderRefresh(sourceID: sourceID, acquisitionProvider: provider)
        guard !native || acquisitionBook != nil else {
            throw DownloadFailure.invalid("Choose a recording from this source to download it.")
        }
        let files = try DownloadFile.authorized(files, sourceID: acquisitionBook?.sourceID, policy: redirectPolicy)
        if let acquisitionBook {
            guard directAcquisition == nil else { throw DownloadFailure.invalid("Choose one download source for this recording.") }
            _ = try library.acquisitionTarget(for: acquisitionBook, targetBookID: bookID)
        }
        if let existing = jobs.first(where: { job in
            guard job.bookID == bookID, job.libraryRecordID == book.persistentModelID else { return false }
            if let acquisitionBook {
                guard let prior = job.acquisitionBook, job.state != .ready || library.hasAudio(book) else { return false }
                return AcquisitionStatusIndex.identity(acquisitionBook) == AcquisitionStatusIndex.identity(prior)
            }
            return job.state.isActive || job.state == .queued
        }) { return existing.id }
        guard streamFormat == nil || manualLocatorID != nil else { throw DownloadFailure.invalid("Stream downloads require a private manual locator.") }
        let descriptors = try Self.descriptors(files, hosts: allowedHosts, allowStableIdentity: native, streamFormat: streamFormat)
        if jobs.contains(where: { $0.bookID == bookID && $0.libraryRecordID == book.persistentModelID && ($0.state.isActive || $0.state == .queued) }) {
            throw DownloadFailure.invalid("Another recording is downloading to this book. Open Downloads to manage it first.")
        }
        guard jobs.count < 1_000 else { throw DownloadFailure.invalid("Remove old download records before adding more.") }
        let id = UUID().uuidString
        var job = DownloadJob(id: id, bookID: bookID, libraryRecordID: book.persistentModelID,
            sourceID: sourceID, sourceBookID: manualLocatorID ?? acquisitionBook?.bookID ?? book.sourceBookID ?? "", title: title,
            createdAt: Date(), generation: UUID().uuidString, state: .queued, descriptors: descriptors,
            currentFile: 0, receivedBytes: 0, expectedBytes: nil, errorMessage: nil)
        job.acquisitionBook = acquisitionBook
        job.acquisitionProvider = provider
        if native {
            job.targetRecordingIdentity = book.sourceSeed.recordingID
            job.sanitizeProviderReference(excluding: files)
            if let problem = attachmentProblem(for: job) { throw DownloadFailure.invalid(problem) }
        }
        job.streamFormat = streamFormat
        if let directAcquisition {
            _ = try directAcquisition.plan()
            try directSecrets.write(JSONEncoder().encode(directAcquisition), account: id)
        }
        jobs.insert(job, at: 0)
        plans[id] = DownloadPlan(files: files, allowedHosts: allowedHosts, streamFormat: streamFormat)
        do { try persist() } catch { jobs.removeAll { $0.id == id }; cancellationCheckpoints[id] = nil; plans[id] = nil; if directAcquisition != nil { try? directSecrets.remove(account: id) }; throw error }
        if let reason = networkPolicy.blockReason { suspend(id: id, state: .paused, message: reason, startNext: false) }
        else { continuation?.begin(id: id, title: title); kick() }
        return id
    }

    @discardableResult
    func enqueueStream(bookID: String, title: String, acquisition: StreamAcquisition, allowedHosts: Set<String>, acquisitionBook: SourceBook? = nil, directAcquisition: DirectDownloadAcquisition? = nil) throws -> String {
        guard persistenceAvailable else { throw DownloadFailure.invalid("Downloads are unavailable until their saved record can be opened.") }
        guard let book = library.books.first(where: { $0.id == bookID }) else { throw LibraryError.missingBook }
        guard directAcquisition == nil || acquisitionBook == nil else { throw DownloadFailure.invalid("Choose one download source for this recording.") }
        let sourceID = acquisitionBook?.sourceID ?? book.sourceID ?? ""
        let provider = directAcquisition == nil ? nil : "direct"
        guard !DownloadJob.requiresProviderRefresh(sourceID: sourceID, acquisitionProvider: provider) else {
            throw DownloadFailure.invalid("Request a new file download for this recording.")
        }
        if let acquisitionBook { _ = try library.acquisitionTarget(for: acquisitionBook, targetBookID: bookID) }
        try DownloadURLPolicy.initial(acquisition.manifestURL, allowedHosts: allowedHosts)
        if let existing = jobs.first(where: { job in
            guard job.bookID == bookID, job.libraryRecordID == book.persistentModelID else { return false }
            if let acquisitionBook, let prior = job.acquisitionBook {
                return AcquisitionStatusIndex.identity(acquisitionBook) == AcquisitionStatusIndex.identity(prior)
            }
            return job.state.isActive || job.state == .queued
        }) { return existing.id }
        if jobs.contains(where: { $0.bookID == bookID && $0.libraryRecordID == book.persistentModelID && ($0.state.isActive || $0.state == .queued) }) {
            throw DownloadFailure.invalid("Another recording is downloading to this book. Open Downloads to manage it first.")
        }
        guard jobs.count < 1000 else { throw DownloadFailure.invalid("Remove old download records before adding more.") }
        let id = UUID().uuidString
        var job = DownloadJob(id: id, bookID: bookID, libraryRecordID: book.persistentModelID,
            sourceID: sourceID, sourceBookID: acquisitionBook?.bookID ?? book.sourceBookID ?? "", title: title,
            createdAt: Date(), generation: UUID().uuidString, state: .queued,
            descriptors: [Self.streamDescriptor(acquisition.kind, title: title)], currentFile: 0,
            receivedBytes: 0, expectedBytes: nil, errorMessage: nil)
        job.streamKind = acquisition.kind
        job.acquisitionBook = acquisitionBook
        job.acquisitionProvider = provider
        if let directAcquisition {
            _ = try directAcquisition.plan()
            try directSecrets.write(JSONEncoder().encode(directAcquisition), account: id)
        }
        jobs.insert(job, at: 0)
        plans[id] = DownloadPlan(allowedHosts: allowedHosts, stream: acquisition)
        do { try persist() } catch { jobs.removeAll { $0.id == id }; plans[id] = nil; if directAcquisition != nil { try? directSecrets.remove(account: id) }; throw error }
        if let reason = networkPolicy.blockReason { suspend(id: id, state: .paused, message: reason, startNext: false) }
        else { continuation?.begin(id: id, title: title); kick() }
        return id
    }
    @discardableResult
    func enqueueDirect(bookID: String, title: String, locator: URL) throws -> String {
        guard let target = library.books.first(where: { $0.id == bookID }) else { throw LibraryError.missingBook }
        if let existing = jobs.first(where: { job in
            guard job.bookID == bookID, job.libraryRecordID == target.persistentModelID, job.acquisitionProvider == "direct",
                  let data = try? directSecrets.read(account: job.id),
                  let prior = try? JSONDecoder().decode(DirectDownloadAcquisition.self, from: data) else { return false }
            return prior.locator == locator
        }) { return existing.id }
        let reference = DirectDownloadAcquisition(locator: locator, title: title)
        let plan = try reference.plan()
        if let stream = plan.stream {
            return try enqueueStream(bookID: bookID, title: title, acquisition: stream, allowedHosts: plan.allowedHosts, directAcquisition: reference)
        }
        return try enqueue(bookID: bookID, title: title, files: plan.files, allowedHosts: plan.allowedHosts, directAcquisition: reference)
    }
    func directPlan(for job: DownloadJob) throws -> DownloadPlan {
        guard job.acquisitionProvider == "direct", let bytes = try directSecrets.read(account: job.id), bytes.count <= 32 * 1024 else {
            throw DownloadFailure.invalid("The saved audio link is no longer available on this device. Add the link again.")
        }
        return try JSONDecoder().decode(DirectDownloadAcquisition.self, from: bytes).plan()
    }

    private static func streamDescriptor(_ kind: StreamAcquisition.Kind, title: String) -> DownloadDescriptor {
        DownloadDescriptor(filename: "offline.m4b", title: title, expectedBytes: nil, identity: "stream:" + kind.rawValue)
    }

    @discardableResult
    func enqueueAcquisition(bookID: String, title: String, reference: TorBoxAcquisitionReference, requestID: String,
                            acquisitionBook: SourceBook? = nil) throws -> String {
        guard persistenceAvailable else { throw DownloadFailure.invalid("Downloads are unavailable until their saved record can be opened.") }
        try reference.validateStructure()
        guard UUID(uuidString: requestID) != nil else { throw TorBoxError.invalidInput }
        guard let book = library.books.first(where: { $0.id == bookID }) else { throw LibraryError.missingBook }
        if let existing = jobs.first(where: { $0.acquisitionRequestID == requestID }) {
            guard existing.bookID == bookID, existing.libraryRecordID == book.persistentModelID,
                  existing.acquisitionProvider == "torbox", existing.torBoxAcquisition == reference,
                  existing.acquisitionBook?.recordingID == acquisitionBook?.recordingID,
                  existing.targetRecordingIdentity.map({ $0 == book.sourceSeed.recordingID }) ?? true else { throw TorBoxError.invalidInput }
            return existing.id
        }
        guard book.canReceiveNewAudio else { throw NativeTorrentError.audioAlreadyAttached }
        if let acquisitionBook, !book.matchesTorrentOffer(acquisitionBook) { throw NativeTorrentError.staleBook }
        guard jobs.count < 1_000 else { throw DownloadFailure.invalid("Remove old download records before adding more.") }
        let descriptors = try reference.selected.map { file in
            let filename = file.sourcePath.split(separator: "/").last.map(String.init) ?? ""
            guard Self.safeLeaf(filename), filename.count <= 1_000 else { throw TorBoxError.malformedResponse }
            return DownloadDescriptor(filename: filename, title: file.sourcePath, expectedBytes: file.expectedBytes,
                identity: try reference.stableIdentity(for: file))
        }
        let id = UUID().uuidString, generation = UUID().uuidString
        jobs.insert(DownloadJob(id: id, bookID: bookID, libraryRecordID: book.persistentModelID,
            sourceID: acquisitionBook?.sourceID ?? book.sourceID ?? "", sourceBookID: acquisitionBook?.bookID ?? book.sourceBookID ?? "", title: title, createdAt: Date(),
            generation: generation, state: .paused, descriptors: descriptors, currentFile: 0, receivedBytes: 0,
            expectedBytes: nil, errorMessage: nil, acquisitionBook: acquisitionBook?.torrentRecording,
            targetRecordingIdentity: book.sourceSeed.recordingID, acquisitionProvider: "torbox",
            acquisitionRequestID: requestID, torBoxAcquisition: reference), at: 0)
        do { try persist() } catch { jobs.removeAll { $0.id == id }; throw error }
        Task { @MainActor [weak self] in
            guard let self, let index = self.index(id), self.jobs[index].generation == generation, self.jobs[index].state == .paused else { return }
            await self.retry(id: id)
        }
        return id
    }
    func discardTransientPlans(acquisitionProvider: String) {
        for job in jobs where job.acquisitionProvider == acquisitionProvider {
            if job.state != .ready { suspend(id: job.id, state: .paused, message: "The account changed. Resume with the matching signed-in account.", startNext: false) }
            plans[job.id] = nil; resumeData[job.id] = nil; resumeURLs[job.id] = nil; pausedTokens[job.id] = nil
        }
        kick()
    }

    func discardTransientPlans(sourceID: String) { discardTransientPlans(sourceIDs: [sourceID]) }
    func discardTransientPlans(sourceIDs: Set<String>) {
        for job in jobs where sourceIDs.contains(job.sourceID) {
            if job.state != .ready { suspend(id: job.id, state: .paused, message: "The account changed. Resume with the matching signed-in account.", startNext: false) }
            plans[job.id] = nil; resumeData[job.id] = nil; resumeURLs[job.id] = nil; pausedTokens[job.id] = nil
        }
        kick()
    }

    func cancelForBook(_ bookID: String) {
        for job in jobs where job.bookID == bookID && job.state != .ready {
            suspend(id: job.id, state: .cancelled, message: "This book was removed. Audio was not attached.", startNext: false)
        }
        kick()
    }
    func pause(id: String) { suspend(id: id, state: .paused, message: "Paused. Finished chapter files are kept.") }
    func cancel(id: String) { suspend(id: id, state: .cancelled, message: "Cancelled. Finished chapter files are kept until you delete this record.") }
    func pauseForSuspension() {
        for job in jobs where job.state.isActive || job.state == .queued {
            let id = job.id, generation = job.generation
            guard let continuation else {
                suspend(id: id, state: .paused, message: "Paused in the background. Resume when you return; finished chapters are kept.", startNext: false)
                continue
            }
            Task { @MainActor [weak self] in
                guard let self else { return }
                await continuation.settleForBackground(id: id, isCurrent: { [weak self] in
                    guard let current = self?.jobs.first(where: { $0.id == id }) else { return false }
                    return current.generation == generation && (current.state.isActive || current.state == .queued)
                }, pauseAndCheckpoint: { [weak self] in
                    guard let self else { return }
                    let work = self.work[id], resolution = self.resolutionTasks[id]
                    self.suspend(id: id, state: .paused, message: "The system paused this download. Resume to continue; finished chapters are kept.", startNext: false)
                    await work?.value
                    _ = try? await resolution?.value
                })
            }
        }
    }
    func retry(id: String) async {
        guard let index = self.index(id), [.paused, .failed, .cancelled].contains(jobs[index].state) else { return }
        if let problem = retryBlockReason(for: jobs[index]) { fail(id, problem); return }
        if let reason = networkPolicy.blockReason { suspend(id: id, state: .paused, message: reason, startNext: false); return }
        if jobs[index].requiresProviderRefresh { discardProviderPlan(id) }
        // Explicit pause may still be producing URLSession's native checkpoint.
        let pausedGeneration = jobs[index].generation
        if jobs[index].state == .paused, let pending = cancellationCheckpoints[id] {
            let deadline = ContinuousClock.now.advanced(by: .seconds(2))
            while cancellationCheckpoints[id] == pending, ContinuousClock.now < deadline {
                do { try await Task.sleep(for: .milliseconds(10)) } catch { return }
                guard let current = self.index(id), jobs[current].generation == pausedGeneration, jobs[current].state == .paused else { return }
            }
            if cancellationCheckpoints[id] == pending {
                guard let current = self.index(id), jobs[current].generation == pausedGeneration, jobs[current].state == .paused else { return }
                jobs[current].errorMessage = "Finishing the pause checkpoint. Try Resume again shortly; partial download data is being kept."
                saveOrReport()
                return
            }
        }
        guard let index = self.index(id), jobs[index].generation == pausedGeneration else { return }
        let retainedPausePlan = jobs[index].state == .paused ? plans[id] : nil
        let previousReceived = jobs[index].receivedBytes
        continuation?.begin(id: id, title: jobs[index].title)
        let generation = UUID().uuidString
        jobs[index].generation = generation; jobs[index].state = .resolving; jobs[index].errorMessage = nil
        if retainedPausePlan == nil { jobs[index].receivedBytes = 0; jobs[index].expectedBytes = nil }
        saveOrReport()
        do {
            let plan: DownloadPlan
            if let retainedPausePlan {
                networkPaused.remove(id)
                plan = retainedPausePlan
            } else if networkPaused.remove(id) != nil, let cached = plans[id] {
                plan = cached
            } else if jobs[index].acquisitionProvider == "direct" {
                plan = try directPlan(for: jobs[index])
            } else if let resolve {
                // A refreshed acquisition is not a validated same-file byte-range resume.
                resumeData[id] = nil; resumeURLs[id] = nil; pausedTokens[id] = nil
                let job = jobs[index]
                let task = Task { try await resolve(job) }
                resolutionTasks[id] = task
                plan = try await task.value
                if jobs.first(where: { $0.id == id })?.generation == generation { resolutionTasks[id] = nil }
            }
            else if let retained = plans[id] { plan = retained }
            else { throw DownloadFailure.invalid("Open the source and retry to request fresh download links.") }
            guard let index = self.index(id), jobs[index].generation == generation, jobs[index].state == .resolving else { return }
            if let problem = attachmentProblem(for: jobs[index]) { throw DownloadFailure.invalid(problem) }
            if jobs[index].requiresProviderRefresh {
                guard plan.stream == nil else { throw DownloadFailure.invalid("Request a new file download for this recording.") }
                _ = try DownloadFile.authorized(plan.files, sourceID: jobs[index].sourceID)
            }
            if let reference = jobs[index].torBoxAcquisition {
                guard reference.selected.count == plan.files.count else { throw TorBoxError.malformedResponse }
                for (selected, file) in zip(reference.selected, plan.files) {
                    guard file.stableIdentity == (try reference.stableIdentity(for: selected)), file.expectedBytes == selected.expectedBytes,
                          file.title == selected.sourcePath else { throw TorBoxError.malformedResponse }
                    if case .torBox = file.redirectPolicy { } else { throw TorBoxError.unsafeAddress }
                }
            }
            guard plan.streamFormat == jobs[index].streamFormat else { throw DownloadFailure.invalid("The saved download format changed. Add this URL again.") }
            let descriptors: [DownloadDescriptor]
            if let stream = plan.stream {
                guard plan.files.isEmpty, plan.streamFormat == nil, jobs[index].streamKind == stream.kind else { throw StreamFailure.unsupported }
                try DownloadURLPolicy.initial(stream.manifestURL, allowedHosts: plan.allowedHosts)
                descriptors = [Self.streamDescriptor(stream.kind, title: jobs[index].title)]
            } else {
                guard jobs[index].streamKind == nil else { throw StreamFailure.invalid("This source no longer offers the same offline stream.") }
                descriptors = try Self.descriptors(plan.files, hosts: plan.allowedHosts,
                    allowStableIdentity: jobs[index].acquisitionProvider == "torbox" || jobs[index].requiresProviderRefresh,
                    streamFormat: plan.streamFormat)
            }
            let oldDescriptors = jobs[index].descriptors
            let same = descriptors.count == oldDescriptors.count && zip(descriptors, oldDescriptors).allSatisfy { left, right in
                left.filename == right.filename && left.title == right.title && left.expectedBytes == right.expectedBytes &&
                    left.identity != nil && left.identity == right.identity && left.protectionKind == right.protectionKind && left.streamRole == right.streamRole
            }
            if !same {
                try removeStaging(id)
                jobs[index].descriptors = descriptors
                jobs[index].currentFile = 0
            } else {
                for fileIndex in jobs[index].descriptors.indices {
                    guard let name = jobs[index].descriptors[fileIndex].stagedName,
                          let bytes = jobs[index].descriptors[fileIndex].completedBytes,
                          let file = try? stagedFile(id: id, name: name), Self.regularSize(file) == bytes else {
                        jobs[index].descriptors[fileIndex].stagedName = nil
                        jobs[index].descriptors[fileIndex].completedBytes = nil
                        jobs[index].descriptors[fileIndex].transferredBytes = nil
                        continue
                    }
                }
            }
            plans[id] = plan
            jobs[index].state = .queued; jobs[index].receivedBytes = same && retainedPausePlan != nil && resumeData[id] != nil ? previousReceived : 0; jobs[index].expectedBytes = nil
            try persist(); kick()
        } catch {
            guard let current = self.index(id), jobs[current].generation == generation else { return }
            resolutionTasks[id] = nil
            fail(id, Self.safeMessage(error))
            kick()
        }
    }
    func delete(id: String) throws {
        guard index(id) != nil else { return }
        // Invalidate before any asynchronous transfer/probe can return.
        suspend(id: id, state: .cancelled, message: nil, startNext: false)
        try removeStaging(id)
        jobs.removeAll { $0.id == id }; plans[id] = nil; resumeData[id] = nil; resumeURLs[id] = nil; pausedTokens[id] = nil
        try persist(); try? directSecrets.remove(account: id); kick()
    }
    private func index(_ id: String) -> Int? { jobs.firstIndex { $0.id == id } }
    private func currentRecord(_ job: DownloadJob) -> Bool {
        library.books.first(where: { $0.id == job.bookID })?.persistentModelID == job.libraryRecordID
    }
    func retryBlockReason(for job: DownloadJob) -> String? {
        guard [.paused, .failed, .cancelled].contains(job.state) else { return nil }
        return attachmentProblem(for: job)
    }
    /// LibraryStore asks again after its async copy/probe, immediately before committing.
    /// An offer may target a different catalog's book. The selected record and its
    /// original edition must still be there, with no competing recording attached.
    private func attachmentProblem(for job: DownloadJob) -> String? {
        guard let savedBook = library.books.first(where: { $0.id == job.bookID }),
              savedBook.persistentModelID == job.libraryRecordID else {
            return "This book was removed. Remove this transfer and choose a saved book again."
        }
        if job.acquisitionProvider == "torbox" {
            guard savedBook.canReceiveNewAudio else { return NativeTorrentError.audioAlreadyAttached.localizedDescription }
            guard job.targetRecordingIdentity.map({ $0 == savedBook.sourceSeed.recordingID }) ?? true,
                  job.acquisitionBook.map({ $0.sourceID == job.sourceID && $0.bookID == job.sourceBookID && savedBook.matchesTorrentOffer($0) }) ?? true
            else { return NativeTorrentError.staleBook.localizedDescription }
            return nil
        }
        guard job.requiresProviderRefresh else { return nil }
        if let problem = job.invalidProviderReference { return problem }
        guard savedBook.canReceiveNewAudio else {
            return library.hasAudio(savedBook)
                ? "This book already has audio. Its files were kept. You can remove this transfer."
                : "This book still has saved file references. Open it to review or relink the files."
        }
        let changed = "The saved recording changed. Open the book to choose a recording again."
        let target = savedBook.sourceSeed
        guard let offer = job.acquisitionBook, offer.sourceID == job.sourceID, offer.bookID == job.sourceBookID,
              job.targetRecordingIdentity.map({ $0 == target.recordingID }) ?? true,
              savedBook.matchesRedownload(offer) else { return changed }
        if job.sourceID == "downpour" { return DownpourDelivery.matches(job, target: savedBook) ? nil : changed }
        if job.sourceID == "librofm", savedBook.sourceID == job.sourceID, savedBook.sourceBookID != offer.bookID { return changed }
        return target.matchesDetailOffer(offer) ? nil : changed
    }
    private func discardProviderPlan(_ id: String) {
        plans[id] = nil
        resumeData[id] = nil
        resumeURLs[id] = nil
        pausedTokens[id] = nil
        cancellationCheckpoints[id] = nil
        networkPaused.remove(id)
    }
    private func matches(_ token: DownloadToken) -> Bool {
        guard let index = self.index(token.jobID) else { return false }
        guard jobs[index].generation == token.generation && jobs[index].currentFile == token.fileIndex else { return false }
        guard currentRecord(jobs[index]) else {
            suspend(id: token.jobID, state: .cancelled, message: "This book was removed. Audio was not attached.")
            return false
        }
        return true
    }
    private func enforceNetworkPolicy() {
        let tightened = lastNetworkMode != networkPolicy.mode && networkPolicy.mode == .unmetered
        lastNetworkMode = networkPolicy.mode
        transport.setUnmeteredOnly(networkPolicy.mode == .unmetered)
        let reason = networkPolicy.blockReason ?? (tightened ? "Download network changed. Tap Resume to continue on an unmetered connection." : nil)
        guard let reason else { return } // Manual Resume preserves listener intent.
        for job in jobs where [DownloadState.downloading, .resolving, .queued].contains(job.state) {
            networkPaused.insert(job.id)
            suspend(id: job.id, state: .paused, message: reason, startNext: false)
        }
    }
    private func kick() {
        if networkPolicy.blockReason != nil { enforceNetworkPolicy(); return }
        guard !jobs.contains(where: { $0.state.isActive }) else { return }
        guard let job = jobs.filter({ $0.state == .queued }).min(by: { $0.createdAt < $1.createdAt }) else { return }
        if let problem = attachmentProblem(for: job) { fail(job.id, problem); kick(); return }
        guard let plan = plans[job.id] else {
            if let index = self.index(job.id) { jobs[index].state = .paused; jobs[index].errorMessage = "Resume to request fresh source links."; saveOrReport() }
            kick(); return
        }
        startNext(job.id, plan: plan)
    }
    private func startNext(_ id: String, plan: DownloadPlan) {
        guard let index = self.index(id), currentRecord(jobs[index]) else { fail(id, "This book was removed. Audio was not attached."); return }
        let missing = jobs[index].descriptors.firstIndex { $0.stagedName == nil }
        guard let fileIndex = missing else { publish(id); return }
        if let reason = networkPolicy.blockReason { suspend(id: id, state: .paused, message: reason, startNext: false); return }
        if let stream = plan.stream { startStream(id, acquisition: stream, hosts: plan.allowedHosts); return }
        guard plan.files.indices.contains(fileIndex) else { fail(id, "The source changed its chapter list. Retry to refresh it."); return }
        let token = DownloadToken(jobID: id, generation: jobs[index].generation, fileIndex: fileIndex)
        if let role = jobs[index].descriptors[fileIndex].streamRole {
            do {
                let completed = DownloadJob.safeByteTotal(jobs[index].descriptors.compactMap(\.completedBytes))
                guard completed < AudioStreamAssembler.totalLimit,
                      AudioStreamAssembler.acceptsTransfer(role: role, completed: completed, received: 0, expected: jobs[index].descriptors[fileIndex].expectedBytes) else {
                    throw DownloadFailure.invalid("This stream exceeded its supported size.")
                }
                let folder = try stagingDirectory(id)
                let cap = role == .initialization ? AudioStreamAssembler.initializationLimit : AudioStreamAssembler.mediaLimit
                if let free = try folder.resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey]).volumeAvailableCapacityForImportantUsage {
                    guard free > cap + 64 * 1024 * 1024 else { throw DownloadFailure.invalid("Free storage before downloading more stream parts.") }
                }
            } catch { fail(id, Self.safeMessage(error)); return }
        }
        let previousReceived = jobs[index].currentFile == fileIndex ? jobs[index].receivedBytes : 0
        jobs[index].currentFile = fileIndex; jobs[index].receivedBytes = 0
        jobs[index].expectedBytes = jobs[index].descriptors[fileIndex].expectedBytes
        jobs[index].state = .downloading; jobs[index].errorMessage = nil
        do { try persist() } catch { fail(id, "The download record could not be saved. Free storage and retry."); return }
        let file = plan.files[fileIndex]
        let reusable = file.redirectPolicy.allowsResumeData && resumeURLs[id] == file.url ? resumeData[id] : nil
        resumeData[id] = nil; pausedTokens[id] = nil; resumeURLs[id] = file.redirectPolicy.allowsResumeData ? file.url : nil
        if reusable != nil { jobs[index].receivedBytes = previousReceived }
        transport.setUnmeteredOnly(networkPolicy.mode == .unmetered)
        transferTiming[id] = DownloadRemainingTimeEstimator(clock: progressClock)
        taskIDs[id] = transport.start(url: file.url, token: token, resumeData: reusable, policy: file.redirectPolicy)
    }
    private func receive(_ event: DownloadTransferEvent) {
        switch event {
        case .progress(let token, let received, let expected):
            guard matches(token), let index = self.index(token.jobID), jobs[index].state == .downloading else { return }
            let role = jobs[index].descriptors[token.fileIndex].streamRole
            let limit = role == .initialization ? AudioStreamAssembler.initializationLimit : role == .media ? AudioStreamAssembler.mediaLimit : AudioStreamAssembler.totalLimit
            let completed = DownloadJob.safeByteTotal(jobs[index].descriptors.compactMap(\.completedBytes))
            guard received <= limit, expected.map({ $0 <= limit }) ?? true,
                  role.map({ AudioStreamAssembler.acceptsTransfer(role: $0, completed: completed, received: received, expected: expected) }) ?? true else {
                cancel(id: token.jobID); fail(token.jobID, "This audio download exceeded the supported size."); return
            }
            transferTiming[token.jobID]?.update(done: max(0, received), total: jobs[index].descriptors[token.fileIndex].expectedBytes ?? expected ?? 0)
            jobs[index].receivedBytes = max(0, received)
            jobs[index].expectedBytes = jobs[index].descriptors[token.fileIndex].expectedBytes ?? expected
            if Date().timeIntervalSince(lastPersist) >= 1 { saveOrReport() }
        case .finished(let token, let file):
            guard matches(token), let index = self.index(token.jobID), jobs[index].state == .downloading else {
                if isOwnedInbox(file) { try? FileManager.default.removeItem(at: file) }
                return
            }
            transferTiming[token.jobID] = nil
            taskIDs[token.jobID] = nil
            guard isOwnedInbox(file) else { fail(token.jobID, "A download returned an unsafe temporary file."); kick(); return }
            jobs[index].state = plans[token.jobID]?.files[token.fileIndex].preparation == nil ? .checking : .preparing
            jobs[index].preparationProgress = nil
            saveOrReport()
            work[token.jobID] = Task { [weak self] in await self?.check(file, token: token) }
        case .failed(let token, let cancelled, let data):
            if cancellationCheckpoints[token.jobID] == token { cancellationCheckpoints[token.jobID] = nil }
            if pausedTokens[token.jobID] == token, let index = self.index(token.jobID), [.paused, .cancelled].contains(jobs[index].state) {
                if let data, !jobs[index].requiresProviderRefresh { resumeData[token.jobID] = data }
                return
            }
            guard matches(token), let index = self.index(token.jobID), jobs[index].state == .downloading else { return }
            taskIDs[token.jobID] = nil
            if cancelled {
                fail(token.jobID, "The transfer was interrupted. Retry to continue.")
            } else if jobs[index].requiresProviderRefresh, jobs[index].sourceID == "downpour" {
                fail(token.jobID, DownpourDelivery.reverify)
            } else {
                fail(token.jobID, "Check your connection and retry to request fresh download links.")
            }
            kick()
        }
    }
    private func check(_ file: URL, token: DownloadToken) async {
        defer { if isOwnedInbox(file) { try? FileManager.default.removeItem(at: file) } }
        do {
            guard let index = self.index(token.jobID), matches(token) else { return }
            let descriptor = jobs[index].descriptors[token.fileIndex]
            var audioFile = file
            var transferredBytes: Int64?
            var preparedOutput: URL?
            defer { if let preparedOutput, isOwnedInbox(preparedOutput) { try? FileManager.default.removeItem(at: preparedOutput) } }
            let bytes: Int64
            if let input = plans[token.jobID]?.files[token.fileIndex], let preparation = input.preparation {
                let prepared = try await protectedPreparer.prepare(input: file, preparation: preparation, chapters: input.chapters,
                    expectedBytes: descriptor.expectedBytes) { [weak self] fraction in
                    Task { @MainActor [weak self] in
                        guard let self, self.matches(token), let index = self.index(token.jobID),
                              self.jobs[index].state == .preparing, fraction.isFinite, (0...1).contains(fraction) else { return }
                        self.jobs[index].preparationProgress = fraction
                        self.continuation?.update(self.jobs[index])
                    }
                }
                preparedOutput = prepared.url
                guard isOwnedInbox(prepared.url) else { throw LibraryError.unsafePath }
                audioFile = prepared.url; bytes = prepared.outputBytes; transferredBytes = prepared.inputBytes
            } else if let role = descriptor.streamRole {
                let probe = Task.detached { try AudioStreamAssembler.validatePart(file, role: role) }
                bytes = try await withTaskCancellationHandler { try await probe.value } onCancel: { probe.cancel() }
                guard matches(token), let current = self.index(token.jobID) else { return }
                let completed = DownloadJob.safeByteTotal(jobs[current].descriptors.compactMap(\.completedBytes))
                guard completed <= AudioStreamAssembler.totalLimit - bytes else { throw DownloadFailure.invalid("This stream exceeded its supported size.") }
            } else {
                guard descriptor.protectionKind == nil else { throw ProtectedAudioError.invalidCredential }
                bytes = try await DownloadAudioValidator.shared.validate(file, expectedBytes: descriptor.expectedBytes)
            }
            try Task.checkCancellation()
            guard matches(token), let index = self.index(token.jobID), [.checking, .preparing].contains(jobs[index].state) else { return }
            let name = Self.stagingName(index: token.fileIndex, filename: descriptor.protectionKind == nil ? descriptor.filename : "prepared.m4b")
            let destination = try stagedFile(id: token.jobID, name: name)
            if FileManager.default.fileExists(atPath: destination.path) { try FileManager.default.removeItem(at: destination) }
            try FileManager.default.moveItem(at: audioFile, to: destination)
            jobs[index].descriptors[token.fileIndex].stagedName = name
            jobs[index].descriptors[token.fileIndex].completedBytes = bytes
            jobs[index].descriptors[token.fileIndex].transferredBytes = transferredBytes
            jobs[index].preparationProgress = nil
            jobs[index].receivedBytes = 0; jobs[index].expectedBytes = nil
            try persist()
            work[token.jobID] = nil
            if let plan = plans[token.jobID] { startNext(token.jobID, plan: plan) }
            else { pause(id: token.jobID) }
        } catch {
            guard matches(token) else { return }
            fail(token.jobID, Self.safeMessage(error)); work[token.jobID] = nil; kick()
        }
    }
    private func startStream(_ id: String, acquisition: StreamAcquisition, hosts: Set<String>) {
        guard let index = self.index(id), jobs[index].streamKind == acquisition.kind else { fail(id, "The stream source changed. Retry it."); return }
        let token = DownloadToken(jobID: id, generation: jobs[index].generation, fileIndex: 0)
        jobs[index].currentFile = 0; jobs[index].state = .downloading; jobs[index].errorMessage = nil
        saveOrReport()
        work[id] = Task { [weak self] in
            guard let self else { return }
            do {
                let workspace = try self.stagingDirectory(id).appending(path: "stream", directoryHint: .isDirectory)
                let output = try await self.streamPreparer.prepare(acquisition: acquisition, allowedHosts: hosts, workspace: workspace, unmeteredOnly: self.networkPolicy.mode == .unmetered, cancelled: { false }, progress: { [weak self] fraction in
                    Task { @MainActor in
                        guard let self, self.matches(token), let index = self.index(id), fraction.isFinite, (0...1).contains(fraction),
                              [.downloading, .preparing].contains(self.jobs[index].state) else { return }
                        self.jobs[index].preparationProgress = fraction
                        self.jobs[index].state = fraction >= 0.9 ? .preparing : .downloading
                        if Date().timeIntervalSince(self.lastPersist) >= 1 { self.saveOrReport() }
                    }
                })
                guard self.matches(token), let checking = self.index(id), !Task.isCancelled else { try? FileManager.default.removeItem(at: output); return }
                self.jobs[checking].state = .checking
                self.jobs[checking].preparationProgress = nil
                self.saveOrReport()
                let bytes = try await self.streamValidator(output)
                guard self.matches(token), let index = self.index(id), !Task.isCancelled else { try? FileManager.default.removeItem(at: output); return }
                let destination = try self.stagedFile(id: id, name: "0000.m4b")
                if FileManager.default.fileExists(atPath: destination.path) { try FileManager.default.removeItem(at: destination) }
                try FileManager.default.moveItem(at: output, to: destination)
                self.jobs[index].descriptors[0].stagedName = "0000.m4b"
                self.jobs[index].descriptors[0].completedBytes = bytes
                self.jobs[index].preparationProgress = nil
                try self.persist()
                self.work[id] = nil
                self.publish(id)
            } catch {
                guard self.matches(token) else { return }
                self.fail(id, Self.safeMessage(error)); self.work[id] = nil; self.kick()
            }
        }
    }

    private func publish(_ id: String) {
        guard let index = self.index(id), currentRecord(jobs[index]) else { fail(id, "This book was removed. Audio was not attached."); return }
        jobs[index].state = jobs[index].streamFormat == nil ? .saving : .preparing; jobs[index].errorMessage = nil; saveOrReport()
        let generation = jobs[index].generation
        work[id] = Task { [weak self] in
            guard let self, let initial = self.index(id), self.jobs[initial].generation == generation else { return }
            let job = self.jobs[initial]
            do {
                if let problem = self.attachmentProblem(for: job) { throw DownloadFailure.invalid(problem) }
                var inputs = try job.descriptors.map { descriptor -> DownloadedAudioFile in
                    guard let name = descriptor.stagedName else { throw DownloadFailure.invalid("A chapter is missing. Retry this download.") }
                    return DownloadedAudioFile(url: try self.stagedFile(id: id, name: name), title: descriptor.title, filename: descriptor.protectionKind == nil ? descriptor.filename : URL(fileURLWithPath: descriptor.filename).deletingPathExtension().lastPathComponent + ".m4b")
                }
                var assembled: URL?
                defer { if let assembled { try? FileManager.default.removeItem(at: assembled) } }
                if job.streamFormat != nil {
                    let parts = try job.descriptors.map { descriptor -> (URL, StreamPartRole) in
                        guard let name = descriptor.stagedName, let role = descriptor.streamRole else { throw DownloadFailure.invalid("A stream part is missing.") }
                        return (try self.stagedFile(id: id, name: name), role)
                    }
                    let destination = self.inbox.appending(path: UUID().uuidString + ".m4a")
                    assembled = destination
                    let assembly = Task.detached { try await AudioStreamAssembler.assemble(parts, destination: destination) }
                    _ = try await withTaskCancellationHandler { try await assembly.value } onCancel: { assembly.cancel() }
                    guard let current = self.index(id), self.jobs[current].generation == generation,
                          self.jobs[current].state == .preparing, self.currentRecord(self.jobs[current]) else { throw CancellationError() }
                    self.jobs[current].state = .saving; self.saveOrReport()
                    inputs = [DownloadedAudioFile(url: destination, title: self.jobs[current].title, filename: "Stream.m4a")]
                }
                try await self.library.attachDownloadedAudio(inputs, to: job.bookID, acquisitionBook: job.acquisitionBook) { [weak self] in
                    guard let self, let index = self.index(id) else { return false }
                    return self.jobs[index].generation == generation && self.jobs[index].state == .saving &&
                        self.attachmentProblem(for: self.jobs[index]) == nil
                }
                guard let index = self.index(id), self.jobs[index].generation == generation, self.jobs[index].state == .saving else { return }
                if job.acquisitionProvider == "torbox" {
                    self.jobs[index].torBoxAudioDirectory = self.library.books.first { $0.persistentModelID == job.libraryRecordID }?.audioDirectory
                }
                self.jobs[index].state = .ready; self.jobs[index].receivedBytes = 0; self.jobs[index].expectedBytes = nil
                try self.persist()
                if self.jobs[index].acquisitionProvider == "direct" { try? self.directSecrets.remove(account: id) }
                try? self.removeStaging(id)
                self.plans[id] = nil; self.resumeData[id] = nil; self.resumeURLs[id] = nil
                self.continuation?.finish(id: id, success: true)
                self.onReady?(self.jobs[index].bookID)
            } catch {
                guard let index = self.index(id), self.jobs[index].generation == generation else { return }
                self.fail(id, self.attachmentProblem(for: job) ?? Self.safeMessage(error))
            }
            self.work[id] = nil; self.kick()
        }
    }
    private func suspend(id: String, state: DownloadState, message: String?, startNext: Bool = true) {
        transferTiming[id] = nil
        guard let index = self.index(id), jobs[index].state != .ready else { return }
        continuation?.finish(id: id, success: false)
        let old = DownloadToken(jobID: id, generation: jobs[index].generation, fileIndex: jobs[index].currentFile)
        pausedTokens[id] = old
        jobs[index].generation = UUID().uuidString; jobs[index].state = state; jobs[index].preparationProgress = nil; jobs[index].errorMessage = message
        resolutionTasks[id]?.cancel(); resolutionTasks[id] = nil
        work[id]?.cancel(); work[id] = nil
        if let task = taskIDs.removeValue(forKey: id) { cancellationCheckpoints[id] = old; transport.cancel(id: task) }
        if jobs[index].requiresProviderRefresh {
            discardProviderPlan(id)
            jobs[index].receivedBytes = 0
            jobs[index].expectedBytes = nil
        }
        if state == .cancelled, plans[id]?.files.contains(where: { $0.preparation != nil }) == true { plans[id] = nil; resumeData[id] = nil; resumeURLs[id] = nil }
        if state == .cancelled, jobs[index].acquisitionProvider == "torbox" {
            plans[id] = nil; resumeData[id] = nil; resumeURLs[id] = nil; pausedTokens[id] = nil
        }
        saveOrReport()
        if startNext { kick() }
    }
    private func fail(_ id: String, _ message: String) {
        transferTiming[id] = nil
        guard let index = self.index(id) else { return }
        continuation?.finish(id: id, success: false)
        if jobs[index].requiresProviderRefresh { discardProviderPlan(id) }
        jobs[index].state = .failed; jobs[index].errorMessage = message
        saveOrReport()
    }
    private func persist() throws {
        guard persistenceAvailable else { throw DownloadFailure.invalid("The downloads record is unavailable.") }
        let data = try JSONEncoder().encode(jobs)
        try data.write(to: root.appending(path: "jobs.json"), options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
        lastPersist = Date()
        for job in jobs where job.state.isActive || job.state == .queued { continuation?.update(job) }
    }
    private func saveOrReport() {
        do { try persist() }
        catch { errorMessage = "The download record could not be saved. Existing audio has been kept." }
    }
    private func validateLedger() throws {
        let requests = jobs.compactMap(\.acquisitionRequestID)
        guard Set(requests).count == requests.count else { throw TorBoxError.malformedResponse }
        for job in jobs {
            if let request = job.acquisitionRequestID {
                guard UUID(uuidString: request) != nil, job.acquisitionProvider == "torbox" else { throw TorBoxError.malformedResponse }
            }
            if job.acquisitionProvider == ManualAudioStore.provider {
                guard job.sourceID == ManualAudioStore.sourceID,
                      UUID(uuidString: job.sourceBookID) != nil,
                      job.acquisitionRequestID == nil, job.torBoxAcquisition == nil,
                      job.acquisitionBook == nil, job.streamKind == nil, job.descriptors.allSatisfy({ $0.protectionKind == nil }),
                      Self.validStreamRoles(job.descriptors.map(\.streamRole), format: job.streamFormat) else {
                    throw DownloadFailure.invalid("The saved manual download record is invalid.")
                }
                if job.streamFormat != nil {
                    guard DownloadJob.safeByteTotal(job.descriptors.compactMap(\.completedBytes)) <= AudioStreamAssembler.totalLimit,
                          job.descriptors.allSatisfy({ descriptor in
                              let cap = descriptor.streamRole == .initialization ? AudioStreamAssembler.initializationLimit : AudioStreamAssembler.mediaLimit
                              return descriptor.identity?.range(of: "^[a-f0-9]{64}$", options: .regularExpression) != nil &&
                                  (descriptor.completedBytes.map { $0 <= cap } ?? true) && (descriptor.expectedBytes.map { $0 <= cap } ?? true)
                          }) else { throw DownloadFailure.invalid("The saved stream parts are invalid.") }
                }
                continue
            }
            guard job.streamFormat == nil, job.descriptors.allSatisfy({ $0.streamRole == nil }) else { throw DownloadFailure.invalid("The saved stream record is invalid.") }
            if job.streamKind != nil {
                guard [nil, "direct"].contains(job.acquisitionProvider), job.torBoxAcquisition == nil, job.descriptors.count == 1,
                      job.descriptors[0].filename == "offline.m4b" else { throw StreamFailure.unsupported }
            }
            if job.acquisitionProvider == "direct" {
                guard job.torBoxAcquisition == nil, job.acquisitionRequestID == nil, job.acquisitionBook == nil,
                      job.descriptors.count == 1, job.descriptors[0].protectionKind == nil else { throw DownloadFailure.invalid("The direct download record is invalid.") }
                continue
            }
            if job.acquisitionProvider == nil && job.torBoxAcquisition == nil { continue }
            guard job.acquisitionProvider == "torbox", let reference = job.torBoxAcquisition,
                  reference.selected.count == job.descriptors.count else { throw TorBoxError.malformedResponse }
            try reference.validateStructure()
            for (selected, descriptor) in zip(reference.selected, job.descriptors) {
                guard descriptor.identity == (try reference.stableIdentity(for: selected)), descriptor.expectedBytes == selected.expectedBytes,
                      descriptor.title == selected.sourcePath else { throw TorBoxError.malformedResponse }
            }
        }
        guard jobs.count <= 1_000, Set(jobs.map(\.id)).count == jobs.count,
              jobs.allSatisfy({ UUID(uuidString: $0.id) != nil && UUID(uuidString: $0.generation) != nil && $0.descriptors.count <= ($0.streamFormat == nil ? 500 : 10_001) &&
                  !$0.descriptors.isEmpty && $0.currentFile >= 0 && $0.currentFile < $0.descriptors.count && $0.receivedBytes >= 0 && $0.receivedBytes <= 16 * 1024 * 1024 * 1024 && $0.descriptors.allSatisfy { d in
                      (d.stagedName.map(Self.safeLeaf) ?? true) &&
                      (d.expectedBytes.map { $0 > 0 && $0 <= 16 * 1024 * 1024 * 1024 } ?? true) &&
                      (d.completedBytes.map { $0 > 0 && $0 <= 16 * 1024 * 1024 * 1024 } ?? true) &&
                      (d.transferredBytes.map { $0 > 0 && $0 <= 16 * 1024 * 1024 * 1024 } ?? true) &&
                      (d.protectionKind.map { ["aax", "aaxc"].contains($0) } ?? true)
                  } }) else { throw DownloadFailure.invalid("The saved downloads record is invalid.") }
    }
    private static func descriptors(_ files: [DownloadFile], hosts: Set<String>, allowStableIdentity: Bool = false, streamFormat: ManualStreamFormat? = nil) throws -> [DownloadDescriptor] {
        guard !files.isEmpty, files.count <= (streamFormat == nil ? 500 : 10_001),
              streamFormat == nil ? files.allSatisfy({ $0.streamRole == nil }) : validStreamRoles(files.map(\.streamRole), format: streamFormat),
              streamFormat == nil || files.allSatisfy({ $0.preparation == nil && $0.chapters.isEmpty && $0.stableIdentity != nil }) else { throw DownloadFailure.invalid("The download returned an invalid audio or stream part list.") }
        var urls = Set<URL>()
        return try files.map { file in
            try DownloadURLPolicy.initial(file.url, allowedHosts: hosts)
            if case .kobo(let authorization) = file.redirectPolicy {
                _ = try authorization.request(file.url, redirects: 0)
            } else {
                try file.redirectPolicy.validate(file.url)
            }
            guard file.stableIdentity == nil || ((allowStableIdentity || streamFormat != nil) && file.stableIdentity?.range(of: "^[a-f0-9]{64}$", options: .regularExpression) != nil) else { throw TorBoxError.malformedResponse }
            try file.preparation?.validate()
            guard urls.insert(file.url).inserted, file.expectedBytes.map({ $0 > 0 && $0 <= 16 * 1024 * 1024 * 1024 }) ?? true,
                  !file.filename.isEmpty, file.filename.count <= 1_000 else { throw DownloadFailure.invalid("The source returned invalid audio file descriptors.") }
            let identity = file.stableIdentity ?? SHA256.hash(data: Data(file.url.absoluteString.utf8)).map { String(format: "%02x", $0) }.joined()
            return DownloadDescriptor(filename: file.filename, title: file.title ?? file.filename, expectedBytes: file.expectedBytes, identity: identity, protectionKind: file.preparation?.kind, streamRole: file.streamRole)
        }
    }
    private static func validStreamRoles(_ roles: [StreamPartRole?], format: ManualStreamFormat?) -> Bool {
        guard let format else { return roles.count == 1 && roles.first! == nil }
        return format != .audio && roles.count >= 2 && roles.count <= 10_001 && roles.first! == .initialization && roles.dropFirst().allSatisfy({ $0 == .media })
    }
    private static func safeLeaf(_ name: String) -> Bool { !name.isEmpty && name != "." && name != ".." && !name.contains("/") && !name.contains("\\") }
    private static func stagingName(index: Int, filename: String) -> String {
        let suffix = URL(fileURLWithPath: filename).pathExtension.lowercased()
        let ext = ["mp3", "m4a", "m4b", "wav", "aac", "flac", "aiff", "aif", "caf", "opus", "ogg", "oga"].contains(suffix) ? suffix : "audio"
        return String(format: "%04d", index) + "." + ext
    }
    private func stagingDirectory(_ id: String) throws -> URL {
        guard UUID(uuidString: id) != nil else { throw LibraryError.unsafePath }
        let directory = root.appending(path: id, directoryHint: .isDirectory).standardizedFileURL
        guard directory.resolvingSymlinksInPath().pathComponents == directory.pathComponents else { throw LibraryError.unsafePath }
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        return directory
    }
    private func stagedFile(id: String, name: String) throws -> URL {
        guard Self.safeLeaf(name) else { throw LibraryError.unsafePath }
        let file = try stagingDirectory(id).appending(path: name).standardizedFileURL
        guard file.resolvingSymlinksInPath().pathComponents == file.pathComponents else { throw LibraryError.unsafePath }
        return file
    }
    private func removeStaging(_ id: String) throws {
        let directory = try stagingDirectory(id)
        if FileManager.default.fileExists(atPath: directory.path) { try FileManager.default.removeItem(at: directory) }
    }
    private func isOwnedInbox(_ file: URL) -> Bool {
        let normalized = file.standardizedFileURL
        return normalized.isFileURL && normalized.deletingLastPathComponent().pathComponents == inbox.pathComponents &&
            normalized.resolvingSymlinksInPath().pathComponents == normalized.pathComponents
    }
    private static func regularSize(_ url: URL) -> Int64? {
        guard let values = try? url.resourceValues(forKeys: [.isRegularFileKey, .fileSizeKey]), values.isRegularFile == true,
              let size = values.fileSize else { return nil }
        return Int64(size)
    }
    private static func safeMessage(_ error: Error) -> String {
        if let failure = error as? TorBoxError { return failure.localizedDescription }
        if let failure = error as? KoboError { return failure.localizedDescription }
        if let failure = error as? LibroError { return failure.localizedDescription }
        if error is DownloadAudioValidationError { return "This file couldn’t be verified as playable audio. Retry or choose another recording." }
        if let failure = error as? DownloadFailure {
            let message = failure.localizedDescription
            guard !message.contains("://"), !message.localizedCaseInsensitiveContains("Bearer ") else {
                return "The source couldn’t refresh this recording. Check your account in Sources and retry."
            }
            return message
        }
        if let failure = error as? LibraryError { return failure.localizedDescription }
        if let failure = error as? ProtectedAudioError { return failure.localizedDescription }
        return "The download could not finish. Existing audio has been kept. Retry when ready."
    }
}
