import SwiftUI
import SwiftData
import SharedCore

struct CatalogSearchView: View {
    @Bindable var catalog: SourceCatalog
    @Bindable var store: LibraryStore
    @Bindable var player: PlaybackService
    @Binding var showPlayer: Bool
    @Binding var query: String
    var browseTopic: String? = nil
    var embedded: Bool = false
    var focusedSourceID: String? = nil
    @Environment(\.listenerOpenBook) private var openBook
    @Environment(\.listenerOpenPlayer) private var rootOpenPlayer
    @Environment(LanguagePreferences.self) private var languages
    @State private var revealLanguages = false
    @State private var terminalAnnouncements = TerminalAccessibilityAnnouncer()
    @State private var searchVisible = false
    @State private var selectedGroup: SourceGroup?
    @State private var playAfterGroup = false
    @Environment(\.dismiss) private var dismiss
    @Environment(\.listenerPalette) private var palette
    @State private var appliedFocus = false
    @State private var managingSources = false
    private var sourceID: String { catalog.searchSourceID ?? "all" }
    @AppStorage("source.search.sort") private var sort = "best"
    @State private var results = CatalogSearchDisplayProjection(localIDs: [], groups: [])
    @State private var classified: [SearchAvailabilityGroup] = []
    @State private var availableLocalIDs = Set<String>()
    @Environment(DownloadStore.self) private var searchDownloads
    @Environment(\.audiobookshelf) private var audiobookshelf
    @Environment(AudibleAccountService.self) private var accounts
    @Environment(\.listenerPreferences) private var preferences
    private var audioKey: String {
        let files = store.books.map { book in [book.id, book.audioDirectory ?? "", book.tracks.map(\.filename).joined(separator: "|")].joined(separator: "|") }.joined(separator: "|")
        return files + String(store.isImporting) + searchDownloads.jobs.filter { $0.state == .ready }.map(\.id).joined(separator: "|")
    }
    private var displayKey: String {
        let ready = searchDownloads.jobs.filter { $0.state == .ready }.map(\.id).joined(separator: "|")
        let providers = catalog.searchPackages.map(\.id).joined(separator: "|")
        let owned = accounts.library.map(\.id).joined(separator: "|")
        let groups = catalog.groups.map { group in
            group.id + group.offers.map { $0.id + $0.title + $0.author + ($0.series ?? "") + ($0.language ?? "") }.joined(separator: "|")
        }.joined(separator: "|")
        let saved = store.books.map { book in
            [book.id, book.title, book.author, book.series ?? "", book.sourceID ?? "", book.sourceBookID ?? "", book.audioDirectory ?? "", book.tracks.map(\.filename).joined(separator: "|")].joined(separator: "|")
        }.joined(separator: "|")
        let connected = LibraryCloudIDs.connected(audiobookshelf).sorted().joined(separator: "|")
        return [query, sort, String(describing: languages.filter), String(revealLanguages), availableLocalIDs.sorted().joined(separator: "|"), String(store.isImporting), ready, providers, accounts.market.id, String(accounts.isSignedIn), owned, groups, saved, connected, String(store.listAliases.hashValue)].joined(separator: "|")
    }
    var body: some View {
        List {
            let matches = localMatches
            sourceScope.listRowBackground(palette.surface)
            Section {
                if catalog.searchPackages.isEmpty { Text("Enable a source in Manage Sources to search catalogs.").foregroundStyle(palette.onSurfaceVariant) }
                else if sourceID == "all" && catalog.enabledPackages.isEmpty { Text("Select Soulseek to search peers. All Sources skips peer searches.").foregroundStyle(palette.onSurfaceVariant) }
                else if query.isEmpty { Text("Search titles, authors or series. Submit to search your enabled catalogs.").foregroundStyle(palette.onSurfaceVariant) }
                else if catalog.interruptedSearch || catalog.searchedQuery != query.trimmingCharacters(in: .whitespacesAndNewlines) || (catalog.groups.isEmpty && !catalog.isLoading) {
                    Button("Search Sources", systemImage: "magnifyingglass") { submit() }
                }
            }.listRowBackground(palette.surface)
            if catalog.isLoading { ProgressView("Searching sources…") }
            if !results.groups.isEmpty || !matches.isEmpty {
                if let series = results.series {
                    CatalogSeriesShortcut(series: series, catalog: catalog, store: store, player: player, showPlayer: $showPlayer)
                }
                if matches.count + results.groups.count > 1 {
                    Picker("Sort Results", selection: $sort) {
                        Text("Best Match").tag("best")
                        Text("Title").tag("title")
                        Text("Series Order").tag("series")
                    }.pickerStyle(.menu).accessibilityIdentifier("catalog-sort")
                }
                let available = classified.filter { $0.bucket == .available }
                let downloads = classified.filter { $0.bucket == .downloadSources }
                let checkAccess = classified.filter { $0.bucket == .checkAccess }
                let without = classified.filter { $0.bucket == .withoutSources }
                let onDevice = matches.filter { availableLocalIDs.contains($0.id) }
                let cloud = matches.filter { results.cloudIDs.contains($0.id) && !availableLocalIDs.contains($0.id) }
                let savedMetadata = matches.filter { !availableLocalIDs.contains($0.id) && !results.cloudIDs.contains($0.id) }
                if !available.isEmpty || !onDevice.isEmpty {
                    Section("Available to Listen") {
                        ForEach(onDevice) { book in localRow(book, status: "On This Device") }
                        sourceRows(available)
                    }
                }
                if !cloud.isEmpty {
                    Section("In cloud") {
                        ForEach(cloud) { book in localRow(book, status: "Audiobookshelf · In cloud") }
                    }
                }
                if !downloads.isEmpty {
                    Section { sourceRows(downloads) } header: { Text("Download Sources") } footer: { Text("These sources support downloads. Files and availability are checked when you open the recording.") }
                }
                if !checkAccess.isEmpty {
                    Section("Recordings") { sourceRows(checkAccess) }
                }
                if !without.isEmpty || !savedMetadata.isEmpty {
                    if available.isEmpty && onDevice.isEmpty && cloud.isEmpty && downloads.isEmpty && checkAccess.isEmpty {
                        Section("Book Details Only") { metadataRows(savedMetadata, without) }
                    } else {
                        DisclosureGroup("Without Sources (\(without.count + savedMetadata.count))") {
                            metadataRows(savedMetadata, without)
                        }
                    }
                }
            } else if !catalog.searchedQuery.isEmpty && !catalog.isLoading && catalog.errors.isEmpty {
                Text("No source results for “\(catalog.searchedQuery)”. Try a shorter title or another source.").foregroundStyle(palette.onSurfaceVariant)
            }
            if !catalog.errors.isEmpty || !catalog.loadErrors.isEmpty {
                DisclosureGroup("Source Status · \(catalog.errors.count + catalog.loadErrors.count) Issues") {
                    ForEach(catalog.loadErrors, id: \.self) { Text($0).foregroundStyle(palette.onSurfaceVariant) }
                    ForEach(catalog.errors.keys.sorted(), id: \.self) { id in
                        VStack(alignment: .leading, spacing: 4) {
                            Text(catalog.package(id)?.name ?? id).font(.subheadline.weight(.semibold))
                            Text(catalog.errors[id] ?? "").font(.footnote).foregroundStyle(palette.onSurfaceVariant)
                            if id == "kobo" && catalog.enabledIDs.contains(id) {
                                KoboSearchFallback(query: catalog.searchedQuery, catalog: catalog, store: store)
                            }
                        }
                    }
                    Button("Try Again") { submit() }
                }.font(.subheadline)
            }

        }
        .listStyle(.plain)
        .listenerPage()
        .navigationDestination(isPresented: $managingSources) {
            SourcesSettingsView(catalog: catalog, store: store, preferences: preferences)
        }
        .searchable(text: $query, prompt: "Title, Author, or Series")
        .onSubmit(of: .search, submit)
        .navigationTitle(embedded ? "Discover" : browseTopic ?? "Search")
        .navigationBarTitleDisplayMode(embedded ? .large : .inline)
        .task(id: audioKey) {
            availableLocalIDs = []
            let request = LibraryProjectionRequest(items: store.books.map { LibraryProjectionItem(id: $0.id, title: $0.title, author: $0.author, series: $0.series, source: $0.sourceID ?? "local", added: $0.addedAt, played: $0.lastPlayedAt, finished: $0.finished, directory: $0.audioDirectory ?? $0.id, filenames: $0.tracks.map(\.filename)) }, root: store.audioRoot, query: "", status: "all", source: "all", sort: "added")
            let worker = Task.detached(priority: .userInitiated) { LibraryProjection.prepare(request).audioIDs }
            let result = await withTaskCancellationHandler { await worker.value } onCancel: { worker.cancel() }
            guard !Task.isCancelled else { return }; availableLocalIDs = result
        }
        .task(id: displayKey) {
            let originalGroups = catalog.groups, query = query, sort = sort
            let language = languages.filter, reveal = revealLanguages
            let saved = CatalogSearchLocalSnapshot.presented(in: store)
            let connected = LibraryCloudIDs.connected(audiobookshelf)
            let audioIDs = availableLocalIDs
            let providers = catalog.searchPackages.map(SearchAvailabilityProvider.init), order = catalog.sourceOrder
            let owned = accounts.isSignedIn ? Set(accounts.library.map(\.id)) : [], market = accounts.isSignedIn ? accounts.market.id : nil
            let worker = Task.detached(priority: .userInitiated) {
                let groups = originalGroups.compactMap { group -> SourceGroup? in
                    let offers = reveal ? group.offers : group.offers.filter(language.accepts)
                    return offers.isEmpty ? nil : SourceGroup(id: group.id, offers: offers)
                }
                let display = try CatalogSearchDisplayProjection.make(query: query, sort: sort, groups: groups, saved: saved,
                    suppressLocalIDs: audioIDs, connectedIDs: connected)
                let availability = try SearchAvailabilityProjection.make(groups: display.groups, providers: providers, ownedAudibleIDs: owned, marketplace: market, order: order)
                return (display, availability)
            }
            let result = await withTaskCancellationHandler { try? await worker.value } onCancel: { worker.cancel() }
            guard !Task.isCancelled, let result else { return }
            results = result.0; classified = result.1
        }
        .toolbar { ToolbarItem(placement: .topBarTrailing) {
            Menu {
                NavigationLink("Language Preferences") { LanguagePreferencesView() }
                if languages.filter.active { Toggle("Show Hidden Languages", isOn: $revealLanguages) }
            } label: {
                Label("Languages", systemImage: "globe").labelStyle(.iconOnly).foregroundStyle(palette.primary)
            }.tint(palette.primary)
        } }
        .onChange(of: query) { _, value in
            if value.trimmingCharacters(in: .whitespacesAndNewlines) != catalog.searchedQuery { catalog.clear() }
        }
        .onAppear {
            searchVisible = true
            if !appliedFocus, let focusedSourceID {
                catalog.chooseSearchSource(focusedSourceID)
            }
            appliedFocus = true
            catalog.resumeInterruptedSearch(query)
        }
        .onChange(of: catalog.terminalSearch) { _, event in
            guard let event, searchVisible, selectedGroup == nil else { return }
            let summary = "Search finished. \(event.bookCount) results." + (event.errorCount == 0 ? "" : " \(event.errorCount) sources couldn’t be checked. See Source Status.")
            terminalAnnouncements.finish(terminalAnnouncements.begin(), message: summary, visible: true)
        }
        .onDisappear {
            searchVisible = false
            terminalAnnouncements.cancel()
            if selectedGroup == nil { catalog.cancel() }
        }
        .navigationDestination(isPresented: Binding(get: { selectedGroup != nil }, set: { if !$0 { selectedGroup = nil } })) {
            if let group = selectedGroup { SourceDetailView(group: group, catalog: catalog, store: store) }
        }
    }
    @ViewBuilder private var sourceScope: some View {
        let sources = catalog.searchPackages
        if sources.isEmpty {
            NavigationLink {
                SourcesSettingsView(catalog: catalog, store: store, preferences: preferences)
            } label: {
                Label("Manage Sources", systemImage: "switch.2")
            }
        } else {
            let selected = sources.first(where: { $0.id == sourceID })?.name ?? "All Sources"
            Menu {
                Picker("Source", selection: Binding(get: { sourceID }, set: { id in
                    catalog.chooseSearchSource(id == "all" ? nil : id, resubmitting: query)
                })) {
                    Text("All Sources").tag("all")
                    ForEach(sources) { source in Text(source.name).tag(source.id) }
                }.pickerStyle(.inline)
                Divider()
                Button("Manage Sources", systemImage: "switch.2") { managingSources = true }
            } label: {
                HStack(spacing: 8) {
                    Text("Source").foregroundStyle(palette.onSurface)
                    Spacer(minLength: 8)
                    Text(selected).multilineTextAlignment(.trailing)
                    Image(systemName: "chevron.up.chevron.down").font(.caption.weight(.medium)).accessibilityHidden(true)
                }.foregroundStyle(palette.primary).frame(minHeight: 44).contentShape(Rectangle())
            }
            .accessibilityLabel("Source")
            .accessibilityValue(selected)
            .accessibilityIdentifier("catalog-source-menu")
        }
    }

