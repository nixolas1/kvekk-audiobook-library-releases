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

/// Default sessions allow a redirect decision at every hop. Apple's background sessions do not.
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
        let configuration = URLSessionConfiguration.default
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
        request.allowsCellularAccess = !unmeteredOnly
        request.allowsExpensiveNetworkAccess = !unmeteredOnly
        return request
    }
    private func makeSession(unmeteredOnly: Bool) -> URLSession {
        let queue = OperationQueue(); queue.maxConcurrentOperationCount = 1
        return URLSession(configuration: Self.configuration(unmeteredOnly: unmeteredOnly), delegate: self, delegateQueue: queue)
    }
    func setUnmeteredOnly(_ value: Bool) { lock.withLock { unmeteredOnly = value } }
    init(inbox: URL) { self.inbox = inbox; super.init() }
    func start(url: URL, token: DownloadToken, resumeData: Data? = nil, policy: DownloadRedirectPolicy = .publicHTTPS) -> Int {
        let restricted = lock.withLock { unmeteredOnly }
        let session = restricted ? unmeteredSession : ordinarySession
        let task: URLSessionDownloadTask
        if let resumeData { task = session.downloadTask(withResumeData: resumeData) }
        else {
            var request = URLRequest(url: url)
            request.setValue("identity", forHTTPHeaderField: "Accept-Encoding")
            task = session.downloadTask(with: Self.restricted(request, unmeteredOnly: restricted))
        }
        task.taskDescription = token.description
        let handle = lock.withLock { nextHandle += 1; handles[nextHandle] = task; policies[ObjectIdentifier(task)] = policy; return nextHandle }
        do { try policy.validate(url) } catch {
            task.cancel()
            onEvent?(.failed(token, cancelled: false, resumeData: nil))
            return handle
        }
        task.resume()
        return handle
    }
    func cancel(id: Int) {
        guard let task = lock.withLock({ handles[id] }), let token = DownloadToken(task.taskDescription) else { return }
        let first = lock.withLock { explicitlyCancelled.insert(ObjectIdentifier(task)).inserted }
        guard first else { return }
        task.cancel(byProducingResumeData: { [weak self] data in
            self?.onEvent?(.failed(token, cancelled: true, resumeData: data))
        })
    }
    func invalidate() { ordinarySession.invalidateAndCancel(); unmeteredSession.invalidateAndCancel() }
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        let count = lock.withLock { redirectCounts[ObjectIdentifier(task), default: 0] += 1; return redirectCounts[ObjectIdentifier(task)]! }
        let policy = lock.withLock { policies[ObjectIdentifier(task)] }
        guard let policy, let url = request.url, (try? policy.validate(url)) != nil else { completionHandler(nil); return }
        let clean = try? DownloadURLPolicy.redirected(request, count: count)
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
            let destination = inbox.appending(path: UUID().uuidString + ".part")
            try FileManager.default.moveItem(at: location, to: destination)
            try FileManager.default.setAttributes([.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication], ofItemAtPath: destination.path)
            onEvent?(.finished(token, file: destination))
        } catch { onEvent?(.failed(token, cancelled: false, resumeData: nil)) }
    }
    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        let explicit = lock.withLock {
            let explicit = explicitlyCancelled.remove(ObjectIdentifier(task)) != nil
            redirectCounts.removeValue(forKey: ObjectIdentifier(task)); policies.removeValue(forKey: ObjectIdentifier(task)); handles = handles.filter { $0.value !== task }
            return explicit
        }
        // Explicit cancellation acknowledges only after resume data is produced.
        guard !explicit else { return }
        guard let error = error as NSError?, let token = DownloadToken(task.taskDescription) else { return }
        let resume = error.userInfo[NSURLSessionDownloadTaskResumeData] as? Data
        onEvent?(.failed(token, cancelled: error.code == NSURLErrorCancelled, resumeData: resume))
    }
}
