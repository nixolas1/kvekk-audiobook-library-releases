import Foundation

/// The marker is added to the unsigned IPA only. SideStore may change the installed bundle ID.
enum SideStoreChannel: Equatable {
    case disabled, sidestore
    #if DEBUG
    enum Fixture: String { case newer, current, unavailable }
    case fixture(Fixture)
    #endif

    static let current = resolve(arguments: ProcessInfo.processInfo.arguments,
                                 packaged: Bundle.main.url(forResource: "KvekkSideStore", withExtension: "json") != nil)

    static func resolve(arguments: [String], packaged: Bool) -> Self {
        if arguments.contains("-qa-library") || arguments.contains("-qa-sidestore-update") {
            #if DEBUG
            if let library = arguments.firstIndex(of: "-qa-library"), arguments.indices.contains(library + 1),
               UUID(uuidString: arguments[library + 1]) != nil,
               let flag = arguments.firstIndex(of: "-qa-sidestore-update"), arguments.indices.contains(flag + 1),
               let fixture = Fixture(rawValue: arguments[flag + 1]) {
                return .fixture(fixture)
            }
            #endif
            return .disabled
        }
        return packaged ? .sidestore : .disabled
    }
}

struct SideStoreRelease: Equatable {
    let version: String
    let notes: String
}

enum SideStoreUpdateStatus: Equatable {
    case idle, checking, unpublished, unavailable, current
    case newer(SideStoreRelease)

    var release: SideStoreRelease? {
        if case .newer(let release) = self { return release }
        return nil
    }
}

enum SideStoreUpdates {
    static let preferenceKey = "sidestore.showUpdates"
    static let sourceURL = URL(string: "https://kvekk.no/ios/source.json")!
    static let setupURL = URL(string: "https://kvekk.no/ios/")!
    static let maximumSize = 64 * 1024
    static let interval: TimeInterval = 12 * 60 * 60
    private static let cacheKey = "sidestore.source.v1"

    private struct Source: Decodable {
        let identifier, sourceURL: String
        let apps: [App]
        struct App: Decodable {
            let name, bundleIdentifier: String
            let marketplaceID: String?
            let versions: [Version]
        }
        struct Version: Decodable {
            let version, date, localizedDescription, minOSVersion, sha256, downloadURL: String
            let buildVersion: String?
            let draft, prerelease, beta: Bool?
            let size: Int
        }
    }

    private static func components(_ version: String) -> [Int]? {
        let parts = version.split(separator: ".", omittingEmptySubsequences: false)
        let numbers = parts.compactMap { Int($0) }
        guard numbers.count == 3, numbers.allSatisfy({ $0 >= 0 }),
              numbers.map({ String($0) }).joined(separator: ".") == version else { return nil }
        return numbers
    }

    static func status(data: Data?, installed: String, now: Date) -> SideStoreUpdateStatus {
        guard let data else { return .unpublished }
        guard data.count <= maximumSize, let source = try? JSONDecoder().decode(Source.self, from: data),
              source.identifier == "no.kvekk.sidestore", source.sourceURL == sourceURL.absoluteString,
              source.apps.count == 1, let app = source.apps.first, app.name == "Kvekk",
              app.bundleIdentifier == "app.mybooks.ios", app.marketplaceID == nil,
              app.versions.count == 1, let item = app.versions.first, item.buildVersion == nil,
              item.draft != true, item.prerelease != true, item.beta != true,
              let latest = components(item.version), let current = components(installed),
              item.minOSVersion == "26.0", item.size > 0,
              item.sha256.count == 64, item.sha256.allSatisfy({ "0123456789abcdef".contains($0) }),
              let date = ISO8601DateFormatter().date(from: item.date), date <= now,
              item.localizedDescription.utf8.count <= 4096 else { return .unavailable }

        let notes = item.localizedDescription.trimmingCharacters(in: .whitespacesAndNewlines)
        let prefix = "https://github.com/nixolas1/kvekk-audiobook-library-releases/releases/download/ios-v\(item.version)/Kvekk-iOS-\(item.version)-"
        guard !notes.isEmpty, item.downloadURL.hasPrefix(prefix), item.downloadURL.hasSuffix(".ipa"),
              let build = Int(item.downloadURL.dropFirst(prefix.count).dropLast(4)), build > 0,
              item.downloadURL == "\(prefix)\(build).ipa" else { return .unavailable }
        guard current.lexicographicallyPrecedes(latest) else { return .current }
        return .newer(SideStoreRelease(version: item.version, notes: notes))
    }

