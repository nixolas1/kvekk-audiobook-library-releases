import Foundation

/// Same public-name boundary as Android UrlRules: no DNS pinning claim.
enum DownloadURLPolicy {
    static func initial(_ url: URL, allowedHosts: Set<String>) throws {
        try publicHTTPS(url)
        guard let host = url.host?.lowercased(), allowedHosts.contains(host) else {
            throw DownloadFailure.invalid("The source returned an undeclared download host.")
        }
    }
    static func publicHTTPS(_ url: URL) throws {
        guard url.scheme?.lowercased() == "https", let host = url.host?.lowercased(),
              SourceURLPolicy.validateHost(host), url.user == nil, url.password == nil,
              url.fragment == nil, url.port == nil || url.port == 443,
              url.absoluteString.count <= 16_384 else {
            throw DownloadFailure.invalid("The source returned an unsafe download address.")
        }
    }
    static func redirected(_ request: URLRequest, count: Int) throws -> URLRequest {
        guard count <= 8, let url = request.url else { throw DownloadFailure.invalid("This download redirected too many times.") }
        try publicHTTPS(url)
        // No source credentials, cookies, or authorization headers cross an origin boundary.
        var clean = URLRequest(url: url)
        clean.httpMethod = "GET"
        clean.setValue("identity", forHTTPHeaderField: "Accept-Encoding")
        clean.timeoutInterval = 60
        return clean
    }
}
