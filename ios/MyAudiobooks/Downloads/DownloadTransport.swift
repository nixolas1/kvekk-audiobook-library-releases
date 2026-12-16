import Foundation

struct DownloadTransferSnapshot: Sendable { let id: Int; let token: DownloadToken }
enum DownloadTransferEvent: Sendable {
    case progress(DownloadToken, received: Int64, expected: Int64?)
    case finished(DownloadToken, file: URL)
    case failed(DownloadToken, cancelled: Bool, resumeData: Data?)
}
protocol DownloadTransferring: AnyObject {
    var onEvent: (@Sendable (DownloadTransferEvent) -> Void)? { get set }
    func start(url: URL, token: DownloadToken, resumeData: Data?, policy: DownloadRedirectPolicy) -> Int
    func setUnmeteredOnly(_ value: Bool)
    func cancel(id: Int)
    func invalidate()
}

extension DownloadTransferring { func setUnmeteredOnly(_ value: Bool) {} }

/// Ephemeral foreground sessions let us authorize each redirect without storing credentials.
final class GuardedDownloadTransport: NSObject, DownloadTransferring, URLSessionDownloadDelegate, @unchecked Sendable {
    private let inbox: URL
    private let lock = NSLock()
    private var redirectCounts: [ObjectIdentifier: Int] = [:]
    private var policies: [ObjectIdentifier: DownloadRedirectPolicy] = [:]
    private var explicitlyCancelled = Set<ObjectIdentifier>()
    private var handles: [Int: URLSessionDownloadTask] = [:]
    private var nextHandle = 0
    private var unmeteredOnly = false
    private var callback: (@Sendable (DownloadTransferEvent) -> Void)?
    var onEvent: (@Sendable (DownloadTransferEvent) -> Void)? {
        get { lock.withLock { callback } }
        set { lock.withLock { callback = newValue } }
    }
    private lazy var ordinarySession = makeSession(unmeteredOnly: false)
    private lazy var unmeteredSession = makeSession(unmeteredOnly: true)
    static func configuration(unmeteredOnly: Bool) -> URLSessionConfiguration {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.httpShouldSetCookies = false
        configuration.httpCookieStorage = nil
        configuration.urlCredentialStorage = nil
        configuration.urlCache = nil
        configuration.requestCachePolicy = .reloadIgnoringLocalCacheData
        configuration.timeoutIntervalForRequest = 60
        configuration.timeoutIntervalForResource = 7 * 24 * 60 * 60
        configuration.allowsCellularAccess = !unmeteredOnly
        configuration.allowsExpensiveNetworkAccess = !unmeteredOnly
        return configuration
    }
    static func restricted(_ request: URLRequest, unmeteredOnly: Bool) -> URLRequest {
        var request = request
        if unmeteredOnly {
            request.allowsCellularAccess = false
            request.allowsExpensiveNetworkAccess = false
        }
        return request
    }
    private func makeSession(unmeteredOnly: Bool) -> URLSession {
        let queue = OperationQueue(); queue.maxConcurrentOperationCount = 1
        return URLSession(configuration: Self.configuration(unmeteredOnly: unmeteredOnly), delegate: self, delegateQueue: queue)
    }
    func setUnmeteredOnly(_ value: Bool) { lock.withLock { unmeteredOnly = value } }
    init(inbox: URL) { self.inbox = inbox; super.init() }
    func start(url: URL, token: DownloadToken, resumeData: Data? = nil, policy: DownloadRedirectPolicy = .publicHTTPS) -> Int {
        let (handle, restricted) = lock.withLock { nextHandle += 1; return (nextHandle, unmeteredOnly) }
        let request: URLRequest
        do {
            request = try DownloadURLPolicy.request(url, policy: policy)
        } catch {
            onEvent?(.failed(token, cancelled: false, resumeData: nil))
            return handle
        }
        let session = restricted ? unmeteredSession : ordinarySession
        let task: URLSessionDownloadTask
        if policy.allowsResumeData, let resumeData {
            task = session.downloadTask(withResumeData: resumeData)
        } else {
            task = session.downloadTask(with: Self.restricted(request, unmeteredOnly: restricted))
        }
        task.taskDescription = token.description
        lock.withLock { handles[handle] = task; policies[ObjectIdentifier(task)] = policy }
        task.resume()
        return handle
    }
    func cancel(id: Int) {
        let cancellation = lock.withLock { () -> (URLSessionDownloadTask, DownloadToken, Bool)? in
            guard let task = handles[id], let token = DownloadToken(task.taskDescription),
                  explicitlyCancelled.insert(ObjectIdentifier(task)).inserted else { return nil }
            return (task, token, policies[ObjectIdentifier(task)]?.allowsResumeData == true)
        }
        guard let (task, token, allowsResume) = cancellation else { return }
        if allowsResume {
            task.cancel(byProducingResumeData: { [weak self] data in
                self?.onEvent?(.failed(token, cancelled: true, resumeData: data))
            })
        } else {
            task.cancel()
            onEvent?(.failed(token, cancelled: true, resumeData: nil))
        }
    }
    func invalidate() { ordinarySession.invalidateAndCancel(); unmeteredSession.invalidateAndCancel() }
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        let count = lock.withLock { redirectCounts[ObjectIdentifier(task), default: 0] += 1; return redirectCounts[ObjectIdentifier(task)]! }
        let policy = lock.withLock { policies[ObjectIdentifier(task)] }
        guard let policy else { completionHandler(nil); return }
        let clean = try? DownloadURLPolicy.redirected(request, count: count, policy: policy)
        completionHandler(clean.map { Self.restricted($0, unmeteredOnly: !session.configuration.allowsCellularAccess) })
    }
    func urlSession(_ session: URLSession, downloadTask: URLSessionDownloadTask,
                    didWriteData bytesWritten: Int64, totalBytesWritten: Int64, totalBytesExpectedToWrite: Int64) {
        guard let token = DownloadToken(downloadTask.taskDescription) else { return }
        onEvent?(.progress(token, received: totalBytesWritten, expected: totalBytesExpectedToWrite > 0 ? totalBytesExpectedToWrite : nil))
    }
    func urlSession(_ session: URLSession, downloadTask: URLSessionDownloadTask, didFinishDownloadingTo location: URL) {
        guard let token = DownloadToken(downloadTask.taskDescription) else { return }
        do {
            guard let response = downloadTask.response as? HTTPURLResponse,
                  (200..<300).contains(response.statusCode), let url = response.url else {
                throw DownloadFailure.invalid("The server did not return an audio download.")
            }
            guard let policy = lock.withLock({ policies[ObjectIdentifier(downloadTask)] }) else { throw TorBoxError.unsafeAddress }
            try policy.validate(url)
            if case .downpour = policy { try DownpourDelivery.validate(response) }
            let destination = inbox.appending(path: UUID().uuidString + ".part")
            try FileManager.default.moveItem(at: location, to: destination)
            do {
                try FileManager.default.setAttributes([.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication], ofItemAtPath: destination.path)
            } catch {
                try? FileManager.default.removeItem(at: destination)
                throw error
            }
            onEvent?(.finished(token, file: destination))
        } catch { onEvent?(.failed(token, cancelled: false, resumeData: nil)) }
    }
    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        let (explicit, allowsResume) = lock.withLock {
            let explicit = explicitlyCancelled.remove(ObjectIdentifier(task)) != nil
            let policy = policies.removeValue(forKey: ObjectIdentifier(task))
            redirectCounts.removeValue(forKey: ObjectIdentifier(task))
            handles = handles.filter { $0.value !== task }
            return (explicit, policy?.allowsResumeData == true)
        }
        // Explicit cancellation has a single acknowledgement in cancel(id:).
        guard !explicit else { return }
        guard let error = error as NSError?, let token = DownloadToken(task.taskDescription) else { return }
        let resume = allowsResume ? error.userInfo[NSURLSessionDownloadTaskResumeData] as? Data : nil
        onEvent?(.failed(token, cancelled: error.code == NSURLErrorCancelled, resumeData: resume))
    }
}
