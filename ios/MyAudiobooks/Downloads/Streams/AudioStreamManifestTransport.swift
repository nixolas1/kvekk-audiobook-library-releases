import Foundation

protocol AudioStreamManifestFetching: Sendable {
    func fetch(_ url: URL, unmeteredOnly: Bool) async throws -> Data
}

private final class AudioStreamRedirectGuard: NSObject, URLSessionTaskDelegate, @unchecked Sendable {
    private var redirects = 0
    let unmeteredOnly: Bool
    init(unmeteredOnly: Bool) { self.unmeteredOnly = unmeteredOnly }
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        redirects += 1
        let clean = try? DownloadURLPolicy.redirected(request, count: redirects)
        completionHandler(clean.map { GuardedDownloadTransport.restricted($0, unmeteredOnly: unmeteredOnly) })
    }
}

struct AudioStreamManifestTransport: AudioStreamManifestFetching {
    func fetch(_ url: URL, unmeteredOnly: Bool) async throws -> Data {
        try DownloadURLPolicy.publicHTTPS(url)
        let configuration = GuardedDownloadTransport.configuration(unmeteredOnly: unmeteredOnly)
        configuration.timeoutIntervalForResource = 60
        let session = URLSession(configuration: configuration, delegate: AudioStreamRedirectGuard(unmeteredOnly: unmeteredOnly), delegateQueue: nil)
        defer { session.invalidateAndCancel() }
        var request = URLRequest(url: url); request.setValue("identity", forHTTPHeaderField: "Accept-Encoding")
        request = GuardedDownloadTransport.restricted(request, unmeteredOnly: unmeteredOnly)
        let (bytes, response) = try await session.bytes(for: request)
        try Self.validateResponse(response, selectedURL: url)
        var data = Data()
        for try await byte in bytes {
            try Task.checkCancellation()
            guard data.count < 512 * 1024 else { throw DownloadFailure.invalid("The stream manifest is too large.") }
            data.append(byte)
        }
        return data
    }
    static func validateResponse(_ response: URLResponse, selectedURL: URL) throws {
        guard let http = response as? HTTPURLResponse, (200..<300).contains(http.statusCode),
              let finalURL = http.url else { throw DownloadFailure.invalid("The stream manifest could not be downloaded.") }
        try DownloadURLPolicy.publicHTTPS(finalURL)
        // Relative references must retain the user-selected manifest origin/path.
        // Redirected manifests are accepted only when they preserve that URL.
        guard finalURL == selectedURL else { throw DownloadFailure.invalid("Use the final stream manifest URL instead of a redirect.") }
        guard response.expectedContentLength <= 512 * 1024 else { throw DownloadFailure.invalid("The stream manifest is too large.") }
    }
}
