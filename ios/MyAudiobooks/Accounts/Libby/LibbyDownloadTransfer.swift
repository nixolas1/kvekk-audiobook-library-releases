import Foundation

struct LibbyMediaProbe: Equatable, Sendable {
    let bytes: Int64
    let validator: String?
}

enum LibbyMediaPolicy {
    static func request(url: URL, web: URL, cookies: [HTTPCookie], probe: Bool) throws -> URLRequest {
        guard LibbyDownloadOrigin.media(url, player: web), let host = url.host?.lowercased(),
              let origin = web.host else { throw LibbyError.unsafeURL }
        var request = URLRequest(url: url)
        request.httpShouldHandleCookies = false
        request.setValue("https://\(origin)/", forHTTPHeaderField: "Referer")
        request.setValue("identity", forHTTPHeaderField: "Accept-Encoding")
        if probe { request.setValue("bytes=0-1023", forHTTPHeaderField: "Range") }
        let eligible = cookies.filter { cookie in
            let domain = cookie.domain.lowercased().trimmingCharacters(in: CharacterSet(charactersIn: "."))
            let allowed = ["libbyapp.com", "overdrive.com", "libbyshelf.com"].contains {
                domain == $0 || domain.hasSuffix("." + $0)
            }
            let hostMatches = host == domain || (cookie.domain.hasPrefix(".") && host.hasSuffix("." + domain))
            let path = cookie.path
            let pathMatches = url.path == path || url.path.hasPrefix(path.hasSuffix("/") ? path : path + "/")
            return allowed && hostMatches && pathMatches && cookie.isSecure && (cookie.expiresDate.map { $0 > Date() } ?? true)
        }
        if !eligible.isEmpty {
            for (key, value) in HTTPCookie.requestHeaderFields(with: eligible) {
                request.setValue(value, forHTTPHeaderField: key)
            }
        }
        return request
    }

    static func normalizedETag(_ value: String?) -> String? {
        guard var tag = value?.trimmingCharacters(in: .whitespacesAndNewlines), !tag.isEmpty else { return nil }
        if tag.lowercased().hasPrefix("w/") { tag.removeFirst(2) }
        return tag.isEmpty ? nil : tag
    }

    static func representation(_ response: HTTPURLResponse, probe: Bool, actual: Int64? = nil,
                               expected: Int64? = nil, validator: String? = nil) throws -> LibbyMediaProbe {
        switch response.statusCode {
        case 200, 206: break
        case 408, 425, 429, 500...599: throw LibbyTransferError.temporary
        case 401, 403, 410: throw LibbyError.denied
        default: throw LibbyTransferError.unsafeRepresentation
        }
        let mime = response.mimeType?.lowercased() ?? ""
        guard mime.hasPrefix("audio/") || mime == "application/octet-stream" else { throw LibbyTransferError.unsafeRepresentation }
        let tag = normalizedETag(response.value(forHTTPHeaderField: "ETag"))
        if let validator = normalizedETag(validator), let tag, validator != tag { throw LibbyTransferError.unsafeRepresentation }
        let range = response.value(forHTTPHeaderField: "Content-Range")
        let length = response.expectedContentLength
        let total: Int64
        if response.statusCode == 206 {
            guard let range, range.hasPrefix("bytes 0-") else { throw LibbyTransferError.incomplete }
            let pieces = range.dropFirst("bytes 0-".count).split(separator: "/", omittingEmptySubsequences: false)
            guard pieces.count == 2, let last = Int64(pieces[0]), let full = Int64(pieces[1]),
                  (1...OfflineAudioBudget.maximum).contains(full), last >= 0, last < full,
                  (probe ? last == min(1_023, full - 1) : last == full - 1),
                  length == -1 || length == last + 1 else { throw LibbyTransferError.incomplete }
            total = full
        } else {
            guard range == nil else { throw LibbyTransferError.incomplete }
            total = length >= 0 ? length : (actual ?? expected ?? 0)
        }
        guard (1...OfflineAudioBudget.maximum).contains(total),
              expected == nil || expected == total, actual == nil || actual == total else { throw LibbyTransferError.incomplete }
        return LibbyMediaProbe(bytes: total, validator: tag)
    }

    static func retryable(_ error: Error) -> Bool {
        if let transfer = error as? LibbyTransferError { return transfer == .temporary || transfer == .incomplete }
        guard let url = error as? URLError else { return false }
        return [.timedOut, .networkConnectionLost, .cannotConnectToHost, .cannotFindHost, .dnsLookupFailed,
                .notConnectedToInternet, .resourceUnavailable].contains(url.code)
    }
}

/// The system streams directly to its temporary file. Report only measured bytes,
/// throttle callbacks, and abort an oversized response while it is still arriving.
private final class LibbyMediaProgress: NSObject, URLSessionDownloadDelegate, @unchecked Sendable {
    let limit: Int64
    let report: @Sendable (Int64) -> Void
    private let lock = NSLock()
    private var lastReport = Date.distantPast
    private var rejected = false
    var exceededLimit: Bool { lock.withLock { rejected } }

