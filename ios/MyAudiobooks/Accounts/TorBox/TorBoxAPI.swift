import Foundation
import CoreFoundation

struct TorBoxHTTPResponse: Sendable {
    let status: Int
    let retryAfter: String?
    let body: Data
}
protocol TorBoxHTTPTransport: Sendable {
    func send(_ request: URLRequest) async throws -> TorBoxHTTPResponse
}
private final class TorBoxNoRedirects: NSObject, URLSessionTaskDelegate, @unchecked Sendable {
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) { completionHandler(nil) }
}
final class TorBoxURLSessionTransport: TorBoxHTTPTransport, @unchecked Sendable {
    private let session: URLSession
    init() {
        let config = URLSessionConfiguration.ephemeral
        config.httpShouldSetCookies = false; config.httpCookieStorage = nil
        config.urlCredentialStorage = nil; config.urlCache = nil
        config.requestCachePolicy = .reloadIgnoringLocalCacheData
        config.timeoutIntervalForRequest = 20; config.timeoutIntervalForResource = 30
        session = URLSession(configuration: config, delegate: TorBoxNoRedirects(), delegateQueue: nil)
    }
    func send(_ request: URLRequest) async throws -> TorBoxHTTPResponse {
        do {
            let (stream, response) = try await session.bytes(for: request)
            guard let response = response as? HTTPURLResponse, response.expectedContentLength <= 2_097_152 else { throw TorBoxError.malformedResponse }
            var body = Data()
            for try await byte in stream {
                guard body.count < 2_097_152 else { throw TorBoxError.malformedResponse }
                body.append(byte)
            }
            return TorBoxHTTPResponse(status: response.statusCode, retryAfter: response.value(forHTTPHeaderField: "Retry-After"), body: body)
        } catch is CancellationError { throw CancellationError() }
        catch let error as TorBoxError { throw error }
        catch { if Task.isCancelled { throw CancellationError() }; throw TorBoxError.network }
    }
}