    @ViewBuilder private func metadataRows(_ saved: [LibraryBook], _ results: [SearchAvailabilityGroup]) -> some View {
        ForEach(saved) { book in localRow(book, status: "Saved Metadata • Audio Not on This Device") }
        sourceRows(results)
    }

    @ViewBuilder private func localRow(_ book: LibraryBook, status: String) -> some View {
        Button { openBook(book) } label: {
            VStack(alignment: .leading) { Text(book.title).font(.headline); Text(book.author).font(.subheadline).foregroundStyle(palette.onSurfaceVariant); Text(status).font(.caption).foregroundStyle(palette.onSurfaceVariant) }.frame(maxWidth: .infinity, minHeight: 64, alignment: .leading).contentShape(Rectangle())
        }.listRowBackground(palette.surface)
    }
    @ViewBuilder private func sourceRows(_ entries: [SearchAvailabilityGroup]) -> some View {
        let providerNames = Dictionary(catalog.searchPackages.map { ($0.id, $0.name) }, uniquingKeysWith: { first, _ in first })
        ForEach(entries) { entry in
            Button { selectedGroup = entry.group } label: {
                HStack(alignment: .top, spacing: 12) {
                    SourceCover(book: entry.group.book, hosts: catalog.package(entry.group.book.sourceID)?.hosts ?? [], allowsExternal: catalog.package(entry.group.book.sourceID)?.raw["coverPolicy"].text == "any-https", compactPlaceholder: true).frame(width: 48, height: 66)
                    VStack(alignment: .leading, spacing: 4) {
                        Text(entry.group.book.title).font(.headline)
                        Text(entry.group.book.author).font(.subheadline).foregroundStyle(palette.onSurfaceVariant)
                        Text(providerSummary(entry.group, names: providerNames)).font(.caption).foregroundStyle(palette.onSurfaceVariant)
                        if entry.group.offers.contains(where: { $0.sourceID == "soulseek" }) {
                            SoulseekSearchFacts(group: entry.group)
                        }
                        Text(entry.message).font(.caption).foregroundStyle(palette.onSurfaceVariant)
                    }.accessibilityElement(children: .combine)
                }.padding(.vertical, 4).frame(maxWidth: .infinity, minHeight: 80, alignment: .leading).contentShape(Rectangle())
            }.listRowBackground(palette.surface)
        }
    }
    private func providerSummary(_ group: SourceGroup, names: [String: String]) -> String {
        var seen = Set<String>()
        let providers = group.offers.compactMap { book -> String? in
            let id = book.isAudibleRecording ? "audible" : book.sourceID
            guard seen.insert(id).inserted else { return nil }
            return names[id]
        }
        return providers.prefix(3).joined(separator: " • ") + (providers.count > 3 ? " • +\(providers.count - 3) More" : "")
    }
    private var localMatches: [LibraryBook] {
        let lookup = Dictionary(store.books.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        return results.localIDs.compactMap { lookup[$0] }
    }
    private func submit() {
        guard !catalog.searchPackages.isEmpty, sourceID != "all" || !catalog.enabledPackages.isEmpty else { return }
        if let browseTopic, query == browseTopic { catalog.browse(query, sourceID: sourceID == "all" ? nil : sourceID) }
        else { catalog.search(query, sourceID: sourceID == "all" ? nil : sourceID) }
    }

}

private struct CatalogSeriesShortcut: View {
    let series: CatalogSearchSeries
    let catalog: SourceCatalog
    let store: LibraryStore
    let player: PlaybackService
    @Binding var showPlayer: Bool

