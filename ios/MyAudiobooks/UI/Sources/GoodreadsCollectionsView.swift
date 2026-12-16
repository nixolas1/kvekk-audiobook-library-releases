import SwiftUI

struct GoodreadsCollectionsView: View {
    @Environment(\.listenerPalette) private var palette
    @Bindable var catalog: SourceCatalog
    @Bindable var library: LibraryStore
    var initialURL: URL? = nil
    var embedded = false
    @State private var announcements = TerminalAccessibilityAnnouncer()
    @State private var sourceAnnouncements = TerminalAccessibilityAnnouncer()
    @State private var active = false
    @State private var collection: GoodreadsCollectionsStore
    @State private var selectedBook: SourceBook?
    @State private var acquisitionRoutes: [String: ExistingAcquisitionRoute] = [:]
    @State private var progressRoute: ExistingAcquisitionRoute?
    @Environment(PlaybackService.self) private var player
    @Environment(DownloadStore.self) private var downloads
    @Environment(NativeTorrentStore.self) private var torrents
    @Environment(\.listenerOpenPlayer) private var openPlayer
    @Environment(\.listenerPreferences) private var preferences
    private var sourceFingerprint: String { GoodreadsListeningSourcesChecker.fingerprint(catalog: catalog) }
    private var availabilityContext: String {
        String(active) + sourceFingerprint + AcquisitionStatusIndex.revisionKey(library: library, downloads: downloads, torrents: torrents) + collection.books.map { $0.id + $0.title + $0.author }.joined(separator: "|")
    }
    private var goodreadsEnabled: Bool { catalog.enabledIDs.contains("goodreads") }

    init(catalog: SourceCatalog, library: LibraryStore, initialURL: URL? = nil, retainedStore: GoodreadsCollectionsStore? = nil, embedded: Bool = false) {
        self.catalog = catalog; self.library = library; self.initialURL = initialURL; self.embedded = embedded
        _collection = State(initialValue: retainedStore ?? GoodreadsCollectionsStore())
    }

    @ViewBuilder private func sourceStatus(_ book: SourceBook) -> some View {
        if let route = acquisitionRoutes[book.id] {
            Text(route.isListenRoute ? "On This Device" : "Acquisition in Progress").font(.caption).foregroundStyle(palette.onSurfaceVariant)
        } else { switch collection.sourceStates[book.id] ?? .unchecked {
        case .unchecked: Text("Sources Not Checked").font(.caption).foregroundStyle(palette.onSurfaceVariant)
        case .checking: Text("Checking Sources…").font(.caption).foregroundStyle(palette.onSurfaceVariant)
        case .available(_, let warning):
            Text("Listening Source Found").font(.caption).foregroundStyle(palette.onSurfaceVariant)
            if let warning { Text(warning).font(.caption).foregroundStyle(palette.onSurfaceVariant) }
        case .noMatch: Text("No Match in Checked Sources").font(.caption).foregroundStyle(palette.onSurfaceVariant)
        case .failed(let message): Text("Couldn’t Check Sources: " + message).font(.caption).foregroundStyle(palette.onSurfaceVariant)
        }
        }
    }

    private func open(_ book: SourceBook) {
        guard let route = acquisitionRoutes[book.id] else { selectedBook = book; return }
        switch route {
        case .listen(let id):
            guard let local = library.books.first(where: { $0.id == id }) else { selectedBook = book; return }
            do {
                if player.currentBookID != local.id { try player.load(bookID: local.id, title: local.title, urls: library.urls(for: local), trackIndex: local.trackIndex, positionSeconds: local.positionSeconds, trackTitles: local.tracks.map(\.title)) }
                player.play(); openPlayer()
            } catch { library.errorMessage = error.localizedDescription }
        case .download, .torrent: progressRoute = route
        }
    }

    private func bookRow(_ book: SourceBook) -> some View {
                            Button { open(book) } label: {
                                HStack(alignment: .top, spacing: 12) {
                                    SourceCover(book: book, hosts: ["i.gr-assets.com", "images.gr-assets.com", "s.gr-assets.com"], allowsExternal: false)
                                        .frame(width: 48, height: 64).accessibilityHidden(true)
                                    VStack(alignment: .leading, spacing: 4) {
                                        Text(book.title).foregroundStyle(palette.onSurface)
                                        Text(book.author).font(.subheadline).foregroundStyle(palette.onSurfaceVariant)
                                        Label(acquisitionRoutes[book.id].map { $0.isListenRoute ? "Listen" : "See Progress" } ?? "Find Listening Sources", systemImage: acquisitionRoutes[book.id].map { $0.isListenRoute ? "play.fill" : "arrow.down.circle" } ?? "headphones").font(.caption).foregroundStyle(palette.primary)
                                        sourceStatus(book)
                                    }.frame(maxWidth: .infinity, alignment: .leading)
                                }.frame(maxWidth: .infinity, minHeight: 64, alignment: .leading).contentShape(Rectangle())
                            }.buttonStyle(.plain)
    }

