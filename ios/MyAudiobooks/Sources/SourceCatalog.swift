import Foundation
import Observation
import SharedCore

@MainActor @Observable final class SourceCatalog {
    let registry: SourceRegistry
    var savedCatalogURLs: [String] {
        get { defaults.stringArray(forKey: "sources.catalogs.v1") ?? [] }
        set { defaults.set(Array(newValue.prefix(20)), forKey: "sources.catalogs.v1") }
    }
    var packages: [SourcePackage] {
        let registered = registry.packages
        let ids = Set(registered.map(\.id))
        return registered + nativePackages.filter { !ids.contains($0.id) }
    }
    private let nativePackages: [SourcePackage]
    private let includesNative: Bool
    private var selectedLibby: LibbyLibrary
    private var selectedAudibleMarket: String?
    var loadErrors: [String] { registry.errors }
    private let defaults: UserDefaults
    private let lookupTimeout: TimeInterval
    private let client: SourceClient
    private let accountService: HTMLSourceAccountService?
    @ObservationIgnored private var searchTask: Task<Void, Never>?
    private var generation = UUID()
    @ObservationIgnored private var projectionTask: Task<Void, Never>?
    private var projectionGeneration = UUID()
    private(set) var groups: [SourceGroup] = []
    private var lastSourceID: String?
    private var browsing = false
    @ObservationIgnored private var settingsObserver: NSObjectProtocol?
    @ObservationIgnored private var registryObserver: NSObjectProtocol?
    private(set) var books: [SourceBook] = []
    private(set) var errors: [String: String] = [:]
    struct SearchTerminalEvent: Equatable { let id: UUID; let bookCount: Int; let errorCount: Int }
    private(set) var terminalSearch: SearchTerminalEvent?
    private(set) var isLoading = false
    private(set) var completedSourceIDs: Set<String> = []
    private(set) var searchedQuery = ""
    var enabledIDs: Set<String> {
        didSet {
            if oldValue != enabledIDs {
                defaults.set(Array(enabledIDs), forKey: "sources.enabled.v1")
                NotificationCenter.default.post(name: UserDefaults.didChangeNotification, object: defaults)
                if !searchedQuery.isEmpty { startSearch(searchedQuery, sourceID: lastSourceID, browse: browsing) } else { cancel() }
            }
        }
    }

