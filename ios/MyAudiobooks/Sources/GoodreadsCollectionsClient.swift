import Foundation
import CryptoKit

/// Only public category/list pages; no account cookies, private API or challenge bypass.
enum GoodreadsCollectionsURLPolicy {
    static let hosts: Set<String> = ["goodreads.com", "www.goodreads.com"]
    static func validate(_ url: URL) throws -> URL {
        guard url.absoluteString.utf8.count <= 1500,
              (try? SourceURLPolicy.validate(url, hosts: hosts)) != nil,
              url.fragment == nil, let parts = URLComponents(url: url, resolvingAgainstBaseURL: false),
              parts.percentEncodedPath == url.path else { throw GoodreadsCollectionsError.invalidURL }
        let path = url.path
        let category = path.range(of: #"^/(shelf/show|list/tag)/[a-z0-9][a-z0-9-]{0,99}$"#, options: .regularExpression) != nil
        let list = path.range(of: #"^/list/show/[1-9][0-9]{0,9}(?:\.[A-Za-z0-9_-]{1,250})?$"#, options: .regularExpression) != nil
        guard category || list else { throw GoodreadsCollectionsError.invalidURL }
        let query = parts.queryItems ?? []
        guard query.count <= 1, query.allSatisfy({ $0.name == "page" && $0.value.flatMap(Int.init).map { (1...1000).contains($0) } == true }) else { throw GoodreadsCollectionsError.invalidURL }
        return url
    }
    static func identity(_ url: URL) -> String {
        if url.path.hasPrefix("/list/show/") { return "list:" + String(url.lastPathComponent.prefix(while: \.isNumber)) }
        return url.path
    }
    static func categoryURL(_ query: String) throws -> URL {
        let words = query.trimmingCharacters(in: .whitespacesAndNewlines).lowercased().split(whereSeparator: \.isWhitespace)
        let slug = words.joined(separator: "-")
        guard !slug.isEmpty, slug.count <= 100, slug.range(of: #"^[a-z0-9]+(?:-[a-z0-9]+)*$"#, options: .regularExpression) != nil,
              let url = URL(string: "https://www.goodreads.com/shelf/show/" + slug) else { throw GoodreadsCollectionsError.invalidCategory }
        return try validate(url)
    }
}
struct GoodreadsCollectionsResponse: Sendable { let data: Data; let url: URL; let status: Int }
protocol GoodreadsCollectionsTransport: Sendable { func fetch(_ url: URL) async throws -> GoodreadsCollectionsResponse }
private final class GoodreadsCollectionsNoRedirect: NSObject, URLSessionTaskDelegate, @unchecked Sendable {
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) { completionHandler(nil) }
}
private struct GoodreadsCollectionsHTTP: GoodreadsCollectionsTransport {
    func fetch(_ input: URL) async throws -> GoodreadsCollectionsResponse {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.httpShouldSetCookies = false; configuration.httpCookieStorage = nil
        configuration.urlCredentialStorage = nil; configuration.urlCache = nil
        configuration.timeoutIntervalForResource = 20
        let session = URLSession(configuration: configuration, delegate: GoodreadsCollectionsNoRedirect(), delegateQueue: nil)
        defer { session.invalidateAndCancel() }
        var url = try GoodreadsCollectionsURLPolicy.validate(input)
        for hop in 0...3 {
            try Task.checkCancellation()
            var request = URLRequest(url: url); request.timeoutInterval = 15
            request.setValue("text/html,application/xhtml+xml", forHTTPHeaderField: "Accept")
            request.setValue("MyAudiobooks/GoodreadsCollections", forHTTPHeaderField: "User-Agent")
            let (bytes, response) = try await session.bytes(for: request)
            guard let response = response as? HTTPURLResponse, response.url == url else { throw GoodreadsCollectionsError.invalidURL }
            if [301, 302, 303, 307, 308].contains(response.statusCode) {
                guard hop < 3, let raw = response.value(forHTTPHeaderField: "Location"), let next = URL(string: raw, relativeTo: url)?.absoluteURL,
                      GoodreadsCollectionsURLPolicy.identity(try GoodreadsCollectionsURLPolicy.validate(next)) == GoodreadsCollectionsURLPolicy.identity(input),
                      URLComponents(url: next, resolvingAgainstBaseURL: false)?.queryItems == URLComponents(url: input, resolvingAgainstBaseURL: false)?.queryItems else { throw GoodreadsCollectionsError.invalidURL }
                url = next; continue
            }
            guard response.statusCode == 200 else { return GoodreadsCollectionsResponse(data: Data(), url: url, status: response.statusCode) }
            guard ["text/html", "application/xhtml+xml"].contains(response.mimeType?.lowercased() ?? ""), response.expectedContentLength <= 4 * 1024 * 1024 else { throw GoodreadsCollectionsError.layout }
            var data = Data()
            for try await byte in bytes {
                if data.count % 16384 == 0 { try Task.checkCancellation() }
                guard data.count < 4 * 1024 * 1024 else { throw GoodreadsCollectionsError.tooLarge }
                data.append(byte)
            }
            return GoodreadsCollectionsResponse(data: data, url: url, status: response.statusCode)
        }
        throw GoodreadsCollectionsError.invalidURL
    }
}
actor GoodreadsCollectionsClient: GoodreadsCollectionsServing {
    private let transport: any GoodreadsCollectionsTransport
    init() { transport = GoodreadsCollectionsHTTP() }
    init(transport: any GoodreadsCollectionsTransport) { self.transport = transport }
    func searchCategory(_ query: String) async throws -> GoodreadsCollectionPage {
        let trimmed = query.trimmingCharacters(in: .whitespacesAndNewlines)
        if trimmed.hasPrefix("https://"), let url = URL(string: trimmed) { return try await load(url) }
        let shelf = try GoodreadsCollectionsURLPolicy.categoryURL(query)
        return try await load(URL(string: "https://www.goodreads.com/list/tag/" + shelf.lastPathComponent)!)
    }
    func load(_ input: URL) async throws -> GoodreadsCollectionPage {
        let url = try GoodreadsCollectionsURLPolicy.validate(input), transport = self.transport
        return try await SourceOperationDeadline.run(seconds: 20) {
            let response = try await transport.fetch(url)
            let final = try GoodreadsCollectionsURLPolicy.validate(response.url)
            guard GoodreadsCollectionsURLPolicy.identity(final) == GoodreadsCollectionsURLPolicy.identity(url),
                  URLComponents(url: final, resolvingAgainstBaseURL: false)?.queryItems == URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems else { throw GoodreadsCollectionsError.invalidURL }
            if [401, 403, 429].contains(response.status) { throw GoodreadsCollectionsError.blocked }
            if response.status == 404 { throw GoodreadsCollectionsError.notFound }
            guard response.status == 200 else { throw SourceError.response(response.status) }
            try Task.checkCancellation()
            let task = Task.detached(priority: .userInitiated) { try GoodreadsCollectionsParser.parse(response.data, url: final) }
            return try await withTaskCancellationHandler { try await task.value } onCancel: { task.cancel() }
        }
    }
}


/// Isolated bounded lookups. A provider capability alone is never an available source.
@MainActor final class GoodreadsListeningSourcesChecker: GoodreadsListeningSourcesChecking {
    private let catalog: SourceCatalog
    init(catalog: SourceCatalog) { self.catalog = catalog.makeSession() }
    static func eligibleSources(catalog: SourceCatalog) -> [BookOfferSource] {
        catalog.enabledPackages.filter { !$0.metadataOnly && $0.canDownload }.map(BookOfferSource.init)
    }
    static func fingerprint(catalog: SourceCatalog) -> String {
        func canonical(_ value: SourceJSON) -> String {
            switch value {
            case .object(let fields): return "o{" + fields.keys.sorted().map { key in canonical(.string(key)) + canonical(fields[key]!) }.joined() + "}"
            case .array(let values): return "a[" + values.map(canonical).joined() + "]"
            case .string(let value): return "s" + String(value.utf8.count) + ":" + value
            case .number(let value): return "n" + String(value) + ";"
            case .bool(let value): return value ? "t" : "f"
            case .null: return "z"
            }
        }
        let rows = catalog.enabledPackages.sorted { $0.id < $1.id }.map { package in
            package.id + ":" + package.version + ":" + canonical(package.raw)
        }
        return SHA256.hash(data: Data(rows.joined(separator: "\n").utf8)).map { String(format: "%02x", $0) }.joined()
    }
    private enum Outcome: Sendable { case provider([SourceBook], String?), deadline }
    func check(_ book: SourceBook) async throws -> GoodreadsListeningSourcesResult {
        let sources = catalog.enabledPackages.filter { !$0.metadataOnly && $0.canDownload }
        guard !sources.isEmpty else { throw SourceError.invalid("Enable a listening source in Manage Sources before checking this list.") }
        let catalog = self.catalog
        var offers: [SourceBook] = [], failures = 0, next = 0, completed = 0
        // Leave a small join margin inside the store's twenty-second caller budget.
        await withTaskGroup(of: Outcome.self) { group in
            group.addTask { do { try await Task.sleep(for: .seconds(19)) } catch { }; return .deadline }
            func addNext() {
                guard next < sources.count else { return }
                let source = sources[next]; next += 1
                group.addTask {
                    do {
                        try Task.checkCancellation()
                        let results = try await catalog.searchBooks(book.detailSearchTitle, sourceID: source.id)
                        let matching = Task.detached { results.filter { book.matchesDetailOffer($0) } }
                        let candidates = await withTaskCancellationHandler { await matching.value } onCancel: { matching.cancel() }
                        var found: [SourceBook] = []
                        for candidate in candidates.prefix(2) {
                            try Task.checkCancellation()
                            guard await catalog.enabledIDs.contains(source.id) else { throw SourceError.unknownSource }
                            let acquisition = try await catalog.resolve(candidate)
                            guard await catalog.enabledIDs.contains(source.id) else { throw SourceError.unknownSource }
                            switch acquisition {
                            case .files(let files): if !files.isEmpty { found.append(candidate) }
                            case .stream, .torrent: found.append(candidate)
                            case .external, .unavailable: break
                            }
                            if !found.isEmpty { break }
                        }
                        return .provider(found, candidates.count > 2 && found.isEmpty ? "Some matching recordings were not checked." : nil)
                    } catch is CancellationError { return .provider([], "Checking stopped before every source completed.") }
                    catch { return .provider([], source.name + ": " + error.localizedDescription) }
                }
            }
            for _ in 0..<min(4, sources.count) { addNext() }
            for await result in group {
                if Task.isCancelled { group.cancelAll(); return }
                switch result {
                case .deadline:
                    if completed < sources.count { failures += 1 }
                    group.cancelAll()
                    return
                case .provider(let found, let error):
                    completed += 1; offers += found
                    if error != nil { failures += 1 }
                    if completed == sources.count { group.cancelAll(); return }
                    addNext()
                }
            }
        }
        try Task.checkCancellation()
        guard !offers.isEmpty || failures == 0 else { throw SourceError.invalid("Some listening sources could not be fully checked. Try this batch again; unchecked sources are not confirmed missing.") }
        var seen = Set<String>()
        return .init(offers: offers.filter { seen.insert($0.id).inserted }, warning: failures > 0 ? "A listening source was found, but some other source checks did not finish." : nil)
    }
}
