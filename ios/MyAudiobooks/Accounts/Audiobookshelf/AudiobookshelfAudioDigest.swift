import CryptoKit
import Foundation

extension AudiobookshelfTransport {
    // The normal transport streams below. Injected fixture transports stay fully offline.
    func audioDigest(_ request: URLRequest, policy: AudiobookshelfURLPolicy, expectedBytes: Int64) async throws -> Data {
        guard let size = Int(exactly: expectedBytes), size > 0 else { throw AudiobookshelfError.invalidResponse }
        let (data, status) = try await send(request, policy: policy, maximumBytes: size)
        guard status == 200, data.count == size else { throw AudiobookshelfArchiveError.incomplete }
        return Data(SHA256.hash(data: data))
    }
}

extension NativeAudiobookshelfTransport {
    func audioDigest(_ request: URLRequest, policy: AudiobookshelfURLPolicy, expectedBytes: Int64) async throws -> Data {
        guard let url = request.url else { throw AudiobookshelfError.unsafeURL }
        _ = try policy.check(url)
        return try await AudiobookshelfAudioDigest(expectedBytes: expectedBytes).read(request)
    }
}

/// One request, one serial delegate queue. Only the digest and byte count survive each callback.
private final class AudiobookshelfAudioDigest: NSObject, URLSessionDataDelegate, @unchecked Sendable {
    private let expectedBytes: Int64
    private var received: Int64 = 0
    private var digest = SHA256()
    private var rejected = false
    private let lock = NSLock()
    private var task: URLSessionDataTask?
    private var completion: CheckedContinuation<Data, Error>?

    init(expectedBytes: Int64) { self.expectedBytes = expectedBytes }

    func read(_ request: URLRequest) async throws -> Data {
        let config = URLSessionConfiguration.ephemeral
        config.httpShouldSetCookies = false
        config.urlCache = nil
        config.timeoutIntervalForRequest = 30
        config.timeoutIntervalForResource = 604800
        let session = URLSession(configuration: config, delegate: self, delegateQueue: nil)
        defer { session.invalidateAndCancel() }
        return try await withTaskCancellationHandler {
            try Task.checkCancellation()
            return try await withCheckedThrowingContinuation { continuation in
                let task = session.dataTask(with: request)
                lock.withLock { self.completion = continuation; self.task = task }
                task.resume()
                if Task.isCancelled { task.cancel() }
            }
        } onCancel: { self.lock.withLock { self.task?.cancel() } }
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping @Sendable (URLRequest?) -> Void) {
        completionHandler(nil)
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive response: URLResponse,
                    completionHandler: @escaping @Sendable (URLSession.ResponseDisposition) -> Void) {
        guard let response = response as? HTTPURLResponse, response.statusCode == 200,
              response.value(forHTTPHeaderField: "Content-Range") == nil,
              response.mimeType?.hasPrefix("audio/") == true || response.mimeType == "application/octet-stream",
              response.expectedContentLength < 0 || response.expectedContentLength == expectedBytes else {
            rejected = true
            completionHandler(.cancel)
            return
        }
        completionHandler(.allow)
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive data: Data) {
        guard Int64(data.count) <= expectedBytes - received else { rejected = true; dataTask.cancel(); return }
        received += Int64(data.count)
        digest.update(data: data)
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        let continuation = lock.withLock { let result = completion; completion = nil; self.task = nil; return result }
        if rejected || received != expectedBytes { continuation?.resume(throwing: AudiobookshelfArchiveError.incomplete) }
        else if let error { continuation?.resume(throwing: error) }
        else { continuation?.resume(returning: Data(digest.finalize())) }
    }
}
