import Foundation
import Observation
import SwiftData

enum TorBoxDraftState: String, Codable, Sendable { case creating, waiting, choosing, failed, cancelled, queued }
struct TorBoxDraft: Identifiable, Codable, Sendable {
    let id: String
    let bookID: String
    let libraryRecordID: PersistentIdentifier
    let title: String
    var admittedInfoHash: String? = nil
    var admittedAccountScope: UUID? = nil
    var targetRecordingIdentity: String? = nil
    var acquisitionBook: SourceBook? = nil
    let createdAt: Date
    var generation: UUID
    var reference: TorBoxRemoteReference?
    var files: [TorBoxFileReference]
    var state: TorBoxDraftState
    var cloudDownloadedBytes: Int64 = 0
    var totalBytes: Int64 = 0
    var errorMessage: String?

    /// The queue commits the selected files before the draft is marked queued.
    /// Recover that exact receipt even if saving the draft was interrupted.
    func acceptedJob(in jobs: [DownloadJob]) -> DownloadJob? {
        guard let reference else { return nil }
        return jobs.first { job in
            job.acquisitionRequestID == id && job.acquisitionProvider == "torbox" &&
                job.bookID == bookID && job.libraryRecordID == libraryRecordID &&
                job.torBoxAcquisition?.remote == reference &&
                job.acquisitionBook?.recordingID == acquisitionBook?.recordingID &&
                (targetRecordingIdentity == nil || targetRecordingIdentity == job.targetRecordingIdentity)
        }
    }
}
extension TorBoxFileReference {
    var isAudio: Bool {
        let ext = URL(fileURLWithPath: sourcePath).pathExtension.lowercased()
        return ["mp3", "m4a", "m4b", "aac", "flac", "wav", "aif", "aiff", "caf", "opus", "ogg", "oga"].contains(ext)
    }
}

