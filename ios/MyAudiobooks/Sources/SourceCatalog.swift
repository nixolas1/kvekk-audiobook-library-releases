import Foundation
import Observation
import SharedCore

@MainActor @Observable final class SourceCatalog {
    let registry: SourceRegistry
    var savedCatalogURLs: [String] {
        get {
            (defaults.stringArray(forKey: "sources.catalogs.v1") ?? []).filter {
                !NativeSourceProviders.isHiddenHost(URL(string: $0)?.host ?? "")
            }
        }
        set { defaults.set(Array(newValue.prefix(20)), forKey: "sources.catalogs.v1") }
    }
    var packages: [SourcePackage] {
        let registered = registry.packages
        let ids = Set(registered.map(\.id))
        let installed = registered + nativePackages.filter { !ids.contains($0.id) }
        return sourceOrder.sorted(installed, id: { $0.id }, metadata: { $0.metadataOnly })
    }
    private let nativePackages: [SourcePackage]
    private let providers: [String: any NativeSourceProvider]
    private(set) var sourceOrder: SourceOrder
    @ObservationIgnored private var revisions: [String: UUID] = [:]
    private let includesNative: Bool
    private(set) var selectedLibby: [LibbyLibrary]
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
    private(set) var searchSourceID: String?
    private(set) var interruptedSearch = false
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
    private var selection: Set<String>
    var enabledIDs: Set<String> {
        get { selection }
        set {
            let accepted = Self.allowed(newValue, defaults: defaults)
            guard selection != accepted else { return }
            for id in selection.symmetricDifference(accepted) { revisions[id] = UUID() }
            selection = accepted
            defaults.set(accepted.sorted(), forKey: "sources.enabled.v1")
            NotificationCenter.default.post(name: UserDefaults.didChangeNotification, object: defaults)
            refreshAfterSourceChange()
        }
    }

    // A pre-consent release enabled ABB by default. Its presence in an old
    // selection, saved setup draft or installed manifest is not user consent.
    private static func acceptedTerms(_ id: String, defaults: UserDefaults) -> Bool {
        guard NativeSourceProviders.optIn.contains(id) else { return true }
        guard let flag = defaults.object(forKey: "sources.terms." + id + ".v1") as? NSNumber,
              CFGetTypeID(flag) == CFBooleanGetTypeID() else { return false }
        return flag.boolValue
    }
    private static func allowed(_ ids: Set<String>, defaults: UserDefaults) -> Set<String> {
        var result = ids.subtracting(SourceRegistry.retiredSourceIDs)
        if result.remove("audible.catalog") != nil { result.insert(AudibleCatalog.sourceID) }
        return result.filter { !NativeSourceProviders.isHidden($0) && acceptedTerms($0, defaults: defaults) }
    }
    private static func savedSelection(_ defaults: UserDefaults) -> Set<String>? {
        guard defaults.object(forKey: "sources.enabled.v1") != nil else { return nil }
        return Set(defaults.stringArray(forKey: "sources.enabled.v1") ?? [])
    }

