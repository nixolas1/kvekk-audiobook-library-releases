import SwiftUI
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
    @State private var sourceID = "all"
    @AppStorage("source.search.sort") private var sort = "best"
    @State private var cachedLocalIDs: [String] = []
    @State private var cachedGroups: [SourceGroup] = []
    @State private var classified: [SearchAvailabilityGroup] = []
    @State private var availableLocalIDs = Set<String>()
    @Environment(DownloadStore.self) private var searchDownloads
    @Environment(AudibleAccountService.self) private var accounts
    @Environment(\.listenerPreferences) private var preferences
    private var audioKey: String {
        let files = store.books.map { book in [book.id, book.audioDirectory ?? "", book.tracks.map(\.filename).joined(separator: "|")].joined(separator: "|") }.joined(separator: "|")
        return files + String(store.isImporting) + searchDownloads.jobs.filter { $0.state == .ready }.map(\.id).joined(separator: "|")
    }
    private var displayKey: String {
        let ready = searchDownloads.jobs.filter { $0.state == .ready }.map(\.id).joined(separator: "|")
        let providers = catalog.enabledIDs.sorted().joined(separator: "|")
        let owned = accounts.library.map(\.id).joined(separator: "|")
        let groups = catalog.groups.map { group in
            group.id + group.offers.map { $0.id + $0.title + $0.author + ($0.series ?? "") + ($0.language ?? "") }.joined(separator: "|")
        }.joined(separator: "|")
        let saved = store.books.map { book in
            [book.id, book.title, book.author, book.series ?? "", book.sourceID ?? "", book.sourceBookID ?? "", book.audioDirectory ?? "", book.tracks.map(\.filename).joined(separator: "|")].joined(separator: "|")
        }.joined(separator: "|")
        return [query, sort, String(describing: languages.filter), String(revealLanguages), availableLocalIDs.sorted().joined(separator: "|"), String(store.isImporting), ready, providers, accounts.market.id, String(accounts.isSignedIn), owned, groups, saved].joined(separator: "|")
    }
    var body: some View {
        List {
            Picker("Source", selection: $sourceID) {
                Text("All Sources").tag("all")
                ForEach(catalog.enabledPackages) { source in Text(source.name).tag(source.id) }
            }.pickerStyle(.menu)
            NavigationLink {
                SourcesSettingsView(catalog: catalog, store: store, preferences: preferences)
            } label: {
                Label("Manage Sources", systemImage: "switch.2")
            }
            Section {
                if catalog.enabledPackages.isEmpty { Text("Enable a source in Manage Sources to search catalogs.").foregroundStyle(.secondary) }
                else if query.isEmpty { Text("Search titles, authors or series. Submit to search your enabled catalogs.").foregroundStyle(.secondary) }
                else if catalog.searchedQuery != query || (catalog.groups.isEmpty && !catalog.isLoading) { Button("Search Sources", systemImage: "magnifyingglass") { submit() } }
            }
            if catalog.isLoading { ProgressView("Searching sources…") }
            if !visibleGroups.isEmpty || !localMatches.isEmpty {
                Picker("Sort Results", selection: $sort) { Text("Best Match").tag("best"); Text("Title").tag("title"); Text("Series Order").tag("series") }.pickerStyle(.menu)
                let available = classified.filter { $0.bucket == .available }
                let downloads = classified.filter { $0.bucket == .downloadSources }
                let without = classified.filter { $0.bucket == .withoutSources }
                let onDevice = orderedLocalMatches.filter { availableLocalIDs.contains($0.id) }
                let savedMetadata = orderedLocalMatches.filter { !availableLocalIDs.contains($0.id) }
                if !available.isEmpty || !onDevice.isEmpty {
                    Section("Available to Listen") {
                        ForEach(onDevice) { book in localRow(book, status: "On This Device") }
                        sourceRows(available)
                    }
                }
                if !downloads.isEmpty {
                    Section { sourceRows(downloads) } header: { Text("Download Sources") } footer: { Text("These sources support downloads. Files and availability are checked when you open the recording.") }
                }
                if !without.isEmpty || !savedMetadata.isEmpty {
                    DisclosureGroup("Without Sources (\(without.count + savedMetadata.count))") {
                        ForEach(savedMetadata) { book in localRow(book, status: "Saved Metadata • Audio Not on This Device") }
                        sourceRows(without)
                    }
                }
            } else if !catalog.searchedQuery.isEmpty && !catalog.isLoading && catalog.errors.isEmpty {
                Text("No source results for “\(catalog.searchedQuery)”. Try a shorter title or another source.").foregroundStyle(.secondary)
            }
            if !catalog.errors.isEmpty || !catalog.loadErrors.isEmpty {
                DisclosureGroup("Source Status · \(catalog.errors.count + catalog.loadErrors.count) Issues") {
                    ForEach(catalog.loadErrors, id: \.self) { Text($0).foregroundStyle(.secondary) }
                    ForEach(catalog.errors.keys.sorted(), id: \.self) { id in
                        VStack(alignment: .leading, spacing: 4) {
                            Text(catalog.package(id)?.name ?? id).font(.subheadline.weight(.semibold))
                            Text(catalog.errors[id] ?? "").font(.footnote).foregroundStyle(.secondary)
                        }
                    }
                    Button("Try Again") { submit() }
                }.font(.subheadline)
            }

        }
        .listStyle(.plain)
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
            let saved = store.books.map { CatalogSearchLocalSnapshot(id: $0.id, book: $0.sourceSeed) }
            let audioIDs = availableLocalIDs
            let providers = catalog.enabledPackages.map(SearchAvailabilityProvider.init)
            let owned = accounts.isSignedIn ? Set(accounts.library.map(\.id)) : [], market = accounts.isSignedIn ? accounts.market.id : nil
            let worker = Task.detached(priority: .userInitiated) {
                let groups = originalGroups.compactMap { group -> SourceGroup? in
                    let offers = reveal ? group.offers : group.offers.filter(language.accepts)
                    return offers.isEmpty ? nil : SourceGroup(id: group.id, offers: offers)
                }
                let display = try CatalogSearchDisplayProjection.make(query: query, sort: sort, groups: groups, saved: saved, suppressLocalIDs: audioIDs)
                let availability = try SearchAvailabilityProjection.make(groups: display.groups, providers: providers, ownedAudibleIDs: owned, marketplace: market)
                return (display, availability)
            }
            let result = await withTaskCancellationHandler { try? await worker.value } onCancel: { worker.cancel() }
            guard !Task.isCancelled, let result else { return }
            cachedLocalIDs = result.0.localIDs; cachedGroups = result.0.groups; classified = result.1
        }
        .toolbar { ToolbarItem(placement: .topBarTrailing) {
            Menu("Languages", systemImage: "globe") {
                NavigationLink("Language Preferences") { LanguagePreferencesView() }
                if languages.filter.active { Toggle("Show Hidden Languages", isOn: $revealLanguages) }
            }
        } }
        .onChange(of: query) { _, value in if value != catalog.searchedQuery { catalog.clear() } }
        .onChange(of: catalog.enabledIDs) { _, enabled in if sourceID != "all" && !enabled.contains(sourceID) { sourceID = "all" } }
        .onChange(of: sourceID) { _, _ in submit() }
        .onAppear { searchVisible = true; if let focusedSourceID, sourceID != focusedSourceID { sourceID = focusedSourceID } }
        .onChange(of: catalog.terminalSearch) { _, event in
            guard let event, searchVisible, selectedGroup == nil else { return }
            let summary = "Search finished. \(event.bookCount) results." + (event.errorCount == 0 ? "" : " \(event.errorCount) sources couldn’t be checked. See Source Status.")
            terminalAnnouncements.finish(terminalAnnouncements.begin(), message: summary, visible: true)
        }
        .onDisappear { searchVisible = false; terminalAnnouncements.cancel(); catalog.cancel() }
        .navigationDestination(isPresented: Binding(get: { selectedGroup != nil }, set: { if !$0 { selectedGroup = nil } })) {
            if let group = selectedGroup { SourceDetailView(group: group, catalog: catalog, store: store) }
        }
    }
    @ViewBuilder private func localRow(_ book: LibraryBook, status: String) -> some View {
        Button { openBook(book) } label: {
            VStack(alignment: .leading) { Text(book.title).font(.headline); Text(book.author).font(.subheadline).foregroundStyle(.secondary); Text(status).font(.caption).foregroundStyle(.secondary) }.frame(maxWidth: .infinity, minHeight: 64, alignment: .leading).contentShape(Rectangle())
        }
    }
    @ViewBuilder private func sourceRows(_ entries: [SearchAvailabilityGroup]) -> some View {
        let providerNames = Dictionary(catalog.enabledPackages.map { ($0.id, $0.name) }, uniquingKeysWith: { first, _ in first })
        ForEach(entries) { entry in
            Button { selectedGroup = entry.group } label: {
                HStack(alignment: .top, spacing: 12) {
                    SourceCover(book: entry.group.book, hosts: catalog.package(entry.group.book.sourceID)?.hosts ?? [], allowsExternal: catalog.package(entry.group.book.sourceID)?.raw["coverPolicy"].text == "any-https").frame(width: 48, height: 66)
                    VStack(alignment: .leading, spacing: 4) { Text(entry.group.book.title).font(.headline); Text(entry.group.book.author).font(.subheadline).foregroundStyle(.secondary); Text(providerSummary(entry.group, names: providerNames)).font(.caption).foregroundStyle(.secondary); Text(entry.message).font(.caption).foregroundStyle(.secondary) }.accessibilityElement(children: .combine)
                }.padding(.vertical, 4).frame(maxWidth: .infinity, minHeight: 80, alignment: .leading).contentShape(Rectangle())
            }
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
        return cachedLocalIDs.compactMap { lookup[$0] }
    }
    private var orderedLocalMatches: [LibraryBook] { localMatches }
    private var visibleGroups: [SourceGroup] { cachedGroups }
    private func submit() {
        if let browseTopic, query == browseTopic { catalog.browse(query, sourceID: sourceID == "all" ? nil : sourceID) }
        else { catalog.search(query, sourceID: sourceID == "all" ? nil : sourceID) }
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
    private var matchKey: String {
        let rows: [String] = store.books.map { book in
            let fields: [String] = [book.id, book.title, book.author, book.series ?? "", book.sourceID ?? "", book.sourceBookID ?? ""]
            return fields.joined()
        }
        return group.id + rows.joined(separator: "|")
    }
    private var existing: LibraryBook? { store.books.first { $0.id == existingID } }
    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 20) {
                VStack(spacing: 24) {
                    SourceCover(book: group.book, hosts: catalog.package(group.book.sourceID)?.hosts ?? [], allowsExternal: catalog.package(group.book.sourceID)?.raw["coverPolicy"].text == "any-https").frame(width: 150, height: 200)
                    BookDetailMetadata(book: group.book, catalog: catalog, store: store, player: player, showPlayer: $showPlayer)
                }.padding(.top, 8)
                if let existing {
                    NavigationLink("Open saved book") { BookDetailView(book: existing, store: store, player: player, showPlayer: $showPlayer, catalog: catalog) }
                    if store.hasAudio(existing) {
                        Button("Play", systemImage: "play.fill") {
                            do {
                                if player.currentBookID != existing.id { try player.load(bookID: existing.id, title: existing.title, urls: store.urls(for: existing), trackIndex: existing.trackIndex, positionSeconds: existing.positionSeconds, trackTitles: existing.tracks.map(\.title)) }
                                player.play(); showPlayer = true
                            } catch { store.errorMessage = error.localizedDescription }
                        }.buttonStyle(.borderedProminent).foregroundStyle(palette.onPrimary)
                    }
                }
                SourceOffersView(seed: group.book, seedOffers: group.offers, targetBookID: existing?.id, catalog: catalog, store: store, showsLibraryAction: true).environment(\.listenerOpenPlayer, { showPlayer = true })
                BookCompactActions(book: group.book, store: store, target: existing, showsCompletion: false)
                RelatedDiscoveryView(seed: group.book, catalog: catalog, store: store, player: player, showPlayer: $showPlayer)
                if !group.summary.isEmpty { CompactBookSummary(text: group.summary) }
            }.padding(20)
        }.listenerPage().navigationTitle("").navigationBarTitleDisplayMode(.inline)
            .task(id: matchKey) {
                let seed = group.book, saved = store.books.map { CatalogSearchLocalSnapshot(id: $0.id, book: $0.sourceSeed) }
                let worker = Task.detached(priority: .userInitiated) { try SavedRecordingMatchProjection.uniqueID(for: seed, in: saved) }
                let result = await withTaskCancellationHandler { try? await worker.value } onCancel: { worker.cancel() }
                guard !Task.isCancelled else { return }; existingID = result
            }
            .onChange(of: showPlayer) { _, value in if value { showPlayer = false; openPlayer() } }
    }
}

