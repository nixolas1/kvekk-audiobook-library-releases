import Foundation

/// Never surface an HTTP body, a URLSession error with its request, or an OAuth response.
enum LibroError: LocalizedError, Equatable, Sendable {
    case catalog, recording, credentials, signIn, disconnected, expired, keychain, library, notOwned
    case delivery, files, rateLimit, unavailable, changed, existingAudio, unavailableTarget

    var errorDescription: String? {
        switch self {
        case .catalog: return "Libro.fm search is unavailable. Try again later."
        case .recording: return "Libro.fm could not confirm this recording. Choose the edition again."
        case .credentials: return "Enter your Libro.fm email and password."
        case .signIn: return "Libro.fm declined sign-in. Check your email and password."
        case .disconnected: return "Sign in to Libro.fm in Sources to check your library."
        case .expired: return "Sign in to Libro.fm again to check your library."
        case .keychain: return "Kvekk couldn’t access the saved Libro.fm sign-in. Unlock your iPhone and try again."
        case .library: return "Libro.fm couldn’t confirm your library. Try checking again."
        case .notOwned: return "This edition isn’t in your Libro.fm library."
        case .delivery: return "Libro.fm couldn’t confirm an audio file for this edition. Check your library again."
        case .files: return "This edition has no M4B download. Open Files in your Libro.fm library for other formats."
        case .rateLimit: return "Libro.fm received too many requests. Try again later."
        case .unavailable: return "Couldn’t reach Libro.fm. Check your connection and try again."
        case .changed: return "Your Libro.fm account changed. Check your library again."
        case .existingAudio: return "This saved book already has audio. Your files have been kept."
        case .unavailableTarget: return "The saved book changed. Open it again to choose a recording."
        }
    }
}

struct LibroCredentials: Codable, Sendable, CustomStringConvertible, CustomDebugStringConvertible {
    let access: String
    let refresh: String?
    let expiresAt: Date?
    var description: String { "LibroCredentials(redacted)" }
    var debugDescription: String { description }

    var valid: Bool { Self.validToken(access) && (refresh.map(Self.validToken) ?? true) }

    private static func validToken(_ value: String) -> Bool {
        (1...16_384).contains(value.utf8.count) && value.utf8.allSatisfy { (33...126).contains($0) }
    }
}

protocol LibroTransport: Sendable {
    func send(_ request: URLRequest) async throws -> (Data, Int)
}

private final class LibroNoRedirects: NSObject, URLSessionTaskDelegate, @unchecked Sendable {
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping @Sendable (URLRequest?) -> Void) {
        completionHandler(nil)
    }
}

final class LibroHTTPTransport: LibroTransport {
    private let session: URLSession

    init() {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.httpShouldSetCookies = false
        configuration.httpCookieStorage = nil
        configuration.urlCredentialStorage = nil
        configuration.urlCache = nil
        configuration.requestCachePolicy = .reloadIgnoringLocalCacheData
        configuration.timeoutIntervalForResource = 45
        session = URLSession(configuration: configuration, delegate: LibroNoRedirects(), delegateQueue: nil)
    }

    deinit { session.invalidateAndCancel() }

    func send(_ request: URLRequest) async throws -> (Data, Int) {
        let (bytes, response) = try await session.bytes(for: request)
        guard let http = response as? HTTPURLResponse, http.url == request.url else { throw LibroError.unavailable }
        guard (200..<300).contains(http.statusCode) else { return (Data(), http.statusCode) }
        let limit = 8 * 1_024 * 1_024
        guard http.expectedContentLength <= limit else { throw LibroError.unavailable }
        var body = Data()
        for try await byte in bytes {
            guard body.count < limit else { throw LibroError.unavailable }
            body.append(byte)
        }
        return (body, http.statusCode)
    }
}

struct LibroClient: Sendable {
    let transport: any LibroTransport
    private static let tokenURL = URL(string: "https://libro.fm/oauth/token")!
    private static let libraryURL = URL(string: "https://libro.fm/api/v10/library")!

    private enum Endpoint {
        case search, detail, login, refresh, library, delivery
        var isPublic: Bool { self == .search || self == .detail }
        var malformed: LibroError {
            switch self {
            case .search: return .catalog
            case .detail: return .recording
            case .login: return .signIn
            case .refresh: return .expired
            case .library: return .library
            case .delivery: return .delivery
            }
        }
    }

    func search(_ query: String) async throws -> [SourceBook] {
        let query = query.split(whereSeparator: \.isWhitespace).joined(separator: " ")
        guard !query.isEmpty else { return [] }
        guard query.utf8.count <= 1_000,
              let url = URL(string: "https://libro.fm/api/v12/explore/search?q=" + Self.encode(query) + "&page=1")
        else { throw LibroError.catalog }
        return try LibroRecording.search(await request(url, .search))
    }

    func detail(isbn: String) async throws -> LibroRecording {
        guard LibroRecording.validISBN(isbn),
              let url = URL(string: "https://libro.fm/api/v12/explore/audiobook_details/" + isbn) else { throw LibroError.recording }
        return try LibroRecording.detail(await request(url, .detail), isbn: isbn)
    }

