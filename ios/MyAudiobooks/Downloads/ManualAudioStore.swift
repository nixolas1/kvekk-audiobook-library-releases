import Foundation
import Observation
import CryptoKit

struct ManualAudioInput: Sendable {
    let url: URL
    let filename: String
    static let extensions: Set<String> = ["mp3", "m4a", "m4b", "aac", "wav", "flac", "aif", "aiff", "caf", "opus"]
    static func validate(url raw: String, filename supplied: String) throws -> ManualAudioInput {
        let text = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard text.utf8.count <= 16_384, let url = URL(string: text), let host = url.host else {
            throw DownloadFailure.invalid("Enter a public HTTPS audio URL.")
        }
        do { try DownloadURLPolicy.initial(url, allowedHosts: [host.lowercased()]) }
        catch { throw DownloadFailure.invalid("Enter a public HTTPS audio URL without a username, password or fragment.") }
        let supplied = supplied.trimmingCharacters(in: .whitespacesAndNewlines)
        let filename = supplied.isEmpty ? url.lastPathComponent : supplied
        guard !filename.isEmpty, filename.utf8.count <= 180, !filename.hasPrefix("."),
              !filename.contains("/"), !filename.contains("\\"), filename != ".", filename != "..",
              filename.rangeOfCharacter(from: .controlCharacters) == nil,
              extensions.contains(URL(fileURLWithPath: filename).pathExtension.lowercased()) else {
            throw DownloadFailure.invalid("Enter a file name with a supported audio extension, such as Book.m4b or Chapter.mp3. Stream playlists need a stream download.")
        }
        return ManualAudioInput(url: url, filename: filename)
    }
}

