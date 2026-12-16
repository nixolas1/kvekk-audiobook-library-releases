import Foundation

protocol AudiobookshelfTransport: Sendable {
    func send(_ request: URLRequest, policy: AudiobookshelfURLPolicy, maximumBytes: Int) async throws -> (Data, Int)
    func audioDigest(_ request: URLRequest, policy: AudiobookshelfURLPolicy, expectedBytes: Int64) async throws -> Data
}
final class AudiobookshelfRedirectGuard: NSObject, URLSessionTaskDelegate, @unchecked Sendable {
    let policy: AudiobookshelfURLPolicy
    init(_ policy: AudiobookshelfURLPolicy) { self.policy = policy }
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping @Sendable (URLRequest?) -> Void) {
        guard let url = request.url, (try? policy.check(url)) != nil else { completionHandler(nil); return }
        completionHandler(request)
    }
}
struct NativeAudiobookshelfTransport: AudiobookshelfTransport {
    func send(_ request: URLRequest, policy: AudiobookshelfURLPolicy, maximumBytes: Int) async throws -> (Data, Int) {
        guard let url = request.url else { throw AudiobookshelfError.unsafeURL }; _ = try policy.check(url)
        let config = URLSessionConfiguration.ephemeral; config.httpShouldSetCookies = false
        config.timeoutIntervalForRequest = 20; config.timeoutIntervalForResource = 30
        let session = URLSession(configuration: config, delegate: AudiobookshelfRedirectGuard(policy), delegateQueue: nil)
        defer { session.invalidateAndCancel() }
        let (bytes, response) = try await session.bytes(for: request)
        guard let response = response as? HTTPURLResponse, response.expectedContentLength <= maximumBytes else { throw AudiobookshelfError.invalidResponse }
        var data = Data()
        for try await byte in bytes { try Task.checkCancellation(); guard data.count < maximumBytes else { throw AudiobookshelfError.invalidResponse }; data.append(byte) }
        return (data, response.statusCode)
    }
}
actor AudiobookshelfClient {
    let policy: AudiobookshelfURLPolicy
    private let transport: any AudiobookshelfTransport
    private var credentials: AudiobookshelfCredentials?
    private let credentialsChanged: @Sendable (AudiobookshelfCredentials) async throws -> Void
    private var refresh: Task<AudiobookshelfCredentials, Error>?
    init(policy: AudiobookshelfURLPolicy, credentials: AudiobookshelfCredentials? = nil, transport: any AudiobookshelfTransport = NativeAudiobookshelfTransport(),
         credentialsChanged: @escaping @Sendable (AudiobookshelfCredentials) async throws -> Void = { _ in }) {
        self.policy = policy; self.credentials = credentials; self.transport = transport; self.credentialsChanged = credentialsChanged
    }
    func authenticatedRequest(_ url: URL) throws -> URLRequest {
        _ = try policy.check(url); guard let credentials else { throw AudiobookshelfError.notConnected }
        var request = URLRequest(url: url); request.setValue("Bearer " + credentials.accessToken, forHTTPHeaderField: "Authorization"); return request
    }
    func raw(_ url: URL, limit: Int = 4 * 1024 * 1024) async throws -> Data {
        let request = try authenticatedRequest(url); return try await authorized(request, limit: limit)
    }
    func audioDigest(reference: String, expectedBytes: Int64) async throws -> Data {
        guard expectedBytes > 0 else { throw AudiobookshelfError.invalidResponse }
        var request = try authenticatedRequest(policy.resolve(reference))
        request.setValue("identity", forHTTPHeaderField: "Accept-Encoding")
        return try await transport.audioDigest(request, policy: policy, expectedBytes: expectedBytes)
    }
    private func authorized(_ request: URLRequest, limit: Int = 4 * 1024 * 1024) async throws -> Data {
        let before = credentials
        let (data, status) = try await transport.send(request, policy: policy, maximumBytes: limit)
        if status == 401, let before, !before.apiKey, let refreshToken = before.refreshToken {
            if refresh == nil {
                let policy = self.policy, transport = self.transport
                refresh = Task {
                    var request = URLRequest(url: try policy.url("auth", "refresh")); request.httpMethod = "POST"; request.httpBody = Data("{}".utf8)
                    request.setValue(refreshToken, forHTTPHeaderField: "x-refresh-token"); request.setValue("application/json", forHTTPHeaderField: "Content-Type")
                    let (data, status) = try await transport.send(request, policy: policy, maximumBytes: 1024 * 1024)
                    try Self.checkStatus(status)
                    let root = try Self.object(data); let next = try Self.parseCredentials(root["user"] as? [String: Any] ?? root)
                    guard next.userID == before.userID else { throw AudiobookshelfError.staleAccount }; return next
                }
            }
            let next: AudiobookshelfCredentials
            do { next = try await refresh!.value; refresh = nil } catch { refresh = nil; throw error }
            try Task.checkCancellation(); try await credentialsChanged(next); credentials = next
            var retry = request; retry.setValue("Bearer " + next.accessToken, forHTTPHeaderField: "Authorization")
            let (data, status) = try await transport.send(retry, policy: policy, maximumBytes: limit); try Self.checkStatus(status); return data
        }
        try Self.checkStatus(status); return data
    }
    func login(username: String, password: String) async throws -> (AudiobookshelfCredentials, AudiobookshelfUser) {
        var request = URLRequest(url: try policy.url("login")); request.httpMethod = "POST"
        request.setValue("true", forHTTPHeaderField: "x-return-tokens"); request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.httpBody = try JSONSerialization.data(withJSONObject: ["username": username, "password": password])
        let (data, status) = try await transport.send(request, policy: policy, maximumBytes: 1024 * 1024); try Self.checkStatus(status)
        let root = try Self.object(data); guard let user = root["user"] as? [String: Any] else { throw AudiobookshelfError.invalidResponse }
        let next = try Self.parseCredentials(user); try await credentialsChanged(next); credentials = next; return (next, try AudiobookshelfUser.parse(user))
    }
    func me() async throws -> AudiobookshelfUser { try AudiobookshelfUser.parse(Self.object(await raw(policy.url("api", "me")))) }
    func libraries() async throws -> [AudiobookshelfLibrary] {
        let root = try Self.object(await raw(policy.url("api", "libraries")))
        guard let entries = root["libraries"] as? [[String: Any]], entries.count <= 1000 else { throw AudiobookshelfError.invalidResponse }
        return try entries.filter { $0["mediaType"] as? String == "book" }.map { row in
            guard let id = row["id"] as? String, let name = row["name"] as? String else { throw AudiobookshelfError.invalidResponse }
            let folders = (row["folders"] as? [[String: Any]] ?? []).compactMap { row -> AudiobookshelfFolder? in
                guard let id = row["id"] as? String else { return nil }; return AudiobookshelfFolder(id: id, name: row["fullPath"] as? String ?? row["path"] as? String ?? id)
            }
            return AudiobookshelfLibrary(id: id, name: name, folders: folders)
        }
    }
    func browse(library: String, page: Int, query: String) async throws -> AudiobookshelfPage {
        guard page >= 0, page <= 10000, query.utf8.count <= 1000 else { throw AudiobookshelfError.invalidResponse }
        var url = URLComponents(url: try policy.url("api", "libraries", library, query.isEmpty ? "items" : "search"), resolvingAgainstBaseURL: false)!
        url.queryItems = query.isEmpty ? [URLQueryItem(name: "page", value: String(page)), URLQueryItem(name: "limit", value: "50"), URLQueryItem(name: "minified", value: "0")] : [URLQueryItem(name: "q", value: query), URLQueryItem(name: "limit", value: "100")]
        guard query.isEmpty || page == 0 else { throw AudiobookshelfError.invalidResponse }
        let root = try Self.object(await raw(url.url!))
        // An unreadable search response must never look like permission to overwrite a book.
        guard let entries = root[query.isEmpty ? "results" : "book"] as? [[String: Any]], entries.count <= 200 else {
            throw AudiobookshelfError.invalidResponse
        }
        let books = try entries.map { entry -> AudiobookshelfItem in
            guard let row = query.isEmpty ? entry : entry["libraryItem"] as? [String: Any] else { throw AudiobookshelfError.invalidResponse }
            let item = try Self.parseItem(row)
            guard item.libraryID == library else { throw AudiobookshelfError.staleAccount }
            return item
        }
        let total = root["total"] as? Int ?? (query.isEmpty ? -1 : books.count)
        guard total >= books.count, total <= 500_000 else { throw AudiobookshelfError.invalidResponse }
        return AudiobookshelfPage(books: books, total: total, page: page, limit: query.isEmpty ? 50 : 100)
    }
    func item(_ id: String) async throws -> AudiobookshelfItem {
        var url = URLComponents(url: try policy.url("api", "items", id), resolvingAgainstBaseURL: false)!; url.queryItems = [URLQueryItem(name: "expanded", value: "1")]
        let item = try Self.parseItem(Self.object(await raw(url.url!)))
        guard item.id == id else { throw AudiobookshelfError.staleAccount }
        return item
    }
    private static let maximumSeconds: Double = 7 * 86_400
    private static func validTime(_ value: Double) -> Bool {
        value.isFinite && (0...maximumSeconds).contains(value)
    }
    static func parseItem(_ root: [String: Any]) throws -> AudiobookshelfItem {
        guard let id = root["id"] as? String, !id.isEmpty, let library = root["libraryId"] as? String, !library.isEmpty, let media = root["media"] as? [String: Any],
              let metadata = media["metadata"] as? [String: Any], let title = metadata["title"] as? String else { throw AudiobookshelfError.invalidResponse }
        let rows = media["tracks"] as? [[String: Any]] ?? []; guard rows.count <= 10000 else { throw AudiobookshelfError.invalidResponse }
        let total = media["duration"] as? Double ?? 0
        guard validTime(total) else { throw AudiobookshelfError.invalidResponse }
        var trackSeconds = 0.0
        let tracks = try rows.enumerated().map { index, row -> AudiobookshelfTrack in
            let inode = row["ino"] as? String ?? (row["ino"] as? NSNumber)?.stringValue
            var reference = row["contentUrl"] as? String ?? ""
            if reference.isEmpty, let inode, !inode.isEmpty,
               [id, inode].allSatisfy({ $0.range(of: #"^[a-zA-Z0-9_-]+$"#, options: .regularExpression) != nil }) {
                reference = "api/items/\(id)/file/\(inode)"
            }
            guard !reference.isEmpty, let duration = row["duration"] as? Double, validTime(duration), duration > 0,
                  let offset = row["startOffset"] as? Double, validTime(offset),
                  validTime(offset + duration), validTime(trackSeconds + duration) else { throw AudiobookshelfError.invalidResponse }
            trackSeconds += duration
            guard var locator = URLComponents(string: reference), locator.user == nil, locator.password == nil else { throw AudiobookshelfError.unsafeURL }
            locator.query = nil; locator.fragment = nil
            guard let stable = locator.string else { throw AudiobookshelfError.invalidResponse }
            let filename = (row["metadata"] as? [String: Any])?["filename"] as? String
            return AudiobookshelfTrack(index: row["index"] as? Int ?? index + 1, title: row["title"] as? String ?? filename ?? "Track \(index + 1)", reference: stable, duration: duration, offset: offset, inode: inode, mimeType: row["mimeType"] as? String)
        }.sorted { $0.index < $1.index }
        guard Set(tracks.map(\.index)).count == tracks.count else { throw AudiobookshelfError.invalidResponse }
        let authors = (metadata["authors"] as? [[String: Any]] ?? []).compactMap { $0["name"] as? String }.joined(separator: ", ")
        return AudiobookshelfItem(id: id, libraryID: library, title: title, author: metadata["authorName"] as? String ?? authors,
            narrator: metadata["narratorName"] as? String ?? "", summary: metadata["description"] as? String ?? "", series: metadata["seriesName"] as? String,
            duration: total, bytes: (media["size"] as? NSNumber)?.int64Value ?? 0, tracks: tracks, folderID: root["folderId"] as? String)
    }
    static func object(_ data: Data) throws -> [String: Any] { guard let root = try JSONSerialization.jsonObject(with: data) as? [String: Any] else { throw AudiobookshelfError.invalidResponse }; return root }
    static func parseCredentials(_ row: [String: Any]) throws -> AudiobookshelfCredentials {
        guard let token = row["accessToken"] as? String, !token.isEmpty, !token.contains("\n"), !token.contains("\r"),
              let id = row["id"] as? String, !id.isEmpty else { throw AudiobookshelfError.invalidResponse }
        return AudiobookshelfCredentials(accessToken: token, refreshToken: row["refreshToken"] as? String, userID: id)
    }
    static func checkStatus(_ code: Int) throws {
        guard (200..<300).contains(code) else { switch code { case 401: throw AudiobookshelfError.notConnected; case 403: throw AudiobookshelfError.permission; case 404: throw AudiobookshelfError.missingItem; default: throw AudiobookshelfError.http(code) } }
    }
}

extension AudiobookshelfClient {
    func progress(itemID: String) async throws -> AudiobookshelfRemoteProgress? {
        do {
            let row = try Self.object(await raw(policy.url("api", "me", "progress", itemID)))
            guard let time = row["currentTime"] as? Double, Self.validTime(time),
                  let duration = row["duration"] as? Double, Self.validTime(duration) else { throw AudiobookshelfError.invalidResponse }
            return AudiobookshelfRemoteProgress(position: time, duration: duration, finished: row["isFinished"] as? Bool == true,
                updatedAt: (row["lastUpdate"] as? NSNumber)?.int64Value)
        } catch AudiobookshelfError.missingItem { return nil }
    }
    func updateProgress(itemID: String, progress: AudiobookshelfRemoteProgress) async throws {
        guard Self.validTime(progress.position), Self.validTime(progress.duration) else { throw AudiobookshelfError.invalidResponse }
        var request = try authenticatedRequest(policy.url("api", "me", "progress", itemID)); request.httpMethod = "PATCH"
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.httpBody = try JSONSerialization.data(withJSONObject: ["currentTime": progress.position, "duration": progress.duration, "isFinished": progress.finished])
        _ = try await authorized(request)
    }
    func localSession(id: UUID, itemID: String, position: Double, listened: Double, duration: Double,
                      started: Date, updated: Date, deviceID: UUID, startPosition: Double) async throws {
        guard [position, listened, duration, startPosition].allSatisfy({ $0.isFinite && $0 >= 0 }), updated >= started else { throw AudiobookshelfError.invalidResponse }
        var request = try authenticatedRequest(policy.url("api", "session", "local")); request.httpMethod = "POST"; request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.httpBody = try JSONSerialization.data(withJSONObject: ["id": id.uuidString, "libraryItemId": itemID, "mediaType": "book", "mediaPlayer": "Kvekk", "playMethod": 0,
            "currentTime": position, "timeListening": listened, "startTime": startPosition, "duration": duration,
            "startedAt": Int64(started.timeIntervalSince1970 * 1000), "updatedAt": Int64(updated.timeIntervalSince1970 * 1000),
            "deviceInfo": ["clientName": "Kvekk", "deviceId": deviceID.uuidString]])
        _ = try await authorized(request)
    }
}
