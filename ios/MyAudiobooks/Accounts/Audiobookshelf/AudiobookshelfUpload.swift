import CryptoKit
import Foundation
import Observation

struct AudiobookshelfUploadInput: Sendable, Equatable {
    let url: URL
    let filename: String
    let mimeType: String
}

enum AudiobookshelfMultipartUpload {
    static func write(files: [AudiobookshelfUploadInput], libraryID: String, folderID: String, title: String, output: URL, boundary: String) throws -> Int64 {
        try prepare(files: files, libraryID: libraryID, folderID: folderID, title: title,
                    author: nil, series: nil, output: output, boundary: boundary).size
    }

    static func prepare(files: [AudiobookshelfUploadInput], libraryID: String, folderID: String, title: String,
                        author: String?, series: String?, output: URL, boundary: String) throws -> (size: Int64, files: [AudiobookshelfUploadFile]) {
        guard !files.isEmpty, files.count <= 1000, !title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
              !FileManager.default.fileExists(atPath: output.path) else { throw AudiobookshelfError.invalidResponse }
        var names = Set<String>()
        for file in files {
            let name = file.filename.precomposedStringWithCanonicalMapping.lowercased()
            guard file.url.isFileURL, file.url.standardizedFileURL.path == file.url.resolvingSymlinksInPath().standardizedFileURL.path,
                  !name.isEmpty, name.utf16.count <= 127, !name.hasSuffix("."), !name.hasSuffix(" "),
                  name.rangeOfCharacter(from: CharacterSet(charactersIn: "/?<>\\:*|\"").union(.controlCharacters)) == nil,
                  name.range(of: #"^(con|prn|aux|nul|com[0-9]|lpt[0-9])(\..*)?$"#, options: .regularExpression) == nil,
                  file.mimeType.hasPrefix("audio/"), !file.mimeType.contains("\r"), !file.mimeType.contains("\n"),
                  names.insert(name.replacingOccurrences(of: #"\s+"#, with: " ", options: .regularExpression)).inserted else {
                throw AudiobookshelfError.invalidResponse
            }
        }
        guard FileManager.default.createFile(atPath: output.path, contents: nil,
            attributes: [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication]) else { throw AudiobookshelfError.invalidResponse }
        let handle = try FileHandle(forWritingTo: output)
        defer { try? handle.close() }
        func put(_ value: String) throws { try handle.write(contentsOf: Data(value.utf8)) }
        var fields = [("library", libraryID), ("folder", folderID), ("title", title)]
        if let author, !author.isEmpty { fields.append(("author", author)) }
        if let series, !series.isEmpty { fields.append(("series", series)) }
        for (name, value) in fields {
            try put("--\(boundary)\r\nContent-Disposition: form-data; name=\"\(name)\"\r\n\r\n\(value)\r\n")
        }
        var total: Int64 = 0
        var details: [AudiobookshelfUploadFile] = []
        for (index, file) in files.enumerated() {
            try Task.checkCancellation()
            let stamp = try AudioFileDeletion.stamp(file.url)
            guard stamp.bytes > 0, stamp.bytes <= (16 * 1024 * 1024 * 1024) - total else { throw AudiobookshelfError.invalidResponse }
            total += stamp.bytes
            try put("--\(boundary)\r\nContent-Disposition: form-data; name=\"file\(index)\"; filename=\"\(file.filename)\"\r\nContent-Type: \(file.mimeType)\r\n\r\n")
            let input = try FileHandle(forReadingFrom: file.url)
            defer { try? input.close() }
            var digest = SHA256(), length: Int64 = 0
            while let data = try input.read(upToCount: 65536), !data.isEmpty {
                try Task.checkCancellation()
                length += Int64(data.count)
                guard length <= stamp.bytes else { throw AudiobookshelfArchiveError.changed }
                digest.update(data: data)
                try handle.write(contentsOf: data)
            }
            guard length == stamp.bytes, try AudioFileDeletion.stamp(file.url) == stamp else { throw AudiobookshelfArchiveError.changed }
            details.append(AudiobookshelfUploadFile(filename: file.filename, bytes: length, sha256: Data(digest.finalize())))
            try put("\r\n")
        }
        try put("--\(boundary)--\r\n")
        return (Int64(try handle.offset()), details)
    }
}

struct AudiobookshelfUploadResponse: Sendable {
    let status: Int
    let itemID: String?

    init(status: Int, body: Data = Data()) throws {
        try AudiobookshelfClient.checkStatus(status)
        self.status = status
        let object = try? AudiobookshelfClient.object(body)
        guard object?["success"] as? Bool != false, object?["error"] == nil else { throw AudiobookshelfError.uncertainWrite }
        // A top-level 'id' is an upload batch, not proof of an indexed library item.
        let candidate = object?["libraryItemId"] as? String ?? (object?["libraryItem"] as? [String: Any])?["id"] as? String
        itemID = candidate.flatMap { $0.isEmpty ? nil : $0 }
    }
}

@MainActor @Observable final class AudiobookshelfUploader {
    private(set) var busy = false
    private(set) var sent: Int64 = 0
    private(set) var total: Int64 = 0
    private(set) var phase = ""
    private var lastResult: String?
    private(set) var result: String? {
        get { selectedPlan?.scope == service.scope ? lastResult : nil }
        set { lastResult = newValue }
    }
    private var selectedPlan: AudiobookshelfArchivePlan?
    private var task: Task<Void, Never>?
    private let service: AudiobookshelfService
    private let waitForScan: @Sendable () async throws -> Void
    private let transfer: @Sendable (URLRequest, URL, AudiobookshelfURLPolicy, @escaping @Sendable (Int64) -> Void) async throws -> AudiobookshelfUploadResponse

    var visibleBookID: String? {
        if let plan = selectedPlan, plan.scope == service.scope,
           service.library.books.contains(where: { $0.id == plan.bookID && $0.addedAt == plan.addedAt }) { return plan.bookID }
        guard !busy, let scope = service.scope else { return nil }
        return service.uploads.last { receipt in
            scope.owns(receipt) && receipt.status != .removed &&
                service.library.books.contains(where: { $0.id == receipt.bookID && $0.addedAt == receipt.addedAt })
        }?.bookID
    }

    init(service: AudiobookshelfService,
         waitForScan: @escaping @Sendable () async throws -> Void = { try await Task.sleep(for: .seconds(2)) },
         transfer: (@Sendable (URLRequest, URL, AudiobookshelfURLPolicy, @escaping @Sendable (Int64) -> Void) async throws -> Int)? = nil) {
        self.service = service
        self.waitForScan = waitForScan
        if let transfer {
            self.transfer = { request, payload, policy, progress in
                try AudiobookshelfUploadResponse(status: await transfer(request, payload, policy, progress))
            }
        } else {
            self.transfer = { request, payload, policy, progress in
                try await AudiobookshelfUploadTransfer(policy: policy, progress: progress).upload(request, payload: payload)
            }
        }
    }

    func cancel() { task?.cancel() }

    func send(book: LibraryBook, files: [AudiobookshelfUploadInput], folderID: String) {
        do {
            let plan = try AudiobookshelfArchivePlan(book: book, service: service)
            guard files == plan.files else { throw AudiobookshelfArchiveError.changed }
            send(plan: plan, folderID: folderID, removeLocal: false)
        } catch { result = service.safe(error) }
    }

    func send(plan: AudiobookshelfArchivePlan, folderID: String, removeLocal: Bool,
              prepareRemoval: @escaping @MainActor () throws -> Void = {}) {
        guard !busy else { return }
        guard let client = service.client, plan.scope == service.scope else { result = AudiobookshelfError.staleAccount.localizedDescription; return }
        selectedPlan = plan; busy = true; sent = 0; total = 0; result = nil; phase = "Checking server"
        task = Task { [weak self] in
            guard let self else { return }
            defer { self.busy = false; self.task = nil }
            do {
                try plan.validate(self.service, removing: removeLocal)
                guard plan.prior == self.service.receipt(bookID: plan.bookID) else { throw AudiobookshelfArchiveError.changed }
                if let prior = plan.prior {
                    guard prior.folderID == folderID else { throw AudiobookshelfArchiveError.wrongDestination }
                    guard !removeLocal || [.accepted, .verified, .removed].contains(prior.status) else {
                        throw AudiobookshelfArchiveError.unconfirmed
                    }
                }
                let user = try await client.me()
                try self.service.requireCurrent(plan.scope)
                guard user.id == plan.scope.userID else { throw AudiobookshelfError.staleAccount }
                guard plan.prior != nil || user.canUpload else { throw AudiobookshelfError.permission }
                let destinations = try await client.libraries()
                try self.service.requireCurrent(plan.scope)
                guard destinations.contains(where: { $0.id == plan.scope.libraryID && $0.folders.contains(where: { $0.id == folderID }) }) else {
                    throw AudiobookshelfArchiveError.wrongDestination
                }
                let receipt: AudiobookshelfUploadReceipt
                if let prior = plan.prior {
                    receipt = prior
                } else {
                    receipt = try await self.upload(plan, folderID: folderID, removing: removeLocal, client: client)
                    if !removeLocal { self.result = receipt.message; return }
                }
                self.phase = "Verifying server audio"
                let item = try await self.verify(plan, receipt: receipt, client: client)
                let book = try plan.validate(self.service, removing: removeLocal)
                guard self.service.receipt(bookID: plan.bookID) == receipt else { throw AudiobookshelfArchiveError.changed }
                var verified = receipt
                verified.status = .verified; verified.itemID = item.id
                verified.stagingDirectory = removeLocal ? (book.audioDirectory ?? book.id) : nil
                let newLink = self.service.mapping(bookID: book.id) == nil
                try self.service.storeReceipt(verified, scope: plan.scope, verifiedItem: item)
                if newLink {
                    // The original recording's phone intent must survive a later server pull.
                    self.service.progressOutbox?.record(bookID: book.id, trackIndex: book.trackIndex,
                        positionSeconds: book.positionSeconds, confirmedSeconds: 0, finished: book.finished)
                }
                if removeLocal {
                    guard self.service.progressOutbox?.flush() != false else { throw AudiobookshelfArchiveError.unconfirmed }
                    try prepareRemoval()
                    try plan.removeVerifiedAudio(service: self.service, receipt: verified)
                }
                self.result = self.service.receipt(bookID: plan.bookID)?.message
            } catch {
                if Task.isCancelled || error is CancellationError {
                    self.result = "Upload cancelled. Local audio was kept. Check the server before trying again."
                } else { self.result = self.service.safe(error) }
            }
        }
    }

    private func upload(_ plan: AudiobookshelfArchivePlan, folderID: String, removing: Bool,
                        client: AudiobookshelfClient) async throws -> AudiobookshelfUploadReceipt {
        let scope = plan.scope, boundary = "Kvekk" + UUID().uuidString
        let payload = service.root.appending(path: "upload-" + UUID().uuidString + ".multipart")
        defer { try? FileManager.default.removeItem(at: payload) }
        phase = "Preparing audio"
        let worker = Task.detached(priority: .utility) {
            try AudiobookshelfMultipartUpload.prepare(files: plan.files, libraryID: scope.libraryID, folderID: folderID,
                title: plan.title, author: plan.author, series: plan.series, output: payload, boundary: boundary)
        }
        let prepared = try await withTaskCancellationHandler { try await worker.value } onCancel: { worker.cancel() }
        try plan.validate(service, removing: removing)
        total = prepared.size
        let search = try await client.browse(library: scope.libraryID, page: 0, query: plan.title)
        try service.requireCurrent(scope)
        var receipt = AudiobookshelfUploadReceipt(id: UUID(), connectionID: scope.connectionID, userID: scope.userID,
            libraryID: scope.libraryID, folderID: folderID, bookID: plan.bookID, addedAt: plan.addedAt,
            title: plan.title, files: prepared.files, status: .uncertain)
        guard search.total == 0, search.books.isEmpty else {
            receipt.status = .blockedDuplicate
            try service.storeReceipt(receipt, scope: scope)
            throw AudiobookshelfArchiveError.duplicate
        }
        var request = try await client.authenticatedRequest(client.policy.url("api", "upload"))
        request.httpMethod = "POST"
        request.setValue("multipart/form-data; boundary=" + boundary, forHTTPHeaderField: "Content-Type")
        try plan.validate(service, removing: removing)
        guard service.receipt(bookID: plan.bookID) == nil else { throw AudiobookshelfArchiveError.unconfirmed }
        // The server has no conditional create. A crash/lost response from here on is check-only.
        try service.storeReceipt(receipt, scope: scope)
        phase = "Uploading audio"
        try service.requireCurrent(scope)
        let response = try await transfer(request, payload, client.policy) { [weak self] bytes in
            Task { @MainActor in
                guard let self, self.busy, self.selectedPlan?.id == plan.id, self.service.scope == scope else { return }
                self.sent = bytes
            }
        }
        try service.requireCurrent(scope)
        guard service.receipt(bookID: plan.bookID) == receipt else { throw AudiobookshelfArchiveError.changed }
        receipt.status = .accepted; receipt.itemID = response.itemID
        try service.storeReceipt(receipt, scope: scope)
        return receipt
    }

    private func verify(_ plan: AudiobookshelfArchivePlan, receipt: AudiobookshelfUploadReceipt,
                        client: AudiobookshelfClient) async throws -> AudiobookshelfItem {
        let scope = plan.scope
        var itemID = receipt.itemID
        if itemID == nil {
            // A search is candidate discovery only. Partial, truncated or ambiguous listings cannot
            // establish identity even when a plausible title or author was found.
            for attempt in 0...3 {
                try service.requireCurrent(scope)
                let page = try await client.browse(library: scope.libraryID, page: 0, query: receipt.title)
                try service.requireCurrent(scope)
                guard page.total == page.books.count, page.books.count <= 1 else { throw AudiobookshelfArchiveError.ambiguous }
                if let found = page.books.first { itemID = found.id; break }
                if attempt < 3 { try await waitForScan() }
            }
        }
        guard let itemID else { throw AudiobookshelfArchiveError.pendingScan }
        let item = try await client.item(itemID)
        try service.requireCurrent(scope)
        guard item.libraryID == scope.libraryID, item.folderID == nil || item.folderID == receipt.folderID,
              !item.tracks.isEmpty, item.tracks.count == receipt.files.count,
              Set(item.tracks.map(\.reference)).count == item.tracks.count,
              item.tracks.map(\.title) == receipt.files.map(\.filename) else { throw AudiobookshelfArchiveError.incomplete }
        for (index, track) in item.tracks.enumerated() {
            try service.requireCurrent(scope)
            let expected = receipt.files[index]
            let digest = try await client.audioDigest(reference: track.reference, expectedBytes: expected.bytes)
            try service.requireCurrent(scope)
            guard digest == expected.sha256 else { throw AudiobookshelfArchiveError.incomplete }
        }
        try await plan.compareLocal(with: receipt)
        try service.requireCurrent(scope)
        let confirmed = try await client.item(itemID)
        try service.requireCurrent(scope)
        guard confirmed.libraryID == scope.libraryID, confirmed.folderID == item.folderID,
              confirmed.mediaRevision == item.mediaRevision else { throw AudiobookshelfArchiveError.changed }
        return confirmed
    }
}

private final class AudiobookshelfUploadTransfer: NSObject, URLSessionDataDelegate, @unchecked Sendable {
    let policy: AudiobookshelfURLPolicy
    let progress: @Sendable (Int64) -> Void
    private let lock = NSLock()
    private var continuation: CheckedContinuation<AudiobookshelfUploadResponse, Error>?
    private var task: URLSessionUploadTask?
    private var body = Data()
    init(policy: AudiobookshelfURLPolicy, progress: @escaping @Sendable (Int64) -> Void) { self.policy = policy; self.progress = progress }
    func upload(_ request: URLRequest, payload: URL) async throws -> AudiobookshelfUploadResponse {
        let config = URLSessionConfiguration.ephemeral; config.httpShouldSetCookies = false; config.timeoutIntervalForRequest = 30; config.timeoutIntervalForResource = 604800
        let session = URLSession(configuration: config, delegate: self, delegateQueue: nil); defer { session.invalidateAndCancel() }
        return try await withTaskCancellationHandler {
            try Task.checkCancellation()
            return try await withCheckedThrowingContinuation { continuation in
                let task = session.uploadTask(with: request, fromFile: payload)
                lock.withLock { self.continuation = continuation; self.task = task }; task.resume()
                if Task.isCancelled { task.cancel() }
            }
        } onCancel: { self.lock.withLock { self.task?.cancel() } }
    }
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest, completionHandler: @escaping @Sendable (URLRequest?) -> Void) {
        // A one-shot upload never follows redirects or replays credentials/body.
        completionHandler(nil)
    }
    func urlSession(_ session: URLSession, task: URLSessionTask, didSendBodyData bytesSent: Int64, totalBytesSent: Int64, totalBytesExpectedToSend: Int64) { progress(totalBytesSent) }
    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive data: Data) {
        guard data.count <= 1024 * 1024 - body.count else { dataTask.cancel(); return }
        body.append(data)
    }
    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        let completion = lock.withLock { let value = continuation; continuation = nil; self.task = nil; return value }
        if let error { completion?.resume(throwing: error) }
        else {
            do { completion?.resume(returning: try AudiobookshelfUploadResponse(status: (task.response as? HTTPURLResponse)?.statusCode ?? 0, body: body)) }
            catch { completion?.resume(throwing: error) }
        }
    }
}
