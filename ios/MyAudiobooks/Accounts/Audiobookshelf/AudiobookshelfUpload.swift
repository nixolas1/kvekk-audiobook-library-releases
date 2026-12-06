import Foundation
import Observation

struct AudiobookshelfUploadInput: Sendable { let url: URL; let filename: String; let mimeType: String }
enum AudiobookshelfMultipartUpload {
    static func write(files: [AudiobookshelfUploadInput], libraryID: String, folderID: String, title: String, output: URL, boundary: String) throws -> Int64 {
        guard !files.isEmpty, files.count <= 1000, !title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
              !FileManager.default.fileExists(atPath: output.path) else { throw AudiobookshelfError.invalidResponse }
        var names = Set<String>()
        for file in files {
            guard file.url.isFileURL, file.url.standardizedFileURL == file.url.standardizedFileURL.resolvingSymlinksInPath(),
                  !file.filename.isEmpty, !file.filename.contains(where: { $0 == "/" || $0 == "\\" || $0 == "\"" || $0.isNewline || $0.asciiValue.map { $0 < 32 } == true }),
                  file.mimeType.hasPrefix("audio/"), !file.mimeType.contains("\r"), !file.mimeType.contains("\n"),
                  names.insert(file.filename.precomposedStringWithCanonicalMapping.lowercased()).inserted else { throw AudiobookshelfError.invalidResponse }
        }
        FileManager.default.createFile(atPath: output.path, contents: nil, attributes: [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication])
        let handle = try FileHandle(forWritingTo: output); defer { try? handle.close() }
        func put(_ value: String) throws { try handle.write(contentsOf: Data(value.utf8)) }
        for (name, value) in [("library", libraryID), ("folder", folderID), ("title", title)] {
            try put("--\(boundary)\r\nContent-Disposition: form-data; name=\"\(name)\"\r\n\r\n\(value)\r\n")
        }
        var total: Int64 = 0
        for (index, file) in files.enumerated() {
            try Task.checkCancellation()
            let values = try file.url.resourceValues(forKeys: [.isRegularFileKey, .fileSizeKey])
            guard values.isRegularFile == true, let size = values.fileSize, size > 0 else { throw AudiobookshelfError.invalidResponse }
            let (sum, overflow) = total.addingReportingOverflow(Int64(size)); guard !overflow, sum <= 16 * 1024 * 1024 * 1024 else { throw AudiobookshelfError.invalidResponse }; total = sum
            try put("--\(boundary)\r\nContent-Disposition: form-data; name=\"file\(index)\"; filename=\"\(file.filename)\"\r\nContent-Type: \(file.mimeType)\r\n\r\n")
            let input = try FileHandle(forReadingFrom: file.url); defer { try? input.close() }
            while let data = try input.read(upToCount: 65536), !data.isEmpty { try Task.checkCancellation(); try handle.write(contentsOf: data) }
            try put("\r\n")
        }
        try put("--\(boundary)--\r\n"); return Int64(try handle.offset())
    }
}
@MainActor @Observable final class AudiobookshelfUploader {
    private(set) var busy = false
    private(set) var sent: Int64 = 0
    private(set) var total: Int64 = 0
    private(set) var result: String?
    private var task: Task<Void, Never>?
    private let service: AudiobookshelfService
    private let transfer: @Sendable (URLRequest, URL, AudiobookshelfURLPolicy, @escaping @Sendable (Int64) -> Void) async throws -> Int
    init(service: AudiobookshelfService,
         transfer: (@Sendable (URLRequest, URL, AudiobookshelfURLPolicy, @escaping @Sendable (Int64) -> Void) async throws -> Int)? = nil) {
        self.service = service
        self.transfer = transfer ?? { request, payload, policy, progress in try await AudiobookshelfUploadTransfer(policy: policy, progress: progress).upload(request, payload: payload) }
    }
    func cancel() { task?.cancel() }
    func send(book: LibraryBook, files: [AudiobookshelfUploadInput], folderID: String) {
        guard !busy, let connection = service.connection, connection.canUpload, let client = service.client, let libraryID = connection.libraryID else { result = AudiobookshelfError.permission.localizedDescription; return }
        let generation = service.generation, title = book.title
        busy = true; sent = 0; total = 0; result = nil
        task = Task { [weak self] in
            guard let self else { return }; defer { self.busy = false; self.task = nil }
            let payload = self.service.root.appending(path: "upload-" + UUID().uuidString + ".multipart")
            defer { try? FileManager.default.removeItem(at: payload) }
            do {
                let boundary = "Kvekk" + UUID().uuidString
                self.total = try await Task.detached { try AudiobookshelfMultipartUpload.write(files: files, libraryID: libraryID, folderID: folderID, title: title, output: payload, boundary: boundary) }.value
                try Task.checkCancellation(); guard generation == self.service.generation else { throw AudiobookshelfError.staleAccount }
                var request = try await client.authenticatedRequest(client.policy.url("api", "upload"))
                request.httpMethod = "POST"; request.setValue("multipart/form-data; boundary=" + boundary, forHTTPHeaderField: "Content-Type")
                let status = try await self.transfer(request, payload, client.policy) { [weak self] bytes in Task { @MainActor in self?.sent = bytes } }
                try Task.checkCancellation()
                try AudiobookshelfClient.checkStatus(status); guard generation == self.service.generation else { throw AudiobookshelfError.staleAccount }
                self.result = "Upload accepted. Wait for your server to scan it; this local book was not automatically linked or replaced."
            } catch is CancellationError { self.result = "Upload cancelled. Check the server before retrying; it may have received files." }
            catch { self.result = (error as? AudiobookshelfError)?.localizedDescription ?? AudiobookshelfError.uncertainWrite.localizedDescription }
        }
    }
}
private final class AudiobookshelfUploadTransfer: NSObject, URLSessionDataDelegate, @unchecked Sendable {
    let policy: AudiobookshelfURLPolicy
    let progress: @Sendable (Int64) -> Void
    private let lock = NSLock()
    private var continuation: CheckedContinuation<Int, Error>?
    private var task: URLSessionUploadTask?
    private var received = 0
    init(policy: AudiobookshelfURLPolicy, progress: @escaping @Sendable (Int64) -> Void) { self.policy = policy; self.progress = progress }
    func upload(_ request: URLRequest, payload: URL) async throws -> Int {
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
    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive data: Data) { received += data.count; if received > 1024 * 1024 { dataTask.cancel() } }
    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        let completion = lock.withLock { let value = continuation; continuation = nil; self.task = nil; return value }
        if let error { completion?.resume(throwing: error) }
        else { completion?.resume(returning: (task.response as? HTTPURLResponse)?.statusCode ?? 0) }
    }
}
