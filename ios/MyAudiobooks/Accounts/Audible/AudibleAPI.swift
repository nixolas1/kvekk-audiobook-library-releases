import Foundation

struct AudibleHTTPResponse: Sendable, CustomStringConvertible, CustomDebugStringConvertible {
    var description: String { "AudibleHTTPResponse(<redacted>)" }
    var debugDescription: String { description }
    let status: Int
    let data: Data
    var headers: [String: String] = [:]
    func header(_ name: String) -> String? { headers.first { $0.key.lowercased() == name.lowercased() }?.value }
}
protocol AudibleTransport: Sendable {
    func send(_ request: URLRequest) async throws -> AudibleHTTPResponse
    func probe(_ request: URLRequest) async throws -> AudibleHTTPResponse
}
extension AudibleTransport {
    func probe(_ request: URLRequest) async throws -> AudibleHTTPResponse { try await send(request) }
}
private final class AudibleNoRedirectDelegate: NSObject, URLSessionTaskDelegate, @unchecked Sendable {
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) { completionHandler(nil) }
}
final class AudibleURLSessionTransport: AudibleTransport, @unchecked Sendable {
    private let session: URLSession
    init() {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.httpCookieAcceptPolicy = .never
        configuration.httpShouldSetCookies = false
        configuration.urlCache = nil
        configuration.timeoutIntervalForRequest = 45
        session = URLSession(configuration: configuration, delegate: AudibleNoRedirectDelegate(), delegateQueue: nil)
    }
    func send(_ request: URLRequest) async throws -> AudibleHTTPResponse {
        let (data, response) = try await session.data(for: request)
        guard let http = response as? HTTPURLResponse, data.count <= 16 * 1024 * 1024 else { throw AudibleError.malformedResponse }
        return AudibleHTTPResponse(status: http.statusCode, data: data, headers: http.allHeaderFields.reduce(into: [:]) { $0[String(describing: $1.key)] = String(describing: $1.value) })
    }
    func probe(_ request: URLRequest) async throws -> AudibleHTTPResponse {
        let (bytes, response) = try await session.bytes(for: request)
        defer { bytes.task.cancel() }
        guard let http = response as? HTTPURLResponse else { throw AudibleError.malformedResponse }
        var prefix = Data()
        if http.statusCode == 200 {
            for try await byte in bytes { prefix.append(byte); if prefix.count == 12 { break } }
        }
        return AudibleHTTPResponse(status: http.statusCode, data: prefix, headers: http.allHeaderFields.reduce(into: [:]) { $0[String(describing: $1.key)] = String(describing: $1.value) })
    }
    deinit { session.invalidateAndCancel() }
}