    init(bundle: Bundle = .main, packages: [SourcePackage]? = nil, client: SourceClient = SourceClient(), defaults: UserDefaults = .standard, registry: SourceRegistry? = nil, accountService: HTMLSourceAccountService? = nil, includesNative: Bool? = nil, persistInitialSettings: Bool = true, lookupTimeout: TimeInterval = 20, nativeProviders: [any NativeSourceProvider] = []) {
        self.lookupTimeout = min(120, max(0.001, lookupTimeout.isFinite ? lookupTimeout : 20))
        self.defaults = defaults; self.client = client; self.accountService = accountService
        let includeNative = includesNative ?? (packages == nil)
        self.includesNative = includeNative
        var registered = Set<String>()
        let known = nativeProviders.filter { NativeSourceProviders.ids.contains($0.id) && registered.insert($0.id).inserted }
        self.providers = Dictionary(uniqueKeysWithValues: known.map { ($0.id, $0) })
        let standard: [SourcePackage] = includeNative ? [try? AudibleCatalogClient.audiobookDBPackage(), try? AudibleCatalog.package()].compactMap { $0 } : []
        self.nativePackages = standard + known.map { SourcePackage(provider: $0) }
        self.sourceOrder = SourceOrder(defaults.stringArray(forKey: SourceOrder.key) ?? [])
        self.selectedLibby = LibbyLibrary.selectedLibraries(in: defaults); self.selectedAudibleMarket = defaults.string(forKey: "audible.market.v1")
        let selectedRegistry = registry ?? SourceRegistry(bundle: bundle, defaults: defaults, packages: packages)
        self.registry = selectedRegistry
        // Build the initial snapshot in locals: reading/mutating an observable property
        // during SwiftUI child construction can register a dependency on a discarded session.
        let storedIDs = Self.savedSelection(defaults)
        var initialIDs = storedIDs ?? selectedRegistry.initialSourceIDs
        if storedIDs == nil {
            initialIDs.formUnion(known.map(\.id))
            initialIDs.subtract(NativeSourceProviders.optIn)
        }
        let introduceAudible = self.includesNative && !defaults.bool(forKey: "sources.audible-introduced.v1")
        let introduceDatabase = self.includesNative && !defaults.bool(forKey: "sources.audiobookdb.seeded")
        if storedIDs == nil && introduceAudible && !defaults.bool(forKey: "sources.audible-catalog.seeded") { initialIDs.insert(AudibleCatalog.sourceID) }
        if storedIDs == nil && introduceDatabase && !defaults.bool(forKey: "sources.audible-catalog.seeded") { initialIDs.insert("audiobookdb") }
        let introduceLibriVox = self.includesNative && selectedRegistry.packages.contains { $0.id == "org.librivox.official" } && !defaults.bool(forKey: "sources.librivox-official.seeded")
        if storedIDs == nil && introduceLibriVox { initialIDs.insert("org.librivox.official") }
        initialIDs = Self.allowed(initialIDs, defaults: defaults)
        self.selection = initialIDs
        if persistInitialSettings {
            if storedIDs != initialIDs { defaults.set(initialIDs.sorted(), forKey: "sources.enabled.v1") }
            if introduceAudible { defaults.set(true, forKey: "sources.audible-introduced.v1") }
            if introduceDatabase { defaults.set(true, forKey: "sources.audiobookdb.seeded") }
            if introduceLibriVox { defaults.set(true, forKey: "sources.librivox-official.seeded") }
        }
        self.settingsObserver = NotificationCenter.default.addObserver(forName: UserDefaults.didChangeNotification, object: defaults, queue: .main) { [weak self] _ in
            Task { @MainActor [weak self] in
                guard let self else { return }
                let savedOrder = self.defaults.stringArray(forKey: SourceOrder.key) ?? []
                let order = savedOrder == self.sourceOrder.preferred ? self.sourceOrder : SourceOrder(savedOrder)
                if order != self.sourceOrder {
                    self.sourceOrder = order
                    if !self.books.isEmpty { self.refreshGroups() }
                }
                let library = LibbyLibrary.selectedLibraries(in: self.defaults), market = self.defaults.string(forKey: "audible.market.v1")
                if library != self.selectedLibby || market != self.selectedAudibleMarket {
                    self.selectedLibby = library; self.selectedAudibleMarket = market
                    self.refreshAfterSourceChange()
                }
                let saved = Self.savedSelection(self.defaults) ?? self.enabledIDs
                let current = Self.allowed(saved, defaults: self.defaults)
                if current != self.enabledIDs { self.enabledIDs = current }
                else if current != saved { self.defaults.set(current.sorted(), forKey: "sources.enabled.v1") }
            }
        }
        self.registryObserver = NotificationCenter.default.addObserver(forName: SourceRegistry.changed, object: self.registry, queue: .main) { [weak self] _ in
            Task { @MainActor [weak self] in
                guard let self else { return }
                self.refreshAfterSourceChange()
            }
        }
    }
    deinit {
        searchTask?.cancel(); projectionTask?.cancel()
        if let settingsObserver { NotificationCenter.default.removeObserver(settingsObserver) }
        if let registryObserver { NotificationCenter.default.removeObserver(registryObserver) }
    }
    func makeSession() -> SourceCatalog {
        SourceCatalog(client: client, defaults: defaults, registry: registry, accountService: accountService,
                      includesNative: includesNative, persistInitialSettings: false, lookupTimeout: lookupTimeout,
                      nativeProviders: Array(providers.values))
    }
    func provider(_ id: String) -> (any NativeSourceProvider)? { providers[id] }
    func connectDownloads(_ downloads: DownloadStore, store: LibraryStore) {
        for provider in providers.values { provider.connectDownloads(downloads, store: store) }
    }
    func sceneBecameActive() {
        for provider in providers.values where enabledIDs.contains(provider.id) { provider.sceneBecameActive() }
    }
    func moveSources(visible: [String], from indices: IndexSet, to destination: Int) {
        applyOrder(sourceOrder.moved(visible: visible, from: indices, to: destination))
    }
    func resetSourceOrder() { applyOrder(SourceOrder()) }
    private func applyOrder(_ order: SourceOrder) {
        guard order != sourceOrder else { return }
        sourceOrder = order
        defaults.set(order.preferred, forKey: SourceOrder.key)
        NotificationCenter.default.post(name: UserDefaults.didChangeNotification, object: defaults)
        if !books.isEmpty { refreshGroups() }
    }
    func needsTerms(_ id: String) -> Bool {
        !Self.acceptedTerms(id, defaults: defaults)
    }
    func acceptTerms(_ id: String) {
        guard NativeSourceProviders.optIn.contains(id) else { return }
        defaults.set(true, forKey: "sources.terms." + id + ".v1")
    }
    func install(_ preview: SourceInstallPreview) throws {
        let checked = try registry.validateInstall(preview)
        let isNew = package(checked.id) == nil
        if let old = package(checked.id),
           (try? HTMLSourceAccountConfiguration(package: old).fingerprint) != (try? HTMLSourceAccountConfiguration(package: checked).fingerprint) {
            try accountService?.logout(sourceID: old.id)
        }
        try registry.install(preview)
        // Updates preserve a deliberate off state. Opt-in sources require
        // their own switch, even after a prior uninstall and accepted terms.
        if isNew && !NativeSourceProviders.optIn.contains(checked.id) { setEnabled(checked.id, true) }
    }
    func remove(_ id: String) throws {
        guard !NativeSourceProviders.isHidden(id) else { throw SourceError.unknownSource }
        guard !isBuiltIn(id) else { throw SourceError.invalid("This catalog is built in. Disable it instead.") }
        try accountService?.logout(sourceID: id)
        setEnabled(id, false)
        registry.remove(id)
    }
    /// Only the search picker can include peer-only sources. Personal discovery,
    /// enrichment and automatic recording comparisons all use enabledPackages.
    var searchPackages: [SourcePackage] { packages.filter { enabledIDs.contains($0.id) } }
    var enabledPackages: [SourcePackage] { searchPackages.filter { !NativeSourceProviders.explicitSearchOnly.contains($0.id) } }
    func isBuiltIn(_ id: String) -> Bool { package(id)?.isNativeDeclaration == true }
    func package(_ id: String) -> SourcePackage? {
        let key = id == "audible.catalog" ? AudibleCatalog.sourceID : id
        return registry.packages.first { $0.id == key } ?? nativePackages.first { $0.id == key }
    }
    func setEnabled(_ id: String, _ enabled: Bool) {
        guard !NativeSourceProviders.isHidden(id), !SourceRegistry.retiredSourceIDs.contains(id), !enabled || !needsTerms(id) else { return }
        if enabled { enabledIDs.insert(id) } else { enabledIDs.remove(id) }
    }
    func cancel() {
        if isLoading { interruptedSearch = true }
        terminalSearch = nil; generation = UUID(); searchTask?.cancel(); searchTask = nil
        projectionGeneration = UUID(); projectionTask?.cancel(); projectionTask = nil
        isLoading = false
    }
    func clear() {
        cancel()
        books = []; groups = []; errors = [:]; completedSourceIDs = []; searchedQuery = ""; interruptedSearch = false
    }
    /// Only a deliberate picker change can repeat a previously submitted
    /// catalog query. Drafts, topics and peer searches need a new submission.
    func chooseSearchSource(_ id: String?, resubmitting query: String? = nil) {
        guard searchSourceID != id, id.map({ enabledIDs.contains($0) }) ?? true else { return }
        let explicit = NativeSourceProviders.explicitSearchOnly
        let previous = searchedQuery
        let repeatSearch = !browsing && !previous.isEmpty && query == previous &&
            !explicit.contains(searchSourceID ?? "") && !explicit.contains(id ?? "")
        clear()
        searchSourceID = id
        if repeatSearch { search(previous, sourceID: id) }
    }
    func resumeInterruptedSearch(_ query: String) {
        guard interruptedSearch, searchedQuery == query.trimmingCharacters(in: .whitespacesAndNewlines),
              !NativeSourceProviders.explicitSearchOnly.contains(searchSourceID ?? "") else { return }
        startSearch(searchedQuery, sourceID: searchSourceID, browse: browsing)
    }
    private func refreshAfterSourceChange() {
        // A peer search is permission for one submission only. Invalidate
        // pending work and results even if the provider is already back on.
        if let id = searchSourceID, !enabledIDs.contains(id) {
            searchSourceID = nil
            clear()
            return
        }
        guard !searchedQuery.isEmpty, !NativeSourceProviders.explicitSearchOnly.contains(searchSourceID ?? "") else {
            clear()
            return
        }
        startSearch(searchedQuery, sourceID: searchSourceID, browse: browsing)
    }
    func search(_ rawQuery: String, sourceID: String? = nil) { startSearch(rawQuery, sourceID: sourceID, browse: false) }
    func browse(_ topic: String, sourceID: String? = nil) { startSearch(topic, sourceID: sourceID, browse: true) }
    private func startSearch(_ rawQuery: String, sourceID: String?, browse: Bool) {
        if let sourceID, NativeSourceProviders.isHidden(sourceID) {
            searchSourceID = nil
            clear()
            return
        }
        cancel(); let query = rawQuery.trimmingCharacters(in: .whitespacesAndNewlines)
        searchSourceID = sourceID; browsing = browse; interruptedSearch = false
        guard !query.isEmpty else { clear(); return }
        let token = generation
        books = []; groups = []; errors = [:]; completedSourceIDs = []; isLoading = registry.isLoading || !searchPackages.isEmpty; searchedQuery = query
        let client = self.client
        let providers = self.providers
        let library = selectedLibby
        let deadline = ProcessInfo.processInfo.systemUptime + max(0.001, lookupTimeout)
        searchTask = Task {
            await registry.ready()
            guard token == generation, !Task.isCancelled else { return }
            let selected = sourceID == nil ? enabledPackages : searchPackages.filter { $0.id == sourceID }
            var results: [String: [SourceBook]] = [:]
            await withTaskGroup(of: Outcome.self) { group in
                var next = 0
                func addNext() {
                    guard next < selected.count else { return }
                    let package = selected[next]; next += 1
                    group.addTask {
                        do {
                            let found = try await SourceOperationDeadline.run(seconds: max(0.001, deadline - ProcessInfo.processInfo.systemUptime)) {
                                if let provider = providers[package.id] {
                                    return try await Self.nativeBooks(query, package: package, provider: provider, browse: browse)
                                }
                                if browse && !LibbyCatalogAdapter.applies(package) { return try await client.browse(query, package: package) }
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
        let books = self.books, query = searchedQuery, browsing = self.browsing, order = sourceOrder
        let metadata = Set(packages.filter(\.metadataOnly).map(\.id))
        projectionTask = Task.detached(priority: .userInitiated) { [weak self] in
            do { try await Task.sleep(for: .milliseconds(30)) } catch { return }
            let groups = SourceCatalogProjection.make(books: books, query: query, metadata: metadata, browsing: browsing, order: order)
            guard !Task.isCancelled else { return }
            await MainActor.run { [weak self] in
                guard let self, self.projectionGeneration == token else { return }
                self.groups = groups
                self.projectionTask = nil
            }
        }
    }
    var topicMarketID: String { selectedAudibleMarket ?? AudibleMarket.all[0].id }
    var topicLibrary: LibbyLibrary { selectedLibby.first ?? .deichman }
    nonisolated private static func nativeBooks(_ query: String, package: SourcePackage, provider: any NativeSourceProvider, browse: Bool) async throws -> [SourceBook] {
        let found = try await (browse ? provider.browse(query) : provider.search(query))
        try Task.checkCancellation()
        guard found.allSatisfy({ $0.sourceID == package.id && !$0.bookID.isEmpty }) else {
            throw SourceError.invalid("The source returned a recording with an unexpected identity.")
        }
        return found
    }
    func topicReferences(sourceID: String, market: AudibleMarket, force: Bool = false) async throws -> [SourceTopicReference] {
        await registry.ready()
        try Task.checkCancellation()
        guard enabledIDs.contains(sourceID), let source = package(sourceID) else { throw SourceError.unknownSource }
        #if DEBUG
        if SourceFixturePolicy.isolatedSources {
            let topic = FixtureSourceTransport.classics
            return topic.sourceID == sourceID ? [topic] : []
        }
        #endif
        let library = selectedLibby, marketSnapshot = selectedAudibleMarket
        let native = providers[sourceID], revision = revisions[sourceID]
        let result = try await SourceOperationDeadline.run(seconds: lookupTimeout) {
            if let native { return try await native.topics(force: force) }
            return try await SourceTopicDirectory.shared.topics(package: source, market: market, library: library, force: force)
        }
        try Task.checkCancellation()
        guard revisions[sourceID] == revision, enabledIDs.contains(sourceID), package(sourceID)?.version == source.version, selectedLibby == library, selectedAudibleMarket == marketSnapshot, result.allSatisfy({ $0.sourceID == sourceID }) else { throw SourceError.unknownSource }
        return result
    }
    func topicBooks(_ topic: SourceTopicReference, market: AudibleMarket) async throws -> [SourceBook] {
        await registry.ready()
        try Task.checkCancellation()
        guard enabledIDs.contains(topic.sourceID), let source = package(topic.sourceID) else { throw SourceError.unknownSource }
        #if DEBUG
        if SourceFixturePolicy.isolatedSources {
            guard topic == FixtureSourceTransport.classics else { throw SourceError.unknownSource }
            return try await client.search(topic.label, package: source)
        }
        #endif
        let library = selectedLibby, marketSnapshot = selectedAudibleMarket
        let native = providers[source.id], revision = revisions[source.id]
        let result = try await SourceOperationDeadline.run(seconds: lookupTimeout) {
            if let native { return try await native.books(topic: topic) }
            return try await SourceTopicDirectory.shared.books(topic: topic, package: source, market: market, library: library)
        }
        try Task.checkCancellation()
        guard revisions[source.id] == revision, enabledIDs.contains(source.id), package(source.id)?.version == source.version, selectedLibby == library, selectedAudibleMarket == marketSnapshot, result.allSatisfy({ $0.sourceID == source.id }) else { throw SourceError.unknownSource }
        return result
    }
    func browseBooks(_ topic: String, sourceID: String) async throws -> [SourceBook] {
        await registry.ready()
        try Task.checkCancellation()
        guard enabledIDs.contains(sourceID), let source = package(sourceID) else { throw SourceError.unknownSource }
        let client = self.client, native = providers[sourceID], revision = revisions[sourceID], library = selectedLibby
        let books = try await SourceOperationDeadline.run(seconds: lookupTimeout) {
            if let native { return try await Self.nativeBooks(topic, package: source, provider: native, browse: true) }
            if LibbyCatalogAdapter.applies(source) {
                return try await LibbyCatalogAdapter.search(topic, package: source, client: client, library: library)
            }
            return try await client.browse(topic, package: source)
        }
        try Task.checkCancellation()
        guard revisions[sourceID] == revision, enabledIDs.contains(sourceID), package(sourceID)?.version == source.version,
              !LibbyCatalogAdapter.applies(source) || selectedLibby == library else { throw SourceError.unknownSource }
        return books
    }
    func searchBooks(_ query: String, sourceID: String) async throws -> [SourceBook] {
        await registry.ready()
        try Task.checkCancellation()
        guard enabledIDs.contains(sourceID), let source = package(sourceID) else { throw SourceError.unknownSource }
        let client = self.client, library = selectedLibby, native = providers[sourceID], revision = revisions[sourceID]
        let books = try await SourceOperationDeadline.run(seconds: lookupTimeout) {
            if let native { return try await Self.nativeBooks(query, package: source, provider: native, browse: false) }
            return try await (LibbyCatalogAdapter.applies(source) ? LibbyCatalogAdapter.search(query, package: source, client: client, library: library) : client.search(query, package: source))
        }
        try Task.checkCancellation()
        guard revisions[sourceID] == revision, enabledIDs.contains(sourceID), package(sourceID)?.version == source.version,
              !LibbyCatalogAdapter.applies(source) || selectedLibby == library else { throw SourceError.unknownSource }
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
        guard !needsTerms(book.sourceID), let package = package(book.sourceID) else { throw SourceError.unknownSource }
        if let provider = providers[book.sourceID] {
            guard enabledIDs.contains(book.sourceID) else { throw SourceError.unknownSource }
            let revision = revisions[book.sourceID]
            let detail = try await SourceOperationDeadline.run(seconds: lookupTimeout) { try await provider.details(book) }
            try Task.checkCancellation()
            guard revisions[book.sourceID] == revision, detail.sourceID == book.sourceID, detail.bookID == book.bookID else { throw SourceError.unknownSource }
            return detail
        }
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
        guard !needsTerms(book.sourceID), let package = package(book.sourceID) else { throw SourceError.unknownSource }
        if let provider = providers[book.sourceID] {
            guard enabledIDs.contains(book.sourceID) else { throw SourceError.unknownSource }
            let revision = revisions[book.sourceID]
            let result = try await SourceOperationDeadline.run(seconds: lookupTimeout) { try await provider.resolve(book) }
            try Task.checkCancellation()
            guard revisions[book.sourceID] == revision else { throw SourceError.unknownSource }
            return result
        }
        if LibbyCatalogAdapter.applies(package) { return try LibbyCatalogAdapter.resolve(book) }
        let client = self.client
        let result = try await SourceOperationDeadline.run(seconds: lookupTimeout) { try await client.resolve(book, package: package) }
        try Task.checkCancellation()
        guard self.package(book.sourceID)?.version == package.version else { throw SourceError.unknownSource }
        return result
    }
    private enum Outcome: Sendable { case success(String, [SourceBook]), failure(String, String), cancelled }
}