/// User-entered URLs can contain private tokens: only opaque identifiers enter jobs and backups.
@MainActor @Observable final class ManualAudioStore {
    static let sourceID = "local.manual-audio"
    static let provider = "manual-audio"
    private struct Locator: Codable { let bookID: String; let url: String; let filename: String; var streamFormat: ManualStreamFormat? = nil }
    private let manifestTransport: any AudioStreamManifestFetching
    private let secrets: any AccountSecretStore
    private let defaults: UserDefaults
    private var references: [String: String]
    private let available: Bool
    init(secrets: any AccountSecretStore, defaults: UserDefaults, manifestTransport: any AudioStreamManifestFetching = AudioStreamManifestTransport()) {
        self.manifestTransport = manifestTransport
        self.secrets = secrets; self.defaults = defaults
        let raw = defaults.dictionary(forKey: "manual.audio.locators.v1") ?? [:]
        let parsed = raw.compactMapValues { $0 as? String }
        self.available = raw.count == parsed.count && raw.count <= 1_000 && parsed.allSatisfy { UUID(uuidString: $0.key) != nil && UUID(uuidString: $0.value) != nil }
        self.references = parsed
    }
    @discardableResult
    func enqueue(url: String, filename: String, title: String, author: String, targetBookID: String? = nil,
                 allowReplacement: Bool = false, library: LibraryStore, downloads: DownloadStore,
                 prepareTarget: (String) -> Void = { _ in }) throws -> String {
        let input = try ManualAudioInput.validate(url: url, filename: filename)
        return try enqueuePrepared(input: input, title: title, author: author, targetBookID: targetBookID,
            allowReplacement: allowReplacement, library: library, downloads: downloads,
            plan: DownloadPlan(files: [DownloadFile(url: input.url, filename: input.filename)], allowedHosts: [input.url.host!.lowercased()]), prepareTarget: prepareTarget)
    }
    func enqueueStream(url: String, title: String, author: String, format: ManualStreamFormat, targetBookID: String? = nil,
                       allowReplacement: Bool = false, library: LibraryStore, downloads: DownloadStore,
                       isCurrent: () -> Bool = { true }, prepareTarget: (String) -> Void = { _ in }) async throws -> String {
        guard format != .audio, let manifestURL = URL(string: url.trimmingCharacters(in: .whitespacesAndNewlines)) else {
            throw DownloadFailure.invalid("Enter a public HTTPS HLS or DASH manifest URL.")
        }
        do { try DownloadURLPolicy.publicHTTPS(manifestURL) }
        catch { throw DownloadFailure.invalid("Enter a public HTTPS stream URL without a username, password or fragment.") }
        let targetRecord = targetBookID.flatMap { id in library.books.first(where: { $0.id == id })?.persistentModelID }
        if targetBookID != nil, targetRecord == nil { throw LibraryError.missingBook }
        let plan = try await streamPlan(url: manifestURL, format: format, networkPolicy: downloads.networkPolicy)
        try Task.checkCancellation()
        guard isCurrent() else { throw CancellationError() }
        if let targetBookID {
            guard library.books.first(where: { $0.id == targetBookID })?.persistentModelID == targetRecord else { throw LibraryError.staleAttachment }
        }
        return try enqueuePrepared(input: ManualAudioInput(url: manifestURL, filename: "Stream.m4a"), title: title, author: author,
            targetBookID: targetBookID, allowReplacement: allowReplacement, library: library, downloads: downloads,
            plan: plan, prepareTarget: prepareTarget)
    }
    private func enqueuePrepared(input: ManualAudioInput, title: String, author: String, targetBookID: String?, allowReplacement: Bool,
                                 library: LibraryStore, downloads: DownloadStore, plan: DownloadPlan, prepareTarget: (String) -> Void) throws -> String {
        guard available, references.count < 1_000 else { throw DownloadFailure.invalid("Private download links could not be opened, or their limit was reached. Existing records were kept.") }
        try downloads.networkPolicy.requireTransferAllowed()
        let locatorID = UUID().uuidString
        let target: LibraryBook
        let created = targetBookID == nil
        if let targetBookID {
            guard let existing = library.books.first(where: { $0.id == targetBookID }) else { throw LibraryError.missingBook }
            guard !library.hasAudio(existing) || allowReplacement else { throw DownloadFailure.invalid("Confirm replacing this book’s audio before downloading.") }
            guard !downloads.jobs.contains(where: { $0.bookID == existing.id && ($0.state.isActive || $0.state == .queued) }) else { throw DownloadFailure.invalid("Pause or cancel this book’s current download before adding another URL.") }
            target = existing
        } else {
            let cleanTitle = sourceText(title, limit: 500)
            let cleanAuthor = sourceText(author, limit: 500)
            target = try library.saveCatalogBook(sourceID: Self.sourceID, sourceBookID: locatorID,
                title: cleanTitle.isEmpty ? URL(fileURLWithPath: input.filename).deletingPathExtension().lastPathComponent : cleanTitle,
                author: cleanAuthor.isEmpty ? "Unknown author" : cleanAuthor, summary: "", coverURL: nil, series: nil,
                narrator: nil, releaseDate: nil, durationSeconds: 0, sizeBytes: 0)
        }
        do {
            let data = try JSONEncoder().encode(Locator(bookID: target.id, url: input.url.absoluteString, filename: input.filename, streamFormat: plan.streamFormat))
            try secrets.write(data, account: Self.account(locatorID))
            references[locatorID] = target.id; persistReferences()
            try downloads.networkPolicy.requireTransferAllowed()
            prepareTarget(target.id)
            return try downloads.enqueue(bookID: target.id, title: target.title,
                files: plan.files, allowedHosts: plan.allowedHosts, manualLocatorID: locatorID, streamFormat: plan.streamFormat)
        } catch {
            do { try secrets.remove(account: Self.account(locatorID)); references[locatorID] = nil }
            catch { references[locatorID] = target.id } // Retain cleanup ownership if Keychain is temporarily unavailable.
            persistReferences()
            if created, library.books.contains(where: { $0.persistentModelID == target.persistentModelID }), !library.hasAudio(target) {
                try? library.remove(target, deleteAudio: false)
            }
            throw error
        }
    }
    func plan(job: DownloadJob, library: LibraryStore) throws -> DownloadPlan {
        guard available, job.sourceID == Self.sourceID, job.acquisitionProvider == Self.provider,
              UUID(uuidString: job.sourceBookID) != nil,
              let book = library.books.first(where: { $0.id == job.bookID }), book.persistentModelID == job.libraryRecordID,
              let data = try secrets.read(account: Self.account(job.sourceBookID)), data.count <= 32_768 else {
            throw DownloadFailure.invalid("This private audio link is unavailable. Add the URL again to the same book.")
        }
        let locator = try JSONDecoder().decode(Locator.self, from: data)
        guard locator.bookID == job.bookID else { throw LibraryError.staleAttachment }
        guard locator.streamFormat == nil, job.streamFormat == nil else { throw DownloadFailure.invalid("Resume this stream using its saved manifest.") }
        let input = try ManualAudioInput.validate(url: locator.url, filename: locator.filename)
        return DownloadPlan(files: [DownloadFile(url: input.url, filename: input.filename, title: job.title)], allowedHosts: [input.url.host!.lowercased()])
    }
    func refreshedPlan(job: DownloadJob, library: LibraryStore, networkPolicy: DownloadNetworkPolicy) async throws -> DownloadPlan {
        guard job.streamFormat != nil else { return try plan(job: job, library: library) }
        guard available, job.sourceID == Self.sourceID, job.acquisitionProvider == Self.provider,
              UUID(uuidString: job.sourceBookID) != nil,
              library.books.first(where: { $0.id == job.bookID })?.persistentModelID == job.libraryRecordID,
              let data = try secrets.read(account: Self.account(job.sourceBookID)), data.count <= 32_768 else {
            throw DownloadFailure.invalid("This private stream link is unavailable. Add the URL again to the same book.")
        }
        let locator = try JSONDecoder().decode(Locator.self, from: data)
        guard locator.bookID == job.bookID, let format = locator.streamFormat, format != .audio,
              format == job.streamFormat, let url = URL(string: locator.url) else { throw LibraryError.staleAttachment }
        let plan = try await streamPlan(url: url, format: format, networkPolicy: networkPolicy)
        try Task.checkCancellation()
        guard library.books.first(where: { $0.id == job.bookID })?.persistentModelID == job.libraryRecordID else { throw LibraryError.staleAttachment }
        return plan
    }
    private func streamPlan(url: URL, format: ManualStreamFormat, networkPolicy: DownloadNetworkPolicy) async throws -> DownloadPlan {
        try networkPolicy.requireTransferAllowed()
        let restricted = networkPolicy.mode == .unmetered
        let transport = manifestTransport
        let fetch = Task { try await transport.fetch(url, unmeteredOnly: restricted) }
        let observer = networkPolicy.observeBlockedChange {
            if networkPolicy.blockReason != nil || (networkPolicy.mode == .unmetered && !restricted) { fetch.cancel() }
        }
        defer { networkPolicy.removeObserver(observer) }
        let bytes = try await withTaskCancellationHandler { try await fetch.value } onCancel: { fetch.cancel() }
        try Task.checkCancellation(); try networkPolicy.requireTransferAllowed()
        let parsed = try AudioStreamParser.parse(bytes, format: format, baseURL: url)
        let snapshot = SHA256.hash(data: bytes).map { String(format: "%02x", $0) }.joined()
        let files = parsed.resources.enumerated().map { index, resource in
            let identity = SHA256.hash(data: Data((snapshot + "|" + String(index) + "|" + resource.role.rawValue + "|" + resource.url.absoluteString).utf8)).map { String(format: "%02x", $0) }.joined()
            return DownloadFile(url: resource.url, filename: String(format: "part-%05d.mp4", index), stableIdentity: identity, streamRole: resource.role)
        }
        return DownloadPlan(files: files, allowedHosts: Set(parsed.resources.compactMap { $0.url.host?.lowercased() }), streamFormat: format)
    }
    func removeLocatorsForMissingBooks(library: LibraryStore) throws {
        guard available else { return }
        let live = Set(library.books.map(\.id))
        for (id, bookID) in references where !live.contains(bookID) {
            try secrets.remove(account: Self.account(id)); references[id] = nil
        }
        persistReferences()
    }
    private static func account(_ id: String) -> String { "manual-audio." + id }
    private func persistReferences() { defaults.set(references, forKey: "manual.audio.locators.v1") }
}
