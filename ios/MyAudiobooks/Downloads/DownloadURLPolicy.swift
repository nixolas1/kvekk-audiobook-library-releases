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
              url.absoluteString.count <= 16_384, !NativeSourceProviders.isHiddenArtwork(url) else {
            throw DownloadFailure.invalid("The source returned an unsafe download address.")
        }
    }
    /// Build each hop from its destination. Never forward headers supplied by a redirect.
    static func request(_ url: URL, policy: DownloadRedirectPolicy, redirects: Int = 0) throws -> URLRequest {
        guard (0...8).contains(redirects) else { throw DownloadFailure.invalid("This download redirected too many times.") }
        try publicHTTPS(url)
        try policy.validate(url)
        var clean: URLRequest
        if case .kobo(let authorization) = policy {
            clean = try authorization.request(url, redirects: redirects)
        } else {
            clean = URLRequest(url: url)
        }
        clean.httpMethod = "GET"
        clean.setValue("identity", forHTTPHeaderField: "Accept-Encoding")
        clean.timeoutInterval = 60
        return clean
    }
    static func redirected(_ request: URLRequest, count: Int, policy: DownloadRedirectPolicy = .publicHTTPS) throws -> URLRequest {
        guard let url = request.url, count > 0 else { throw DownloadFailure.invalid("This download returned an invalid redirect.") }
        return try self.request(url, policy: policy, redirects: count)
    }
}

extension DownloadRedirectPolicy {
    /// A native provider must authorize a new GET. Opaque URLSession checkpoints can
    /// carry an expired signed URL or bypass the provider's header and host rules.
    var allowsResumeData: Bool { nativeSourceID == nil }
    var nativeSourceID: String? {
        switch self {
        case .kobo: "kobo"
        case .libroFM: "librofm"
        case .downpour: "downpour"
        case .publicHTTPS, .torBox: nil
        }
    }
}
