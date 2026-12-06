import Foundation

protocol LibbyTransport: Sendable {
    func send(_ request: URLRequest, allowedHosts: Set<String>) async throws -> (Data, Int)
}
private final class LibbyRedirectGuard: NSObject, URLSessionTaskDelegate, @unchecked Sendable {
    let hosts: Set<String>
    init(_ hosts: Set<String>) { self.hosts = hosts }
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping @Sendable (URLRequest?) -> Void) {
        guard let url = request.url, url.scheme == "https", let host = url.host, hosts.contains(host),
              url.user == nil, url.password == nil, url.port == nil || url.port == 443 else { completionHandler(nil); return }
        completionHandler(request)
    }
}
struct NativeLibbyTransport: LibbyTransport {
    func send(_ request: URLRequest, allowedHosts: Set<String>) async throws -> (Data, Int) {
        guard let url = request.url, url.scheme == "https", let host = url.host, allowedHosts.contains(host),
              url.user == nil, url.password == nil, url.port == nil || url.port == 443 else { throw LibbyError.unsafeURL }
        let config = URLSessionConfiguration.ephemeral
        config.timeoutIntervalForRequest = 20; config.timeoutIntervalForResource = 30
        config.httpShouldSetCookies = false
        let session = URLSession(configuration: config, delegate: LibbyRedirectGuard(allowedHosts), delegateQueue: nil)
        defer { session.invalidateAndCancel() }
        let (stream, response) = try await session.bytes(for: request)
        guard let http = response as? HTTPURLResponse, http.expectedContentLength <= 4 * 1024 * 1024 else { throw LibbyError.invalidResponse }
        var data = Data()
        for try await byte in stream {
            try Task.checkCancellation()
            guard data.count < 4 * 1024 * 1024 else { throw LibbyError.invalidResponse }
            data.append(byte)
        }
        return (data, http.statusCode)
    }
}
struct LibbyClient: Sendable {
    let transport: any LibbyTransport
    init(transport: any LibbyTransport = NativeLibbyTransport()) { self.transport = transport }
    private let api = URL(string: "https://sentry.libbyapp.com/")!
    private func request(_ url: URL, identity: String? = nil, method: String = "GET", body: Data? = nil) async throws -> Data {
        var request = URLRequest(url: url); request.httpMethod = method; request.httpBody = body
        request.setValue("Mozilla/5.0", forHTTPHeaderField: "User-Agent"); request.setValue("https://libbyapp.com", forHTTPHeaderField: "Origin")
        if let identity { request.setValue("Bearer " + identity, forHTTPHeaderField: "Authorization") }
        if body != nil { request.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type") }
        let (data, status) = try await transport.send(request, allowedHosts: [url.host!])
        guard status != 401 && status != 403 else { throw LibbyError.denied }
        guard (200..<300).contains(status) else { throw LibbyError.unavailable }
        return data
    }
    private func json(_ url: URL, identity: String? = nil, method: String = "GET", body: Data? = nil) async throws -> [String: Any] {
        guard let root = try JSONSerialization.jsonObject(with: await request(url, identity: identity, method: method, body: body)) as? [String: Any] else { throw LibbyError.invalidResponse }
        return root
    }
    func pair(code: String) async throws -> (LibbyDeviceIdentity, [LibbyLoan]) {
        let code = code.filter { !$0.isWhitespace }
        guard code.range(of: "^[0-9]{8}$", options: .regularExpression) != nil else { throw LibbyError.invalidCode }
        let html = String(decoding: try await request(URL(string: "https://libbyapp.com/")!), as: UTF8.self)
        let pattern = try NSRegularExpression(pattern: "version:\\s*['\"]([0-9.]+)['\"]")
        guard let match = pattern.firstMatch(in: html, range: NSRange(html.startIndex..., in: html)),
              let range = Range(match.range(at: 1), in: html) else { throw LibbyError.invalidResponse }
        var chipURL = URLComponents(url: api.appending(path: "chip"), resolvingAgainstBaseURL: false)!
        chipURL.queryItems = [URLQueryItem(name: "c", value: "d:" + html[range]), URLQueryItem(name: "s", value: "0")]
        let first = try await json(chipURL.url!, method: "POST", body: Data())
        guard let identity = first["identity"] as? String, !identity.isEmpty, let chip = first["chip"] as? String, !chip.isEmpty else { throw LibbyError.invalidResponse }
        _ = try await json(api.appending(path: "chip/clone/code"), identity: identity, method: "POST", body: Data(("code=" + code).utf8))
        chipURL.queryItems?.append(URLQueryItem(name: "v", value: String(chip.prefix(8))))
        let refreshed = try await json(chipURL.url!, identity: identity, method: "POST", body: Data())
        guard let token = refreshed["identity"] as? String, !token.isEmpty else { throw LibbyError.invalidResponse }
        let state = try await json(api.appending(path: "chip/sync"), identity: token)
        guard let cards = state["cards"] as? [[String: Any]], !cards.isEmpty else { throw LibbyError.noCards }
        return (LibbyDeviceIdentity(identity: token, chip: chip), try LibbyProtocol.loans(state))
    }
    func loans(identity: LibbyDeviceIdentity) async throws -> [LibbyLoan] {
        try LibbyProtocol.loans(await json(api.appending(path: "chip/sync"), identity: identity.identity))
    }
}

struct LibbyPlaybackAuthorization: Sendable {
    let web: URL
    let message: String
    let openBook: URL?
}
extension LibbyClient {
    func authorize(loan: LibbyLoan, identity: LibbyDeviceIdentity) async throws -> LibbyPlaybackAuthorization {
        if let due = loan.dueAt, due <= Date() { throw LibbyError.expiredLoan }
        guard loan.titleID.range(of: "^[0-9]+$", options: .regularExpression) != nil,
              loan.cardID.range(of: "^[A-Za-z0-9_-]+$", options: .regularExpression) != nil else { throw LibbyError.invalidResponse }
        var url = URLComponents(string: "https://sentry.libbyapp.com/open/audiobook/card/\(loan.cardID)/title/\(loan.titleID)")!
        let codex: [String: Any] = ["codex": ["title": ["titleId": loan.titleID, "slug": loan.titleID],
            "loan": ["psnKey": loan.cardID + "-" + loan.titleID, "slug": loan.cardID + "-" + loan.titleID],
            "library": ["key": loan.libraryKey ?? "", "name": loan.libraryKey ?? ""]], "dewey-url": "https://libbyapp.com", "spec": "V31"]
        url.queryItems = [URLQueryItem(name: "t", value: try JSONSerialization.data(withJSONObject: codex).base64EncodedString())]
        if let website = loan.websiteID { url.queryItems?.append(URLQueryItem(name: "website_id", value: website)) }
        let root = try await json(url.url!, identity: identity.identity)
        guard let urls = root["urls"] as? [String: String], let web = urls["web"].flatMap(URL.init(string:)), LibbyProtocol.trustedPlayer(web),
              let message = root["message"] as? String, !message.isEmpty, message.utf8.count <= 65536 else { throw LibbyError.invalidResponse }
        let open = urls["openbook"].flatMap(URL.init(string:)).flatMap { candidate in
            candidate.scheme == "https" && (candidate.host == web.host || candidate.host == "sentry.libbyapp.com") ? candidate : nil
        }
        return LibbyPlaybackAuthorization(web: web, message: message, openBook: open)
    }
}