    /// Manual checks always bypass the automatic interval, even when notices are disabled.
    @MainActor static func check(manual: Bool, enabled: Bool, active: Bool, defaults: UserDefaults,
                                 channel: SideStoreChannel = .current,
                                 installed: String = Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "",
                                 now: Date = Date(), load: () async throws -> Data? = fetch) async -> SideStoreUpdateStatus {
        guard active, manual || enabled, channel != .disabled, !Task.isCancelled else { return .idle }
        #if DEBUG
        if case .fixture(let fixture) = channel {
            return status(data: fixture.source(installed: installed), installed: installed, now: now)
        }
        #endif
        if !manual, let cache = defaults.dictionary(forKey: cacheKey), let checked = cache["date"] as? Date,
           (0..<interval).contains(now.timeIntervalSince(checked)) {
            if cache["failed"] as? Bool == true { return .unavailable }
            return status(data: cache["data"] as? Data, installed: installed, now: now)
        }
        var cache: [String: Any] = ["date": now]
        let result: SideStoreUpdateStatus
        do {
            let data = try await load()
            result = status(data: data, installed: installed, now: now)
            if result != .unavailable { cache["data"] = data }
        } catch {
            result = .unavailable
        }
        guard !Task.isCancelled else { return .idle }
        if result == .unavailable { cache["failed"] = true }
        defaults.set(cache, forKey: cacheKey)
        return result
    }

    private final class NoRedirects: NSObject, URLSessionTaskDelegate, @unchecked Sendable {
        func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                        newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
            completionHandler(nil)
        }
    }

    private static func fetch() async throws -> Data? {
        let config = URLSessionConfiguration.ephemeral
        config.httpShouldSetCookies = false
        config.httpCookieStorage = nil
        config.urlCredentialStorage = nil
        config.urlCache = nil
        config.requestCachePolicy = .reloadIgnoringLocalCacheData
        config.timeoutIntervalForRequest = 10
        config.timeoutIntervalForResource = 15
        let session = URLSession(configuration: config, delegate: NoRedirects(), delegateQueue: nil)
        defer { session.invalidateAndCancel() }
        var request = URLRequest(url: sourceURL)
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        let (bytes, response) = try await session.bytes(for: request)
        guard let http = response as? HTTPURLResponse, http.url == sourceURL else { throw URLError(.badServerResponse) }
        if http.statusCode == 404 || http.statusCode == 410 { return nil }
        guard http.statusCode == 200, http.mimeType == "application/json",
              http.expectedContentLength <= maximumSize else { throw URLError(.badServerResponse) }
        var data = Data()
        for try await byte in bytes {
            guard data.count < maximumSize else { throw URLError(.dataLengthExceedsMaximum) }
            data.append(byte)
        }
        return data
    }
}

#if DEBUG
extension SideStoreChannel.Fixture {
    func source(installed: String) -> Data? {
        if self == .unavailable { return nil }
        let version = self == .current ? installed : "9.9.9"
        let notes = "Choose the recording you prefer before adding it to your library. Your place is easier to find when you return to a long chapter, and you can review saved bookmarks from the player."
        let item: [String: Any] = [
            "version": version, "date": "2025-01-01T00:00:00Z", "localizedDescription": notes,
            "minOSVersion": "26.0", "sha256": String(repeating: "a", count: 64), "size": 123,
            "downloadURL": "https://github.com/nixolas1/kvekk-audiobook-library-releases/releases/download/ios-v\(version)/Kvekk-iOS-\(version)-1.ipa"
        ]
        let app: [String: Any] = ["name": "Kvekk", "bundleIdentifier": "app.mybooks.ios", "versions": [item]]
        let source: [String: Any] = ["identifier": "no.kvekk.sidestore", "sourceURL": SideStoreUpdates.sourceURL.absoluteString, "apps": [app]]
        return try? JSONSerialization.data(withJSONObject: source)
    }
}
#endif