    private var follows: [LibraryFollow] {
        _ = store.stateRevision
        return store.follows.filter { SeriesOverviewProjection.matchesFollow($0, name: series.name) }
    }
    var body: some View {
        HStack(spacing: 12) {
            NavigationLink {
                SeriesOverviewView(seed: series.seed, catalog: catalog, library: store, player: player, showPlayer: $showPlayer)
            } label: {
                VStack(alignment: .leading, spacing: 4) {
                    Text(series.name).font(.headline)
                    Text(series.count == 1 ? "Browse 1 book" : "Browse \(series.count) books")
                        .font(.subheadline).foregroundStyle(.secondary)
                }.frame(minHeight: 44)
            }
            Button(follows.isEmpty ? "Follow" : "Following") {
                do {
                    if follows.isEmpty { try store.follow(kind: "series", name: series.name) }
                    else { for follow in follows { try store.unfollow(kind: "series", name: follow.name) } }
                } catch { store.errorMessage = error.localizedDescription }
            }
            .buttonStyle(.borderless).frame(minHeight: 44)
            .accessibilityLabel((follows.isEmpty ? "Follow " : "Unfollow ") + series.name)
        }
    }
}

struct SourceDetailView: View {
    let group: SourceGroup
    @Bindable var catalog: SourceCatalog
    @Bindable var store: LibraryStore
    @Environment(\.listenerPalette) private var palette
    @Environment(PlaybackService.self) private var player
    @Environment(\.dismiss) private var dismiss
    @Environment(\.listenerOpenPlayer) private var openPlayer
    @State private var showPlayer = false
    @State private var existingID: String?
    @State private var comparedOffers: [SourceBook] = []
    @State private var readNotice: DiscoveryReadNotice?
    @Environment(\.audiobookshelfProgress) private var progress
    private var matchKey: String {
        let rows: [String] = store.books.map { book in
            let fields: [String] = [book.id, book.title, book.author, book.series ?? "", book.sourceID ?? "", book.sourceBookID ?? "",
                                    book.sourceMarketplace ?? "", book.audioDirectory ?? "", String(book.tracksData.hashValue)]
            return fields.joined(separator: "~")
        }
        return group.id + group.offers.map(\.recordingID).joined(separator: "|") + rows.joined(separator: "|")
    }
    private var existing: LibraryBook? {
        guard let saved = store.books.first(where: { $0.id == existingID }) else { return nil }
        if !store.hasAudio(saved), let companion = store.libraryCompanions[saved.id], store.hasAudio(companion) { return companion }
        return saved
    }
    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                VStack(spacing: 24) {
                    SourceCover(book: group.book, hosts: catalog.package(group.book.sourceID)?.hosts ?? [], allowsExternal: catalog.package(group.book.sourceID)?.raw["coverPolicy"].text == "any-https").frame(width: 150, height: 200)
                    BookDetailMetadata(book: group.book, catalog: catalog, store: store, player: player,
                                       showPlayer: $showPlayer, offers: comparedOffers)
                }.padding(.top, 8).padding(.bottom, 24)
                if let existing, store.hasAudio(existing) {
                    SavedBookPlayback(book: existing, store: store, player: player, showPlayer: $showPlayer,
                                      catalog: catalog, offers: comparedOffers)
                }
                SourceOffersView(seed: group.book, seedOffers: group.offers, targetBookID: existing?.id,
                                 catalog: catalog, store: store, showsLibraryAction: true, comparedOffers: $comparedOffers) {
                    if let existing {
                        NavigationLink("Open saved book") {
                            BookDetailView(book: existing, store: store, player: player, showPlayer: $showPlayer, catalog: catalog)
                        }.frame(maxWidth: .infinity, minHeight: 44)
                    }
                }.environment(\.listenerOpenPlayer, { showPlayer = true })
                VStack(spacing: 4) {
                    BookCompactActions(book: group.book, store: store, target: existing, showsCompletion: false)
                    CatalogPersonalActions(book: group.book, saved: existing, store: store, notice: $readNotice)
                }
                RelatedDiscoveryView(seed: group.book, catalog: catalog, store: store, player: player, showPlayer: $showPlayer)
                if !group.summary.isEmpty { CompactBookSummary(text: group.summary) }
            }.padding(24)
        }.listenerPage().navigationTitle("").navigationBarTitleDisplayMode(.inline)
            .discoveryReadNotice($readNotice, store: store) { undo in
                CatalogPersonalActions.reportChanges(undo, store: store, progress: progress)
            }
            .task(id: matchKey) {
                let seed = group.book, offers = group.offers
                let saved = store.books.map {
                    RecordingComparison.Saved(id: $0.id, book: $0.sourceSeed, acceptsAudio: $0.canReceiveNewAudio && $0.matchesRedownload(seed))
                }
                let worker = Task.detached(priority: .userInitiated) {
                    try RecordingComparison.savedID(for: seed, alternatives: offers, in: saved)
                }
                let result = await withTaskCancellationHandler { try? await worker.value } onCancel: { worker.cancel() }
                guard !Task.isCancelled else { return }; existingID = result
            }
            .onChange(of: showPlayer) { _, value in if value { showPlayer = false; openPlayer() } }
    }
}