    func signIn(email: String, password: String) async throws -> LibroCredentials {
        let email = email.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !email.isEmpty, !password.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
            throw LibroError.credentials
        }
        return try await grant([("grant_type", "password"), ("username", email), ("password", password)], refresh: nil)
    }

    func refresh(_ token: String) async throws -> LibroCredentials {
        try await grant([("grant_type", "refresh_token"), ("refresh_token", token)], refresh: token)
    }

    private func grant(_ fields: [(String, String)], refresh: String?) async throws -> LibroCredentials {
        let form = fields.map { $0.0 + "=" + Self.encode($0.1) }.joined(separator: "&")
        let response = try await request(Self.tokenURL, refresh == nil ? .login : .refresh, body: Data(form.utf8))
        guard response.text("token_type").lowercased() == "bearer" else {
            throw refresh == nil ? LibroError.signIn : LibroError.expired
        }
        let lifetime = LibroRecording.scalar(response["expires_in"]).flatMap(TimeInterval.init)
        let expiry = lifetime.flatMap { $0.isFinite && $0 >= 0 ? Date().addingTimeInterval($0) : nil }
        let credentials = LibroCredentials(access: response.text("access_token"),
            refresh: response["refresh_token"]?.string ?? refresh, expiresAt: expiry)
        guard credentials.valid else { throw refresh == nil ? LibroError.signIn : LibroError.expired }
        return credentials
    }

    func library(access: String) async throws -> [SourceBook] {
        var next: URL? = Self.libraryURL
        var visited = Set<URL>(), seen = Set<String>()
        var books: [SourceBook] = []
        var total = 0
        while let url = next {
            try Task.checkCancellation()
            guard visited.count < 100, visited.insert(url).inserted else { throw LibroError.library }
            let page = try await request(url, .library, access: access)
            guard let rows = page["audiobooks"]?.array, rows.count <= 10_000, total + rows.count <= 50_000 else {
                throw LibroError.library
            }
            total += rows.count
            for row in rows {
                try Task.checkCancellation()
                // An incomplete ownership snapshot must never mean "not owned".
                guard let book = try? LibroRecording.parse(row) else { throw LibroError.library }
                if seen.insert(book.bookID).inserted { books.append(book) }
            }
            next = try Self.nextPage(page["next_page"], relativeTo: url)
        }
        return books
    }

    private static func nextPage(_ value: JSONValue?, relativeTo previous: URL) throws -> URL? {
        guard let value, value != .null else { return nil }
        guard let raw = LibroRecording.scalar(value) else { throw LibroError.library }
        if raw.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { return nil }
        let address = Int(raw) == nil ? raw : "?page=" + raw
        guard let url = URL(string: address, relativeTo: previous)?.absoluteURL,
              (try? SourceURLPolicy.validate(url, hosts: ["libro.fm"])) != nil,
              let parts = URLComponents(url: url, resolvingAgainstBaseURL: false),
              parts.percentEncodedPath == "/api/v10/library", let items = parts.queryItems,
              items.filter({ $0.name == "page" }).count == 1, items.filter({ $0.name == "per_page" }).count <= 1,
              items.allSatisfy({ item in
                  guard ["page", "per_page"].contains(item.name), let number = item.value,
                        number.utf8.allSatisfy({ (48...57).contains($0) }), let count = Int(number) else { return false }
                  return count > 0
              }) else { throw LibroError.library }
        return url
    }

    func delivery(isbn: String, access: String) async throws -> URL? {
        guard LibroRecording.validISBN(isbn),
              let url = URL(string: "https://libro.fm/api/v10/audiobooks/\(isbn)/packaged_m4b") else { throw LibroError.recording }
        let row: [String: JSONValue]
        do { row = try await request(url, .delivery, access: access) }
        catch LibroError.files { return nil }
        guard row["isbn"] == nil || LibroRecording.scalar(row["isbn"]) == isbn,
              let raw = row["m4b_url"]?.string, let link = URL(string: raw),
              (try? LibroDelivery.validate(link)) != nil else { throw LibroError.delivery }
        return link
    }

    private static func encode(_ value: String) -> String {
        let allowed = CharacterSet(charactersIn: "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789-._~")
        return (value.addingPercentEncoding(withAllowedCharacters: allowed) ?? "").replacingOccurrences(of: "%20", with: "+")
    }

    private func request(_ url: URL, _ endpoint: Endpoint, access: String? = nil, body: Data? = nil) async throws -> [String: JSONValue] {
        try Task.checkCancellation()
        guard (try? SourceURLPolicy.validate(url, hosts: ["libro.fm"])) != nil else { throw endpoint.malformed }
        var request = URLRequest(url: url, timeoutInterval: endpoint == .detail ? 5 : 20)
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        request.setValue("Kvekk/1.0 (iOS; audiobook catalog)", forHTTPHeaderField: "User-Agent")
        request.setValue(endpoint.isPublic ? "7.37.4" : "7.34.8", forHTTPHeaderField: "X-LibroFm-AppVer")
        if let access { request.setValue("Bearer " + access, forHTTPHeaderField: "Authorization") }
        if let body {
            request.httpMethod = "POST"
            request.httpBody = body
            request.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
        }
        let data: Data, status: Int
        do { (data, status) = try await transport.send(request) }
        catch is CancellationError { throw CancellationError() }
        catch {
            try Task.checkCancellation()
            throw endpoint.isPublic ? endpoint.malformed : LibroError.unavailable
        }
        try Task.checkCancellation()
        if status == 429 { throw LibroError.rateLimit }
        if status == 404 && endpoint == .delivery { throw LibroError.files }
        if endpoint == .login && [400, 401, 403].contains(status) { throw LibroError.signIn }
        if endpoint == .refresh && [400, 401, 403].contains(status) { throw LibroError.expired }
        if !endpoint.isPublic && [401, 403].contains(status) { throw LibroError.expired }
        guard (200..<300).contains(status), data.count <= 8 * 1_024 * 1_024,
              let row = try? JSONDecoder().decode([String: JSONValue].self, from: data) else {
            throw endpoint.malformed
        }
        return row
    }
}
