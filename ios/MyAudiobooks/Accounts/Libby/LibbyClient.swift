import Foundation

protocol LibbyTransport: Sendable {
    func send(_ request: URLRequest, allowedHosts: Set<String>) async throws -> (Data, Int)
}
private final class LibbyRedirectGuard: NSObject, URLSessionTaskDelegate, @unchecked Sendable {
    let hosts: Set<String>
    init(_ hosts: Set<String>) { self.hosts = hosts }
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping @Sendable (URLRequest?) -> Void) {
        guard task.originalRequest?.httpMethod == "GET",
              task.originalRequest?.value(forHTTPHeaderField: "Authorization") == nil,
              let url = request.url, url.scheme == "https", let host = url.host, hosts.contains(host),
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
        config.urlCache = nil
        config.urlCredentialStorage = nil
        config.requestCachePolicy = .reloadIgnoringLocalCacheData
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

struct LibbyHTTPFailure: Error { let status: Int }

struct LibbyClient: Sendable {
    let transport: any LibbyTransport
    let pairingInterval: Duration
    init(transport: any LibbyTransport = NativeLibbyTransport(), pairingInterval: Duration = .seconds(3)) {
        self.transport = transport
        self.pairingInterval = pairingInterval
    }
    let api = URL(string: "https://sentry.libbyapp.com/")!
    func request(_ url: URL, identity: String? = nil, method: String = "GET", body: Data? = nil,
                 form: Bool = false, language: String? = nil, reportStatus: Bool = false) async throws -> Data {
        try Task.checkCancellation()
        guard url.scheme == "https", url.port == nil, url.user == nil, url.password == nil,
              let host = url.host, ["sentry.libbyapp.com", "libbyapp.com", "thunder.api.overdrive.com"].contains(host),
              (identity == nil && language == nil || host == api.host) else { throw LibbyError.unsafeURL }
        var request = URLRequest(url: url); request.httpMethod = method; request.httpBody = body
        request.setValue("Mozilla/5.0", forHTTPHeaderField: "User-Agent"); request.setValue("https://libbyapp.com", forHTTPHeaderField: "Origin")
        if let identity {
            guard !identity.isEmpty, identity.utf8.count <= 16_384, identity.utf8.allSatisfy({ (33...126).contains($0) }) else {
                throw LibbyError.invalidResponse
            }
            request.setValue("Bearer " + identity, forHTTPHeaderField: "Authorization")
        }
        if let language { request.setValue(language, forHTTPHeaderField: "Accept-Language") }
        if host != "libbyapp.com" { request.setValue("application/json", forHTTPHeaderField: "Accept") }
        if host == "thunder.api.overdrive.com" { request.setValue("dewey", forHTTPHeaderField: "x-client-id") }
        if body != nil { request.setValue(form ? "application/x-www-form-urlencoded" : "application/json", forHTTPHeaderField: "Content-Type") }
        let (data, status) = try await transport.send(request, allowedHosts: [host])
        try Task.checkCancellation()
        if reportStatus && !(200..<300).contains(status) { throw LibbyHTTPFailure(status: status) }
        guard status != 401 && status != 403 else { throw LibbyError.denied }
        guard (200..<300).contains(status) else { throw LibbyError.unavailable }
        return data
    }
    func json(_ url: URL, identity: String? = nil, method: String = "GET", body: Data? = nil,
              form: Bool = false, language: String? = nil, reportStatus: Bool = false) async throws -> [String: Any] {
        let data = try await request(url, identity: identity, method: method, body: body, form: form, language: language, reportStatus: reportStatus)
        guard let root = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else { throw LibbyError.invalidResponse }
        return root
    }
    /// Compatibility with clients that already obtained a setup code. The account UI uses pairDevice.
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
        _ = try await json(api.appending(path: "chip/clone/code"), identity: identity, method: "POST", body: Data(("code=" + code).utf8), form: true)
        chipURL.queryItems?.append(URLQueryItem(name: "v", value: String(chip.prefix(8))))
        let refreshed = try await json(chipURL.url!, identity: identity, method: "POST", body: Data())
        guard let token = refreshed["identity"] as? String, !token.isEmpty else { throw LibbyError.invalidResponse }
        let device = LibbyDeviceIdentity(identity: token, chip: chip)
        let state = try await sync(identity: device)
        guard !state.cards.isEmpty else { throw LibbyError.noCards }
        return (device, state.loans)
    }
    func sync(identity: LibbyDeviceIdentity) async throws -> LibbySnapshot {
        guard identity.valid else { throw LibbyError.notConnected }
        let state = try await json(api.appending(path: "chip/sync"), identity: identity.identity)
        if let chip = state["chip"] as? String, chip != identity.chip { throw LibbyError.staleOperation }
        return try LibbyProtocol.snapshot(state, accountID: identity.fingerprint)
    }
    func loans(identity: LibbyDeviceIdentity) async throws -> [LibbyLoan] {
        try await sync(identity: identity).loans
    }
}

struct LibbyPlaybackAuthorization: Sendable, LibbyPrivateValue {
    let web: URL
    let message: String
    let openBook: URL?
    var rosters: URL? = nil
}
extension LibbyClient {
    func authorize(loan: LibbyLoan, identity: LibbyDeviceIdentity) async throws -> LibbyPlaybackAuthorization {
        if let due = loan.dueAt, due <= Date() { throw LibbyError.expiredLoan }
        guard identity.valid, loan.accountID == nil || loan.accountID == identity.fingerprint,
              LibbyProtocol.validTitleID(loan.titleID), LibbyProtocol.validCardID(loan.cardID),
              loan.libraryKey.map(LibbyLibrary.validKey) != false else { throw LibbyError.invalidResponse }
        var url = URLComponents(string: "https://sentry.libbyapp.com/open/audiobook/card/\(loan.cardID)/title/\(loan.titleID)")!
        let codex: [String: Any] = ["codex": ["title": ["titleId": loan.titleID, "slug": loan.titleID],
            "loan": ["psnKey": loan.cardID + "-" + loan.titleID, "slug": loan.cardID + "-" + loan.titleID],
            "library": ["key": loan.libraryKey ?? "", "name": loan.libraryKey ?? ""]], "dewey-url": "https://libbyapp.com", "spec": "V31"]
        url.queryItems = [URLQueryItem(name: "t", value: try JSONSerialization.data(withJSONObject: codex).base64EncodedString())]
        if let website = loan.websiteID { url.queryItems?.append(URLQueryItem(name: "website_id", value: website)) }
        let root = try await json(url.url!, identity: identity.identity)
        guard let urls = root["urls"] as? [String: Any], let web = (urls["web"] as? String).flatMap(URL.init(string:)), LibbyProtocol.trustedPlayer(web),
              let message = root["message"] as? String, !message.isEmpty, message.utf8.count <= 65536 else { throw LibbyError.invalidResponse }
        func resource(_ name: String) -> URL? {
            guard let address = urls[name] as? String, let candidate = URL(string: address),
                  LibbyProtocol.trustedPlayer(candidate),
                  candidate.host == web.host || candidate.host == api.host else { return nil }
            return candidate
        }
        return LibbyPlaybackAuthorization(web: web, message: message, openBook: resource("openbook"), rosters: resource("rosters"))
    }
}
