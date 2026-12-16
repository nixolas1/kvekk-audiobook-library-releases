import Foundation

struct CompanionRange: Equatable {
    let offset: Int
    let end: Int?
    let total: Int?
    let complete: Bool

    static func validate(status: Int, contentRange: String?, length: Int64, existing: Int) throws -> CompanionRange {
        guard length <= CompanionArchive.fileLimit, (0...CompanionArchive.fileLimit).contains(existing)
        else { throw CompanionError.tooLarge }
        if status == 200 {
            let size = length >= 0 ? Int(length) : nil
            return CompanionRange(offset: 0, end: size, total: size, complete: false)
        }
        guard existing > 0, let contentRange else { throw CompanionError.transfer }
        if status == 416, contentRange == "bytes */\(existing)" {
            return CompanionRange(offset: existing, end: existing, total: existing, complete: true)
        }
        guard status == 206,
              let parts = CompanionRanking.groups(#"^bytes (\d{1,10})-(\d{1,10})/(\d{1,10})$"#, in: contentRange),
              let start = Int(parts[0]), let end = Int(parts[1]), let total = Int(parts[2]),
              start == existing, start <= end, end < total, length < 0 || length == end - start + 1
        else { throw CompanionError.transfer }
        guard total <= CompanionArchive.fileLimit else { throw CompanionError.tooLarge }
        return CompanionRange(offset: existing, end: end + 1, total: total, complete: false)
    }
}

/// Exactly one request per instance. All response state and file writes are confined to
/// URLSession's serial delegate queue. Cancellation only touches URLSessionTask.
private final class CompanionTransfer: NSObject, URLSessionDataDelegate, @unchecked Sendable {
    private let file: URL
    private let offset: Int
    private let report: @Sendable (Int, Int?) -> Void
    private let startLock = NSLock()
    private var started = false
    private var completion: CheckedContinuation<Void, Error>?
    private var output: FileHandle?
    private var responseRange: CompanionRange?
    private var failure: CompanionError?
    private var redirects = 0
    private var received = 0
    private var lastReported = 0
    private var signature = Data()

    init(file: URL, offset: Int, report: @escaping @Sendable (Int, Int?) -> Void) {
        self.file = file
        self.offset = offset
        self.report = report
    }

    func run(url: URL, referer: URL) async throws {
        guard !CompanionAccess.localOnly else { throw CompanionError.unreachable }
        _ = try SourceURLPolicy.validate(url, hosts: Set(CompanionDiscovery.mirrors))
        let config = URLSessionConfiguration.ephemeral
        config.urlCache = nil
        config.httpCookieStorage = nil
        config.httpShouldSetCookies = false
        config.urlCredentialStorage = nil
        config.timeoutIntervalForRequest = 30
        config.timeoutIntervalForResource = 300
        let session = URLSession(configuration: config, delegate: self, delegateQueue: nil)
        defer { session.invalidateAndCancel() }
        var request = URLRequest(url: url)
        request.setValue("Kvekk (iOS; +https://kvekk.no)", forHTTPHeaderField: "User-Agent")
        request.setValue("identity", forHTTPHeaderField: "Accept-Encoding")
        request.setValue(referer.absoluteString, forHTTPHeaderField: "Referer")
        if offset > 0 { request.setValue("bytes=\(offset)-", forHTTPHeaderField: "Range") }
        let task = session.dataTask(with: request)
        try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, Error>) in
                startLock.withLock {
                    guard !Task.isCancelled else {
                        continuation.resume(throwing: CancellationError())
                        return
                    }
                    completion = continuation
                    started = true
                    task.resume()
                }
            }
        } onCancel: {
            // A suspended URLSession task may finish cancellation immediately. Don't
            // let that callback run before the continuation has been installed.
            if self.startLock.withLock({ self.started }) { task.cancel() }
        }
        try Task.checkCancellation()
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        redirects += 1
        guard redirects <= 6, var safe = try? DownloadURLPolicy.redirected(request, count: redirects) else {
            failure = .unsafe
            completionHandler(nil)
            return
        }
        if offset > 0 { safe.setValue("bytes=\(offset)-", forHTTPHeaderField: "Range") }
        completionHandler(safe)
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive response: URLResponse,
                    completionHandler: @escaping (URLSession.ResponseDisposition) -> Void) {
        do {
            if let failure { throw failure }
            guard let http = response as? HTTPURLResponse, let url = http.url, (try? DownloadURLPolicy.publicHTTPS(url)) != nil
            else { throw CompanionError.unsafe }
            let range = try CompanionRange.validate(status: http.statusCode, contentRange: http.value(forHTTPHeaderField: "Content-Range"),
                                                    length: http.expectedContentLength, existing: offset)
            responseRange = range
            received = range.offset
            if range.complete { completionHandler(.cancel); return }
            if received == 0 {
                guard FileManager.default.createFile(atPath: file.path, contents: nil) else { throw CompanionError.storage }
            }
            let handle = try FileHandle(forWritingTo: file)
            output = handle
            if received == 0 { try handle.truncate(atOffset: 0) }
            guard try handle.seekToEnd() == UInt64(received) else { throw CompanionError.storage }
            lastReported = received
            report(received, range.total)
            completionHandler(.allow)
        } catch {
            failure = (error as? CompanionError) ?? .storage
            completionHandler(.cancel)
        }
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive data: Data) {
        guard failure == nil, let range = responseRange, let output else { return }
        guard data.count <= CompanionArchive.fileLimit - received,
              data.count <= (range.end ?? CompanionArchive.fileLimit) - received else {
            failure = .tooLarge
            dataTask.cancel()
            return
        }
        if range.offset == 0 && signature.count < 4 {
            signature.append(data.prefix(4 - signature.count))
            if !Data([0x50, 0x4b, 3, 4]).starts(with: signature) {
                failure = .invalidBook
                dataTask.cancel()
                return
            }
        }
        do {
            try output.write(contentsOf: data)
            received += data.count
            if received - lastReported >= 128 * 1024 || received == range.total {
                lastReported = received
                report(received, range.total)
            }
        } catch {
            failure = .storage
            dataTask.cancel()
        }
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        defer { completion = nil }
        do {
            try output?.close()
            if let failure { throw failure }
            if responseRange?.complete == true { completion?.resume(); return }
            if let error { throw error }
            guard let range = responseRange, received > 0, range.total == nil || range.total == received else {
                throw CompanionError.transfer
            }
            report(received, range.total)
            completion?.resume()
        } catch {
            completion?.resume(throwing: error)
        }
    }
}

protocol CompanionProviding: Sendable {
    func search(_ work: CompanionWork) async throws -> [CompanionCandidate]
    func download(_ edition: CompanionCandidate, to file: URL, progress: @escaping @Sendable (Int, Int?) -> Void) async throws
}

extension CompanionDiscovery: CompanionProviding {
    func download(_ edition: CompanionCandidate, to file: URL, progress: @escaping @Sendable (Int, Int?) -> Void) async throws {
        let link = try await downloadURL(for: edition)
        for attempt in 0...2 {
            try Task.checkCancellation()
            let existing = (try? file.resourceValues(forKeys: [.fileSizeKey]).fileSize) ?? 0
            do {
                try await CompanionTransfer(file: file, offset: existing, report: progress).run(url: link.url, referer: link.referer)
                return
            } catch {
                try Task.checkCancellation()
                let reason = (error as? CompanionError) ?? .transfer
                guard reason == .transfer, attempt < 2 else { throw reason }
                try await Task.sleep(for: .seconds(attempt + 1))
            }
        }
    }
}
