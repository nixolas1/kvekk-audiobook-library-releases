import CryptoKit
import Foundation

enum HTMLSourceVerification: Equatable, Sendable { case authenticated, anonymous, inconclusive }
enum HTMLSourceAccountStatus: String { case signedOut, saved, checking, signedIn }
enum HTMLSourceSessionError: LocalizedError {
    case invalid, notVerified, stale, storage
    var errorDescription: String? {
        switch self {
        case .invalid: "This source does not have a supported secure sign-in configuration."
        case .notVerified: "The source did not confirm a signed-in session. Complete its sign-in or challenge, then verify again."
        case .stale: "The sign-in changed or was cancelled. Start again if needed."
        case .storage: "The source session could not be saved securely. Existing library audio was kept."
        }
    }
}
struct HTMLSourceAccountConfiguration: Sendable {
    let sourceID: String
    let hosts: Set<String>
    let cookieHosts: Set<String>
    let loginURL: URL
    let verifyURL: URL
    let fingerprint: String
    let recheckSeconds: TimeInterval
    init(package: SourcePackage) throws {
        let auth = package.raw["authentication"]
        let cookieHosts = Set(auth["cookieHosts"].strings)
        guard package.raw["execution"].text == "declarative-html", auth["type"].text == "html-form",
              package.raw["capabilities"].strings.contains("account.sign-in"), !cookieHosts.isEmpty, cookieHosts.count <= 4,
              cookieHosts.isSubset(of: package.hosts), let login = auth["loginUrl"].text.flatMap(URL.init(string:)),
              let verify = auth["verify"]["url"].text.flatMap(URL.init(string:)) else { throw HTMLSourceSessionError.invalid }
        _ = try SourceURLPolicy.validate(login, hosts: cookieHosts); _ = try SourceURLPolicy.validate(verify, hosts: cookieHosts)
        let interval = Double(auth["recheckSeconds"].text ?? "300") ?? 300
        guard (30...3600).contains(interval) else { throw HTMLSourceSessionError.invalid }
        sourceID = package.id; hosts = package.hosts; self.cookieHosts = cookieHosts
        loginURL = login; verifyURL = verify; recheckSeconds = interval
        // The cover policy and the exact package bytes also decide where signed-in page data can flow:
        // a replacement with different bytes is a different origin and keeps no session.
        let identity: [String: Any] = ["id": package.id, "domains": package.hosts.sorted(), "base": package.raw["baseUrl"].text ?? "", "auth": Self.json(auth),
            "coverPolicy": package.raw["coverPolicy"].text ?? "declared", "declaration": package.declarationHash]
        let encoded = try JSONSerialization.data(withJSONObject: identity, options: [.sortedKeys])
        fingerprint = SHA256.hash(data: encoded).map { String(format: "%02x", $0) }.joined()
    }
    private static func json(_ value: SourceJSON) -> Any {
        switch value {
        case .object(let values): return values.mapValues(json)
        case .array(let values): return values.map(json)
        case .string(let value): return value
        case .number(let value): return value
        case .bool(let value): return value
        case .null: return NSNull()
        }
    }
}
struct HTMLSourceCookie: Codable, Sendable, CustomStringConvertible {
    let name: String
    let value: String
    let host: String
    let path: String
    let secure: Bool
    let expires: Date?
    var description: String { "HTMLSourceCookie(redacted)" }
    init?(_ cookie: HTTPCookie, allowedHosts: Set<String>, now: Date = Date()) {
        let host = cookie.domain.lowercased().hasPrefix(".") ? String(cookie.domain.lowercased().dropFirst()) : cookie.domain.lowercased()
        guard allowedHosts.contains(host), !cookie.name.isEmpty, cookie.name.utf8.count <= 256, cookie.value.utf8.count <= 4096,
              cookie.name.range(of: "^[!#$%&'*+.^_`|~0-9A-Za-z-]+$", options: .regularExpression) != nil,
              !cookie.value.unicodeScalars.contains(where: { CharacterSet.controlCharacters.contains($0) || $0 == ";" }),
              cookie.path.hasPrefix("/"), cookie.path.utf8.count <= 2048,
              !cookie.path.unicodeScalars.contains(where: CharacterSet.controlCharacters.contains),
              cookie.expiresDate.map({ $0 > now }) ?? true else { return nil }
        name = cookie.name; value = cookie.value; self.host = host; path = cookie.path; secure = cookie.isSecure; expires = cookie.expiresDate
    }
    func isValid(hosts: Set<String>, now: Date) -> Bool {
        guard hosts.contains(host), host == host.lowercased(), !host.hasPrefix("."), !host.hasSuffix(".") else { return false }
        guard let cookie = HTTPCookie(properties: [.name: name, .value: value, .domain: host, .path: path, .secure: secure ? "TRUE" : "FALSE"]),
              HTMLSourceCookie(cookie, allowedHosts: hosts, now: now) != nil else { return false }
        return expires.map { $0 > now } ?? true
    }
    func matches(_ url: URL) -> Bool {
        guard url.host?.lowercased() == host, url.scheme == "https" else { return false }
        let requestedPath = url.path.isEmpty ? "/" : url.path
        return requestedPath == path || requestedPath.hasPrefix(path.hasSuffix("/") ? path : path + "/")
    }
}
struct HTMLSourcePage: Sendable {
    // The response can clear the jar without making the returned document public.
    var requestHadCookies = false
    let finalURL: URL
    let status: Int
    let body: Data
    let cookies: [HTMLSourceCookie]
    init(finalURL: URL, status: Int, body: Data, cookies: [HTMLSourceCookie] = []) {
        self.finalURL = finalURL; self.status = status; self.body = body; self.cookies = cookies
    }
}
protocol HTMLSourcePageProvider: Sendable {
    func page(_ url: URL, package: SourcePackage) async throws -> HTMLSourcePage
}
protocol HTMLSourceSessionTransport: Sendable {
    func get(_ url: URL, hosts: Set<String>, cookieHosts: Set<String>, cookies: [HTMLSourceCookie]) async throws -> HTMLSourcePage
}