struct AudibleAPI {
    let transport: any AudibleTransport
    var now: () -> Date = Date.init
    var requestID: () throws -> String = {
        try AudibleCrypto.random(20).map { String(format: "%02X", $0) }.joined()
    }
    func register(_ attempt: AudibleLoginAttempt, code: String) async throws -> AudibleCredentials {
        let root = try await json(host: attempt.market.registrationHost, path: "/auth/register", body: AudibleProtocol.registrationBody(attempt: attempt, code: code))
        let credentials = try AudibleProtocol.credentials(from: root, attempt: attempt, now: now())
        // Fully validate RSA import before replacing a prior usable account.
        _ = try AudibleCrypto.sign(method: "GET", pathAndQuery: "/1.0/library", body: Data(), timestamp: timestamp(), credentials: credentials)
        return credentials
    }
    func refresh(_ credentials: AudibleCredentials, market: AudibleMarket) async throws -> AudibleCredentials {
        let values = ["app_name": "Audible", "app_version": AudibleProtocol.appVersion, "source_token": credentials.refreshToken,
                      "requested_token_type": "access_token", "source_token_type": "refresh_token"]
        var components = URLComponents(); components.queryItems = values.keys.sorted().map { URLQueryItem(name: $0, value: values[$0]) }
        var request = URLRequest(url: URL(string: "https://\(market.registrationHost)/auth/token")!)
        request.httpMethod = "POST"
        // URLQueryItem encodes literal '+' as legal query data, but forms decode it as space.
        request.httpBody = Data((components.percentEncodedQuery ?? "").replacingOccurrences(of: "+", with: "%2B").utf8)
        request.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
        let root = try await execute(request)
        guard let token = AudibleProtocol.nonempty(root["access_token"]), let ttl = AudibleProtocol.number(root["expires_in"]), ttl > 0, ttl < 365 * 86400 else { throw AudibleError.malformedResponse }
        var result = credentials; result.accessToken = token; result.expiresAt = now().addingTimeInterval(ttl)
        return result
    }
    func deregister(_ credentials: AudibleCredentials, market: AudibleMarket) async throws {
        _ = try await json(host: market.registrationHost, path: "/auth/deregister", body: ["deregister_all_existing_accounts": false], accessToken: credentials.accessToken)
    }
    func library(_ credentials: AudibleCredentials, market: AudibleMarket) async throws -> AudibleLibrarySnapshot {
        var all: [AudibleLibraryItem] = []
        var seen: Set<String> = []
        let pageSize = 200
        for page in 1...100 {
            try Task.checkCancellation()
            let root = try await json(host: market.apiHost, path: "/1.0/library", query: [
                "num_results": String(pageSize), "page": String(page), "response_groups": "contributors,media,product_attrs,product_desc,series,is_playable,is_finished",
                "image_sizes": "500", "sort_by": "-PurchaseDate"], credentials: credentials)
            guard let values = root["items"] as? [[String: Any]] else { throw AudibleError.malformedResponse }
            var newCount = 0
            for value in values {
                guard let item = Self.libraryItem(value) else { continue }
                if seen.insert(item.id).inserted { all.append(item); newCount += 1 }
            }
            if values.count < pageSize { return AudibleLibrarySnapshot(market: market, items: all) }
            guard newCount > 0 else { throw AudibleError.paginationLimit }
        }
        throw AudibleError.paginationLimit // Never present a truncated library as complete.
    }
    func license(asin: String, credentials: AudibleCredentials, market: AudibleMarket) async throws -> AudibleResolvedLicense {
        guard asin.range(of: "^[A-Z0-9]{10}$", options: .regularExpression) != nil else { throw AudibleError.malformedResponse }
        let root = try await json(host: market.apiHost, path: "/1.0/content/\(asin)/licenserequest", body: [
            "supported_drm_types": ["Mpeg", "Adrm"], "quality": "High", "consumption_type": "Download",
            "response_groups": "last_position_heard,pdf_url,content_reference"], credentials: credentials, allowLicenseError: true, iPhoneLicenseHeaders: true)
        if (root["error_code"] as? String) == "000307" {
            return AudibleResolvedLicense(outcome: .unsupported("Audible did not offer an AAXC asset. Some titles require Widevine, which this native iPhone adapter does not support."), diagnostic: AudibleLicenseDiagnostic(response: root))
        }
        return AudibleResolvedLicense(outcome: try AudibleProtocol.license(root, asin: asin, credentials: credentials), diagnostic: AudibleLicenseDiagnostic(response: root))
    }
    /// Signed metadata only. Never requests a licence, activation bytes, keys or audio URL.
    func downloadInfo(asin: String, credentials: AudibleCredentials, market: AudibleMarket) async throws -> AudibleDownloadInfo {
        guard asin.range(of: "^[A-Z0-9]{10}$", options: .regularExpression) != nil else { throw AudibleError.malformedResponse }
        let root = try await json(host: market.apiHost, path: "/1.0/content/\(asin)/metadata",
            query: ["response_groups": "content_reference", "quality": "High", "drm_type": "Adrm"], credentials: credentials)
        try Task.checkCancellation()
        return AudibleDownloadInfo.parse(root, asin: asin)
    }
    func chapters(asin: String, credentials: AudibleCredentials, market: AudibleMarket) async throws -> [AudibleChapter] {
        guard asin.range(of: "^[A-Z0-9]{10}$", options: .regularExpression) != nil else { throw AudibleError.malformedResponse }
        let root = try await json(host: market.apiHost, path: "/1.0/content/\(asin)/metadata",
            query: ["response_groups": "chapter_info,content_reference", "quality": "High"], credentials: credentials)
        let metadata = root["content_metadata"] as? [String: Any] ?? root
        return AudibleProtocol.chapters(metadata["chapter_info"] as? [String: Any])
    }
    private func json(host: String, path: String, query: [String: String] = [:], body: [String: Any]? = nil,
                      credentials: AudibleCredentials? = nil, accessToken: String? = nil, allowLicenseError: Bool = false, iPhoneLicenseHeaders: Bool = false) async throws -> [String: Any] {
        var components = URLComponents(); components.scheme = "https"; components.host = host; components.path = path
        if !query.isEmpty { components.queryItems = query.keys.sorted().map { URLQueryItem(name: $0, value: query[$0]) } }
        guard let url = components.url else { throw AudibleError.malformedResponse }
        var request = URLRequest(url: url)
        request.httpMethod = body == nil ? "GET" : "POST"
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        request.setValue(AudibleProtocol.userAgent, forHTTPHeaderField: "User-Agent")
        if iPhoneLicenseHeaders {
            let id = try requestID()
            guard id.range(of: "^[A-F0-9]{40}$", options: .regularExpression) != nil else { throw AudibleError.malformedResponse }
            request.setValue(id, forHTTPHeaderField: "X-Amzn-RequestId")
            request.setValue("37801821", forHTTPHeaderField: "X-ADP-SW")
            request.setValue("WIFI", forHTTPHeaderField: "X-ADP-Transport")
            request.setValue("120", forHTTPHeaderField: "X-ADP-LTO")
            request.setValue(AudibleProtocol.deviceType, forHTTPHeaderField: "X-Device-Type-Id")
            request.setValue("phone", forHTTPHeaderField: "device_idiom")
        }
        if let body {
            request.httpBody = try JSONSerialization.data(withJSONObject: body, options: [.sortedKeys, .withoutEscapingSlashes])
            request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        }
        if let credentials {
            let path = components.percentEncodedPath + (components.percentEncodedQuery.map { "?" + $0 } ?? "")
            let signed = try AudibleCrypto.sign(method: request.httpMethod!, pathAndQuery: path, body: request.httpBody ?? Data(), timestamp: timestamp(), credentials: credentials)
            signed.forEach { request.setValue($0.value, forHTTPHeaderField: $0.key) }
        }
        if let accessToken { request.setValue(accessToken, forHTTPHeaderField: "x-amz-access-token") }
        return try await execute(request, allowLicenseError: allowLicenseError)
    }
    private func execute(_ request: URLRequest, allowLicenseError: Bool = false) async throws -> [String: Any] {
        let response = try await transport.send(request)
        guard response.data.count <= 16 * 1024 * 1024 else { throw AudibleError.malformedResponse }
        let root = (try? JSONSerialization.jsonObject(with: response.data)) as? [String: Any]
        guard (200..<300).contains(response.status) || (allowLicenseError && response.status == 400 && root?["error_code"] as? String == "000307") else { throw AudibleError.http(response.status) }
        if response.data.isEmpty { return [:] }
        guard let root else { throw AudibleError.malformedResponse }
        return root
    }
    func timestamp() -> String {
        let value = now()
        let wholeSeconds = floor(value.timeIntervalSince1970)
        let micros = min(999999, max(0, Int((value.timeIntervalSince1970 - wholeSeconds) * 1_000_000)))
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.timeZone = TimeZone(secondsFromGMT: 0)
        formatter.dateFormat = "yyyy-MM-dd'T'HH:mm:ss"
        return formatter.string(from: Date(timeIntervalSince1970: wholeSeconds)) + String(format: ".%06dZ", micros)
    }
    static func libraryItem(_ value: [String: Any]) -> AudibleLibraryItem? {
        guard let asin = value["asin"] as? String, asin.range(of: "^[A-Z0-9]{10}$", options: .regularExpression) != nil,
              let rawTitle = value["title"] as? String else { return nil }
        func clean(_ text: String, limit: Int) -> String { String(text.components(separatedBy: .whitespacesAndNewlines).filter { !$0.isEmpty }.joined(separator: " ").prefix(limit)) }
        let title = clean(rawTitle, limit: 500)
        guard !title.isEmpty else { return nil }
        func names(_ field: String) -> String { clean((value[field] as? [[String: Any]] ?? []).compactMap { $0["name"] as? String }.joined(separator: ", "), limit: 500) }
        let images = value["product_images"] as? [String: String] ?? [:]
        let cover = (images["500"] ?? images.values.sorted().first).flatMap { try? AudibleProtocol.contentURL($0) }
        let narrator = names("narrators")
        let minutes = AudibleProtocol.number(value["runtime_length_min"])
        return AudibleLibraryItem(id: asin, title: title, author: names("authors"), narrator: narrator.isEmpty ? nil : narrator,
            summary: String((value["publisher_summary"] as? String ?? "").prefix(20000)), coverURL: cover,
            durationSeconds: minutes.flatMap { $0 > 0 && $0 < 100000 ? $0 * 60 : nil },
            isPlayable: value["is_playable"] as? Bool, isFinished: value["is_finished"] as? Bool,
            series: (value["series"] as? [[String: Any]])?.first.flatMap { entry in
                AudibleProtocol.nonempty(entry["title"]).map { title in
                    let sequence = AudibleProtocol.nonempty(entry["sequence"])
                    return clean(title + (sequence.map { " #" + $0 } ?? ""), limit: 500)
                }
            }, releaseDate: AudibleProtocol.releaseDate(value["release_date"] as? String))
    }
}
