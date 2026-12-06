import AVFoundation
import CryptoKit
import Foundation
import Observation

struct LibbyDownloadJob: Codable, Identifiable, Sendable {
    enum State: String, Codable { case authorizing, downloading, preparing, saving, ready, paused, failed, cancelled }
    let id: UUID
    let loanID: String
    let bookID: String
    let title: String
    var generation: UUID
    var state: State
    var receivedBytes: Int64 = 0
    var completedParts: Int = 0
    var totalParts: Int = 0
    var error: String?
    var accountFingerprint: String? = nil
    var planRevision: String? = nil
}
@MainActor @Observable final class LibbyDownloadCoordinator {
    private(set) var jobs: [LibbyDownloadJob] = []
    private(set) var recoveryError: String?
    private var ledgerAvailable = true
    private let root: URL
    private let account: LibbyAccountService
    private let library: LibraryStore
    let continuation: DownloadContinuation
    private let client: LibbyClient
    private let resolvePlayer: @MainActor (LibbyPlaybackAuthorization) async throws -> LibbyResolvedPlayer
    @ObservationIgnored private var transferTotals: [UUID: Int64] = [:]
    @ObservationIgnored private var admissions: [UUID: DownloadContinuationToken] = [:]
    @ObservationIgnored private var stopping: [UUID: Task<Void, Never>] = [:]
    @ObservationIgnored private var tasks: [UUID: Task<Void, Never>] = [:]
    @ObservationIgnored private var resolvers: [UUID: LibbyPlayerResolver] = [:]
    init(account: LibbyAccountService, library: LibraryStore, root: URL,
         client: LibbyClient = LibbyClient(), continuation: DownloadContinuation? = nil,
         resolvePlayer: (@MainActor (LibbyPlaybackAuthorization) async throws -> LibbyResolvedPlayer)? = nil) {
        self.account = account; self.library = library; self.root = root
        self.continuation = continuation ?? DownloadContinuation(allowQueuedAdmission: false)
        self.client = client
        self.resolvePlayer = resolvePlayer ?? { authorization in try await LibbyPlayerResolver().resolve(authorization) }
        do {
            try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true, attributes: [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication])
            if let data = try? Data(contentsOf: root.appending(path: "jobs.json")) {
                guard data.count <= 2 * 1024 * 1024 else { throw LibbyError.invalidResponse }
                jobs = try JSONDecoder().decode([LibbyDownloadJob].self, from: data)
                for i in jobs.indices where ![.ready, .cancelled, .failed, .paused].contains(jobs[i].state) { jobs[i].state = .paused; jobs[i].error = "Interrupted. Refresh your Libby loans and resume." }
            }
        } catch {
            ledgerAvailable = false
            recoveryError = "Saved Libby transfers could not be opened. Their records and audio were kept. Restore access or contact support before starting another transfer."
        }
        self.continuation.onAsyncExpiration = { [weak self] id, token in
            guard let self, let id = UUID(uuidString: id), self.admissions[id] == token else { return }
            self.pause(id: id)
            await self.stopping[id]?.value
        }
    }
    func accountChanged() {
        for job in jobs where ![.ready, .paused, .failed, .cancelled].contains(job.state) { pause(id: job.id) }
    }
    func handleBackground() {
        for job in jobs where ![.ready, .paused, .failed, .cancelled].contains(job.state) {
            guard let token = admissions[job.id] else { pause(id: job.id); continue }
            Task { @MainActor [weak self] in
                guard let self else { return }
                await self.continuation.settleForBackground(id: job.id.uuidString, token: token,
                    isCurrent: { [weak self] in self?.jobs.contains { $0.id == job.id && $0.generation == job.generation } == true },
                    pauseAndCheckpoint: { [weak self] in self?.pause(id: job.id); await self?.stopping[job.id]?.value })
            }
        }
    }
    @discardableResult func start(loan: LibbyLoan, bookID: String) throws -> UUID {
        guard ledgerAvailable else { throw LibbyError.unavailable }
        guard library.books.contains(where: { $0.id == bookID }) else { throw LibbyError.staleOperation }
        let generation = account.accountGeneration
        _ = try account.authorizedIdentity(for: loan, generation: generation)
        if let existing = jobs.first(where: { $0.loanID == loan.id && $0.bookID == bookID && $0.state != .cancelled }) { resume(id: existing.id, loan: loan); return existing.id }
        guard jobs.count < 100 else { throw LibbyError.unavailable }
        let job = LibbyDownloadJob(id: UUID(), loanID: loan.id, bookID: bookID, title: loan.title, generation: UUID(), state: .paused)
        jobs.insert(job, at: 0); try persist(); resume(id: job.id, loan: loan); return job.id
    }
    func pause(id: UUID, cancel: Bool = false) {
        let work = tasks.removeValue(forKey: id); work?.cancel(); resolvers[id] = nil
        let token = admissions.removeValue(forKey: id)
        let previous = stopping[id]
        stopping[id] = Task { @MainActor [weak self] in
            await previous?.value; await work?.value
            if let token { self?.continuation.finish(id: id.uuidString, success: false, token: token) }
        }
        guard let i = jobs.firstIndex(where: { $0.id == id }), jobs[i].state != .ready else { return }
        jobs[i].generation = UUID(); jobs[i].state = cancel ? .cancelled : .paused
        jobs[i].error = cancel ? "Cancelled. Saved library audio is kept." : "Paused. Refresh loans and resume to continue."
        try? persist()
    }
    func resume(id: UUID, loan: LibbyLoan) {
        guard ledgerAvailable, tasks[id] == nil, let i = jobs.firstIndex(where: { $0.id == id }), jobs[i].state != .ready,
              jobs[i].loanID == loan.id else { return }
        let token = UUID(), accountToken = account.accountGeneration
        let previous = stopping[id]
        jobs[i].generation = token; jobs[i].state = .authorizing; jobs[i].error = nil
        do { try persist() } catch {
            jobs[i].state = .failed; jobs[i].error = "The Libby transfer could not be saved. Existing files were kept."; return
        }
        tasks[id] = Task { [weak self] in
            guard let self else { return }
            do {
                await previous?.value; try self.check(id, token, accountToken)
                let identity = try self.account.authorizedIdentity(for: loan, generation: accountToken)
                let fingerprint = SHA256.hash(data: Data((identity.identity + "\u{0}" + identity.chip).utf8)).map { String(format: "%02x", $0) }.joined()
                guard let index = self.jobs.firstIndex(where: { $0.id == id }), self.jobs[index].accountFingerprint == nil || self.jobs[index].accountFingerprint == fingerprint else { throw LibbyError.staleOperation }
                self.jobs[index].accountFingerprint = fingerprint
                let admission = self.continuation.beginWithToken(id: id.uuidString, title: loan.title); self.admissions[id] = admission
                self.continuation.update(id: id.uuidString, title: loan.title, subtitle: "Authorizing Libby loan", completed: 0, total: -1, token: admission)
                let authorization = try await self.client.authorize(loan: loan, identity: identity)
                try self.check(id, token, accountToken)
                let resolved = try await self.resolvePlayer(authorization)
                try self.check(id, token, accountToken)
                let counts = resolved.plan.parts.compactMap(\.expectedBytes)
                if counts.count == resolved.plan.parts.count {
                    var total: Int64 = 0
                    for count in counts { let (sum, overflow) = total.addingReportingOverflow(count); guard !overflow, sum <= 16 * 1024 * 1024 * 1024 else { throw LibbyError.invalidResponse }; total = sum }
                    self.transferTotals[id] = total
                }
                // A refreshed plan may replace/reorder equally-sized audio parts.
                // Separate immutable staging generations prevent mixing old and new.
                let revision = resolved.plan.revision
                try self.change(id, token) { $0.planRevision = revision }
                let directory = self.root.appending(path: id.uuidString).appending(path: revision)
                try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true, attributes: [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication])
                try self.change(id, token) { $0.state = .downloading; $0.totalParts = resolved.plan.parts.count; $0.completedParts = 0; $0.receivedBytes = 0 }
                var files: [URL] = []
                for (position, part) in resolved.plan.parts.enumerated() {
                    try self.check(id, token, accountToken)
                    let file = directory.appending(path: String(format: "%04d.mp3", position))
                    // Only complete, previously validated parts may be reused.
                    if FileManager.default.fileExists(atPath: file.path),
                       (try? await DownloadAudioValidator.shared.validate(file, expectedBytes: part.expectedBytes)) != nil {
                        files.append(file); try self.change(id, token) { $0.completedParts = position + 1; $0.receivedBytes += Int64((try? file.resourceValues(forKeys: [.fileSizeKey]).fileSize) ?? 0) }; continue
                    }
                    let temporary = directory.appending(path: String(format: "%04d.partial", position))
                    try? FileManager.default.removeItem(at: temporary)
                    try await self.fetch(part, web: authorization.web, cookies: resolved.cookies, destination: temporary, id: id, token: token, account: accountToken)
                    _ = try await DownloadAudioValidator.shared.validate(temporary, expectedBytes: part.expectedBytes)
                    let audio = try AVAudioFile(forReading: temporary)
                    let seconds = Double(audio.length) / audio.processingFormat.sampleRate
                    guard abs(seconds - part.durationSeconds) <= max(2, part.durationSeconds * 0.01) else { throw LibbyError.invalidResponse }
                    try self.check(id, token, accountToken)
                    try? FileManager.default.removeItem(at: file); try FileManager.default.moveItem(at: temporary, to: file)
                    files.append(file); try self.change(id, token) { $0.completedParts = position + 1 }
                    self.report(id, subtitle: "Downloaded part \(position + 1) of \(resolved.plan.parts.count)", fraction: Double(position + 1) / Double(resolved.plan.parts.count) * 0.8)
                }
                try self.change(id, token) { $0.state = .preparing }
                self.report(id, subtitle: "Preparing chaptered audio", fraction: 0.8)
                let output = directory.appending(path: "book.m4b"); try? FileManager.default.removeItem(at: output)
                let available = try directory.resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey]).volumeAvailableCapacityForImportantUsage ?? 0
                guard let budget = OfflineAudioBudget.outputCapacity(available: available, libraryCopy: true) else { throw NativeTorrentStorageError.unknown }
                _ = try await OfflineAudioPreparer.prepareParts(inputs: files, output: output, maximumBytes: budget, chapters: resolved.plan.chapters)
                _ = try await DownloadAudioValidator.shared.validate(output, expectedBytes: nil)
                try self.check(id, token, accountToken); try self.change(id, token) { $0.state = .saving }
                self.report(id, subtitle: "Saving audio to Library", fraction: 0.9)
                while self.library.isImporting { try await Task.sleep(for: .milliseconds(100)); try self.check(id, token, accountToken) }
                let bookID = self.jobs.first(where: { $0.id == id })!.bookID
                try await self.library.attachDownloadedAudio([DownloadedAudioFile(url: output, title: loan.title, filename: "book.m4b")], to: bookID) { [weak self] in
                    guard let self else { return false }; return self.isCurrent(id, token, accountToken)
                }
                try self.check(id, token, accountToken); try self.change(id, token) { $0.state = .ready; $0.error = nil }
                self.report(id, subtitle: "Audio saved to Library", fraction: 1)
                if let admitted = self.admissions.removeValue(forKey: id) { self.continuation.finish(id: id.uuidString, success: true, token: admitted) }
            } catch is CancellationError { }
            catch { if self.isCurrent(id, token, accountToken) { try? self.change(id, token) { $0.state = .failed; $0.error = (error as? LibbyError)?.localizedDescription ?? "Libby audio could not be prepared. Saved parts were kept; refresh loans and retry." } } }
            if self.jobs.first(where: { $0.id == id })?.generation == token {
                if let admitted = self.admissions.removeValue(forKey: id) { self.continuation.finish(id: id.uuidString, success: false, token: admitted) }
                self.tasks[id] = nil; self.resolvers[id] = nil
            }
        }
    }
    private func fetch(_ part: LibbyAudioPart, web: URL, cookies: [HTTPCookie], destination: URL, id: UUID, token: UUID, account: UUID) async throws {
        guard part.url.host == web.host, LibbyProtocol.trustedPlayer(part.url) else { throw LibbyError.unsafeURL }
        let config = URLSessionConfiguration.ephemeral; config.httpShouldSetCookies = false; config.timeoutIntervalForRequest = 30; config.timeoutIntervalForResource = 604800
        let session = URLSession(configuration: config, delegate: LibbyMediaRedirectGuard(host: web.host!), delegateQueue: nil)
        defer { session.invalidateAndCancel() }
        var request = URLRequest(url: part.url); request.setValue(web.absoluteString, forHTTPHeaderField: "Referer")
        let eligible = cookies.filter { cookie in
            let domain = cookie.domain.trimmingCharacters(in: CharacterSet(charactersIn: "."))
            return cookie.isSecure && (part.url.host == domain || part.url.host!.hasSuffix("." + domain)) && part.url.path.hasPrefix(cookie.path)
        }
        for (key, value) in HTTPCookie.requestHeaderFields(with: eligible) { request.setValue(value, forHTTPHeaderField: key) }
        let (bytes, response) = try await session.bytes(for: request)
        guard let http = response as? HTTPURLResponse, http.statusCode == 200,
              http.mimeType?.lowercased().hasPrefix("audio/") == true else { throw LibbyError.denied }
        FileManager.default.createFile(atPath: destination.path, contents: nil)
        let handle = try FileHandle(forWritingTo: destination); defer { try? handle.close() }
        var count: Int64 = 0, buffer = Data()
        for try await byte in bytes {
            buffer.append(byte)
            if buffer.count >= 65536 {
                try check(id, token, account); count += Int64(buffer.count)
                guard count <= 16 * 1024 * 1024 * 1024, part.expectedBytes == nil || count <= part.expectedBytes! else { throw LibbyError.invalidResponse }
                try handle.write(contentsOf: buffer); buffer.removeAll(keepingCapacity: true)
                try change(id, token) { $0.receivedBytes += 65536 }
                report(id, subtitle: "Downloading authorized Libby audio", fraction: 0)
            }
        }
        if !buffer.isEmpty { try check(id, token, account); try handle.write(contentsOf: buffer); count += Int64(buffer.count); try change(id, token) { $0.receivedBytes += Int64(buffer.count) } }
        guard count > 0, count <= 16 * 1024 * 1024 * 1024, part.expectedBytes == nil || count == part.expectedBytes else { throw LibbyError.invalidResponse }
    }
    private func report(_ id: UUID, subtitle: String, fraction: Double) {
        guard let job = jobs.first(where: { $0.id == id }), let token = admissions[id] else { return }
        if let bytes = transferTotals[id] {
            let budget = NativeTorrentWorkBudget(selectedBytes: bytes)
            let completed = fraction < 0.8 ? min(budget.network, job.receivedBytes) : budget.phaseCompleted(Int64(fraction * 10000))
            continuation.update(id: id.uuidString, title: job.title, subtitle: subtitle, completed: completed, total: budget.total, token: token)
        } else {
            continuation.update(id: id.uuidString, title: job.title, subtitle: subtitle, completed: job.receivedBytes, total: -1, token: token)
        }
    }
    private func isCurrent(_ id: UUID, _ token: UUID, _ accountToken: UUID) -> Bool {
        account.accountGeneration == accountToken && jobs.contains { job in job.id == id && job.generation == token && library.books.contains { $0.id == job.bookID } }
    }
    private func check(_ id: UUID, _ token: UUID, _ accountToken: UUID) throws { try Task.checkCancellation(); guard isCurrent(id, token, accountToken) else { throw LibbyError.staleOperation } }
    private func change(_ id: UUID, _ token: UUID, _ edit: (inout LibbyDownloadJob) -> Void) throws {
        guard let i = jobs.firstIndex(where: { $0.id == id && $0.generation == token }) else { throw LibbyError.staleOperation }
        edit(&jobs[i]); try persist()
    }
    private func persist() throws { guard ledgerAvailable else { throw LibbyError.unavailable }; try JSONEncoder().encode(jobs).write(to: root.appending(path: "jobs.json"), options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication]) }
}
private final class LibbyMediaRedirectGuard: NSObject, URLSessionTaskDelegate, @unchecked Sendable {
    let host: String
    init(host: String) { self.host = host }
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest,
                    completionHandler: @escaping @Sendable (URLRequest?) -> Void) {
        guard let url = request.url, LibbyProtocol.trustedPlayer(url), url.host == host else { completionHandler(nil); return }
        completionHandler(request)
    }
}
