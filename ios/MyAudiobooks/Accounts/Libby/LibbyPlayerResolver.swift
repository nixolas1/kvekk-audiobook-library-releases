import Foundation
import SwiftSoup

/// Short-lived, single-transfer authorization. Nothing in this type is Codable.
struct LibbyResolvedPlayer: Sendable, LibbyPrivateValue {
    let plan: LibbyAudioPlan
    let cookies: [HTTPCookie]
    var web: URL?
    var validators: [URL: String] = [:]
    var expiresAt: Date?
}

enum LibbyDownloadOrigin {
    static func secure(_ url: URL) -> Bool {
        url.scheme == "https" && url.user == nil && url.password == nil &&
            (url.port == nil || url.port == 443) && url.host != nil
    }

    static func official(_ url: URL) -> Bool {
        secure(url) && url.host?.lowercased() == "libbyapp.com"
    }

    static func player(_ url: URL) -> Bool {
        guard secure(url), let host = url.host?.lowercased() else { return false }
        return [".listen.libbyapp.com", ".listen.libbyshelf.com", ".listen.overdrive.com"]
            .contains { host.count > $0.count && host.hasSuffix($0) }
    }

    static func media(_ url: URL, player web: URL) -> Bool {
        guard player(web), secure(url), let host = url.host?.lowercased(), url.fragment == nil else { return false }
        return host == web.host?.lowercased() || host.hasSuffix(".cdn.overdrive.com")
    }

    static func queryURL(_ url: URL, message: String) throws -> URL {
        guard !message.isEmpty, message.utf8.count <= 65_536,
              var base = URLComponents(url: url, resolvingAgainstBaseURL: false) else { throw LibbyError.invalidResponse }
        base.query = nil
        base.fragment = nil
        // Never assign untrusted data to percentEncodedQuery, whose setter can trap.
        guard let prefix = base.string, let result = URL(string: prefix + "?" + message, encodingInvalidCharacters: false),
              result.fragment == nil, result.query(percentEncoded: true) == message else { throw LibbyError.invalidResponse }
        return result
    }
}

enum LibbyDownloadManifest {
    static func audio(_ book: [String: Any], web: URL, sizes: [String: Int64] = [:]) throws -> LibbyAudioPlan {
        guard LibbyDownloadOrigin.player(web), let spine = book["spine"] as? [[String: Any]],
              !spine.isEmpty, spine.count <= 1_000,
              spine.compactMap({ $0["-odread-spine-position"] as? Int }).sorted() == Array(spine.indices) else {
            throw LibbyError.invalidResponse
        }
        if let signatures = book["-odread-cmpt-params"] as? [String] {
            guard signatures.count <= 1_000 else { throw LibbyError.invalidResponse }
            for query in signatures where !query.isEmpty { _ = try LibbyDownloadOrigin.queryURL(web, message: query) }
        }
        let plan = try LibbyProtocol.audio(book, web: web)
        guard Set(plan.parts.map { $0.url.path }).count == spine.count else { throw LibbyTransferError.duplicate }
        let parts = try plan.parts.map { part -> LibbyAudioPart in
            guard LibbyDownloadOrigin.media(part.url, player: web), part.url.host == web.host else { throw LibbyError.unsafeURL }
            let bytes = part.expectedBytes ?? sizes[part.url.path]
            if let bytes, !(1...OfflineAudioBudget.maximum).contains(bytes) { throw LibbyError.invalidResponse }
            return LibbyAudioPart(url: part.url, expectedBytes: bytes, durationSeconds: part.durationSeconds)
        }
        // Unescape entities once, without treating literal '<...>' text as markup.
        let chapters = try plan.chapters.compactMap { chapter -> ProtectedAudioChapter? in
            guard chapter.durationSeconds > 0 else { return nil }
            let title = try Entities.unescape(chapter.title).trimmingCharacters(in: .whitespacesAndNewlines)
            guard !title.isEmpty else { return nil }
            guard title.utf8.count <= 10_000, !title.contains("\0") else { throw LibbyError.invalidResponse }
            return ProtectedAudioChapter(title: title, startSeconds: chapter.startSeconds, durationSeconds: chapter.durationSeconds)
        }
        return LibbyAudioPlan(parts: parts, chapters: chapters)
    }

