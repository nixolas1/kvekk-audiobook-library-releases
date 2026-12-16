import Foundation
import Observation
import CryptoKit

@MainActor @Observable final class LibraryThingService {
    private(set) var configured = false
    private(set) var enabled = false
    private(set) var revision: UUID
    private(set) var error: String?
    private let defaults: UserDefaults
    private let secrets: any AccountSecretStore
    private let http: any LibraryThingHTTP
    private let bibliography: any LibraryThingBibliography
    private let root: URL
    private let now: @Sendable () -> Date
    private var operation = UUID()
    private var loading = false
    private struct Cache: Codable { let at: Date; let candidates: [LibraryThingCandidate]; var contribution: LibraryThingContribution? }
    init(defaults: UserDefaults, secretStore: any AccountSecretStore = KeychainAccountSecretStore(),
         http: any LibraryThingHTTP = NativeLibraryThingHTTP(), bibliography: (any LibraryThingBibliography)? = nil,
         root: URL? = nil, now: @escaping @Sendable () -> Date = { Date() }) {
        self.defaults = defaults; self.secrets = secretStore; self.http = http
        self.bibliography = bibliography ?? OpenLibraryThingBibliography(http: http); self.now = now
        let restoredRevision = defaults.string(forKey: "librarything.revision.v1").flatMap(UUID.init(uuidString:)) ?? UUID()
        revision = restoredRevision
        defaults.set(restoredRevision.uuidString, forKey: "librarything.revision.v1")
        let scope = defaults.string(forKey: "librarything.scope.v1").flatMap(UUID.init(uuidString:)) ?? UUID(); defaults.set(scope.uuidString, forKey: "librarything.scope.v1")
        self.root = root ?? URL.applicationSupportDirectory.appending(path: "LibraryThing/" + scope.uuidString)
        configured = (try? secrets.read(account: "librarything.personal-key")) != nil
        enabled = configured && (defaults.object(forKey: "librarything.enabled.v1") == nil || defaults.bool(forKey: "librarything.enabled.v1"))
    }
    func saveKey(_ raw: String) throws {
        let key = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard key.range(of: "^[A-Za-z0-9_-]{8,256}$", options: .regularExpression) != nil else { throw LibraryThingFailure.invalidKey }
        try secrets.write(Data(key.utf8), account: "librarything.personal-key"); configured = true; enabled = true; changed()
    }
    func disconnect() throws { try secrets.remove(account: "librarything.personal-key"); configured = false; enabled = false; changed() }
    func setEnabled(_ value: Bool) { enabled = value && configured; changed() }
    private func changed() {
        revision = UUID(); operation = UUID(); error = nil
        defaults.set(enabled, forKey: "librarything.enabled.v1"); defaults.set(revision.uuidString, forKey: "librarything.revision.v1")
    }
    func load(liked: [SourceBook], metadataEnabled: Bool) async -> LibraryThingContribution {
        guard enabled, configured else { return LibraryThingContribution() }
        guard metadataEnabled else { return LibraryThingContribution(warning: "Enable Open Library to identify LibraryThing recommendations by ISBN.") }
        guard !loading else { return LibraryThingContribution(warning: "A recommendation lookup is already running.") }
        let token = UUID(), session = revision; operation = token; loading = true
        defer { loading = false }
        func current() -> Bool { !Task.isCancelled && revision == session && operation == token && enabled && configured }
        do {
            try await Task.sleep(for: .milliseconds(1500)); guard current() else { return LibraryThingContribution() }
            var seeds: [SourceBook] = [], seen = Set<String>()
            for seed in liked.reversed() where seen.insert(seed.workKey).inserted { seeds.append(seed); if seeds.count == 2 { break } }
            var inputs: [String: String] = [:]
            let deadline = ContinuousClock.now.advanced(by: .seconds(12))
            for seed in seeds {
                guard current() else { return LibraryThingContribution() }
                guard ContinuousClock.now < deadline else { return LibraryThingContribution(warning: "ISBN identification paused before contacting LibraryThing. Try again later.") }
                if let number = try await bibliography.isbn(for: seed).flatMap(LibraryThingProtocol.isbn) {
                    if let prior = inputs[number], prior != seed.workKey { throw LibraryThingFailure.invalidResponse }
                    inputs[number] = seed.workKey
                }
            }
            guard current(), Set(inputs.values).count >= 2 else { return LibraryThingContribution(warning: "LibraryThing needs ISBN matches for at least two distinct books you liked.") }
            let name = SHA256.hash(data: Data((session.uuidString + ":" + inputs.keys.sorted().joined(separator: ",")).utf8)).map { String(format: "%02x", $0) }.joined()
            let cacheURL = root.appending(path: "cache-" + name + ".json")
            var cache: Cache?
            if let data = try? Data(contentsOf: cacheURL), data.count <= 4 * 1024 * 1024,
               let saved = try? JSONDecoder().decode(Cache.self, from: data), now().timeIntervalSince(saved.at) >= 0, now().timeIntervalSince(saved.at) < 7 * 86400 { cache = saved }
            if let result = cache?.contribution, current() { return result }
            if cache == nil {
                guard let data = try secrets.read(account: "librarything.personal-key"), let key = String(data: data, encoding: .utf8), current() else { return LibraryThingContribution() }
                try LibraryThingQuota(file: root.appending(path: "quota.json")).reserve(now: now())
                var url = URLComponents(string: "https://www.librarything.com/api/multirecommendations.php")!
                url.queryItems = [URLQueryItem(name: "apiKey", value: key), URLQueryItem(name: "isbns", value: inputs.keys.sorted().joined(separator: ",")), URLQueryItem(name: "maxItems", value: "16"), URLQueryItem(name: "maxPerAuthor", value: "2")]
                let response = try await http.get(url.url!, limit: 1024 * 1024)
                guard current() else { return LibraryThingContribution() }
                cache = Cache(at: now(), candidates: try LibraryThingProtocol.evidence(response, inputs: inputs), contribution: nil)
                try JSONEncoder().encode(cache!).write(to: cacheURL, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
            }
            let candidates = cache!.candidates
            let identified = try await bibliography.books(for: candidates.flatMap(\.isbns))
            guard current() else { return LibraryThingContribution() }
            var result = LibraryThingContribution(), seenBooks = Set<String>()
            for candidate in candidates {
                guard let actual = candidate.isbns.compactMap({ identified[$0] }).first else { continue }
                var book = SourceBook(sourceID: "librarything", bookID: candidate.work, title: actual.title, author: actual.author, summary: actual.summary,
                    coverURL: actual.coverURL, series: actual.series, narrator: nil, releaseDate: actual.releaseDate, durationSeconds: 0, sizeBytes: 0, price: nil, availability: nil, tags: actual.tags)
                book.sourceURL = "https://www.librarything.com/work/" + candidate.work; book.isbn = actual.isbn
                guard seenBooks.insert(book.workKey).inserted else { continue }
                result.books.append(book); result.support[book.workKey] = candidate.origins
            }
            if !candidates.isEmpty && result.books.isEmpty { result.warning = "Recommendations are saved, but their ISBNs could not be identified. Retry identification without another LibraryThing request." }
            else { cache!.contribution = result; try JSONEncoder().encode(cache!).write(to: cacheURL, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication]) }
            return result
        } catch is CancellationError { return LibraryThingContribution() }
        catch {
            guard current() else { return LibraryThingContribution() }
            let message = (error as? LibraryThingFailure)?.localizedDescription ?? "Recommendations are unavailable. Your library was kept."
            self.error = message; return LibraryThingContribution(warning: message)
        }
    }
}