    var body: some View {
        let visibleBooks = collection.visibleBooks
        let eligibleSources = GoodreadsListeningSourcesChecker.eligibleSources(catalog: catalog)
        let failedChecks = collection.sourceStates.values.contains { if case .failed = $0 { return true }; return false }
        ListenerList {
            if !goodreadsEnabled {
                Section {
                    Text("Goodreads is disabled. Enable it in Manage Sources to search public lists.")
                    NavigationLink { SourcesSettingsView(catalog: catalog, store: library, preferences: preferences) } label: { Label("Manage Sources", systemImage: "switch.2") }
                }
            } else {
                if initialURL == nil, collection.page == nil {
                    Section("Search Goodreads Lists") {
                        Text("Find public Goodreads lists by topic, or paste a list URL.")
                            .font(.subheadline).foregroundStyle(palette.onSurfaceVariant)
                        Button("Search Lists", systemImage: "magnifyingglass") { collection.submit() }
                            .disabled(collection.input.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                    }
                }
                if collection.stopped {
                    Section { Text("Loading stopped.").foregroundStyle(palette.onSurfaceVariant); Button("Try Again") { collection.retry() } }
                }
                if collection.isLoading {
                    Section { ProgressView("Loading Goodreads…"); Button("Stop Loading", role: .cancel) { collection.cancel() } }
                }
                if let error = collection.error {
                    Section("Couldn’t Load Goodreads") { Text(error).foregroundStyle(palette.onSurfaceVariant); Button("Try Again") { collection.retry() } }
                }
                if let warning = collection.warning { Text(warning).font(.footnote).foregroundStyle(palette.onSurfaceVariant) }
                if !collection.collections.isEmpty {
                    Section("Lists") {
                        ForEach(collection.collections) { link in
                            NavigationLink { GoodreadsCollectionsView(catalog: catalog, library: library, initialURL: link.url) } label: {
                                VStack(alignment: .leading, spacing: 4) {
                                    Text(link.title)
                                    if let count = link.bookCount { Text("\(count) books on Goodreads").font(.caption).foregroundStyle(palette.onSurfaceVariant) }
                                }.frame(maxWidth: .infinity, minHeight: 44, alignment: .leading).contentShape(Rectangle())
                            }
                        }
                    }
                }
                if !collection.books.isEmpty {
                    Section {
                        Toggle("Only Show with Sources", isOn: Binding(get: { collection.onlyWithSources }, set: { collection.setOnlyWithSources($0) }))
                        if collection.onlyWithSources {
                            Text("\(collection.sourceCheckedCount) of \(collection.sourceEligibleCount) loaded books checked").font(.footnote).foregroundStyle(palette.onSurfaceVariant)
                            if collection.sourceChecksRunning {
                                ProgressView("Checking Listening Sources…")
                                Button("Stop Checking", role: .cancel) { collection.cancelSourceChecks() }
                            } else if collection.hasMoreSourceChecks {
                                Button("Check Next 10 Books") { collection.checkNextSourceBatch() }
                            }
                            if let error = collection.sourceCheckError { Text(failedChecks ? "Some sources couldn’t be checked. Retry to finish." : error).font(.footnote).foregroundStyle(palette.onSurfaceVariant) }
                            if failedChecks { Button("Retry Failed Checks") { collection.retrySourceChecks() }.disabled(collection.sourceChecksRunning) }
                        }
                        DisclosureGroup("Enabled Download Sources") {
                            if eligibleSources.isEmpty { Text("No download sources are enabled. Choose sources in Manage Sources.").font(.subheadline).foregroundStyle(palette.onSurfaceVariant) }
                            ForEach(eligibleSources) { source in Text(source.name).font(.subheadline) }
                            NavigationLink { SourcesSettingsView(catalog: catalog, store: library, preferences: preferences) } label: { Label("Manage Sources", systemImage: "switch.2") }
                        }
                    } footer: { Text(collection.onlyWithSources ? "Checks use your enabled sources. Unchecked books stay hidden." : "Turn on the filter to check your enabled sources.") }
                    if collection.onlyWithSources, visibleBooks.isEmpty {
                        if collection.sourceChecksRunning {
                            Text("Checking loaded books for listening sources. Unchecked books are hidden.").foregroundStyle(palette.onSurfaceVariant)
                        } else if collection.hasMoreSourceChecks || failedChecks {
                            Text("No verified listening matches yet. Some loaded books are unchecked or could not be checked.").foregroundStyle(palette.onSurfaceVariant)
                        } else {
                            Text("No listening matches in the sources checked for these loaded books.").foregroundStyle(palette.onSurfaceVariant)
                        }
                    }
                    Section {
                        ForEach(visibleBooks) { book in
                            bookRow(book)
                        }
                    } header: { Text("Books · \(visibleBooks.count) Shown of \(collection.books.count) Loaded") } footer: { Text("Results reflect your enabled sources.") }
                }
                if collection.hasMore { Button("Load More") { collection.loadMore() } }
                if let page = collection.page {
                    if collection.books.isEmpty && collection.collections.isEmpty && !collection.isLoading { Text("No entries returned by Goodreads.").foregroundStyle(palette.onSurfaceVariant) }
                    Section { Link("Open Collection on Goodreads", destination: page.url) }
                }
            }
        }
        .navigationTitle(embedded ? "Discover" : collection.page?.title ?? "Goodreads Lists")
        .navigationBarTitleDisplayMode(embedded ? .large : .inline)
        .modifier(GoodreadsRootSearch(text: $collection.input, enabled: initialURL == nil))
        .onSubmit(of: .search) { collection.submit() }
        .onAppear { active = true }
        .task(id: availabilityContext) {
            guard active else { return }
            let context = availabilityContext, books = collection.books
            let index = await AcquisitionStatusIndex.snapshot(library: library, downloads: downloads, torrents: torrents)
            let worker = Task.detached(priority: .userInitiated) {
                Dictionary(books.compactMap { book in index.route(for: book, metadataOnly: true).map { (book.id, $0) } }, uniquingKeysWith: { first, _ in first })
            }
            let found = await withTaskCancellationHandler { await worker.value } onCancel: { worker.cancel() }
            guard active, !Task.isCancelled, context == availabilityContext else { return }
            acquisitionRoutes = found
            collection.configureSourceChecks(checker: GoodreadsListeningSourcesChecker(catalog: catalog), fingerprint: sourceFingerprint, locallyAvailableBookIDs: Set(found.keys))
        }
        .task {
            collection.setEnabled(goodreadsEnabled)
            if collection.page == nil, goodreadsEnabled, let initialURL { collection.open(initialURL) }
        }
        .onChange(of: goodreadsEnabled) { _, enabled in
            collection.setEnabled(enabled)
            if enabled, collection.page == nil, let initialURL { collection.open(initialURL) }
        }
        .onChange(of: collection.terminalEvent) { _, event in
            guard let event, active, selectedBook == nil, progressRoute == nil else { return }
            announcements.finish(announcements.begin(), message: event.summary, visible: true)
        }
        .onChange(of: collection.sourceTerminalEvent) { _, event in
            guard let event, active, selectedBook == nil, progressRoute == nil else { return }
            sourceAnnouncements.finish(sourceAnnouncements.begin(), message: event.summary, visible: true)
        }
        .onDisappear { active = false; announcements.cancel(); sourceAnnouncements.cancel(); collection.cancel() }
        .navigationDestination(isPresented: Binding(get: { progressRoute != nil }, set: { if !$0 { progressRoute = nil } })) {
            if let route = progressRoute {
                switch route {
                case .download: DownloadsView(store: library, player: player).navigationTitle("Downloads")
                case .torrent(let jobID, _): NativeTorrentDetailView(id: jobID)
                case .listen: EmptyView()
                }
            }
        }
        .navigationDestination(isPresented: Binding(get: { selectedBook != nil }, set: { if !$0 { selectedBook = nil } })) {
            if let book = selectedBook { SourceDetailView(group: SourceGroup(id: book.id, offers: [book] + collection.knownOffers(for: book)), catalog: catalog, store: library) }
        }
    }
}

private struct GoodreadsRootSearch: ViewModifier {
    @Binding var text: String
    let enabled: Bool
    @ViewBuilder func body(content: Content) -> some View {
        if enabled {
            content.searchable(text: $text, placement: .navigationBarDrawer(displayMode: .always), prompt: "Search Goodreads Lists")
        } else { content }
    }
}

private extension ExistingAcquisitionRoute {
    var isListenRoute: Bool { if case .listen = self { return true }; return false }
}