@MainActor @Observable final class TorBoxTransferStore {
    private(set) var drafts: [TorBoxDraft] = []
    private(set) var errorMessage: String?
    @ObservationIgnored private let account: TorBoxAccountService
    @ObservationIgnored private let library: LibraryStore
    @ObservationIgnored private let root: URL
    @ObservationIgnored private var available = true
    @ObservationIgnored private var checks: [String: Task<Void, Never>] = [:]
    @ObservationIgnored private var creations: [String: Task<TorBoxRemoteReference, Error>] = [:]
    @ObservationIgnored private let sleep: @Sendable () async throws -> Void
    init(account: TorBoxAccountService, library: LibraryStore, defaults: UserDefaults, rootURL: URL? = nil,
         sleep: @escaping @Sendable () async throws -> Void = { try await Task.sleep(for: .seconds(2)) }) {
        self.account = account; self.library = library; self.sleep = sleep
        let key = "torbox.drafts.scope.v1", saved = defaults.string(forKey: "torbox.drafts.scope.v1")
        let scope = saved.flatMap(UUID.init(uuidString:)) ?? UUID()
        root = (rootURL ?? URL.applicationSupportDirectory.appending(path: "TorBox", directoryHint: .isDirectory)
            .appending(path: scope.uuidString, directoryHint: .isDirectory)).standardizedFileURL.resolvingSymlinksInPath()
        do {
            guard saved == nil || UUID(uuidString: saved!) != nil else { throw TorBoxError.storage }
            if saved == nil { defaults.set(scope.uuidString, forKey: key) }
            try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
            let file = root.appending(path: "drafts.json")
            if FileManager.default.fileExists(atPath: file.path) {
                let data = try Data(contentsOf: file)
                guard data.count <= 8 * 1024 * 1024 else { throw TorBoxError.malformedResponse }
                drafts = try JSONDecoder().decode([TorBoxDraft].self, from: data)
                guard drafts.count <= 1000, Set(drafts.map(\.id)).count == drafts.count,
                      drafts.allSatisfy({ UUID(uuidString: $0.id) != nil && $0.files.count <= 500 }) else { throw TorBoxError.malformedResponse }
                for index in drafts.indices where [.creating, .waiting].contains(drafts[index].state) {
                    drafts[index].generation = UUID()
                    drafts[index].state = drafts[index].reference == nil ? .failed : .waiting
                    drafts[index].errorMessage = drafts[index].reference == nil ? "Creation was interrupted. Check your TorBox dashboard before adding this magnet again." : "Check this saved transfer to continue."
                }
                try persist()
            }
        } catch { available = false; drafts = []; errorMessage = "TorBox transfers could not open. Saved records were kept." }
    }
    func reusableDraft(infoHash: String, targetBookID: String?, acquisitionBook: SourceBook?) throws -> TorBoxDraft? {
        guard let draft = drafts.first(where: { draft in
            draft.state != .cancelled && draft.state != .queued &&
            (draft.admittedInfoHash ?? draft.reference?.infoHash) == infoHash &&
            library.books.contains { $0.id == draft.bookID && $0.persistentModelID == draft.libraryRecordID }
        }) else { return nil }
        guard validBook(draft), targetBookID.map({ $0 == draft.bookID }) ?? (acquisitionBook != nil),
              acquisitionBook.map({ $0.recordingID == draft.acquisitionBook?.recordingID }) ?? true else {
            throw NativeTorrentError.conflictingDestination
        }
        guard let scope = account.accountScope, scope == (draft.admittedAccountScope ?? draft.reference?.accountScope) else {
            throw TorBoxError.staleAccount
        }
        return draft
    }
    @discardableResult
    func start(bookID: String, title: String, magnet: String, acquisitionBook: SourceBook? = nil,
               waitForFiles: Bool = true) async throws -> String {
        try Task.checkCancellation()
        guard available else { throw TorBoxError.storage }
        let hash = try TorBoxAccountService.infoHash(magnet)
        guard let book = library.books.first(where: { $0.id == bookID }) else { throw LibraryError.missingBook }
        if let existing = try reusableDraft(infoHash: hash, targetBookID: bookID, acquisitionBook: acquisitionBook) { return existing.id }
        guard let scope = account.accountScope else { throw TorBoxError.notSignedIn }
        guard book.canReceiveNewAudio else { throw NativeTorrentError.audioAlreadyAttached }
        if let acquisitionBook, !book.matchesTorrentOffer(acquisitionBook) { throw NativeTorrentError.staleBook }
        guard drafts.count < 1000 else { throw TorBoxError.limited }
        let id = UUID().uuidString, generation = UUID()
        drafts.insert(TorBoxDraft(id: id, bookID: bookID, libraryRecordID: book.persistentModelID, title: title,
            createdAt: Date(), generation: generation, reference: nil, files: [], state: .creating), at: 0)
        drafts[0].admittedInfoHash = hash
        drafts[0].admittedAccountScope = scope
        drafts[0].targetRecordingIdentity = book.sourceSeed.recordingID
        drafts[0].acquisitionBook = acquisitionBook?.torrentRecording
        do { try persist() } catch { drafts.removeAll { $0.id == id }; throw error }
        let task = Task { try await account.create(magnet: magnet) }; creations[id] = task
        do {
            let reference = try await withTaskCancellationHandler { try await task.value } onCancel: { task.cancel() }
            try Task.checkCancellation()
            guard let index = index(id), drafts[index].generation == generation, validBook(drafts[index]),
                  reference.accountScope == scope, account.accountScope == scope else { throw TorBoxError.staleAccount }
            // Save the remote ID before polling; never replay create after an uncertain outcome.
            drafts[index].reference = reference; drafts[index].state = .waiting
            try persist(); creations[id] = nil
            if waitForFiles { await check(id: id) }
            else {
                Task { @MainActor [weak self] in
                    guard let self, self.drafts.first(where: { $0.id == id })?.generation == generation else { return }
                    await self.check(id: id)
                }
            }
            return id
        } catch {
            creations[id] = nil
            if let index = index(id), drafts[index].generation == generation {
                drafts[index].state = .failed; drafts[index].errorMessage = safeMessage(error)
                saveOrReport()
            }
            throw error
        }
    }
    func check(id: String) async {
        guard let index = index(id), let reference = drafts[index].reference, validBook(drafts[index]),
              reference.accountScope == account.accountScope, drafts[index].state != .queued, drafts[index].state != .cancelled else { return }
        checks[id]?.cancel()
        let generation = UUID(); drafts[index].generation = generation; drafts[index].state = .waiting
        drafts[index].errorMessage = nil; saveOrReport()
        let task = Task { @MainActor [weak self] in
            guard let self else { return }
            do {
                for _ in 0..<40 {
                    try Task.checkCancellation()
                    let status = try await self.account.status(reference: reference)
                    guard let current = self.index(id), self.drafts[current].generation == generation, self.validBook(self.drafts[current]) else { return }
                    self.drafts[current].cloudDownloadedBytes = status.downloadedBytes; self.drafts[current].totalBytes = status.totalBytes
                    if !status.files.isEmpty {
                        let audio = status.files.filter(\.isAudio)
                        guard !audio.isEmpty else { throw TorBoxError.malformedResponse }
                        self.drafts[current].files = audio; self.drafts[current].state = .choosing
                        try self.persist(); return
                    }
                    self.saveOrReport(); try await self.sleep()
                }
                throw TorBoxError.network
            } catch {
                guard let current = self.index(id), self.drafts[current].generation == generation else { return }
                self.drafts[current].state = .failed; self.drafts[current].errorMessage = self.safeMessage(error); self.saveOrReport()
            }
        }
        checks[id] = task
        await withTaskCancellationHandler { await task.value } onCancel: { task.cancel() }
        if let current = self.index(id), drafts[current].generation == generation { checks[id] = nil }
    }
    @discardableResult
    func enqueue(id: String, selectedFileIDs: Set<Int64>, downloads: DownloadStore) throws -> String {
        guard let index = index(id), validBook(drafts[index]), let remote = drafts[index].reference,
              drafts[index].state == .choosing || drafts[index].state == .queued,
              account.accountScope == remote.accountScope, !selectedFileIDs.isEmpty,
              selectedFileIDs.isSubset(of: Set(drafts[index].files.filter { $0.isAudio && $0.expectedBytes > 0 }.map(\.id))) else { throw TorBoxError.staleAccount }
        let reference = TorBoxAcquisitionReference(remote: remote, selected: drafts[index].files.filter { selectedFileIDs.contains($0.id) })
        let job = try downloads.enqueueAcquisition(bookID: drafts[index].bookID, title: drafts[index].title,
            reference: reference, requestID: drafts[index].id, acquisitionBook: drafts[index].acquisitionBook)
        drafts[index].state = .queued; drafts[index].errorMessage = nil
        do { try persist() } catch {
            errorMessage = "The download is already queued. The transfer list could not be saved; use Downloads to continue."
            throw TorBoxError.queuedLocally
        }
        return job
    }
    func cancel(id: String) {
        guard let index = index(id) else { return }
        drafts[index].generation = UUID(); drafts[index].state = .cancelled
        checks[id]?.cancel(); checks[id] = nil; creations[id]?.cancel(); creations[id] = nil; saveOrReport()
    }
    func remove(id: String) throws { cancel(id: id); drafts.removeAll { $0.id == id }; try persist() }
    func accountChanged() {
        for draft in drafts where draft.state != .queued {
            cancel(id: draft.id)
            if let index = index(draft.id) { drafts[index].errorMessage = "The account changed. Saved remote references require the matching account." }
        }
        saveOrReport()
    }
    private func validBook(_ draft: TorBoxDraft) -> Bool {
        guard let book = library.books.first(where: { $0.id == draft.bookID && $0.persistentModelID == draft.libraryRecordID }),
              draft.targetRecordingIdentity.map({ $0 == book.sourceSeed.recordingID }) ?? true else { return false }
        return draft.acquisitionBook.map { book.matchesTorrentOffer($0) } ?? true
    }
    private func index(_ id: String) -> Int? { drafts.firstIndex { $0.id == id } }
    private func persist() throws {
        guard available else { throw TorBoxError.storage }
        try JSONEncoder().encode(drafts).write(to: root.appending(path: "drafts.json"), options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
    }
    private func saveOrReport() { do { try persist() } catch { errorMessage = "TorBox transfers could not be saved. Existing records were kept." } }
    private func safeMessage(_ error: Error) -> String {
        if let error = error as? TorBoxError { return error.localizedDescription }
        if error is CancellationError { return "Transfer check cancelled. Your remote transfer was kept." }
        return "TorBox could not complete this request. Check your dashboard before adding the magnet again."
    }
}
