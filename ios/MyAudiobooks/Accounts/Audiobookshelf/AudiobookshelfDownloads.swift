import Foundation
import Observation

struct AudiobookshelfDownloadJob: Identifiable, Codable, Sendable {
    let id: UUID
    let connectionID: UUID
    let userID: String
    let itemID: String
    let bookID: String
    let title: String
    var revision: String
    var generation: UUID
    var state: LibbyDownloadJob.State
    var received: Int64 = 0
    var completedTracks: Int = 0
    var error: String?
    var mappingID: UUID?
}
@MainActor @Observable final class AudiobookshelfDownloads {
    private(set) var jobs: [AudiobookshelfDownloadJob] = []
    private(set) var recoveryError: String?
    private let service: AudiobookshelfService
    private let library: LibraryStore
    private let root: URL
    private let mediaFetch: (@Sendable (URLRequest, URL) async throws -> Void)?
    let continuation: DownloadContinuation
    @ObservationIgnored private var admissions: [UUID: DownloadContinuationToken] = [:]
    @ObservationIgnored private var expectedTotals: [UUID: Int64] = [:]
    @ObservationIgnored private var work: [UUID: Task<Void, Never>] = [:]
    @ObservationIgnored private var stopping: [UUID: Task<Void, Never>] = [:]
    private var available = true
    var visibleJobs: [AudiobookshelfDownloadJob] { jobs.filter { belongsToSelection($0) } }