struct SourceOffersView<BeforeSources: View>: View {
    let seed: SourceBook
    let targetBookID: String?
    let displayedDurationSeconds: Double?
    let showsLibraryAction: Bool
    private let hasTransfer: Bool
    private let beforeSources: BeforeSources
    @Binding private var comparedOffers: [SourceBook]
    @Environment(\.audiobookshelf) private var abs
    @State private var selections: [String: String] = [:]
    @State private var alternateABB: [SourceBook] = []
    @State private var checkingABB = false
    @State private var requestGeneration: UUID?
    @State private var requestTarget: String?
    @State private var requestRecord: PersistentIdentifier?
    @State private var requestEdition: String?
    @State private var requestDirectory: String?
    @State private var requestTracks: Data?
    @State private var refreshingAudible = false
    @State private var audibleCheckError: String?
    @State private var checkedAudibleMarket: String?
    @Bindable var catalog: SourceCatalog
    @Bindable var store: LibraryStore
    @Environment(\.listenerPalette) private var palette
    @Environment(\.listenerOpenPlayer) private var openPlayer
    @State private var session: BookOfferSession?
    private let seedOffers: [SourceBook]
    @State private var offerProjection = BookOfferProjection()
    @State private var browsingSource: BookOfferSource?
    @Environment(AudibleAccountService.self) private var accounts
    @Environment(DownloadStore.self) private var downloads
    @Environment(NativeTorrentStore.self) private var torrents
    @Environment(\.scenePhase) private var acquisitionScenePhase
    @Environment(PlaybackService.self) private var player
    @Environment(\.openURL) private var openURL
    @State private var error: String?
    @State private var fileSelectionError: String?
    @State private var busy: String?
    @State private var files: [SourceFile] = []
    @State private var selectedFileIndices: Set<Int> = []
    @State private var showFiles = false
    @State private var showDownloads = false
    @State private var openDownloadsAfterFiles = false
    @State private var acquisitionBook: SourceBook?
    @State private var torrentJobID: String?
    @State private var sourceTorrent: SourceTorrentRequest?
    @State private var expanded = true
    @State private var diagnostics = false
    @State private var replacing: SourceBook?
    @State private var replacingAlternate = false
    @State private var active = false
    @State private var acquisitionToken = UUID()
    @State private var details: [String: SourceBook] = [:]
    @State private var detailErrors: [String: String] = [:]
    @State private var refreshToken = UUID()
    @State private var acquisitionTask: Task<Void, Never>?
    @State private var acquisitionIndex = AcquisitionStatusIndex()
    @State private var acquisitionVersion: String?
    init(seed: SourceBook, seedOffers: [SourceBook] = [], targetBookID: String? = nil, catalog: SourceCatalog,
         store: LibraryStore, displayedDurationSeconds: Double? = nil, showsLibraryAction: Bool = false,
         hasTransfer: Bool = false, comparedOffers: Binding<[SourceBook]> = .constant([]),
         @ViewBuilder beforeSources: () -> BeforeSources = { EmptyView() }) {
        self.seed = seed.catalogRecording
        self.targetBookID = targetBookID
        self.catalog = catalog
        self.store = store
        self.displayedDurationSeconds = displayedDurationSeconds
        self.showsLibraryAction = showsLibraryAction
        self.hasTransfer = hasTransfer
        self._comparedOffers = comparedOffers
        self.beforeSources = beforeSources()
        _expanded = State(initialValue: !ReleaseDatePresentation.upcoming(seed.releaseDate))
        self.seedOffers = seedOffers.map(\.catalogRecording)
    }
    private var providerKey: String {
        catalog.searchPackages.map { $0.id + ":" + $0.declarationHash }.joined(separator: "|") + catalog.topicMarketID
    }
    private var hydrationKey: String {
        providerKey + refreshToken.uuidString + recordingsToCheck.map(\.recordingID).joined(separator: "|")
    }
    private var sessionLoading: Bool { (session?.isLoading ?? true) || checkingABB }
    private var visibleOffers: [SourceBook] {
        offerProjection.offers.filter { catalog.package($0.sourceID) != nil && catalog.enabledIDs.contains($0.sourceID) }
    }
    private var hydratedOffers: [SourceBook] { visibleOffers.map { $0.withDetails(details[$0.recordingID]) } }
    private var recordingsToCheck: [SourceBook] {
        var seen = Set<String>()
        let choices = visibleOffers.filter { selections[$0.sourceID] == $0.recordingID }
        return (choices + Array(visibleOffers.prefix(10))).filter {
            seen.insert($0.recordingID).inserted && !NativeSourceProviders.explicitSearchOnly.contains($0.sourceID) &&
                (catalog.provider($0.sourceID) != nil || catalog.package($0.sourceID)?.supportsDetails == true)
        }
    }
    private var visibleStatuses: [BookOfferSourceStatus] {
        offerProjection.statuses.filter { catalog.enabledIDs.contains($0.id) && catalog.package($0.id) != nil }
    }
    private var targetBook: LibraryBook? { store.books.first { $0.id == targetBookID } }
    private var alreadyPlayable: Bool {
        guard let targetBook else { return false }
        return store.hasAudio(targetBook) || abs?.mapping(bookID: targetBook.id) != nil
    }
    private var projectionRequest: BookOfferProjectionRequest? {
        session?.projectionRequest(ownedAudibleIDs: accounts.isSignedIn ? Set(accounts.library.map(\.id)) : [],
                                   marketplace: accounts.isSignedIn ? accounts.market.id : nil).addingABB(alternateABB)
    }
    var body: some View {
        let request = projectionRequest
        let offers = hydratedOffers
        let groups = RecordingComparison.groups(offers.filter { catalog.package($0.sourceID)?.metadataOnly != true }, selections: selections)
        let promoted = RecordingComparison.primary(in: groups, alreadyPlayable: alreadyPlayable, hasTransfer: hasTransfer) {
            owned($0) && route(for: $0) == nil
        }
        VStack(alignment: .leading, spacing: 8) {
            if let promoted { primaryDownload(promoted) }
            if showsLibraryAction { BookSaveAction(book: seed, store: store, saved: targetBook) }
            beforeSources
            sourceHeader
            if expanded { sourceRows(groups, promoted: promoted, offers: offers) }
        }
        .onChange(of: offers, initial: true) { _, updated in comparedOffers = updated }
        .task(id: session?.catalog.completedSourceIDs.contains("audiobookbay") == true ? providerKey + refreshToken.uuidString : nil) {
            guard let session, session.catalog.completedSourceIDs.contains("audiobookbay"),
                  catalog.enabledIDs.contains("audiobookbay") else { return }
            let results = [seed] + seedOffers + session.catalog.books
            guard let query = ExplicitVolumeOfferMatching.alternateQuery(for: seed, checked: true, offers: results) else { return }
            checkingABB = true
            defer { if !Task.isCancelled { checkingABB = false } }
            do {
                let found = try await catalog.searchBooks(query, sourceID: "audiobookbay")
                guard !Task.isCancelled, catalog.enabledIDs.contains("audiobookbay") else { return }
                alternateABB = found
            } catch { /* Keep the first lookup's results and its recovery actions. */ }
        }
        .task(id: AcquisitionStatusIndex.revisionKey(library: store, downloads: downloads, torrents: torrents) + String(describing: acquisitionScenePhase)) {
            let revision = AcquisitionStatusIndex.revisionKey(library: store, downloads: downloads, torrents: torrents)
            let snapshot = await AcquisitionStatusIndex.snapshot(library: store, downloads: downloads, torrents: torrents)
            guard !Task.isCancelled, revision == AcquisitionStatusIndex.revisionKey(library: store, downloads: downloads, torrents: torrents) else { return }
            acquisitionIndex = snapshot
        }
        .task(id: request) {
            guard let projectionRequest = request else { return }
            let worker = Task.detached(priority: .userInitiated) { try BookOfferProjection.make(projectionRequest) }
            let projected = await withTaskCancellationHandler { try? await worker.value } onCancel: { worker.cancel() }
            guard !Task.isCancelled, let projected else { return }
            offerProjection = projected
        }
        .navigationDestination(isPresented: Binding(get: { browsingSource.map { catalog.enabledIDs.contains($0.id) } ?? false }, set: { if !$0 { browsingSource = nil } })) {
            if let source = browsingSource, catalog.enabledIDs.contains(source.id) {
                SourceOfferResultsView(source: source, initialQuery: seed.detailSearchTitle,
                    initialBooks: offerProjection.statuses.first(where: { $0.id == source.id })?.results ?? [], catalog: catalog, store: store)
            }
        }
        .confirmationDialog("Replace this book’s downloaded audio?", isPresented: Binding(get: { replacing != nil }, set: { if !$0 { replacing = nil } }), titleVisibility: .visible) {
            Button("Choose replacement audio", role: .destructive) { if let replacing { startAcquisition(replacing, alternate: replacingAlternate) }; replacing = nil }
            Button("Cancel", role: .cancel) { replacing = nil }
        } message: { Text("The recording you choose will replace this book’s audio. Its saved library identity and listening position are kept.") }
        .task(id: hydrationKey) { await loadRecordingDetails() }
        .alert("Audio Couldn’t Be Opened", isPresented: Binding(get: { error != nil && !showFiles }, set: { if !$0 { error = nil } })) {
            Button("OK", role: .cancel) { error = nil }
        } message: {
            Text(error ?? "Try again or choose another source.")
        }
        .onChange(of: accounts.isSignedIn) { _, _ in
            checkedAudibleMarket = nil
            audibleCheckError = nil
        }
        .onChange(of: providerKey) { _, _ in
            checkedAudibleMarket = nil
            audibleCheckError = nil
            cancelAcquisition(); replacing = nil; showFiles = false; acquisitionBook = nil
            browsingSource = nil
            offerProjection = BookOfferProjection()
            selections = [:]
            refreshSources()
        }
        .task {
            active = true
            checkingABB = false
            // Session construction belongs to lifecycle work, never a repeatedly evaluated View.init.
            if session == nil { session = BookOfferSession(seed: seed, catalog: catalog, seedOffers: seedOffers) }
            session?.start()
        }
        .onDisappear { active = false; checkingABB = false; cancelAcquisition(); session?.cancel() }
        .navigationDestination(isPresented: $showDownloads) { DownloadsView(store: store, player: player).navigationTitle("Downloads") }
        .navigationDestination(isPresented: Binding(get: { torrentJobID != nil }, set: { if !$0 { torrentJobID = nil } })) {
            if let torrentJobID { NativeTorrentDetailView(id: torrentJobID) }
        }
        .navigationDestination(item: $sourceTorrent) { request in SourceTorrentLaunchView(request: request) }
        .sheet(isPresented: $showFiles, onDismiss: {
            fileSelectionError = nil
            if openDownloadsAfterFiles { openDownloadsAfterFiles = false; showDownloads = true }
        }) {
            NavigationStack {
                ListenerFlow {
                    Section {
                        if let acquisitionBook {
                            Button("Download audio", systemImage: "arrow.down.circle.fill") {
                                do {
                                    try downloads.networkPolicy.requireTransferAllowed()
                                    try validateProvider(acquisitionBook, version: acquisitionVersion)
                                    let savedBook = try save(acquisitionBook)
                                    if player.currentBookID == savedBook.id {
                                        player.checkpointProgress(); player.stop()
                                    }
                                    _ = try downloads.enqueue(bookID: savedBook.id, title: savedBook.title,
                                        files: selectedFiles.map { DownloadFile(url: $0.url, filename: $0.url.lastPathComponent, title: $0.title, expectedBytes: $0.expectedBytes) },
                                        allowedHosts: catalog.package(acquisitionBook.sourceID)?.hosts ?? [], acquisitionBook: acquisitionBook)
                                    openDownloadsAfterFiles = true; showFiles = false
                                } catch { fileSelectionError = error.localizedDescription }
                            }.listenerProminent().disabled(selectedFiles.isEmpty)
                        }
                        let total = selectedFiles.compactMap(\.expectedBytes).reduce(Int64(0)) { sum, bytes in
                            let next = sum.addingReportingOverflow(bytes); return next.overflow ? Int64.max : next.partialValue
                        }
                        Text("\(selectedFiles.count) of \(files.count) files selected" + (total > 0 ? " · " + ByteCountFormatter.string(fromByteCount: total, countStyle: .file) : ""))
                        Text("Completed files are kept when paused. Selecting part of a recording downloads only those files.").font(ListenerTypography.sans(12)).foregroundStyle(palette.onSurfaceVariant)
                    }
                    Section("Original audio files") {
                        Button(selectedFileIndices.count == files.count ? "Clear selection" : "Select all files") {
                            selectedFileIndices = selectedFileIndices.count == files.count ? [] : Set(files.indices)
                        }
                        ForEach(Array(files.enumerated()), id: \.offset) { index, file in
                            Button {
                                if selectedFileIndices.contains(index) { selectedFileIndices.remove(index) } else { selectedFileIndices.insert(index) }
                            } label: {
                                HStack(spacing: 16) {
                                    let selected = selectedFileIndices.contains(index)
                                    Image(systemName: selected ? "checkmark.square.fill" : "square")
                                        .symbolRenderingMode(.palette)
                                        .foregroundStyle(selected ? palette.onPrimary : palette.onSurfaceVariant, palette.primary)
                                        .font(.system(size: 22)).frame(width: 32).accessibilityHidden(true)
                                    VStack(alignment: .leading, spacing: 4) {
                                        Text("\(index + 1). \(file.title)").font(ListenerTypography.sans(14))
                                        if let bytes = file.expectedBytes {
                                            Text(ByteCountFormatter.string(fromByteCount: bytes, countStyle: .file))
                                                .font(ListenerTypography.sans(12)).foregroundStyle(palette.onSurfaceVariant)
                                        }
                                    }
                                    Spacer()
                                }.frame(minHeight: 56).contentShape(Rectangle())
                            }.buttonStyle(.plain).accessibilityAddTraits(selectedFileIndices.contains(index) ? .isSelected : [])
                        }
                    }
                    Section { Text("These are the source’s ordered original files.").foregroundStyle(palette.onSurfaceVariant) }
                }.navigationTitle("Choose Audio Files").navigationBarTitleDisplayMode(.inline)
                    .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel", systemImage: "xmark") { showFiles = false } } }
                .alert("Download Couldn’t Be Added", isPresented: Binding(get: { fileSelectionError != nil }, set: { if !$0 { fileSelectionError = nil } })) {
                    Button("OK", role: .cancel) { fileSelectionError = nil }
                } message: {
                    Text((fileSelectionError ?? "Try again.") + " Your file selection is still here.")
                }
            }.presentationDetents([.medium, .large]).presentationDragIndicator(.visible)
        }
    }
    private func loadRecordingDetails() async {
        guard let session else { return }
        let key = hydrationKey
        let pending = recordingsToCheck.filter { details[$0.recordingID] == nil && detailErrors[$0.recordingID] == nil }
        let catalog = session.catalog
        await withTaskGroup(of: (SourceBook, SourceBook?, String?).self) { group in
            var next = 0
            func schedule() {
                guard next < pending.count, !Task.isCancelled else { return }
                let original = pending[next]
                next += 1
                group.addTask {
                    do { return (original, try await catalog.details(original), nil) }
                    catch { return (original, nil, error.localizedDescription) }
                }
            }
            for _ in 0..<min(3, pending.count) { schedule() }
            for await (original, detail, failure) in group {
                guard !Task.isCancelled, key == hydrationKey else { group.cancelAll(); return }
                if let detail, detail.sourceID == original.sourceID, detail.recordingID == original.recordingID,
                   seed.matchesDetailOffer(detail) {
                    details[original.recordingID] = detail
                } else if let failure {
                    detailErrors[original.recordingID] = "\(catalog.package(original.sourceID)?.name ?? original.sourceID): \(failure)"
                }
                schedule()
            }
        }
    }
    private var sourceHeader: some View {
        HStack(spacing: 8) {
            Button { expanded.toggle() } label: {
                HStack {
                    Text("Sources").font(ListenerTypography.serif(22))
                    Spacer()
                    Image(systemName: expanded ? "chevron.up" : "chevron.down")
                }.frame(minHeight: 44).contentShape(Rectangle())
            }.buttonStyle(.plain).accessibilityValue(expanded ? "Expanded" : "Collapsed")
            Button("Refresh Sources", systemImage: "arrow.clockwise") { refreshSources() }
                .labelStyle(.iconOnly).frame(width: 44, height: 44)
        }.padding(.top, 8)
    }
    private func refreshSources() {
        refreshToken = UUID()
        checkingABB = false
        alternateABB = []
        details = [:]
        detailErrors = [:]
        session?.refresh()
    }
    @ViewBuilder private func sourceRows(_ groups: [RecordingComparison], promoted: SourceBook?, offers: [SourceBook]) -> some View {
        if sessionLoading {
            HStack {
                ProgressView().controlSize(.small)
                Text("Checking sources…").font(.footnote).foregroundStyle(palette.onSurfaceVariant)
            }
        }
        // Manual peer lookup is placed in the listener's source order, never auto-started.
        ForEach(catalog.searchPackages.filter { !$0.metadataOnly }) { package in
            if let group = groups.first(where: { $0.id == package.id }) {
                recordingRow(group, source: package, promoted: promoted?.recordingID == group.selected.recordingID)
            } else if NativeSourceProviders.explicitSearchOnly.contains(package.id), package.id != seed.sourceID,
                      let manual = catalog.provider(package.id)?.manualSearchView(seed: seed, targetBookID: targetBookID, catalog: catalog, store: store) {
                manual
            }
            if LibbyCatalogAdapter.applies(package) { WorldCatLink(book: seed) }
        }
        if !catalog.searchPackages.contains(where: LibbyCatalogAdapter.applies) { WorldCatLink(book: seed) }
        if groups.isEmpty && !sessionLoading {
            Text("No matching recordings from your enabled sources.").font(.subheadline).foregroundStyle(palette.onSurfaceVariant)
        }
        let metadata = offers.filter { catalog.package($0.sourceID)?.metadataOnly == true }
        if !metadata.isEmpty {
            DisclosureGroup("Book info") {
                ForEach(metadata, id: \.recordingID) { book in
                    VStack(alignment: .leading, spacing: 4) {
                        Text(catalog.package(book.sourceID)?.name ?? book.sourceID).font(.subheadline.weight(.semibold))
                        providerRatings(book)
                        if !facts(book).isEmpty { Text(facts(book)).font(.footnote).foregroundStyle(palette.onSurfaceVariant) }
                        if let page = productPage(book) { Link("Open book page", destination: page).frame(minHeight: 44) }
                    }.frame(maxWidth: .infinity, alignment: .leading).padding(.vertical, 4)
                }
            }.font(ListenerTypography.sans(14))
        }
        if !visibleStatuses.isEmpty {
            DisclosureGroup("\(visibleStatuses.filter { !$0.loading }.count) of \(visibleStatuses.count) sources checked", isExpanded: $diagnostics) {
                ForEach(visibleStatuses) { status in
                    VStack(alignment: .leading, spacing: 4) {
                        Text(status.source.name).font(.subheadline.weight(.medium))
                        Text(status.message).font(.footnote).foregroundStyle(palette.onSurfaceVariant)
                        showResults(status)
                    }.frame(maxWidth: .infinity, alignment: .leading).padding(.vertical, 6)
                }
                ForEach(detailErrors.keys.filter { id in visibleOffers.contains { $0.recordingID == id } }.sorted(), id: \.self) { id in
                    Text(detailErrors[id] ?? "").font(.footnote).foregroundStyle(.secondary)
                }
            }
        }
    }
    private func showResults(_ status: BookOfferSourceStatus) -> some View {
        Button(status.matches == 0 && !status.results.isEmpty ? "Show results" : "More results", systemImage: "magnifyingglass") {
            browsingSource = status.source
        }.font(ListenerTypography.sans(14)).frame(minHeight: 44)
    }
    private func recordingRow(_ group: RecordingComparison, source: SourcePackage, promoted: Bool) -> some View {
        let book = group.selected
        return VStack(alignment: .leading, spacing: 6) {
            HStack(spacing: 8) {
                SourceMark(id: source.id, size: 24)
                Text(source.name).font(.subheadline.weight(.semibold)).fixedSize(horizontal: false, vertical: true)
                Spacer(minLength: 0)
                if group.editions.count > 1 {
                    Menu {
                        ForEach(Array(group.editions.enumerated()), id: \.element.recordingID) { index, edition in
                            Button {
                                selections[source.id] = edition.recordingID
                            } label: {
                                let label = editionLabel(edition, index: index)
                                if edition.recordingID == book.recordingID { Label(label, systemImage: "checkmark") }
                                else { Text(label) }
                            }
                        }
                    } label: {
                        Label("\(group.editions.count) editions", systemImage: "chevron.down").font(.footnote).frame(minHeight: 44)
                    }.accessibilityLabel("Choose \(source.name) edition")
                    .accessibilityValue(editionLabel(book, index: group.editions.firstIndex(of: book) ?? 0))
                    .disabled(busy != nil)
                }
                if let status = visibleStatuses.first(where: { $0.id == source.id }) {
                    showResults(status).labelStyle(.iconOnly).frame(width: 44)
                        .accessibilityHint("Search \(source.name)")
                }
            }
            if let narrator = book.narrator, !narrator.isEmpty, !(sameAudibleRecording(book) && narrator == seed.narrator) {
                Text(narrator).font(.subheadline)
            }
            let offerFacts = facts(book)
            if !offerFacts.isEmpty { Text(offerFacts).font(.footnote).foregroundStyle(palette.onSurfaceVariant) }
            providerRatings(book)
            Group {
                if let provider = catalog.provider(book.sourceID) {
                    provider.offerView(book: book, targetBookID: targetBookID, catalog: catalog, store: store)
                } else if LibbyCatalogAdapter.applies(source) {
                    LibbyOfferView(book: book, targetBookID: targetBookID)
                } else {
                    standardActions(book, source: source, promoted: promoted)
                }
            }.id(book.recordingID)
            if busy == book.recordingID && !promoted {
                ProgressView("Checking source…")
            }
        }
        .padding(.horizontal, 14).padding(.vertical, 10).frame(maxWidth: .infinity, alignment: .leading)
        .background(palette.surface, in: RoundedRectangle(cornerRadius: 12))
        .overlay(RoundedRectangle(cornerRadius: 12).stroke(palette.outlineVariant))
    }
    private func editionLabel(_ book: SourceBook, index: Int) -> String {
        var parts = ["Edition \(index + 1)"]
        if let narrator = book.narrator, !narrator.isEmpty { parts.append(narrator) }
        if book.durationSeconds.isFinite && book.durationSeconds > 0 { parts.append(durationLabel(book.durationSeconds)) }
        if let release = ReleaseDatePresentation.text(book.releaseDate) { parts.append(release) }
        if let price = book.price { parts.append(price) }
        if let language = book.language { parts.append(language) }
        return parts.joined(separator: " · ")
    }
    @ViewBuilder private func standardActions(_ book: SourceBook, source: SourcePackage, promoted: Bool) -> some View {
        let route = route(for: book)
        let localPrimary = route == targetBookID.map { ExistingAcquisitionRoute.listen(bookID: $0) } && alreadyPlayable
        if book.isAudibleRecording && !owned(book) && route == nil {
            if !accounts.isSignedIn { Text("Sign in to check your Audible library.").font(.footnote) }
            else if book.recordingMarketplace != accounts.market.id {
                Text("This edition is from another Audible store.").font(.footnote)
            } else if let entry = accounts.library.first(where: { $0.id == book.bookID }), entry.isPlayable == false {
                Text("This recording is in your library but isn’t available to download.").font(.footnote)
            } else if let entry = accounts.library.first(where: { $0.id == book.bookID }),
                      ReleaseDatePresentation.upcoming(entry.releaseDate) {
                Text("This Audible recording hasn’t been released yet.").font(.footnote)
            } else if let audibleCheckError { Text(audibleCheckError).font(.footnote).foregroundStyle(.secondary) }
            else if checkedAudibleMarket == accounts.market.id || !accounts.library.isEmpty {
                Text("This recording isn’t in your Audible library.").font(.footnote).foregroundStyle(.secondary)
            } else {
                Text("Check your Audible library for this recording.").font(.footnote).foregroundStyle(.secondary)
            }
        }
        HStack(spacing: 8) {
            if !promoted && !localPrimary && (route != nil || owned(book) || !book.isAudibleRecording) {
                if route == nil && ReleaseDatePresentation.upcoming(book.releaseDate) {
                    Text("Not released yet").font(.footnote).foregroundStyle(.secondary)
                } else {
                    Button(actionLabel(book), systemImage: actionIcon(book)) { request(book) }
                        .buttonStyle(.bordered).disabled(busy != nil).frame(minHeight: 44)
                }
            }
            if book.isAudibleRecording, !owned(book), route == nil {
                if accounts.isSignedIn && accounts.market.id == book.recordingMarketplace {
                    Button {
                        refreshingAudible = true
                        audibleCheckError = nil
                        let market = accounts.market.id
                        Task {
                            defer { refreshingAudible = false }
                            do {
                                try await accounts.refreshLibrary()
                                guard accounts.isSignedIn, market == accounts.market.id else { return }
                                checkedAudibleMarket = market
                            } catch {
                                if accounts.isSignedIn, market == accounts.market.id { audibleCheckError = "Library check failed. Try again." }
                            }
                        }
                    } label: {
                        if refreshingAudible { ProgressView().frame(width: 44, height: 44) }
                        else { Image(systemName: "arrow.clockwise").frame(width: 44, height: 44).contentShape(Rectangle()) }
                    }.disabled(accounts.isWorking || refreshingAudible).accessibilityLabel("Refresh Audible library")
                } else {
                    NavigationLink {
                        audibleAccount
                    } label: {
                        Label(accounts.isSignedIn ? "Audible account" : "Sign in", systemImage: "person.crop.circle").frame(minHeight: 44)
                    }
                }
            }
            if source.isHTML, source.raw["capabilities"].strings.contains("account.sign-in") {
                NavigationLink { HTMLSourceAccountView(package: source) } label: {
                    Image(systemName: "person.crop.circle").frame(width: 44, height: 44)
                }.accessibilityLabel("\(source.name) account")
            }
            Spacer(minLength: 0)
            if let page = productPage(book) {
                Link(destination: page) {
                    Image(systemName: "arrow.up.right.square").frame(width: 44, height: 44).contentShape(Rectangle())
                }.accessibilityLabel("Open on \(source.name)")
            }
        }.font(.subheadline)
    }
    private var audibleAccount: some View {
        AudibleAccountView(service: accounts, catalog: catalog, store: store) { item, market in
            var selected = SourceBook(sourceID: "audible.owned", bookID: item.id, title: item.title, author: item.author,
                summary: item.summary, coverURL: item.coverURL?.absoluteString, series: item.series, narrator: item.narrator,
                releaseDate: item.releaseDate, durationSeconds: item.durationSeconds ?? 0, sizeBytes: 0, price: nil, availability: nil, tags: [])
            selected.sourceMarketplace = market.id
            let saved = try store.acquisitionTarget(for: selected)
            if saved.sourceSeed.isAudibleRecording && saved.sourceBookID == item.id {
                try store.setSourceMarketplace(bookID: saved.id, marketplace: market.id)
            }
        }
    }
    private func productPage(_ book: SourceBook) -> URL? {
        if book.isAudibleRecording, let market = AudibleMarket.all.first(where: { $0.id == book.recordingMarketplace }) {
            return try? AudibleCatalog.landingURL(book, market: market)
        }
        guard let raw = book.sourceURL ?? book.goodreadsURL, let url = URL(string: raw),
              let package = catalog.package(book.sourceID) else { return nil }
        return try? SourceURLPolicy.validate(url, hosts: package.hosts)
    }
    private func primaryDownload(_ book: SourceBook) -> some View {
        VStack(spacing: 8) {
            Text("Audible").font(.subheadline.weight(.semibold))
            Button { request(book) } label: {
                Label(busy == book.recordingID ? "Checking download…" : "Download from Audible", systemImage: "arrow.down.circle")
                    .frame(maxWidth: .infinity, minHeight: 48)
            }.listenerProminent().disabled(busy != nil)
            Button { request(book, alternate: true) } label: {
                Text("Try alternate download").frame(maxWidth: .infinity, minHeight: 48).contentShape(Rectangle())
            }.buttonStyle(.borderless).disabled(busy != nil)
            AudibleDownloadEstimate(asin: book.bookID, marketID: book.recordingMarketplace ?? accounts.market.id, account: accounts)
            PortableAudioFormatHelp()
        }
    }

