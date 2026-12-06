import Foundation
import Observation
import CryptoKit

@MainActor @Observable final class SeriesPicksStore {
    private let defaults: UserDefaults
    private let cacheURL: URL
    private let legacyCacheURL: URL?
    private let transport: any SourceTransport
    private(set) var engine: SeriesPicksEngine?
    private(set) var ranks: [String: Int] = [:]
    private(set) var isLoading = false
    private(set) var errorMessage: String?
    init(defaults: UserDefaults, cacheURL: URL? = nil, legacyCacheURL: URL? = nil,
         transport: any SourceTransport = URLSessionSourceTransport(maximumBytes: LootTableImport.maximumBytes)) {
        self.defaults = defaults
        self.legacyCacheURL = legacyCacheURL
        self.cacheURL = cacheURL ?? URL.applicationSupportDirectory.appending(path: "series-picks-\(LootTableImport.version).json")
        self.transport = transport
    }
    /// Opening the screen only reads the cache. The listener must explicitly request download.
    func load(download: Bool = false) async {
        guard !isLoading else { return }
        if engine != nil { return }
        isLoading = true; errorMessage = nil
        defer { isLoading = false }
        let cacheURL = self.cacheURL, transport = self.transport, legacyCacheURL = self.legacyCacheURL
        do {
            let worker = Task.detached(priority: .utility) { () throws -> SeriesPicksEngine? in
                if let size = try? cacheURL.resourceValues(forKeys: [.fileSizeKey]).fileSize, size <= LootTableImport.maximumBytes,
                   let bytes = try? Data(contentsOf: cacheURL), bytes.count <= LootTableImport.maximumBytes,
                   let catalog = try? JSONDecoder().decode(SeriesCatalog.self, from: bytes), Self.valid(catalog) {
                    return SeriesPicksEngine(catalog: catalog)
                }
                if let legacyCacheURL,
                   let size = try? legacyCacheURL.resourceValues(forKeys: [.fileSizeKey]).fileSize, size <= LootTableImport.maximumBytes,
                   let bytes = try? Data(contentsOf: legacyCacheURL),
                   SHA256.hash(data: bytes).map({ String(format: "%02x", $0) }).joined() == LootTableImport.sha256 {
                    let catalog = try LootTableImport.parse(bytes)
                    guard Self.valid(catalog) else { throw SourceError.invalid("The saved series catalog is invalid.") }
                    try JSONEncoder().encode(catalog).write(to: cacheURL, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
                    return SeriesPicksEngine(catalog: catalog)
                }
                guard download else { return nil }
                let bytes = try await transport.fetch(LootTableImport.url, hosts: ["raw.githubusercontent.com"])
                try Task.checkCancellation()
                guard bytes.count <= LootTableImport.maximumBytes,
                      SHA256.hash(data: bytes).map({ String(format: "%02x", $0) }).joined() == LootTableImport.sha256 else {
                    throw SourceError.invalid("The series catalog version could not be verified.")
                }
                let catalog = try LootTableImport.parse(bytes)
                guard Self.valid(catalog) else { throw SourceError.invalid("The series catalog is invalid.") }
                let encoded = try JSONEncoder().encode(catalog)
                guard encoded.count <= LootTableImport.maximumBytes else { throw SourceError.tooLarge }
                try Task.checkCancellation()
                try FileManager.default.createDirectory(at: cacheURL.deletingLastPathComponent(), withIntermediateDirectories: true)
                try encoded.write(to: cacheURL, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
                return SeriesPicksEngine(catalog: catalog)
            }
            let loaded = try await withTaskCancellationHandler { try await worker.value } onCancel: { worker.cancel() }
            try Task.checkCancellation()
            engine = loaded
            let saved = defaults.dictionary(forKey: "series-picks.ranks.v1") ?? defaults.dictionary(forKey: "series.picks.tiers.v1") ?? [:]
            ranks = saved.reduce(into: [:]) { result, item in
                if let tier = item.value as? Int, (0...5).contains(tier), loaded?.works[item.key] != nil { result[item.key] = tier }
            }
        } catch is CancellationError { }
        catch { errorMessage = error.localizedDescription }
    }
    func rate(id: String, tier: Int?) throws {
        guard engine?.works[id] != nil, tier.map({ (0...5).contains($0) }) ?? true else { throw SourceError.invalid("Choose a valid series and tier.") }
        var next = ranks
        next[id] = tier
        defaults.set(next, forKey: "series-picks.ranks.v1")
        ranks = next
    }
    nonisolated private static func valid(_ catalog: SeriesCatalog) -> Bool {
        guard catalog.upstreamVersion == LootTableImport.version, !catalog.works.isEmpty, catalog.works.count <= 30_000,
              catalog.lists.count <= 30_000, Set(catalog.works.map(\.id)).count == catalog.works.count else { return false }
        let ids = Set(catalog.works.map(\.id))
        return catalog.works.allSatisfy { !$0.id.isEmpty && !$0.title.isEmpty && ($0.quality?.isFinite ?? true) } &&
            catalog.lists.allSatisfy { $0.allSatisfy { ids.contains($0.key) && (0...30_000).contains($0.value) } }
    }
}