    static func rosterSizes(_ data: Data, web: URL) throws -> [String: Int64] {
        guard let groups = try JSONSerialization.jsonObject(with: data) as? [[String: Any]] else {
            throw LibbyError.invalidResponse
        }
        var result: [String: Int64] = [:]
        for group in groups {
            for entry in group["entries"] as? [[String: Any]] ?? [] {
                guard let text = entry["url"] as? String, let url = URL(string: text),
                      LibbyDownloadOrigin.media(url, player: web),
                      let bytes = (entry["bytes"] as? NSNumber)?.int64Value,
                      (1...OfflineAudioBudget.maximum).contains(bytes) else { continue }
                if let other = result[url.path], other != bytes { throw LibbyError.invalidResponse }
                result[url.path] = bytes
            }
        }
        return result
    }
}

/// Native preparation uses one isolated HTTP cookie jar for roster admission,
/// openbook and the static player document. This path never instantiates a browser.
struct LibbyPlayerResolver: Sendable {
    typealias Load = @Sendable (URL) async throws -> (Data, [HTTPCookie])
    private let injectedLoad: Load?
    init(load: Load? = nil) { injectedLoad = load }

    func resolve(_ authorization: LibbyPlaybackAuthorization) async throws -> LibbyResolvedPlayer {
        let web = authorization.web
        guard LibbyDownloadOrigin.player(web) else { throw LibbyError.unsafeURL }
        let config = URLSessionConfiguration.ephemeral
        config.timeoutIntervalForRequest = 25
        config.timeoutIntervalForResource = 45
        config.urlCache = nil
        let session = URLSession(configuration: config, delegate: LibbyNoRedirect(), delegateQueue: nil)
        defer { session.invalidateAndCancel() }
        let load: Load = injectedLoad ?? { url in
            let (stream, response) = try await session.bytes(from: url)
            guard let http = response as? HTTPURLResponse, http.url == url, http.statusCode == 200,
                  http.expectedContentLength <= 4 * 1_024 * 1_024 else { throw LibbyError.denied }
            var data = Data()
            for try await byte in stream {
                guard data.count < 4 * 1_024 * 1_024 else { throw LibbyError.invalidResponse }
                if data.count.isMultiple(of: 65_536) { try Task.checkCancellation() }
                data.append(byte)
            }
            return (data, session.configuration.httpCookieStorage?.cookies ?? [])
        }
        let entry = try LibbyDownloadOrigin.queryURL(web, message: authorization.message)
        var sizes: [String: Int64]?
        var page: (Data, [HTTPCookie])?
        if let roster = authorization.rosters, authorization.openBook != nil {
            guard LibbyDownloadOrigin.player(roster), roster.host == web.host else { throw LibbyError.unsafeURL }
            let rosterURL = try LibbyDownloadOrigin.queryURL(roster, message: authorization.message)
            if let response = try? await load(rosterURL) { sizes = try? LibbyDownloadManifest.rosterSizes(response.0, web: web) }
            try Task.checkCancellation()
        }
        if sizes == nil { page = try await load(entry) }
        try Task.checkCancellation()
        if let direct = authorization.openBook {
            guard LibbyDownloadOrigin.secure(direct), direct.host == web.host || direct.host == "sentry.libbyapp.com" else {
                throw LibbyError.unsafeURL
            }
            if let response = try? await load(direct),
               let book = try? JSONSerialization.jsonObject(with: response.0) as? [String: Any] {
                try Task.checkCancellation()
                return LibbyResolvedPlayer(plan: try LibbyDownloadManifest.audio(book, web: web, sizes: sizes ?? [:]),
                                           cookies: response.1, web: web)
            }
        }
        try Task.checkCancellation()
        if page == nil { page = try await load(entry) }
        guard let page else { throw LibbyError.denied }
        let book = try LibbyProtocol.decodePlayer(String(decoding: page.0, as: UTF8.self), web: web)
        return LibbyResolvedPlayer(plan: try LibbyDownloadManifest.audio(book, web: web, sizes: sizes ?? [:]),
                                   cookies: page.1, web: web)
    }
}

final class LibbyNoRedirect: NSObject, URLSessionTaskDelegate, @unchecked Sendable {
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping @Sendable (URLRequest?) -> Void) {
        completionHandler(nil)
    }
}
