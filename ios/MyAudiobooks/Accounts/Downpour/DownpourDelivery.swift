import Foundation

/// The WebKit session supplies evidence, never cookies or credentials. Recheck both
/// the range probe and the queue's independent response, including every redirect.
enum DownpourDelivery {
    static let hosts = DownpourCatalog.storefront.union(["account.downpour.com", "my.downpour.com"])
    static let recovery = "Open your library in Safari and save the audio to Files. Unzip it if needed. Tap Done, then choose Import audio from Files in the Downpour menu. Protected titles need the Downpour app."
    static let reverify = "Open this recording in Kvekk, check your Downpour library and tap Download on the matching audiobook again."
    static let changed = "This book changed or already has audio. Your existing files were kept."
    static let formats = [
        "audio/mpeg": "mp3", "audio/mp3": "mp3", "audio/mp4": "m4b", "audio/x-m4a": "m4a",
        "audio/m4b": "m4b", "audio/x-m4b": "m4b", "audio/flac": "flac", "audio/x-flac": "flac",
        "audio/ogg": "ogg", "application/ogg": "ogg", "audio/opus": "opus"
    ]

    private static func restricted(_ raw: String) -> Bool {
        var value = raw.lowercased()
        for _ in 0..<5 {
            if value.range(of: #"sample|preview|trailer|excerpt|\.(zip|rar|aaxc?|m3u8|mpd|acsm)(?:\b|$)"#, options: .regularExpression) != nil { return true }
            guard let decoded = value.removingPercentEncoding?.lowercased(), decoded != value else { return false }
            value = decoded
        }
        return true
    }

    static func validate(_ url: URL) throws {
        guard (try? DownloadURLPolicy.initial(url, allowedHosts: hosts)) != nil,
              !restricted(url.absoluteString), !url.path.isEmpty, url.path != "/",
              !["products", "pages", "cart", "checkout", "checkouts", "search", "login", "logout"].contains(url.pathComponents.dropFirst().first?.lowercased() ?? "")
        else { throw DownloadFailure.invalid(recovery) }
    }

    static func validate(_ response: HTTPURLResponse) throws {
        guard let url = response.url, [200, 206].contains(response.statusCode),
              let mime = response.mimeType?.lowercased(), formats[mime] != nil,
              !restricted(response.value(forHTTPHeaderField: "Content-Disposition") ?? "") else {
            throw DownloadFailure.invalid(recovery)
        }
        try validate(url)
    }

    static func plan(url: URL, response: HTTPURLResponse, title: String) throws -> DownloadPlan {
        try validate(url)
        try validate(response)
        guard let mime = response.mimeType?.lowercased(), let ext = formats[mime] else { throw DownloadFailure.invalid(recovery) }
        let file = DownloadFile(url: url, filename: "Downpour." + ext, title: title, redirectPolicy: .downpour)
        return DownloadPlan(files: [file], allowedHosts: hosts)
    }

    @MainActor static func accepts(_ offer: SourceBook, target: LibraryBook) -> Bool {
        guard offer.sourceID == "downpour", DownpourCatalog.product(offer.bookID) != nil,
              target.canReceiveNewAudio, target.matchesRedownload(offer) else { return false }
        if target.sourceID == "downpour" {
            guard target.sourceBookID == offer.bookID else { return false }
            if let savedISBN = target.sourceSeed.isbn, let offeredISBN = offer.isbn, savedISBN != offeredISBN { return false }
            return true
        }
        return target.sourceSeed.matchesDetailOffer(offer)
    }

    @MainActor static func matches(_ job: DownloadJob, target: LibraryBook) -> Bool {
        guard job.sourceID == "downpour", job.bookID == target.id, job.libraryRecordID == target.persistentModelID,
              job.targetRecordingIdentity.map({ $0 == target.sourceSeed.recordingID }) ?? true,
              let offer = job.acquisitionBook, job.sourceBookID == offer.bookID else { return false }
        return accepts(offer, target: target)
    }

    static func probe(_ url: URL) async throws -> HTTPURLResponse {
        try validate(url)
        let configuration = URLSessionConfiguration.ephemeral
        configuration.httpShouldSetCookies = false
        configuration.httpCookieStorage = nil
        configuration.urlCredentialStorage = nil
        configuration.urlCache = nil
        configuration.timeoutIntervalForResource = 20
        let session = URLSession(configuration: configuration, delegate: DownpourRedirects(), delegateQueue: nil)
        defer { session.invalidateAndCancel() }
        do {
            let (_, response) = try await session.bytes(for: request(url))
            guard let http = response as? HTTPURLResponse else { throw DownloadFailure.invalid(recovery) }
            try validate(http)
            return http
        } catch {
            try Task.checkCancellation()
            throw DownloadFailure.invalid(recovery)
        }
    }

    fileprivate static func request(_ url: URL) -> URLRequest {
        var request = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 15)
        request.setValue("bytes=0-0", forHTTPHeaderField: "Range")
        request.setValue("identity", forHTTPHeaderField: "Accept-Encoding")
        return request
    }
}

private final class DownpourRedirects: NSObject, URLSessionTaskDelegate, @unchecked Sendable {
    // Each probe owns one session with a serial delegate queue.
    private var count = 0
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        count += 1
        guard count <= 5, let url = request.url, (try? DownpourDelivery.validate(url)) != nil else {
            completionHandler(nil)
            return
        }
        completionHandler(DownpourDelivery.request(url))
    }
}