    init(limit: Int64, report: @escaping @Sendable (Int64) -> Void) {
        self.limit = limit
        self.report = report
    }
    func urlSession(_ session: URLSession, downloadTask: URLSessionDownloadTask, didFinishDownloadingTo location: URL) {}
    func urlSession(_ session: URLSession, downloadTask: URLSessionDownloadTask, didWriteData bytesWritten: Int64,
                    totalBytesWritten: Int64, totalBytesExpectedToWrite: Int64) {
        if totalBytesWritten > limit || totalBytesExpectedToWrite > limit {
            lock.withLock { rejected = true }
            downloadTask.cancel()
        } else if lock.withLock({ () -> Bool in
            guard Date().timeIntervalSince(lastReport) >= 0.25 else { return false }
            lastReport = Date()
            return true
        }) { report(totalBytesWritten) }
    }
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping @Sendable (URLRequest?) -> Void) {
        completionHandler(nil)
    }
}

typealias LibbyPartFetch = @Sendable (LibbyAudioPart, LibbyResolvedPlayer, URL, Int64,
                                      @escaping @Sendable (Int64) -> Void) async throws -> Void

enum LibbyDownloadTransfer {
    private static func session() -> URLSession {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.urlCache = nil
        configuration.httpShouldSetCookies = false
        configuration.httpCookieStorage = nil
        configuration.timeoutIntervalForRequest = 35
        configuration.timeoutIntervalForResource = 3_600
        return URLSession(configuration: configuration, delegate: LibbyNoRedirect(), delegateQueue: nil)
    }

    private static func redirect(_ response: HTTPURLResponse, from url: URL, web: URL) throws -> URL? {
        guard [301, 302, 303, 307, 308].contains(response.statusCode) else { return nil }
        guard let location = response.value(forHTTPHeaderField: "Location"),
              let next = URL(string: location, relativeTo: url)?.absoluteURL,
              LibbyDownloadOrigin.media(next, player: web) else { throw LibbyError.unsafeURL }
        return next
    }

    static func probe(_ candidate: URL, web: URL, cookies: [HTTPCookie]) async throws -> LibbyMediaProbe {
        let session = session()
        defer { session.invalidateAndCancel() }
        var url = candidate
        for _ in 0..<5 {
            try Task.checkCancellation()
            let request = try LibbyMediaPolicy.request(url: url, web: web, cookies: cookies, probe: true)
            let (stream, response) = try await session.bytes(for: request)
            guard let http = response as? HTTPURLResponse, http.url == url else { throw LibbyError.unsafeURL }
            if let next = try redirect(http, from: url, web: web) { url = next; continue }
            let metadata = try LibbyMediaPolicy.representation(http, probe: true)
            var prefix = Data()
            for try await byte in stream {
                prefix.append(byte)
                if prefix.count >= 1_024 { break }
            }
            guard prefix.count == min(1_024, Int(metadata.bytes)),
                  prefix.starts(with: Data("ID3".utf8)) || prefix.first == 0xff ||
                    prefix.dropFirst(4).starts(with: Data("ftyp".utf8)) else { throw LibbyTransferError.unsafeRepresentation }
            return metadata
        }
        throw LibbyError.unsafeURL
    }

    static func fetch(_ part: LibbyAudioPart, player: LibbyResolvedPlayer, destination: URL, limit: Int64,
                      progress: @escaping @Sendable (Int64) -> Void) async throws {
        guard let web = player.web else { throw LibbyError.unsafeURL }
        let session = session()
        defer { session.invalidateAndCancel() }
        var url = part.url
        let delegate = LibbyMediaProgress(limit: min(part.expectedBytes ?? limit, limit), report: progress)
        for _ in 0..<5 {
            try Task.checkCancellation()
            if let expiry = player.expiresAt, expiry <= Date() { throw LibbyTransferError.browserExpired }
            let request = try LibbyMediaPolicy.request(url: url, web: web, cookies: player.cookies, probe: false)
            let temporary: URL, response: URLResponse
            do { (temporary, response) = try await session.download(for: request, delegate: delegate) }
            catch {
                if delegate.exceededLimit { throw LibbyTransferError.unsafeRepresentation }
                throw error
            }
            defer { try? FileManager.default.removeItem(at: temporary) }
            try Task.checkCancellation()
            guard let http = response as? HTTPURLResponse, http.url == url else { throw LibbyError.unsafeURL }
            if let next = try redirect(http, from: url, web: web) { url = next; continue }
            let size = Int64(try temporary.resourceValues(forKeys: [.fileSizeKey]).fileSize ?? 0)
            guard size <= limit else { throw LibbyTransferError.insufficientSpace }
            _ = try LibbyMediaPolicy.representation(http, probe: false, actual: size,
                expected: part.expectedBytes, validator: player.validators[part.url])
            try FileManager.default.moveItem(at: temporary, to: destination)
            try FileManager.default.setAttributes([.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication],
                                                   ofItemAtPath: destination.path)
            return
        }
        throw LibbyError.unsafeURL
    }
}