struct TorBoxAPI: TorBoxServing {
    let transport: any TorBoxHTTPTransport
    init(transport: any TorBoxHTTPTransport = TorBoxURLSessionTransport()) { self.transport = transport }
    func verify(secret: TorBoxSecret) async throws {
        guard (try await call("user/me", secret: secret)) is [String: Any] else { throw TorBoxError.malformedResponse }
    }
    func create(magnet: String, secret: TorBoxSecret) async throws -> Int64 {
        _ = try TorBoxAccountService.infoHash(magnet)
        let boundary = "MyAudiobooks-" + UUID().uuidString
        var request = request("torrents/createtorrent", secret: secret)
        request.httpMethod = "POST"
        request.setValue("multipart/form-data; boundary=\(boundary)", forHTTPHeaderField: "Content-Type")
        let form = [("magnet", magnet), ("seed", "3")].map {
            "--\(boundary)\r\nContent-Disposition: form-data; name=\"\($0.0)\"\r\n\r\n\($0.1)\r\n"
        }.joined() + "--\(boundary)--\r\n"
        request.httpBody = Data(form.utf8)
        let data = try await envelope(request)
        guard let object = data as? [String: Any] else { throw TorBoxError.malformedResponse }
        if let id = Self.integer(object["torrent_id"]), id > 0 { return id }
        if let queued = Self.integer(object["queued_id"]), queued > 0 { throw TorBoxError.queued }
        throw TorBoxError.malformedResponse
    }
    func status(remoteID: Int64, secret: TorBoxSecret) async throws -> TorBoxStatus {
        guard remoteID > 0 else { throw TorBoxError.invalidInput }
        let data = try await call("torrents/mylist", secret: secret, query: [URLQueryItem(name: "id", value: String(remoteID)), URLQueryItem(name: "bypass_cache", value: "true")])
        let rows = (data as? [[String: Any]]) ?? (data as? [String: Any]).map { [$0] } ?? []
        guard let row = rows.first(where: { Self.integer($0["id"]) == remoteID }) else { throw TorBoxError.malformedResponse }
        let total = max(0, Self.integer(row["size"]) ?? 0)
        let rawFiles = row["files"] as? [[String: Any]] ?? []
        guard rawFiles.count <= 500 else { throw TorBoxError.malformedResponse }
        var files: [TorBoxFileReference] = []
        var ids = Set<Int64>()
        for raw in rawFiles {
            guard let id = Self.integer(raw["id"]), id >= 0, ids.insert(id).inserted,
                  let path = raw["name"] as? String, !path.isEmpty, path.utf8.count <= 4096,
                  !path.contains(secret.value), !path.unicodeScalars.contains(where: { CharacterSet.controlCharacters.contains($0) }),
                  let size = Self.integer(raw["size"]), size > 0, size <= 17_179_869_184 else { throw TorBoxError.malformedResponse }
            files.append(TorBoxFileReference(id: id, sourcePath: path.replacingOccurrences(of: "\\", with: "/"), expectedBytes: size))
        }
        files.sort {
            let result = $0.sourcePath.compare($1.sourcePath, options: [.numeric, .caseInsensitive], locale: Locale(identifier: "en_US_POSIX"))
            return result == .orderedSame ? $0.id < $1.id : result == .orderedAscending
        }
        let complete = row["download_finished"] as? Bool == true && row["download_present"] as? Bool == true && !files.isEmpty
        let progress = (row["progress"] as? NSNumber)?.doubleValue ?? 0
        let downloaded = progress.isFinite ? Int64(Double(total) * min(1, max(0, progress))) : 0
        let name = (row["name"] as? String ?? "TorBox transfer").replacingOccurrences(of: secret.value, with: "[redacted]")
        return TorBoxStatus(remoteID: remoteID, name: String(name.filter { !$0.isNewline && !$0.isASCIIControl }.prefix(512)), files: files, ready: complete, downloadedBytes: downloaded, totalBytes: total)
    }
    func download(remoteID: Int64, fileID: Int64, secret: TorBoxSecret) async throws -> TorBoxDownloadLink {
        guard remoteID > 0, fileID >= 0 else { throw TorBoxError.invalidInput }
        let data = try await call("torrents/requestdl", secret: secret, query: [
            URLQueryItem(name: "token", value: secret.value), URLQueryItem(name: "torrent_id", value: String(remoteID)),
            URLQueryItem(name: "file_id", value: String(fileID)), URLQueryItem(name: "redirect", value: "false"),
            URLQueryItem(name: "zip_link", value: "false"), URLQueryItem(name: "append_name", value: "false")], bearer: false)
        guard let text = data as? String, let url = URL(string: text) else { throw TorBoxError.malformedResponse }
        // Queue policy must revalidate this same immutable secret at every redirect hop.
        try TorBoxLinkPolicy.validate(url, secret: secret)
        return TorBoxDownloadLink(url: url, secret: secret)
    }
    private func request(_ path: String, secret: TorBoxSecret, query: [URLQueryItem] = [], bearer: Bool = true) -> URLRequest {
        var parts = URLComponents(string: "https://api.torbox.app/v1/api/" + path)!
        if !query.isEmpty {
            parts.queryItems = query
            parts.percentEncodedQuery = parts.percentEncodedQuery?.replacingOccurrences(of: "+", with: "%2B")
        }
        var request = URLRequest(url: parts.url!)
        request.timeoutInterval = 20; request.setValue("application/json", forHTTPHeaderField: "Accept")
        if bearer { request.setValue("Bearer " + secret.value, forHTTPHeaderField: "Authorization") }
        return request
    }
    private func call(_ path: String, secret: TorBoxSecret, query: [URLQueryItem] = [], bearer: Bool = true) async throws -> Any {
        try await envelope(request(path, secret: secret, query: query, bearer: bearer))
    }
    private func envelope(_ request: URLRequest) async throws -> Any {
        let response: TorBoxHTTPResponse
        do { response = try await transport.send(request) }
        catch is CancellationError { throw CancellationError() }
        catch let error as TorBoxError { throw error }
        catch { throw TorBoxError.network }
        if response.status == 429 { throw TorBoxError.throttled(min(3600, max(1, Int(response.retryAfter ?? "") ?? 30))) }
        if response.status == 401 || response.status == 403 { throw TorBoxError.authentication }
        guard (200...299).contains(response.status), response.body.count <= 2_097_152,
              let root = try? JSONSerialization.jsonObject(with: response.body) as? [String: Any] else { throw TorBoxError.network }
        guard root["success"] as? Bool == true else {
            switch root["error"] as? String {
            case "NO_AUTH", "BAD_TOKEN", "AUTH_ERROR": throw TorBoxError.authentication
            case "ACTIVE_LIMIT", "MONTHLY_LIMIT", "COOLDOWN_LIMIT", "DOWNLOAD_TOO_LARGE", "PLAN_RESTRICTED_FEATURE": throw TorBoxError.limited
            default: throw TorBoxError.malformedResponse
            }
        }
        guard let data = root["data"], !(data is NSNull) else { throw TorBoxError.malformedResponse }
        return data
    }
    static func integer(_ value: Any?) -> Int64? {
        guard let number = value as? NSNumber, CFGetTypeID(number) != CFBooleanGetTypeID() else { return nil }
        let value = number.doubleValue
        guard value.isFinite, abs(value) < 9_000_000_000_000_000, value.rounded() == value else { return nil }
        return Int64(value)
    }
}
private extension Character {
    var isASCIIControl: Bool { unicodeScalars.contains { $0.value < 32 || $0.value == 127 } }
}
