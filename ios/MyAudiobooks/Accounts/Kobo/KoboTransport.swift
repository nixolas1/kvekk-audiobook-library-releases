import Foundation

enum KoboError: LocalizedError, Equatable {
    case network, unavailable, search, product, activation, signIn, secretStore, invalid, tooLarge
    case unsupported, noRecording, existingAudio, accountChanged

    var errorDescription: String? {
        switch self {
        case .network: "Couldn’t reach Kobo. Check your connection and try again."
        case .unavailable: "Kobo is unavailable. Try again later."
        case .search: "Kobo couldn’t show these results. Open the same search in your browser."
        case .product: "Use a link to an audiobook on Kobo. Check that the page shows the right edition."
        case .activation: "Start Kobo sign-in again to get a new code."
        case .signIn: "Connect Kobo in Sources, then try again."
        case .secretStore: "Couldn’t access your saved Kobo sign-in. Unlock your device and try again."
        case .invalid: "Kobo returned an unexpected response. Sync your library and try again."
        case .tooLarge: "This Kobo response is too large to open."
        case .unsupported: "This recording can’t be downloaded here. Listen in Kobo instead."
        case .noRecording: "Couldn’t verify this recording. Sync your Kobo library and choose an owned edition."
        case .existingAudio: "This book already has audio on this device."
        case .accountChanged: "Reconnect the Kobo account used for this download, then retry in Downloads."
        }
    }

    static func message(_ error: Error) -> String {
        (error as? KoboError ?? .unavailable).localizedDescription
    }
}

struct KoboResponse: Sendable {
    let status: Int
    let data: Data
    var location: String?
    var more = false
    var syncToken: String?

    func checked() throws -> Data {
        if status == 401 || status == 403 { throw KoboError.signIn }
        guard status == 200 else { throw KoboError.unavailable }
        return data
    }
}

protocol KoboTransport: Sendable {
    func send(_ request: URLRequest, limit: Int) async throws -> KoboResponse
}

/// Nothing follows redirects automatically, including the two token exchanges.
/// Each workflow decides whether and where a new, clean request may be sent.
private final class KoboNoRedirects: NSObject, URLSessionTaskDelegate, @unchecked Sendable {
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        completionHandler(nil)
    }
}

struct KoboURLSessionTransport: KoboTransport {
    func send(_ request: URLRequest, limit: Int) async throws -> KoboResponse {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.httpCookieStorage = nil
        configuration.httpShouldSetCookies = false
        configuration.urlCredentialStorage = nil
        configuration.urlCache = nil
        configuration.timeoutIntervalForRequest = 30
        configuration.timeoutIntervalForResource = 60
        let session = URLSession(configuration: configuration, delegate: KoboNoRedirects(), delegateQueue: nil)
        defer { session.invalidateAndCancel() }
        do {
            let (stream, response) = try await session.bytes(for: request)
            guard let http = response as? HTTPURLResponse, http.url == request.url else { throw KoboError.invalid }
            var data = Data()
            if http.statusCode == 200 {
                guard http.expectedContentLength <= limit else { throw KoboError.tooLarge }
                for try await byte in stream {
                    guard data.count < limit else { throw KoboError.tooLarge }
                    data.append(byte)
                }
            }
            try Task.checkCancellation()
            return KoboResponse(status: http.statusCode, data: data, location: http.value(forHTTPHeaderField: "Location"),
                                more: http.value(forHTTPHeaderField: "x-kobo-sync")?.lowercased() == "continue",
                                syncToken: http.value(forHTTPHeaderField: "x-kobo-synctoken"))
        } catch let error as KoboError { throw error }
        catch { try Task.checkCancellation(); throw KoboError.network }
    }
}

enum KoboURL {
    static let store = "storeapi.kobo.com"
    static let download = "storedownloads.kobo.com"
    static let auth = "auth.kobobooks.com"
    static let publicHosts: Set<String> = ["www.kobo.com", "kobo.com"]
    static let browser = URL(string: "https://www.kobo.com/activate")!
    static let library = URL(string: "https://www.kobo.com/library")!
    static let redirects: Set<Int> = [301, 302, 303, 307, 308]

    static func valid(_ url: URL, host: String) -> Bool {
        url.host?.lowercased() == host && (try? DownloadURLPolicy.publicHTTPS(url)) != nil
    }

    static func safeHeader(_ value: String) -> Bool {
        (1...8192).contains(value.utf8.count) && value.utf8.allSatisfy { (33...126).contains($0) }
    }

    static func delivery(_ url: URL, signedKoboRedirect: Bool = false) -> Bool {
        guard (try? DownloadURLPolicy.publicHTTPS(url)) != nil, let host = url.host?.lowercased(),
              let components = URLComponents(url: url, resolvingAgainstBaseURL: true) else { return false }
        let items = components.queryItems ?? []
        let sensitive: Set<String> = ["password", "access_token", "refresh_token", "authorization", "userkey"]
        guard !items.contains(where: { sensitive.contains($0.name.lowercased()) }) else { return false }
        if host == download { return true }
        guard items.contains(where: { ["x-amz-signature", "signature"].contains($0.name.lowercased()) && $0.value?.isEmpty == false }) else { return false }
        if signedKoboRedirect && (host.hasSuffix(".kobo.com") || host.hasSuffix(".kobobooks.com")) { return true }
        return host.range(of: #"^(?:[a-z0-9.-]+\.)?s3(?:[.-][a-z0-9-]+)?\.amazonaws\.com$"#, options: .regularExpression) != nil
    }
}

/// Ephemeral policy for a single file or manifest. The queue persists only
/// descriptors. Never forward its credentials to signed CDN or S3 destinations.
struct KoboDownloadAuthorization: Equatable, Sendable, CustomStringConvertible, CustomDebugStringConvertible {
    private let origin: URL
    private let bearer: String?
    var description: String { "KoboDownloadAuthorization(redacted)" }
    var debugDescription: String { description }

    init(url: URL, accessToken: String) throws {
        guard KoboURL.delivery(url), KoboURL.safeHeader(accessToken) else { throw KoboError.unsupported }
        origin = url
        bearer = url.host?.lowercased() == KoboURL.download ? accessToken : nil
    }

    func validate(_ url: URL) throws {
        guard KoboURL.delivery(url, signedKoboRedirect: bearer != nil),
              bearer != nil || url.host?.lowercased() != KoboURL.download else { throw KoboError.unsupported }
    }

    func request(_ url: URL, redirects: Int) throws -> URLRequest {
        guard (0...5).contains(redirects), redirects != 0 || url == origin else { throw KoboError.unsupported }
        try validate(url)
        var request = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 60)
        request.httpShouldHandleCookies = false
        request.setValue("identity", forHTTPHeaderField: "Accept-Encoding")
        request.setValue("requester", forHTTPHeaderField: "x-amz-request-payer")
        if let bearer, url.host?.lowercased() == KoboURL.download {
            request.setValue("Bearer \(bearer)", forHTTPHeaderField: "Authorization")
        }
        return request
    }
}
