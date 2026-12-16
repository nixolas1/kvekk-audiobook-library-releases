import Foundation
import XCTest
@testable import MyAudiobooks

/// Synthetic replies follow the same v12/v10 envelopes as the Android fixtures.
enum LibroFixture {
    static let isbn = "9780593825969"
    static let other = "9781399709927"
    static let token = "/oauth/token"
    static let search = "/api/v12/explore/search"
    static let library = "/api/v10/library"
    static func detail(_ isbn: String) -> String { "/api/v12/explore/audiobook_details/" + isbn }
    static func delivery(_ isbn: String) -> String { "/api/v10/audiobooks/" + isbn + "/packaged_m4b" }
    static let login = LibroReply(#"{"token_type":"Bearer","access_token":"fixture-access","refresh_token":"fixture-renew"}"#)
    static let row = #"{"isbn":9780593825969,"title":"A Witch's Guide to Magical Innkeeping","authors":["Sangu Mandanna"],"audiobook_info":{"narrators":["Samara MacLaren"],"duration":35585,"size_bytes":232869290,"audio_language":"eng"},"publication_date":"2025-07-15T00:00:00Z","cover_url":"//covers.libro.fm/9780593825969_1120.jpg","description":"<p>Fixture &amp; summary</p>","genres":[{"name":"Fantasy"}]}"#
    static let sibling = #"{"isbn":"9781399709927","title":"A Witch's Guide to Magical Innkeeping","authors":["Sangu Mandanna"],"narrators":["Another reader"]}"#
    static let owned = LibroReply(#"{"audiobooks":[\#(row)],"next_page":null}"#)
    static let empty = LibroReply(#"{"audiobooks":[]}"#)
    static func link(_ signature: String) -> LibroReply {
        LibroReply(#"{"m4b_url":"https://cdn.libro.fm/books/file.m4b?Signature=\#(signature)"}"#)
    }
    static func book(_ raw: String = row) throws -> SourceBook {
        try LibroRecording.parse(JSONDecoder().decode(JSONValue.self, from: Data(raw.utf8)))
    }
    static func json(_ raw: String) throws -> [String: JSONValue] {
        try JSONDecoder().decode([String: JSONValue].self, from: Data(raw.utf8))
    }
}

struct LibroReply: Sendable {
    let data: Data
    let status: Int
    let gate: LibroGate?
    init(_ json: String, status: Int = 200, gate: LibroGate? = nil) {
        data = Data(json.utf8)
        self.status = status
        self.gate = gate
    }
}

actor LibroGate {
    private var waiting: CheckedContinuation<Void, Never>?
    func suspend() async { await withCheckedContinuation { waiting = $0 } }
    func waitForRequest() async throws {
        let deadline = ContinuousClock.now.advanced(by: .seconds(3))
        while waiting == nil {
            guard ContinuousClock.now < deadline else { throw LibroError.unavailable }
            try await Task.sleep(for: .milliseconds(5))
        }
    }
    func release() { waiting?.resume(); waiting = nil }
}

actor LibroFixtureTransport: LibroTransport {
    private var replies: [String: [LibroReply]]
    private(set) var requests: [URLRequest] = []

    init(_ replies: [String: [LibroReply]]) { self.replies = replies }
    func count(_ path: String) -> Int { requests.filter { $0.url?.path == path }.count }
    func send(_ request: URLRequest) async throws -> (Data, Int) {
        requests.append(request)
        guard let url = request.url, let response = replies[url.path]?.first else { return (Data(), 599) }
        if (replies[url.path]?.count ?? 0) > 1 { replies[url.path]?.removeFirst() }
        if let gate = response.gate { await gate.suspend() }
        return (response.data, response.status)
    }
}

final class LibroMemorySecrets: AccountSecretStore, @unchecked Sendable {
    private let lock = NSLock()
    private var values: [String: Data] = [:]
    func read(account: String) throws -> Data? { lock.withLock { values[account] } }
    func write(_ data: Data, account: String) throws { lock.withLock { values[account] = data } }
    func remove(account: String) throws { _ = lock.withLock { values.removeValue(forKey: account) } }
}

@MainActor final class LibroFixtureSession {
    let suite = "libro-tests." + UUID().uuidString
    let defaults: UserDefaults
    let secrets = LibroMemorySecrets()
    let http: LibroFixtureTransport
    let provider: LibroProvider
    private let clock = Clock()
    private final class Clock { var seconds: TimeInterval = 0 }

    init(_ replies: [String: [LibroReply]]) {
        defaults = UserDefaults(suiteName: suite)!
        http = LibroFixtureTransport(replies)
        let clock = self.clock
        provider = LibroProvider(defaults: defaults, secrets: secrets, transport: http, uptime: { clock.seconds })
    }

    func signIn() async throws { try await provider.signIn(email: "fixture+reader@example.test", password: "not saved&+%") }
    func advance(_ interval: TimeInterval) { clock.seconds += interval }
    func cleanUp() { defaults.removePersistentDomain(forName: suite) }
}