    init(bundle: Bundle = .main, packages: [SourcePackage]? = nil, client: SourceClient = SourceClient(), defaults: UserDefaults = .standard, registry: SourceRegistry? = nil, accountService: HTMLSourceAccountService? = nil, includesNative: Bool? = nil, persistInitialSettings: Bool = true, lookupTimeout: TimeInterval = 20) {
        self.lookupTimeout = min(120, max(0.001, lookupTimeout.isFinite ? lookupTimeout : 20))
        self.defaults = defaults; self.client = client; self.accountService = accountService
        let includeNative = includesNative ?? (packages == nil)
        self.includesNative = includeNative
        self.nativePackages = includeNative ? [try? AudibleCatalogClient.audiobookDBPackage(), try? AudibleCatalog.package()].compactMap { $0 } : []
        self.selectedLibby = LibbyLibrary.selected(in: defaults); self.selectedAudibleMarket = defaults.string(forKey: "audible.market.v1")
        let selectedRegistry = registry ?? SourceRegistry(bundle: bundle, defaults: defaults, packages: packages)
        self.registry = selectedRegistry
        // Build the initial snapshot in locals: reading/mutating an observable property
        // during SwiftUI child construction can register a dependency on a discarded session.
        let storedIDs = defaults.stringArray(forKey: "sources.enabled.v1")
        var initialIDs = Set(storedIDs ?? selectedRegistry.initialSourceIDs.sorted()).subtracting(SourceRegistry.retiredSourceIDs)
        let introduceAudible = self.includesNative && !defaults.bool(forKey: "sources.audible-introduced.v1")
        let introduceDatabase = self.includesNative && !defaults.bool(forKey: "sources.audiobookdb.seeded")
        if storedIDs == nil && introduceAudible && !defaults.bool(forKey: "sources.audible-catalog.seeded") { initialIDs.insert(AudibleCatalog.sourceID) }
        if initialIDs.remove("audible.catalog") != nil { initialIDs.insert(AudibleCatalog.sourceID) }
        if storedIDs == nil && introduceDatabase && !defaults.bool(forKey: "sources.audible-catalog.seeded") { initialIDs.insert("audiobookdb") }
        let introduceLibriVox = self.includesNative && selectedRegistry.packages.contains { $0.id == "org.librivox.official" } && !defaults.bool(forKey: "sources.librivox-official.seeded")
        if storedIDs == nil && introduceLibriVox { initialIDs.insert("org.librivox.official") }
        self.enabledIDs = initialIDs
        if persistInitialSettings {
            if storedIDs == nil || Set(storedIDs ?? []) != initialIDs { defaults.set(initialIDs.sorted(), forKey: "sources.enabled.v1") }
            if introduceAudible { defaults.set(true, forKey: "sources.audible-introduced.v1") }
            if introduceDatabase { defaults.set(true, forKey: "sources.audiobookdb.seeded") }
            if introduceLibriVox { defaults.set(true, forKey: "sources.librivox-official.seeded") }
        }
        self.settingsObserver = NotificationCenter.default.addObserver(forName: UserDefaults.didChangeNotification, object: defaults, queue: .main) { [weak self] _ in
            Task { @MainActor [weak self] in
                guard let self else { return }
                let library = LibbyLibrary.selected(in: self.defaults), market = self.defaults.string(forKey: "audible.market.v1")
                if library != self.selectedLibby || market != self.selectedAudibleMarket {
                    self.selectedLibby = library; self.selectedAudibleMarket = market
                    if !self.searchedQuery.isEmpty { self.search(self.searchedQuery, sourceID: self.lastSourceID) }
                }
                let current = Set((self.defaults.stringArray(forKey: "sources.enabled.v1") ?? self.packages.map(\.id)).map { $0 == "audible.catalog" ? AudibleCatalog.sourceID : $0 })
                if current != self.enabledIDs { self.enabledIDs = current }
            }
        }
        self.registryObserver = NotificationCenter.default.addObserver(forName: SourceRegistry.changed, object: self.registry, queue: .main) { [weak self] _ in
            Task { @MainActor [weak self] in
                guard let self else { return }
                if !self.searchedQuery.isEmpty { self.startSearch(self.searchedQuery, sourceID: self.lastSourceID, browse: self.browsing) } else { self.clear() }
            }
        }
    }
    deinit {
        searchTask?.cancel(); projectionTask?.cancel()
        if let settingsObserver { NotificationCenter.default.removeObserver(settingsObserver) }
        if let registryObserver { NotificationCenter.default.removeObserver(registryObserver) }
    }
    func makeSession() -> SourceCatalog { SourceCatalog(client: client, defaults: defaults, registry: registry, accountService: accountService, includesNative: includesNative, persistInitialSettings: false, lookupTimeout: lookupTimeout) }
    func install(_ preview: SourceInstallPreview) throws {
        let checked = try registry.validateInstall(preview)
        if let old = package(checked.id),
           (try? HTMLSourceAccountConfiguration(package: old).fingerprint) != (try? HTMLSourceAccountConfiguration(package: checked).fingerprint) {
            try accountService?.logout(sourceID: old.id)
        }
        try registry.install(preview); setEnabled(checked.id, true)
    }
    func remove(_ id: String) throws { guard !isBuiltIn(id) else { throw SourceError.invalid("This catalog is built in. Disable it instead.") }; try accountService?.logout(sourceID: id); setEnabled(id, false); registry.remove(id) }
    var enabledPackages: [SourcePackage] { packages.filter { enabledIDs.contains($0.id) } }
    func isBuiltIn(_ id: String) -> Bool { package(id)?.isNativeDeclaration == true }
    func package(_ id: String) -> SourcePackage? { packages.first { $0.id == (id == "audible.catalog" ? AudibleCatalog.sourceID : id) } }
    func setEnabled(_ id: String, _ enabled: Bool) { guard !SourceRegistry.retiredSourceIDs.contains(id) else { return }; if enabled { enabledIDs.insert(id) } else { enabledIDs.remove(id) } }
    func cancel() { terminalSearch = nil; generation = UUID(); searchTask?.cancel(); searchTask = nil; projectionGeneration = UUID(); projectionTask?.cancel(); projectionTask = nil; isLoading = false }
    func clear() { cancel(); books = []; groups = []; errors = [:]; completedSourceIDs = []; searchedQuery = "" }
    func search(_ rawQuery: String, sourceID: String? = nil) { startSearch(rawQuery, sourceID: sourceID, browse: false) }
    func browse(_ topic: String, sourceID: String? = nil) { startSearch(topic, sourceID: sourceID, browse: true) }
    private func startSearch(_ rawQuery: String, sourceID: String?, browse: Bool) {
        cancel(); let query = rawQuery.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !query.isEmpty else { clear(); return }
        lastSourceID = sourceID; browsing = browse
        let token = generation
        books = []; groups = []; errors = [:]; completedSourceIDs = []; isLoading = registry.isLoading || !enabledPackages.isEmpty; searchedQuery = query
        let client = self.client
        let library = selectedLibby
        let deadline = ProcessInfo.processInfo.systemUptime + max(0.001, lookupTimeout)
        searchTask = Task {
            await registry.ready()
            guard token == generation, !Task.isCancelled else { return }
            let selected = enabledPackages.filter { sourceID == nil || $0.id == sourceID }
            var results: [String: [SourceBook]] = [:]
            await withTaskGroup(of: Outcome.self) { group in
                var next = 0
                func addNext() {
                    guard next < selected.count else { return }
                    let package = selected[next]; next += 1
                    group.addTask {
                        do {
                            let found = try await SourceOperationDeadline.run(seconds: max(0.001, deadline - ProcessInfo.processInfo.systemUptime)) {
                                if browse { return try await client.browse(query, package: package) }
                                return try await (LibbyCatalogAdapter.applies(package) ? LibbyCatalogAdapter.search(query, package: package, client: client, library: library) : client.search(query, package: package))
                            }
                            return .success(package.id, found)
                        }
                        catch is CancellationError { return .failure(package.id, "This source lookup was cancelled. Try again.") }
                        catch { return .failure(package.id, error.localizedDescription) }
                    }
                }
                for _ in 0..<min(4, selected.count) { addNext() }
                for await outcome in group {
                    guard token == generation, !Task.isCancelled else { group.cancelAll(); return }
                    switch outcome {
                    case .success(let id, let found):
                        completedSourceIDs.insert(id)
                        if browse { results[id] = found; books = selected.flatMap { results[$0.id] ?? [] } }
                        else { books += found }
                        refreshGroups()
                    case .failure(let id, let message): completedSourceIDs.insert(id); errors[id] = message
                    case .cancelled: break
                    }
                    addNext()
                }
            }
            await projectionTask?.value
            guard token == generation else { return }
            isLoading = false; searchTask = nil
            terminalSearch = SearchTerminalEvent(id: token, bookCount: books.count, errorCount: errors.count)
        }
    }
    private func refreshGroups() {
        projectionTask?.cancel()
        let token = UUID(); projectionGeneration = token
        let books = self.books, query = searchedQuery, browsing = self.browsing
        let metadata = Set(packages.filter(\.metadataOnly).map(\.id))
        projectionTask = Task.detached(priority: .userInitiated) { [weak self] in
            do { try await Task.sleep(for: .milliseconds(30)) } catch { return }
            let groups = SourceCatalogProjection.make(books: books, query: query, metadata: metadata, browsing: browsing)
            guard !Task.isCancelled else { return }
            await MainActor.run {
                guard let self, self.projectionGeneration == token else { return }
                self.groups = groups
                self.projectionTask = nil
            }
        }
    }
    var topicMarketID: String { selectedAudibleMarket ?? AudibleMarket.all[0].id }
    var topicLibrary: LibbyLibrary { selectedLibby }
    func topicReferences(sourceID: String, market: AudibleMarket, force: Bool = false) async throws -> [SourceTopicReference] {
        await registry.ready()
        try Task.checkCancellation()
        guard enabledIDs.contains(sourceID), let source = package(sourceID) else { throw SourceError.unknownSource }
        let library = selectedLibby, marketSnapshot = selectedAudibleMarket
        let result = try await SourceOperationDeadline.run(seconds: lookupTimeout) { try await SourceTopicDirectory.shared.topics(package: source, market: market, library: library, force: force) }
        try Task.checkCancellation()
        guard enabledIDs.contains(sourceID), package(sourceID)?.version == source.version, selectedLibby == library, selectedAudibleMarket == marketSnapshot else { throw SourceError.unknownSource }
        return result
    }
    func topicBooks(_ topic: SourceTopicReference, market: AudibleMarket) async throws -> [SourceBook] {
        await registry.ready()
        try Task.checkCancellation()
        guard enabledIDs.contains(topic.sourceID), let source = package(topic.sourceID) else { throw SourceError.unknownSource }
        let library = selectedLibby, marketSnapshot = selectedAudibleMarket
        let result = try await SourceOperationDeadline.run(seconds: lookupTimeout) { try await SourceTopicDirectory.shared.books(topic: topic, package: source, market: market, library: library) }
        try Task.checkCancellation()
        guard enabledIDs.contains(source.id), package(source.id)?.version == source.version, selectedLibby == library, selectedAudibleMarket == marketSnapshot else { throw SourceError.unknownSource }
        return result
    }
    func browseBooks(_ topic: String, sourceID: String) async throws -> [SourceBook] {
        await registry.ready()
        try Task.checkCancellation()
        guard enabledIDs.contains(sourceID), let source = package(sourceID) else { throw SourceError.unknownSource }
        let books = try await client.browse(topic, package: source)
        try Task.checkCancellation()
        guard enabledIDs.contains(sourceID), package(sourceID)?.version == source.version else { throw SourceError.unknownSource }
        return books
    }
    func searchBooks(_ query: String, sourceID: String) async throws -> [SourceBook] {
        await registry.ready()
        try Task.checkCancellation()
        guard enabledIDs.contains(sourceID), let source = package(sourceID) else { throw SourceError.unknownSource }
        let client = self.client, library = selectedLibby
        let books = try await SourceOperationDeadline.run(seconds: lookupTimeout) {
            try await (LibbyCatalogAdapter.applies(source) ? LibbyCatalogAdapter.search(query, package: source, client: client, library: library) : client.search(query, package: source))
        }
        try Task.checkCancellation()
        guard enabledIDs.contains(sourceID), package(sourceID)?.version == source.version else { throw SourceError.unknownSource }
        return books
    }
    func newAudioByAuthor(_ author: String) async throws -> [SourceBook] {
        guard enabledIDs.contains(AudibleCatalog.sourceID), package(AudibleCatalog.sourceID) != nil else { throw SourceError.unknownSource }
        let client = self.client
        let books = try await SourceOperationDeadline.run(seconds: lookupTimeout) { try await client.newAudioByAuthor(author) }
        try Task.checkCancellation()
        guard enabledIDs.contains(AudibleCatalog.sourceID), package(AudibleCatalog.sourceID) != nil else { throw SourceError.unknownSource }
        return books
    }
    func details(_ book: SourceBook) async throws -> SourceBook {
        await registry.ready()
        try Task.checkCancellation()
        guard let package = package(book.sourceID) else { throw SourceError.unknownSource }
        if LibbyCatalogAdapter.applies(package) { return book }
        if !package.supportsDetails, package.canDownload, package.raw["acquisition"].object.isEmpty, book.audioURL == nil {
            let client = self.client
            let refreshed = try await SourceOperationDeadline.run(seconds: lookupTimeout) { try await client.search(book.title, package: package) }
            try Task.checkCancellation()
            guard self.package(book.sourceID)?.version == package.version else { throw SourceError.unknownSource }
            guard let exact = refreshed.first(where: { $0.bookID == book.bookID && $0.sourceID == book.sourceID }) else { throw SourceError.invalid("This recording is no longer returned by its source. Your library was kept.") }
            return exact
        }
        let client = self.client
        let result = try await SourceOperationDeadline.run(seconds: lookupTimeout) { try await client.details(book, package: package) }
        try Task.checkCancellation()
        guard self.package(book.sourceID)?.version == package.version else { throw SourceError.unknownSource }
        return result
    }
    func resolve(_ book: SourceBook) async throws -> SourceAcquisition {
        await registry.ready()
        try Task.checkCancellation()
        guard let package = package(book.sourceID) else { throw SourceError.unknownSource }
        if LibbyCatalogAdapter.applies(package) { return try LibbyCatalogAdapter.resolve(book) }
        let client = self.client
        let result = try await SourceOperationDeadline.run(seconds: lookupTimeout) { try await client.resolve(book, package: package) }
        try Task.checkCancellation()
        guard self.package(book.sourceID)?.version == package.version else { throw SourceError.unknownSource }
        return result
    }
    private enum Outcome: Sendable { case success(String, [SourceBook]), failure(String, String), cancelled }
}
