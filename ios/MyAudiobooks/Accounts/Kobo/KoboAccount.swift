import Foundation
import CryptoKit
import Observation

/// Only the device session goes to Keychain. Activation codes, poll URLs and
/// entitlement pages are transient. The browser never shares a password or cookie.
@MainActor @Observable final class KoboAccount {
    private struct Session: Codable, Sendable {
        let access: String
        let refresh: String
        let scope: String
    }
    private struct Pending {
        let code: String
        let poll: URL
        let device: String
        let serial: String
    }

    private static let secretName = "kobo.account.v1"
    private static let platform = "00000000-0000-0000-0000-000000000373"
    private static let version = "4.38.23171"
    private static let maxBytes = 8 * 1024 * 1024
    private static let store = URL(string: "https://storeapi.kobo.com")!
    private let secrets: any AccountSecretStore
    private let defaults: UserDefaults
    private let transport: any KoboTransport
    private var session: Session?
    private var pending: Pending?
    private var activationID = UUID()
    private(set) var generation = UUID()
    private(set) var storageProblem = false
    @ObservationIgnored private var refreshing: Task<Session, Error>?

    var code: String? { pending?.code }
    var scope: String? { session?.scope }
    var connected: Bool { session != nil }

    init(defaults: UserDefaults, secrets: any AccountSecretStore, transport: any KoboTransport) {
        self.defaults = defaults
        self.secrets = secrets
        self.transport = transport
        do {
            if let data = try secrets.read(account: Self.secretName) {
                let saved = try JSONDecoder().decode(Session.self, from: data)
                guard KoboURL.safeHeader(saved.access), KoboURL.safeHeader(saved.refresh),
                      saved.scope.range(of: #"^[a-f0-9]{64}$"#, options: .regularExpression) != nil else { throw KoboError.secretStore }
                session = saved
            }
        } catch { storageProblem = true }
    }

    func disconnect() throws {
        cancelActivation()
        invalidate()
        session = nil
        do { try secrets.remove(account: Self.secretName); storageProblem = false }
        catch { storageProblem = true; throw KoboError.secretStore }
    }

    private func invalidate() {
        generation = UUID()
        refreshing?.cancel()
        refreshing = nil
    }

    func cancelActivation() {
        activationID = UUID()
        pending = nil
    }

    func beginActivation() async throws {
        cancelActivation()
        let attempt = activationID
        let device = Self.randomHex(bytes: 32), serial = Self.randomHex(bytes: 16)
        var url = URLComponents(string: "https://auth.kobobooks.com/ActivateOnWeb")!
        url.queryItems = [
            URLQueryItem(name: "pwspid", value: Self.platform), URLQueryItem(name: "wsa", value: "Kobo"),
            URLQueryItem(name: "pwsdid", value: device), URLQueryItem(name: "pwsav", value: Self.version),
            URLQueryItem(name: "pwsdm", value: Self.platform), URLQueryItem(name: "pwspos", value: "iOS"),
            URLQueryItem(name: "pwspov", value: "NA")
        ]
        guard let address = url.url else { throw KoboError.activation }
        let data = try await send(address).checked()
        guard activationID == attempt else { throw CancellationError() }
        guard let html = String(data: data, encoding: .utf8),
              let path = html.koboCapture(#"(?i)data-poll-endpoint\s*=\s*["']([^"']+)["']"#)?.replacingOccurrences(of: "&amp;", with: "&"),
              let poll = URL(string: path, relativeTo: address)?.absoluteURL, Self.isPoll(poll),
              let code = html.koboCapture(#"(?i)%26code%3D([0-9]{4,12})(?![0-9])"#) else { throw KoboError.activation }
        pending = Pending(code: code, poll: poll, device: device, serial: serial)
    }

    func checkActivation() async throws -> Bool {
        guard let pending else { throw KoboError.activation }
        let attempt = activationID
        let result = try await json(pending.poll, emptyPost: true)
        guard activationID == attempt else { throw CancellationError() }
        guard let status = result["Status"] as? String else { throw KoboError.activation }
        if ["Pending", "Waiting", "Incomplete", "InProgress"].contains(status) { return false }
        guard status == "Complete", let raw = result["RedirectUrl"] as? String else {
            cancelActivation()
            throw KoboError.activation
        }
        let identity = try Self.activationIdentity(raw)
        var payload = Self.clientFields
        payload["AffiliateName"] = "Kobo"
        payload["DeviceId"] = pending.device
        payload["SerialNumber"] = pending.serial
        payload["UserKey"] = identity.key
        let response = try await json(Self.store.appending(path: "v1/auth/device"), payload: payload)
        guard activationID == attempt else { throw CancellationError() }
        let user = identity.userID ?? (response["UserId"] as? String).flatMap { $0.isEmpty ? nil : $0 }
        let scope = accountScope(user.map { "user:" + $0 } ?? "activation:" + identity.key)
        let tokens = try persist(response, scope: scope)
        invalidate()
        session = tokens
        cancelActivation()
        return true
    }

    /// This value is parsed as opaque response data and is never opened or fetched.
    static func activationIdentity(_ raw: String) throws -> (key: String, userID: String?) {
        guard (1...32_768).contains(raw.utf8.count), raw.rangeOfCharacter(from: .controlCharacters) == nil,
              let components = URLComponents(string: raw, encodingInvalidCharacters: false),
              let items = components.queryItems else { throw KoboError.activation }
        let keys = items.filter { $0.name == "userKey" }
        let ids = items.filter { $0.name == "userId" }
        guard keys.count == 1, ids.count <= 1, let key = keys.first?.value, (1...8192).contains(key.utf8.count),
              !key.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
              key.rangeOfCharacter(from: .controlCharacters) == nil else { throw KoboError.activation }
        let userID = ids.first?.value?.trimmingCharacters(in: .whitespacesAndNewlines)
        return (key, userID.flatMap { $0.isEmpty ? nil : $0 })
    }

    // A per-installation salt makes the retry binding opaque outside this installation.
    // No provider account ID or sign-in material goes into preferences or the ledger.
    private func accountScope(_ identity: String) -> String {
        let name = "kobo.installation.v1"
        let salt = defaults.string(forKey: name).flatMap(UUID.init(uuidString:)) ?? UUID()
        defaults.set(salt.uuidString, forKey: name)
        return SHA256.hash(data: Data((salt.uuidString + "|" + identity).utf8)).map { String(format: "%02x", $0) }.joined()
    }

    func library() async throws -> [KoboRecording] {
        let epoch = generation
        let info = try await authenticated(Self.store.appending(path: "v1/initialization"), generation: epoch)
        guard let object = (try? JSONSerialization.jsonObject(with: info.data)) as? [String: Any],
              let resources = object["Resources"] as? [String: Any],
              let raw = resources["library_sync"] as? String, let sync = URL(string: raw, encodingInvalidCharacters: false),
              KoboURL.valid(sync, host: KoboURL.store), sync.path(percentEncoded: true) == "/v1/library/sync" else { throw KoboError.invalid }
        var pages = [Data](), total = 0, token: String?, tokens = Set<String>()
        for _ in 0..<50 {
            let reply = try await authenticated(sync, generation: epoch, syncToken: token)
            total += reply.data.count
            guard total <= Self.maxBytes else { throw KoboError.tooLarge }
            pages.append(reply.data)
            if !reply.more {
                let snapshot = pages
                let books = try await SourceParsing.run {
                    var shelf = KoboShelf()
                    for data in snapshot { try shelf.apply(data) }
                    return shelf.recordings
                }
                try ensureCurrent(epoch)
                return books
            }
            guard let next = reply.syncToken, KoboURL.safeHeader(next), tokens.insert(next).inserted else { throw KoboError.invalid }
            token = next
        }
        throw KoboError.tooLarge
    }

    func chapters(for recording: KoboRecording, generation epoch: UUID) async throws -> [KoboChapter] {
        try ensureCurrent(epoch)
        guard var current = session else { throw KoboError.signIn }
        var url = recording.manifest
        var redirects = 0, refreshed = false
        while redirects <= 5 {
            try ensureCurrent(epoch)
            let auth = try KoboDownloadAuthorization(url: recording.manifest, accessToken: current.access)
            let request = try auth.request(url, redirects: redirects)
            let reply = try await transport.send(request, limit: 4 * 1024 * 1024)
            try ensureCurrent(epoch)
            if reply.status == 401, url.host?.lowercased() == KoboURL.download, !refreshed {
                current = try await refresh(current, generation: epoch)
                refreshed = true
                continue
            }
            if KoboURL.redirects.contains(reply.status), let location = reply.location,
               let next = URL(string: location, relativeTo: url)?.absoluteURL {
                url = next
                redirects += 1
                continue
            }
            let data = try reply.checked()
            let chapters = try await SourceParsing.run { try KoboChapter.parse(data) }
            try ensureCurrent(epoch)
            return chapters
        }
        throw KoboError.unsupported
    }

    func plan(for recording: KoboRecording, generation epoch: UUID) async throws -> DownloadPlan {
        let chapters = try await chapters(for: recording, generation: epoch)
        try ensureCurrent(epoch)
        guard let session else { throw KoboError.signIn }
        return try KoboChapter.plan(chapters, revision: recording.book.bookID, accessToken: session.access)
    }

    private func authenticated(_ url: URL, generation epoch: UUID, syncToken: String? = nil) async throws -> KoboResponse {
        try ensureCurrent(epoch)
        guard let session else { throw KoboError.signIn }
        var reply = try await send(url, bearer: session.access, syncToken: syncToken)
        try ensureCurrent(epoch)
        if reply.status == 401 {
            let updated = try await refresh(session, generation: epoch)
            try ensureCurrent(epoch)
            reply = try await send(url, bearer: updated.access, syncToken: syncToken)
            try ensureCurrent(epoch)
        }
        _ = try reply.checked()
        return reply
    }

    private func refresh(_ rejected: Session, generation epoch: UUID) async throws -> Session {
        try ensureCurrent(epoch)
        guard let session else { throw KoboError.signIn }
        if session.access != rejected.access { return session }
        if let refreshing { return try await refreshing.value }
        let task = Task { () throws -> Session in
            var payload = Self.clientFields
            payload["RefreshToken"] = rejected.refresh
            let result = try await self.json(Self.store.appending(path: "v1/auth/refresh"), payload: payload, bearer: rejected.access)
            try self.ensureCurrent(epoch)
            let updated = try self.persist(result, scope: rejected.scope)
            self.session = updated
            return updated
        }
        refreshing = task
        defer { if generation == epoch { refreshing = nil } }
        return try await task.value
    }

    private func persist(_ result: [String: Any], scope: String) throws -> Session {
        guard result["TokenType"] as? String == "Bearer",
              let access = result["AccessToken"] as? String, KoboURL.safeHeader(access),
              let refresh = result["RefreshToken"] as? String, KoboURL.safeHeader(refresh) else { throw KoboError.signIn }
        let updated = Session(access: access, refresh: refresh, scope: scope)
        do { try secrets.write(JSONEncoder().encode(updated), account: Self.secretName) }
        catch { storageProblem = true; throw KoboError.secretStore }
        storageProblem = false
        return updated
    }

    private func ensureCurrent(_ epoch: UUID) throws {
        try Task.checkCancellation()
        guard generation == epoch else { throw CancellationError() }
    }

    private static var clientFields: [String: String] {
        ["AppVersion": version, "PlatformId": platform, "ClientKey": Data(platform.utf8).base64EncodedString()]
    }

    private static func randomHex(bytes: Int) -> String {
        (0..<bytes).map { _ in String(format: "%02x", UInt8.random(in: .min ... .max)) }.joined()
    }

    private static func isPoll(_ url: URL) -> Bool {
        KoboURL.valid(url, host: KoboURL.auth) &&
        url.path(percentEncoded: true).range(of: #"(?i)^/(?:[a-z]{2}/[a-z]{2}/)?activateonweb/poll$"#, options: .regularExpression) != nil
    }

    private func json(_ url: URL, payload: [String: String]? = nil, bearer: String? = nil, emptyPost: Bool = false) async throws -> [String: Any] {
        let data = try await send(url, payload: payload, bearer: bearer, emptyPost: emptyPost).checked()
        guard let result = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] else { throw KoboError.invalid }
        return result
    }

    private func send(_ url: URL, payload: [String: String]? = nil, bearer: String? = nil,
                      syncToken: String? = nil, emptyPost: Bool = false) async throws -> KoboResponse {
        try Task.checkCancellation()
        let path = url.path(percentEncoded: true)
        let store = KoboURL.valid(url, host: KoboURL.store) && ["/v1/auth/device", "/v1/auth/refresh", "/v1/initialization", "/v1/library/sync"].contains(path)
        let activation = KoboURL.valid(url, host: KoboURL.auth) && (path == "/ActivateOnWeb" || Self.isPoll(url))
        guard store || activation, store || (payload == nil && bearer == nil && syncToken == nil) else { throw KoboError.invalid }
        var request = URLRequest(url: url)
        request.setValue("Kvekk/1.0 (iOS; user-authorized Kobo library downloads)", forHTTPHeaderField: "User-Agent")
        if let payload {
            request.httpMethod = "POST"
            request.setValue("application/json", forHTTPHeaderField: "Content-Type")
            request.httpBody = try JSONEncoder().encode(payload)
        } else if emptyPost {
            request.httpMethod = "POST"
            request.httpBody = Data()
        }
        if let bearer { request.setValue("Bearer \(bearer)", forHTTPHeaderField: "Authorization") }
        if let syncToken { request.setValue(syncToken, forHTTPHeaderField: "x-kobo-synctoken") }
        let reply = try await transport.send(request, limit: Self.maxBytes)
        try Task.checkCancellation()
        return reply
    }
}