    private func belongsToSelection(_ job: AudiobookshelfDownloadJob) -> Bool {
        guard let mapping = service.mapping(bookID: job.bookID) else { return false }
        return mapping.connectionID == job.connectionID && mapping.userID == job.userID &&
            mapping.itemID == job.itemID && (job.mappingID == nil || job.mappingID == mapping.id)
    }
    init(service: AudiobookshelfService, library: LibraryStore, root: URL, continuation: DownloadContinuation? = nil,
         mediaFetch: (@Sendable (URLRequest, URL) async throws -> Void)? = nil) {
        self.service = service; self.library = library; self.root = root; self.mediaFetch = mediaFetch
        self.continuation = continuation ?? DownloadContinuation()
        do {
            try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true, attributes: [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication])
            if let data = try? Data(contentsOf: root.appending(path: "jobs.json")) {
                guard data.count <= 4 * 1024 * 1024 else { throw AudiobookshelfError.invalidResponse }
                jobs = try JSONDecoder().decode([AudiobookshelfDownloadJob].self, from: data)
                for i in jobs.indices where ![.ready, .paused, .failed, .cancelled].contains(jobs[i].state) { jobs[i].state = .paused }
            }
        } catch { available = false; recoveryError = "Saved server transfers could not be opened. Existing records and audio were kept." }
        self.continuation.onAsyncExpiration = { [weak self] id, token in
            guard let self, let id = UUID(uuidString: id), self.admissions[id] == token else { return }
            self.pause(id); await self.stopping[id]?.value
        }
    }
    func handleBackground() {
        for job in jobs where ![.ready, .paused, .failed, .cancelled].contains(job.state) {
            guard let token = admissions[job.id] else { pause(job.id); continue }
            Task { @MainActor [weak self] in
                guard let self else { return }
                await self.continuation.settleForBackground(id: job.id.uuidString, token: token,
                    isCurrent: { [weak self] in self?.jobs.contains { $0.id == job.id && $0.generation == job.generation } == true },
                    pauseAndCheckpoint: { [weak self] in self?.pause(job.id); await self?.stopping[job.id]?.value })
            }
        }
    }
    func pause(_ id: UUID, cancel: Bool = false) {
        let task = work.removeValue(forKey: id); task?.cancel(); let prior = stopping[id]
        let admission = admissions.removeValue(forKey: id)
        stopping[id] = Task { @MainActor [weak self] in
            await prior?.value; await task?.value
            if let admission { self?.continuation.finish(id: id.uuidString, success: false, token: admission) }
        }
        guard let i = jobs.firstIndex(where: { $0.id == id }), jobs[i].state != .ready else { return }
        jobs[i].generation = UUID(); jobs[i].state = cancel ? .cancelled : .paused; try? persist()
    }
    func disconnect() { for job in jobs where ![.ready, .paused, .failed, .cancelled].contains(job.state) { pause(job.id) } }
    @discardableResult func start(item: AudiobookshelfItem) throws -> UUID {
        guard available, let connection = service.connection, connection.canDownload else { throw AudiobookshelfError.permission }
        let book = try service.importItem(item)
        return try start(bookID: book.id)
    }
    @discardableResult func start(bookID: String) throws -> UUID {
        guard available, service.connection?.canDownload == true, let mapping = service.mapping(bookID: bookID),
              let book = service.liveBook(for: mapping) else { throw AudiobookshelfError.permission }
        if let prior = visibleJobs.first(where: { $0.bookID == bookID && $0.state != .cancelled }) {
            if prior.state == .ready && !library.hasAudio(book), let i = jobs.firstIndex(where: { $0.id == prior.id }) {
                jobs[i].state = .paused
            }
            if !library.hasAudio(book) { resume(prior.id) }
            return prior.id
        }
        guard !library.hasAudio(book) else { throw AudiobookshelfArchiveError.changed }
        let job = AudiobookshelfDownloadJob(id: UUID(), connectionID: mapping.connectionID, userID: mapping.userID,
            itemID: mapping.itemID, bookID: book.id, title: book.title, revision: mapping.revision,
            generation: UUID(), state: .paused, mappingID: mapping.id)
        jobs.insert(job, at: 0)
        do { try persist() } catch { jobs.removeFirst(); throw error }
        resume(job.id)
        return job.id
    }
    func resume(_ id: UUID) {
        guard available, work[id] == nil, let i = jobs.firstIndex(where: { $0.id == id }), jobs[i].state != .ready,
              let connection = service.connection, let account = service.scope, belongsToSelection(jobs[i]),
              connection.canDownload, let client = service.client else { return }
        let old = stopping[id], generation = UUID(), job = jobs[i]
        jobs[i].generation = generation; jobs[i].state = .authorizing; jobs[i].error = nil; try? persist()
        work[id] = Task { [weak self] in
            guard let self else { return }
            do {
                await old?.value; try self.check(id, generation, account)
                let admission = self.continuation.beginWithToken(id: id.uuidString, title: job.title); self.admissions[id] = admission
                let item = try await client.item(job.itemID)
                guard item.libraryID == connection.libraryID, !item.tracks.isEmpty else { throw AudiobookshelfError.invalidResponse }
                try self.check(id, generation, account)
                try self.service.adoptExpandedMedia(item, bookID: job.bookID)
                guard let target = self.library.books.first(where: { $0.id == job.bookID }), !self.library.hasAudio(target)
                else { throw AudiobookshelfArchiveError.changed }
                let originalTracks = target.tracks, originalDirectory = target.audioDirectory
                self.expectedTotals[id] = item.bytes > 0 ? item.bytes : nil
                let folder = self.root.appending(path: id.uuidString).appending(path: item.mediaRevision)
                try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true, attributes: [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication])
                try self.edit(id, generation) { $0.revision = item.mediaRevision; $0.state = .downloading; $0.received = 0; $0.completedTracks = 0 }
                var result: [DownloadedAudioFile] = []
                for (index, track) in item.tracks.enumerated() {
                    try self.check(id, generation, account)
                    let url = try client.policy.resolve(track.reference)
                    let supported = ["mp3", "m4b", "m4a", "aac", "flac", "ogg", "opus", "wav"]
                    let mimeExtensions = ["audio/mpeg": "mp3", "audio/mp4": "m4b", "audio/aac": "aac", "audio/flac": "flac", "audio/ogg": "ogg", "audio/opus": "opus", "audio/wav": "wav"]
                    let ext = supported.contains(url.pathExtension.lowercased()) ? url.pathExtension.lowercased() : mimeExtensions[track.mimeType?.lowercased() ?? ""] ?? ""
                    guard supported.contains(ext) else { throw AudiobookshelfError.invalidResponse }
                    let file = folder.appending(path: String(format: "%04d", index) + "." + ext)
                    var reusable = false
                    if FileManager.default.fileExists(atPath: file.path) {
                        reusable = (try? await DownloadAudioValidator.shared.validate(file, expectedBytes: nil)) != nil
                    }
                    if !reusable {
                        let partial = folder.appending(path: String(format: "%04d.partial", index)); try? FileManager.default.removeItem(at: partial)
                        try await self.fetch(url, client: client, policy: client.policy, destination: partial, id: id, generation: generation, account: account)
                        _ = try await DownloadAudioValidator.shared.validate(partial, expectedBytes: nil)
                        try self.check(id, generation, account); try? FileManager.default.removeItem(at: file); try FileManager.default.moveItem(at: partial, to: file)
                    }
                    result.append(DownloadedAudioFile(url: file, title: track.title, filename: file.lastPathComponent))
                    try self.edit(id, generation) { $0.completedTracks = index + 1 }
                }
                try self.check(id, generation, account); try self.edit(id, generation) { $0.state = .saving }
                self.report(id, saving: true)
                while self.library.isImporting { try await Task.sleep(for: .milliseconds(100)); try self.check(id, generation, account) }
                guard !self.library.hasAudio(target) else { throw AudiobookshelfArchiveError.changed }
                try await self.library.attachDownloadedAudio(result, to: job.bookID) { [weak self] in
                    guard let self, self.current(id, generation, account) else { return false }
                    return self.library.books.contains(where: { $0 === target }) &&
                        target.tracks == originalTracks && target.audioDirectory == originalDirectory
                }
                try self.check(id, generation, account); try self.edit(id, generation) { $0.state = .ready }
                try? FileManager.default.removeItem(at: folder)
                if let admission = self.admissions.removeValue(forKey: id) { self.continuation.finish(id: id.uuidString, success: true, token: admission) }
            } catch is CancellationError { }
            catch { if self.current(id, generation, account) { try? self.edit(id, generation) { $0.state = .failed; $0.error = self.service.safe(error) } } }
            if self.jobs.first(where: { $0.id == id })?.generation == generation {
                if let admission = self.admissions.removeValue(forKey: id) { self.continuation.finish(id: id.uuidString, success: false, token: admission) }
                self.work[id] = nil
            }
        }
    }
    private func fetch(_ url: URL, client: AudiobookshelfClient, policy: AudiobookshelfURLPolicy, destination: URL, id: UUID, generation: UUID, account: AudiobookshelfScope) async throws {
        if let mediaFetch {
            _ = try policy.check(url)
            let request = try await client.authenticatedRequest(url)
            try await mediaFetch(request, destination)
            try check(id, generation, account)
            return
        }
        let config = URLSessionConfiguration.ephemeral; config.httpShouldSetCookies = false; config.timeoutIntervalForRequest = 30; config.timeoutIntervalForResource = 604800
        let session = URLSession(configuration: config, delegate: AudiobookshelfRedirectGuard(policy), delegateQueue: nil); defer { session.invalidateAndCancel() }
        var request = try await client.authenticatedRequest(url)
        var opened = try await session.bytes(for: request)
        if (opened.1 as? HTTPURLResponse)?.statusCode == 401 { _ = try await client.me(); request = try await client.authenticatedRequest(url); opened = try await session.bytes(for: request) }
        guard let response = opened.1 as? HTTPURLResponse else { throw AudiobookshelfError.invalidResponse }; try AudiobookshelfClient.checkStatus(response.statusCode)
        guard response.statusCode == 200, response.mimeType?.hasPrefix("audio/") == true || response.mimeType == "application/octet-stream" else { throw AudiobookshelfError.invalidResponse }
        FileManager.default.createFile(atPath: destination.path, contents: nil)
        let file = try FileHandle(forWritingTo: destination); defer { try? file.close() }; var buffer = Data(), total: Int64 = 0
        for try await byte in opened.0 {
            buffer.append(byte)
            if buffer.count >= 65536 {
                try check(id, generation, account); total += Int64(buffer.count); guard total <= 16 * 1024 * 1024 * 1024 else { throw AudiobookshelfError.invalidResponse }
                try file.write(contentsOf: buffer); try edit(id, generation) { $0.received += Int64(buffer.count) }; report(id); buffer.removeAll(keepingCapacity: true)
            }
        }
        try check(id, generation, account); try file.write(contentsOf: buffer); total += Int64(buffer.count)
        guard total > 0, response.expectedContentLength < 0 || total == response.expectedContentLength else { throw AudiobookshelfError.invalidResponse }
    }
    private func report(_ id: UUID, saving: Bool = false) {
        guard let job = jobs.first(where: { $0.id == id }), let token = admissions[id] else { return }
        if let total = expectedTotals[id] {
            let budget = NativeTorrentWorkBudget(selectedBytes: total)
            continuation.update(id: id.uuidString, title: job.title, subtitle: saving ? "Saving audio to Library" : "Downloading server audio",
                completed: saving ? budget.phaseCompleted(9000) : min(budget.network, job.received), total: budget.total, token: token)
        } else { continuation.update(id: id.uuidString, title: job.title, subtitle: saving ? "Saving audio to Library" : "Downloading server audio", completed: job.received, total: -1, token: token) }
    }
    private func current(_ id: UUID, _ generation: UUID, _ account: AudiobookshelfScope) -> Bool {
        service.scope == account && jobs.contains { $0.id == id && $0.generation == generation && belongsToSelection($0) }
    }
    private func check(_ id: UUID, _ generation: UUID, _ account: AudiobookshelfScope) throws {
        try Task.checkCancellation()
        guard current(id, generation, account) else { throw AudiobookshelfError.staleAccount }
    }
    private func edit(_ id: UUID, _ generation: UUID, _ edit: (inout AudiobookshelfDownloadJob) -> Void) throws { guard let i = jobs.firstIndex(where: { $0.id == id && $0.generation == generation }) else { throw AudiobookshelfError.staleAccount }; edit(&jobs[i]); try persist() }
    private func persist() throws { guard available else { throw AudiobookshelfError.invalidResponse }; try JSONEncoder().encode(jobs).write(to: root.appending(path: "jobs.json"), options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication]) }
}