    private func follow(_ route: ExistingAcquisitionRoute) {
        switch route {
        case .download: showDownloads = true
        case .torrent(let jobID, _): torrentJobID = jobID
        case .listen(let bookID):
            guard let saved = store.books.first(where: { $0.id == bookID }), store.hasAudio(saved) else {
                error = "The saved audio files are missing. Open your library to relink or download them again."
                return
            }
            do {
                try BookTransferPresentation.play(saved, store: store, player: player)
                openPlayer()
            } catch { self.error = error.localizedDescription }
        }
    }
    private func route(for book: SourceBook) -> ExistingAcquisitionRoute? {
        acquisitionIndex.route(for: book, targetBookID: targetBookID)
    }
    private func request(_ book: SourceBook, alternate: Bool = false) {
        guard busy == nil else { return }
        guard targetBookID == nil || targetBook != nil else { error = LibraryError.missingBook.localizedDescription; return }
        requestGeneration = store.removalGeneration
        requestTarget = targetBookID
        requestRecord = targetBook?.persistentModelID
        requestEdition = targetBook?.sourceSeed.recordingID
        requestDirectory = targetBook?.audioDirectory
        requestTracks = targetBook?.tracksData
        if route(for: book) != nil {
            startAcquisition(book, alternate: alternate, existingOnly: true)
            return
        }
        if let existing = targetBook, store.hasAudio(existing), catalog.package(book.sourceID)?.canDownload == true || owned(book) {
            replacing = book
            replacingAlternate = alternate
        } else { startAcquisition(book, alternate: alternate) }
    }
    private func validateDestination() throws {
        guard requestGeneration == store.removalGeneration, requestTarget == targetBookID,
              requestRecord == targetBook?.persistentModelID, requestEdition == targetBook?.sourceSeed.recordingID,
              requestDirectory == targetBook?.audioDirectory, requestTracks == targetBook?.tracksData else { throw LibraryError.staleAttachment }
    }
    private func cancelAcquisition() {
        acquisitionToken = UUID(); acquisitionTask?.cancel(); acquisitionTask = nil; busy = nil
        error = nil; fileSelectionError = nil
    }
    private func startAcquisition(_ book: SourceBook, alternate: Bool, existingOnly: Bool = false) {
        acquisitionTask?.cancel()
        acquisitionTask = Task { await acquire(book, alternate: alternate, existingOnly: existingOnly) }
    }
    private func validateProvider(_ book: SourceBook, version: String?) throws {
        try validateDestination()
        guard catalog.enabledIDs.contains(book.sourceID), let version,
              catalog.package(book.sourceID)?.version == version else {
            throw SourceError.invalid("This source changed or was disabled. Refresh sources before downloading.")
        }
    }
    private func sameAudibleRecording(_ book: SourceBook) -> Bool {
        ["audible", "audible.catalog", "audible.owned"].contains(seed.sourceID) && ["audible", "audible.catalog", "audible.owned"].contains(book.sourceID) && seed.bookID == book.bookID && seed.sourceMarketplace != nil && seed.sourceMarketplace == book.sourceMarketplace
    }
    @ViewBuilder private func providerRatings(_ book: SourceBook) -> some View {
        if let rating = book.audibleRating, let count = book.audibleRatingCount,
           let raw = SourceRecordingFacts.providerRatingURL(book.audibleURL, hosts: catalog.package(book.sourceID)?.hosts ?? [], provider: "audible"), let url = URL(string: raw) {
            Link("Audible \(rating.formatted(.number.precision(.fractionLength(1))))/5 · \(count.formatted()) ratings", destination: url).font(ListenerTypography.sans(12))
        }
        if let rating = book.goodreadsRating, let count = book.goodreadsRatingCount,
           let raw = SourceRecordingFacts.providerRatingURL(book.goodreadsURL, hosts: catalog.package(book.sourceID)?.hosts ?? [], provider: "goodreads"), let url = URL(string: raw) {
            Link("Goodreads \(rating.formatted(.number.precision(.fractionLength(1))))/5 · \(count.formatted()) ratings", destination: url).font(ListenerTypography.sans(12))
        }
    }
    private func facts(_ book: SourceBook) -> String {
        var parts: [String] = []
        if book.durationSeconds.isFinite, book.durationSeconds > 0, !(sameAudibleRecording(book) && displayedDurationSeconds == book.durationSeconds) { parts.append(durationLabel(book.durationSeconds)) }
        if book.sizeBytes > 0 { parts.append(ByteCountFormatter.string(fromByteCount: book.sizeBytes, countStyle: .file)) }
        if let price = book.price { parts.append(price) }
        if let date = ReleaseDatePresentation.text(book.releaseDate) { parts.append(date) }
        if owned(book) { parts.append("In your Audible library") }
        else if !book.isAudibleRecording, let availability = book.availability, !availability.isEmpty { parts.append(availability) }
        if let language = book.language { parts.append(language) }
        if let date = book.uploadDate { parts.append("Uploaded " + String(date.prefix(10))) }
        if let seeders = book.seeders { parts.append("\(seeders) seeders") }
        return parts.joined(separator: " · ")
    }
    private var selectedFiles: [SourceFile] { files.enumerated().filter { selectedFileIndices.contains($0.offset) }.map(\.element) }
    private func owned(_ book: SourceBook) -> Bool {
        RecordingComparison.confirmedAudible(book, signedIn: accounts.isSignedIn, market: accounts.market.id, library: accounts.library)
    }
    private func actionLabel(_ book: SourceBook) -> String {
        if let route = route(for: book) {
            if case .listen = route { return "Play" }
            return "See Progress"
        }
        if owned(book) { return "Download" }
        if catalog.package(book.sourceID)?.canDownload == true { return "Choose Files…" }
        return catalog.package(book.sourceID)?.raw["acquisition"]["label"].text ?? "Open Source"
    }
    private func actionIcon(_ book: SourceBook) -> String {
        if case .listen = route(for: book) { return "play.fill" }
        if route(for: book) != nil || owned(book) || catalog.package(book.sourceID)?.canDownload == true { return "arrow.down.circle" }
        return "arrow.up.right.square"
    }
    private func save(_ book: SourceBook) throws -> LibraryBook {
        try validateDestination()
        return try store.acquisitionTarget(for: book, targetBookID: requestTarget)
    }
    private func acquire(_ book: SourceBook, alternate: Bool, existingOnly: Bool) async {
        let token = UUID(); acquisitionToken = token
        busy = book.recordingID; error = nil
        defer { if acquisitionToken == token { busy = nil } }
        let version = catalog.package(book.sourceID)?.version
        do {
            try validateProvider(book, version: version)
            let currentIndex = await AcquisitionStatusIndex.snapshot(library: store, downloads: downloads, torrents: torrents)
            guard active, acquisitionToken == token, !Task.isCancelled else { return }
            acquisitionIndex = currentIndex
            try validateProvider(book, version: version)
            if let route = currentIndex.route(for: book, targetBookID: requestTarget) { follow(route); return }
            guard !existingOnly else { throw SourceError.invalid("The previous download is no longer available. Choose a recording again.") }
            if owned(book) {
                try downloads.networkPolicy.requireTransferAllowed()
                let plan = try await AudibleDownloadAdapter.plan(offer: book, account: accounts, alternate: alternate)
                guard active, acquisitionToken == token, !Task.isCancelled else { return }
                try validateProvider(book, version: version)
                guard owned(book) else { throw SourceError.invalid("Refresh the matching Audible library before downloading.") }
                try downloads.networkPolicy.requireTransferAllowed()
                let saved = try save(book)
                if player.currentBookID == saved.id { player.checkpointProgress(); player.stop() }
                _ = try downloads.enqueue(bookID: saved.id, title: saved.title, files: plan.files, allowedHosts: plan.allowedHosts, acquisitionBook: book)
                showDownloads = true
                return
            }
            let producesDownload = catalog.package(book.sourceID)?.canDownload == true
            if producesDownload { try downloads.networkPolicy.requireTransferAllowed() }
            let resolved = try await catalog.resolve(book)
            guard active, acquisitionToken == token, !Task.isCancelled else { return }
            try validateProvider(book, version: version)
            if producesDownload { try downloads.networkPolicy.requireTransferAllowed() }
            switch resolved {
            case .external(let url, _): openURL(url)
            case .stream(let acquisition):
                let saved = try save(book)
                _ = try downloads.enqueueStream(bookID: saved.id, title: saved.title, acquisition: acquisition, allowedHosts: catalog.package(book.sourceID)?.hosts ?? [], acquisitionBook: book)
                showDownloads = true
            case .files(let selected): acquisitionVersion = version; acquisitionBook = book; files = selected; selectedFileIndices = Set(selected.indices); showFiles = true
            case .torrent(let acquisition):
                sourceTorrent = SourceTorrentRequest(acquisition: acquisition, book: book, targetBookID: requestTarget,
                    allowLocalTorrentFixture: SourceFixturePolicy.localTorrentAllowed,
                    validate: { try validateProvider(book, version: version) })
            case .unavailable(let reason): error = reason
            }
        } catch is CancellationError { }
        catch { if active, acquisitionToken == token, !Task.isCancelled { self.error = error.localizedDescription } }
    }
}

struct SourceCover: View {
    let book: SourceBook
    let hosts: Set<String>
    var allowsExternal = false
    var compactPlaceholder = false
    @State private var image: UIImage?
    var body: some View {
        Group {
            if let image { Image(uiImage: image).resizable().scaledToFit() }
            else if compactPlaceholder { CompactBookPlaceholder() }
            else { BookCover(title: book.title) }
        }
            .accessibilityHidden(true)
            .task(id: book.coverURL) {
                image = nil
                #if DEBUG
                guard !ProcessInfo.processInfo.arguments.contains("-source-fixtures") else { return }
                #endif
                guard let raw = book.coverURL, let url = URL(string: raw) else { return }
                let imageHosts = allowsExternal ? Set(url.host.map { [$0] } ?? []) : hosts
                do { image = UIImage(data: try await URLSessionSourceTransport(accept: "image/*").fetch(url, hosts: imageHosts)) } catch { image = nil }
            }
    }
}