struct SourceOffersView: View {
    let seed: SourceBook
    let targetBookID: String?
    let displayedDurationSeconds: Double?
    let showsLibraryAction: Bool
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
    @State private var loadingTorrent = false
    @State private var expanded = true
    @State private var diagnostics = false
    @State private var replacing: SourceBook?
    @State private var active = false
    @State private var acquisitionToken = UUID()
    @State private var details: [String: SourceBook] = [:]
    @State private var detailErrors: [String: String] = [:]
    @State private var refreshToken = UUID()
    @State private var acquisitionTask: Task<Void, Never>?
    @State private var acquisitionIndex = AcquisitionStatusIndex()
    @State private var acquisitionVersion: String?
    init(seed: SourceBook, seedOffers: [SourceBook] = [], targetBookID: String? = nil, catalog: SourceCatalog, store: LibraryStore, displayedDurationSeconds: Double? = nil, showsLibraryAction: Bool = false) {
        self.seed = seed; self.targetBookID = targetBookID; self.catalog = catalog; self.store = store
        self.displayedDurationSeconds = displayedDurationSeconds
        self.showsLibraryAction = showsLibraryAction
        _expanded = State(initialValue: !SourceRecordingFacts.isFutureRelease(seed.releaseDate))
        self.seedOffers = seedOffers
    }
    private var providerKey: String {
        catalog.enabledPackages.map { $0.id + ":" + $0.version }.sorted().joined(separator: "|")
    }
    private var hydrationKey: String {
        providerKey + refreshToken.uuidString + visibleOffers.map(\.id).joined(separator: "|")
    }
    private var sessionLoading: Bool { session?.isLoading ?? true }
    private var visibleOffers: [SourceBook] { offerProjection.offers.filter { catalog.package($0.sourceID) != nil && catalog.enabledIDs.contains($0.sourceID) } }
    var body: some View {
        let preferredID = preferredAcquisitionID
        let promoted = showsLibraryAction ? visibleOffers.first(where: { owned($0) }) : nil
        let projectionRequest = session?.projectionRequest(ownedAudibleIDs: accounts.isSignedIn ? Set(accounts.library.map(\.id)) : [], marketplace: accounts.isSignedIn ? accounts.market.id : nil)
        VStack(alignment: .leading, spacing: 8) {
            if let promoted {
                acquisitionAction(details[promoted.id] ?? promoted, prominent: true)
                AudibleDownloadEstimate(asin: promoted.bookID, marketID: promoted.sourceMarketplace ?? accounts.market.id, account: accounts)
                PortableAudioFormatHelp()
                offerMenu(details[promoted.id] ?? promoted)
            }
            if showsLibraryAction { BookSaveAction(book: seed, store: store, saved: store.books.first { $0.id == targetBookID }) }
            HStack {
                Button { expanded.toggle() } label: { HStack { Text("Sources").font(ListenerTypography.serif(22)); Spacer(); Image(systemName: expanded ? "chevron.up" : "chevron.down") } }.buttonStyle(.plain)
                Spacer()
                Button("Refresh Sources", systemImage: "arrow.clockwise") { refreshToken = UUID(); session?.refresh() }.labelStyle(.iconOnly).frame(minWidth: 44, minHeight: 44)
            }
            if expanded {
                if sessionLoading {
                    let pending = offerProjection.statuses.filter(\.loading).map { $0.source.name }
                    HStack(alignment: .top) {
                        ProgressView().accessibilityHidden(true)
                        Text(pending.isEmpty ? "Starting source checks…" : "Still Checking: " + pending.prefix(2).joined(separator: ", ") + (pending.count > 2 ? " and \(pending.count - 2) More" : ""))
                            .font(.footnote).foregroundStyle(.secondary)
                    }
                }
                ForEach(visibleOffers.filter { catalog.package($0.sourceID)?.metadataOnly != true && $0.id != promoted?.id }) { original in
                    let book = details[original.id] ?? original
                    VStack(alignment: .leading, spacing: 8) {
                        Text(catalog.package(book.sourceID)?.name ?? book.sourceID).font(.subheadline.weight(.semibold))
                        if let narrator = book.narrator, !narrator.isEmpty, !(sameAudibleRecording(book) && narrator == seed.narrator) { Text(narrator).font(ListenerTypography.sans(14)).foregroundStyle(.secondary) }
                        if !facts(book).isEmpty { Text(facts(book)).font(ListenerTypography.sans(12)).foregroundStyle(.secondary) }
                        providerRatings(book)
                        acquisitionAction(book, prominent: book.id == preferredID)
                        offerMenu(book)
                        if busy == book.id { ProgressView(loadingTorrent ? "Loading torrent file list…" : "Checking source…") }
                    }.padding(14).frame(maxWidth: .infinity, alignment: .leading).background(palette.surface).clipShape(RoundedRectangle(cornerRadius: 12)).overlay(RoundedRectangle(cornerRadius: 12).stroke(palette.outlineVariant))
                }
                if !visibleOffers.contains(where: { catalog.package($0.sourceID)?.metadataOnly != true }) && !sessionLoading { Text("No matching recordings from your enabled sources.").font(ListenerTypography.sans(14)).foregroundStyle(.secondary) }
                if visibleOffers.contains(where: { catalog.package($0.sourceID)?.metadataOnly == true }) {
                    DisclosureGroup("Book metadata") {
                        ForEach(visibleOffers.filter { catalog.package($0.sourceID)?.metadataOnly == true }) { original in
                            let book = details[original.id] ?? original
                            VStack(alignment: .leading, spacing: 4) {
                                Text(catalog.package(book.sourceID)?.name ?? book.sourceID).font(.caption.weight(.semibold))
                                Text("Metadata only; no audiobook download").font(ListenerTypography.sans(12)).foregroundStyle(.secondary)
                                providerRatings(book)
                                if !facts(book).isEmpty { Text(facts(book)).font(ListenerTypography.sans(12)).foregroundStyle(.secondary) }
                            }.padding(.vertical, 4)
                        }
                    }.font(ListenerTypography.sans(14))
                }
                DisclosureGroup("\(offerProjection.statuses.filter { !$0.loading }.count) of \(offerProjection.statuses.count) sources checked", isExpanded: $diagnostics) {
                    ForEach(offerProjection.statuses) { status in
                        VStack(alignment: .leading, spacing: 6) {
                            Text(status.source.name).font(ListenerTypography.sans(14, weight: .medium))
                            Text(status.message).font(ListenerTypography.sans(12)).foregroundStyle(palette.onSurfaceVariant)
                            Button("More Results…") { browsingSource = status.source }.font(ListenerTypography.sans(14))
                        }.frame(maxWidth: .infinity, alignment: .leading).padding(.vertical, 6)
                    }
                    ForEach(detailErrors.keys.sorted(), id: \.self) { id in Text(detailErrors[id] ?? "").font(ListenerTypography.sans(12)).foregroundStyle(.secondary) }
                }
            }
        }
        .task(id: AcquisitionStatusIndex.revisionKey(library: store, downloads: downloads, torrents: torrents) + String(describing: acquisitionScenePhase)) {
            let revision = AcquisitionStatusIndex.revisionKey(library: store, downloads: downloads, torrents: torrents)
            let snapshot = await AcquisitionStatusIndex.snapshot(library: store, downloads: downloads, torrents: torrents)
            guard !Task.isCancelled, revision == AcquisitionStatusIndex.revisionKey(library: store, downloads: downloads, torrents: torrents) else { return }
            acquisitionIndex = snapshot
        }
        .task(id: projectionRequest) {
            guard let projectionRequest else { return }
            let worker = Task.detached(priority: .userInitiated) { try BookOfferProjection.make(projectionRequest) }
            let projected = await withTaskCancellationHandler { try? await worker.value } onCancel: { worker.cancel() }
            guard !Task.isCancelled, let projected else { return }
            offerProjection = projected
        }
        .navigationDestination(isPresented: Binding(get: { browsingSource != nil }, set: { if !$0 { browsingSource = nil } })) {
            if let source = browsingSource {
                SourceOfferResultsView(source: source, initialQuery: seed.detailSearchTitle,
                    initialBooks: offerProjection.statuses.first(where: { $0.id == source.id })?.results ?? [], catalog: catalog, store: store)
            }
        }
        .confirmationDialog("Replace this book’s downloaded audio?", isPresented: Binding(get: { replacing != nil }, set: { if !$0 { replacing = nil } }), titleVisibility: .visible) {
            Button("Choose replacement audio", role: .destructive) { if let replacing { startAcquisition(replacing) }; replacing = nil }
            Button("Cancel", role: .cancel) { replacing = nil }
        } message: { Text("The recording you choose will replace this book’s audio. Its saved library identity and listening position are kept.") }
        .task(id: hydrationKey) {
            guard let session else { return }
            let key = hydrationKey
            details = [:]; detailErrors = [:]
            for original in visibleOffers {
                do {
                    let detail = try await session.catalog.details(original)
                    guard !Task.isCancelled, key == hydrationKey else { return }
                    if detail.id == original.id && seed.matchesDetailOffer(detail) { details[original.id] = detail }
                } catch is CancellationError { return }
                catch {
                    guard !Task.isCancelled, key == hydrationKey else { return }
                    detailErrors[original.id] = "\(catalog.package(original.sourceID)?.name ?? original.sourceID): \(error.localizedDescription)"
                }
            }
        }
        .alert("Audio Couldn’t Be Opened", isPresented: Binding(get: { error != nil && !showFiles }, set: { if !$0 { error = nil } })) {
            Button("OK", role: .cancel) { error = nil }
        } message: {
            Text(error ?? "Try again or choose another source.")
        }
        .onChange(of: providerKey) { _, _ in cancelAcquisition(); replacing = nil; showFiles = false; acquisitionBook = nil }
        .task {
            active = true
            // Session construction belongs to lifecycle work, never a repeatedly evaluated View.init.
            if session == nil { session = BookOfferSession(seed: seed, catalog: catalog, seedOffers: seedOffers) }
            session?.start()
        }
        .onDisappear { active = false; cancelAcquisition(); session?.cancel() }
        .navigationDestination(isPresented: $showDownloads) { DownloadsView(store: store, player: player).navigationTitle("Downloads") }
        .navigationDestination(isPresented: Binding(get: { torrentJobID != nil }, set: { if !$0 { torrentJobID = nil } })) {
            if let torrentJobID { NativeTorrentDetailView(id: torrentJobID) }
        }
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
                            }.buttonStyle(.borderedProminent).foregroundStyle(palette.onPrimary).disabled(selectedFiles.isEmpty)
                        }
                        let total = selectedFiles.compactMap(\.expectedBytes).reduce(Int64(0)) { sum, bytes in
                            let next = sum.addingReportingOverflow(bytes); return next.overflow ? Int64.max : next.partialValue
                        }
                        Text("\(selectedFiles.count) of \(files.count) files selected" + (total > 0 ? " · " + ByteCountFormatter.string(fromByteCount: total, countStyle: .file) : ""))
                        Text("Completed files are kept when paused. Selecting part of a recording downloads only those files.").font(ListenerTypography.sans(12)).foregroundStyle(.secondary)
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
                                    Image(systemName: selectedFileIndices.contains(index) ? "checkmark.square.fill" : "square").font(.system(size: 22)).frame(width: 32)
                                    VStack(alignment: .leading, spacing: 4) { Text("\(index + 1). \(file.title)").font(ListenerTypography.sans(14)); if let bytes = file.expectedBytes { Text(ByteCountFormatter.string(fromByteCount: bytes, countStyle: .file)).font(ListenerTypography.sans(12)).foregroundStyle(.secondary) } }
                                    Spacer()
                                }.frame(minHeight: 56).contentShape(Rectangle())
                            }.buttonStyle(.plain).accessibilityAddTraits(selectedFileIndices.contains(index) ? .isSelected : [])
                        }
                    }
                    Section { Text("These are the source’s ordered original files.").foregroundStyle(.secondary) }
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
                if player.currentBookID != saved.id { try player.load(bookID: saved.id, title: saved.title, urls: store.urls(for: saved), trackIndex: saved.trackIndex, positionSeconds: saved.positionSeconds, trackTitles: saved.tracks.map(\.title)) }
                player.play(); openPlayer()
            } catch { self.error = error.localizedDescription }
        }
    }
    private func request(_ book: SourceBook) {
        if acquisitionIndex.route(for: book) != nil { startAcquisition(book); return }
        let existing = targetBookID.flatMap { id in store.books.first { $0.id == id } } ?? store.books.first { book.matchesDetailOffer($0.sourceSeed) }
        if let existing, store.hasAudio(existing), (catalog.package(book.sourceID)?.canDownload == true || owned(book)) { replacing = book }
        else { startAcquisition(book) }
    }
    private func cancelAcquisition() {
        acquisitionToken = UUID(); acquisitionTask?.cancel(); acquisitionTask = nil; busy = nil; loadingTorrent = false
        error = nil; fileSelectionError = nil
    }
    private func startAcquisition(_ book: SourceBook) {
        acquisitionTask?.cancel()
        acquisitionTask = Task { await acquire(book) }
    }
    private func validateProvider(_ book: SourceBook, version: String?) throws {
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
        if book.durationSeconds > 0, !(sameAudibleRecording(book) && displayedDurationSeconds == book.durationSeconds) { parts.append(durationLabel(book.durationSeconds)) }
        if book.sizeBytes > 0 { parts.append(ByteCountFormatter.string(fromByteCount: book.sizeBytes, countStyle: .file)) }
        if let price = book.price { parts.append(price) }
        if let date = book.releaseDate { parts.append(String(date.prefix(10))) }
        if owned(book) { parts.append("In your Audible library") }
        else if let availability = book.availability { parts.append(availability) }
        if let language = book.language { parts.append(language) }
        if let date = book.uploadDate { parts.append("Uploaded " + String(date.prefix(10))) }
        if let seeders = book.seeders { parts.append("\(seeders) seeders") }
        return parts.joined(separator: " · ")
    }
    private var selectedFiles: [SourceFile] { files.enumerated().filter { selectedFileIndices.contains($0.offset) }.map(\.element) }
    private func ownedSaved(_ book: SourceBook) -> LibraryBook? { store.books.first { owned in AudibleMarket.all.contains { AudibleCatalogOwnership.matches(book, owned: owned, market: $0) } } }
    private func owned(_ book: SourceBook) -> Bool {
        book.sourceID == "audible" && accounts.isSignedIn && book.sourceMarketplace == accounts.market.id && accounts.library.contains { $0.id == book.bookID }
    }
    private func offerMenu(_ book: SourceBook) -> some View {
                        Menu {
                            if let raw = book.sourceURL, let url = URL(string: raw), url.scheme == "https", url.host != nil {
                                Link("Open Recording Page", destination: url)
                            }
                            if book.sourceID == "audible" && !owned(book) {
                                NavigationLink(accounts.isSignedIn ? "Refresh Audible Library" : "Sign In to Audible") {
                                    AudibleAccountView(service: accounts, catalog: catalog, store: store) { item, market in
                                        var selected = SourceBook(sourceID: "audible.owned", bookID: item.id, title: item.title, author: item.author, summary: item.summary, coverURL: item.coverURL?.absoluteString, series: item.series, narrator: item.narrator, releaseDate: item.releaseDate, durationSeconds: item.durationSeconds ?? 0, sizeBytes: 0, price: nil, availability: nil, tags: [])
                                        selected.sourceMarketplace = market.id
                                        let saved = try store.acquisitionTarget(for: selected)
                                        if ["audible", "audible.owned"].contains(saved.sourceID ?? ""), saved.sourceBookID == item.id { try store.setSourceMarketplace(bookID: saved.id, marketplace: market.id) }
                                    }
                                }
                            }
                            if let package = catalog.package(book.sourceID), package.raw["execution"].text == "declarative-html", package.raw["capabilities"].strings.contains("account.sign-in") {
                                NavigationLink("Source Account (Optional)") { HTMLSourceAccountView(package: package) }
                            }
                            if let source = offerProjection.statuses.first(where: { $0.id == book.sourceID })?.source {
                                Button("More Results…", systemImage: "magnifyingglass") { browsingSource = source }
                            }
                        } label: { Label("More Options", systemImage: "ellipsis").font(.subheadline).frame(minHeight: 44).contentShape(Rectangle()) }
                        .accessibilityLabel("More Options for " + (catalog.package(book.sourceID)?.name ?? book.sourceID))
    }
    private var preferredAcquisitionID: String? {
        visibleOffers.first { catalog.package($0.sourceID)?.canDownload == true || owned($0) }?.id
    }
    @ViewBuilder private func acquisitionAction(_ book: SourceBook, prominent: Bool) -> some View {
        if prominent {
            Button { request(book) } label: { Text(actionLabel(book)).frame(maxWidth: .infinity, minHeight: 48) }.buttonStyle(.borderedProminent).controlSize(.large).foregroundStyle(palette.onPrimary).disabled(busy != nil)
        } else {
            Button(actionLabel(book)) { request(book) }.buttonStyle(.bordered).controlSize(.large).disabled(busy != nil)
        }
    }
    private func actionLabel(_ book: SourceBook) -> String {
        if let route = acquisitionIndex.route(for: book) {
            if case .listen = route { return "Listen" }
            return "See Progress"
        }
        if let saved = ownedSaved(book), store.hasAudio(saved) { return saved.positionSeconds > 0 ? "Continue Listening" : "Play" }
        if owned(book) { return "Download from Audible" }
        if catalog.package(book.sourceID)?.raw["execution"].text == "declarative-html" { return "Choose Files…" }
        if catalog.package(book.sourceID)?.canDownload == true { return "Choose Files…" }
        return catalog.package(book.sourceID)?.raw["acquisition"]["label"].text ?? "Open Source"
    }
    private func save(_ book: SourceBook) throws -> LibraryBook {
        try store.acquisitionTarget(for: book, targetBookID: targetBookID)
    }
    private func acquire(_ book: SourceBook) async {
        let token = UUID(); acquisitionToken = token
        busy = book.id; loadingTorrent = false; error = nil
        defer { if acquisitionToken == token { busy = nil; loadingTorrent = false } }
        let version = catalog.package(book.sourceID)?.version
        do {
            try validateProvider(book, version: version)
            let currentIndex = await AcquisitionStatusIndex.snapshot(library: store, downloads: downloads, torrents: torrents)
            guard active, acquisitionToken == token, !Task.isCancelled else { return }
            acquisitionIndex = currentIndex
            if let route = currentIndex.route(for: book) { follow(route); return }
            if let saved = ownedSaved(book), store.hasAudio(saved) {
                if player.currentBookID != saved.id { try player.load(bookID: saved.id, title: saved.title, urls: store.urls(for: saved), trackIndex: saved.trackIndex, positionSeconds: saved.positionSeconds, trackTitles: saved.tracks.map(\.title)) }
                player.play(); openPlayer(); return
            }
            if owned(book) {
                try downloads.networkPolicy.requireTransferAllowed()
                let plan = try await AudibleDownloadAdapter.plan(offer: book, account: accounts)
                guard active, acquisitionToken == token, !Task.isCancelled else { return }
                try validateProvider(book, version: version)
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
                loadingTorrent = true
                let priorJobIDs = Set(torrents.jobs.map(\.id))
                let jobID = try await SourceTorrentAcquisitionAdapter.start(acquisition: acquisition, book: book, store: store, torrents: torrents, targetBookID: targetBookID, allowLocalTorrentFixture: SourceFixturePolicy.localTorrentAllowed)
                guard active, acquisitionToken == token, !Task.isCancelled,
                      catalog.enabledIDs.contains(book.sourceID), catalog.package(book.sourceID)?.version == version else { if !priorJobIDs.contains(jobID) { torrents.cancel(id: jobID) }; return }
                torrentJobID = jobID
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
    @State private var image: UIImage?
    var body: some View {
        Group { if let image { Image(uiImage: image).resizable().scaledToFit() } else { BookCover(title: book.title) } }
            .accessibilityHidden(true)
            .task(id: book.coverURL) {
                image = nil
                guard !ProcessInfo.processInfo.arguments.contains("-source-fixtures"), let raw = book.coverURL, let url = URL(string: raw) else { return }
                let imageHosts = allowsExternal ? Set(url.host.map { [$0] } ?? []) : hosts
                do { image = UIImage(data: try await URLSessionSourceTransport(accept: "image/*").fetch(url, hosts: imageHosts)) } catch { image = nil }
            }
    }
}
