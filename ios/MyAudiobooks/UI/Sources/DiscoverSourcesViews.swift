import SwiftUI
import SharedCore

struct DiscoverView: View {
    @Bindable var store: LibraryStore
    @Bindable var player: PlaybackService
    @Bindable var catalog: SourceCatalog
    @Binding var showPlayer: Bool
    let preferences: UserDefaults
    @Binding var searchOpen: Bool
    @Binding var query: String
    let search: (String) -> Void
    @Environment(\.listenerPalette) private var palette
    @Environment(AudibleAccountService.self) private var accounts
    @Environment(ReleaseAgendaStore.self) private var releaseAgenda
    @Environment(\.scenePhase) private var scenePhase
    @State private var pendingReleaseBook: SourceBook?
    @State private var announcements = TerminalAccessibilityAnnouncer()
    @State private var active = false
    @State private var discovery = PersonalDiscoveryStore()
    @Environment(LanguagePreferences.self) private var languages
    @State private var revealLanguages = false
    @State private var mode = "For you"
    @State private var goodreadsLists = GoodreadsCollectionsStore()
    @State private var hidden = Set<String>()
    @State private var detailsOpen = false
    @State private var hiddenBook: SourceBook?
    @Environment(\.listenerOpenBook) private var openBook
    @State private var selectedBook: SourceBook?
    @State private var causalTitle: String?
    @State private var causalBooks: [SourceBook] = []
    @State private var newAudible: [SourceBook] = []
    @State private var preparedNext: [SourceBook] = []
    @State private var preparedReleases: [SourceBook] = []
    @State private var preparedLocalIDs: [String: String] = [:]
    @State private var preparedRelated: [SourceBook] = []
    @State private var relatedReasons: [String: String] = [:]
    @State private var seriesReadBook: SourceBook?
    @State private var seriesReadCandidates: [SourceBook] = []
    private var authors: [String] {
        let followed = store.follows.filter { $0.kind == "author" }.map(\.name)
        let listened = store.books.filter { $0.finished || $0.lastPlayedAt != nil || $0.positionSeconds > 0 }.sorted { ($0.lastPlayedAt ?? .distantPast) > ($1.lastPlayedAt ?? .distantPast) }.map(\.author)
        return Array(NSOrderedSet(array: followed + listened)).compactMap { $0 as? String }.filter { $0 != "Unknown author" }
    }
    @State private var preparedVisible: [SourceBook] = []
    @State private var preparedSeries: [String] = []
    @State private var suggestedTopics: [String] = []
    private var series: [String] { preparedSeries }
    private var next: [SourceBook] { preparedNext }
    private var releases: [SourceBook] { preparedReleases }
    private var related: [SourceBook] { preparedRelated }
    private var rankingKey: Int {
        var hash = Hasher(); hash.combine(discovery.candidates); hash.combine(seriesReadCandidates)
        for book in store.books {
            hash.combine(book.id); hash.combine(book.title); hash.combine(book.author); hash.combine(book.series)
            hash.combine(book.summary); hash.combine(book.releaseDate); hash.combine(book.finished)
            hash.combine(book.lastPlayedAt != nil)
        }
        for row in store.discoveryFeedback { hash.combine(row.text("bookJson")); hash.combine(row.text("verdict")) }
        for follow in store.follows { hash.combine(follow.id) }
        hash.combine(accounts.market.id)
        hash.combine(hidden); hash.combine(catalog.enabledIDs)
        for package in catalog.packages { hash.combine(package.id); hash.combine(package.metadataOnly) }
        return hash.finalize()
    }
    private func prepareRecommendations() async {
        let candidates = discovery.candidates, additional = seriesReadCandidates
        let saved = store.books.map { DiscoverySavedSnapshot(id: $0.id, book: $0.sourceSeed, finished: $0.finished) }
        let seeds = store.books.sorted { ($0.lastPlayedAt ?? .distantPast) > ($1.lastPlayedAt ?? .distantPast) }.prefix(12).map(\.sourceSeed)
        let taste = DiscoveryTaste.decode(store.discoveryFeedback), follows = store.follows
        let releaseSaved = store.books.map { ReleaseEvidence.Saved(book: $0.sourceSeed, listened: $0.finished || $0.lastPlayedAt != nil || $0.positionSeconds > 0 || $0.trackIndex > 0) }
        let finished = store.books.filter(\.finished).sorted { ($0.lastPlayedAt ?? .distantPast) > ($1.lastPlayedAt ?? .distantPast) }.map(\.sourceSeed)
        let market = accounts.market
        let excluded = hidden.union(DiscoveryRules.hiddenKeys(store.discoveryFeedback)).union(DiscoveryProjection.finishedWorkKeys(store))
        let metadataOnly = Set(catalog.packages.filter(\.metadataOnly).map(\.id)), authors = authors
        let worker = Task.detached(priority: .userInitiated) {
            try MergedDiscoverProjection.make(candidates: candidates, additional: additional, saved: saved, seeds: seeds, taste: taste, follows: follows, hidden: excluded, metadataOnly: metadataOnly, authors: authors)
        }
        let result = await withTaskCancellationHandler { try? await worker.value } onCancel: { worker.cancel() }
        guard !Task.isCancelled, let result else { return }
        preparedNext = result.next; preparedReleases = result.releases; preparedRelated = result.related
        relatedReasons = result.reasons; preparedLocalIDs = result.localIDs; preparedVisible = result.visible
        preparedSeries = result.series; suggestedTopics = result.topics
        let evidence = await Task.detached { ForYouEvidenceShelves.make(candidates: candidates, saved: releaseSaved, finished: finished, follows: follows, taste: taste, market: market) }.value
        guard !Task.isCancelled else { return }
        causalTitle = evidence.title; causalBooks = evidence.causal; newAudible = evidence.newAudible
    }
    private var refreshKey: String { authors.joined(separator: "|") + series.joined(separator: "|") + catalog.enabledIDs.sorted().joined(separator: "|") + catalog.packages.map { $0.id + $0.version }.joined(separator: "|") + accounts.market.id + suggestedTopics.joined(separator: "|") }
    var body: some View {
        VStack(spacing: 0) {
            Picker("Discover", selection: $mode) {
                Text("For You").tag("For you"); Text("Following").tag("Following"); Text("Explore").tag("Explore"); Text("Lists").accessibilityLabel("Goodreads Lists").tag("Lists")
            }.pickerStyle(.segmented).padding(.horizontal).padding(.vertical, 8)
            if mode == "Lists" {
                GoodreadsCollectionsView(catalog: catalog, library: store, retainedStore: goodreadsLists, embedded: true)
            } else if mode == "Explore" {
                ExploreDialView(library: store, catalog: catalog, player: player, showPlayer: $showPlayer, defaults: preferences)
            } else {
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: 0) {
                        if mode == "Following" { following }
                        else {
                            NavigationLink { SeriesPicksView(library: store, catalog: catalog, player: player, defaults: preferences) } label: {
                                HStack { VStack(alignment: .leading, spacing: 2) { Text("Series picks").font(ListenerTypography.serif(20)); Text("Rank your LitRPG favourites. Find your next series.").font(ListenerTypography.bodySmall).foregroundStyle(palette.onSurfaceVariant) }; Spacer(); Image(systemName: "chevron.right").font(.system(size: 20)) }.padding(16).overlay { RoundedRectangle(cornerRadius: 14).stroke(palette.outlineVariant, lineWidth: 1) }
                            }.buttonStyle(.plain).padding(.horizontal, 24).padding(.vertical, 8)
                            status
                            NavigationLink { ReleaseAgendaView(catalog: catalog, library: store) } label: { Label("See Releases", systemImage: "calendar") }.padding(.horizontal, 24).padding(.vertical, 8)
                            NearestReleasePreview(catalog: catalog, library: store)
                            if let causalTitle { discoverySection(causalTitle, books: causalBooks, reason: "From a book you chose") }
                            discoverySection("New from Audible", books: newAudible, reason: "A relevant recording released in the last two months")
                            discoverySection("Next in your series", books: next, reason: "Next in your series")
                            discoverySection("Upcoming and recent audio", books: releases, reason: "From an author you follow")
                            discoverySection("For your next listen", books: related, reason: "Matches your listening interests")
                            if !discovery.loading && next.isEmpty && releases.isEmpty && related.isEmpty {
                                VStack(alignment: .leading, spacing: 12) {
                                    Text(authors.isEmpty && series.isEmpty ? "Make this shelf yours" : "No suggestions yet").font(ListenerTypography.serif(24))
                                    Text(authors.isEmpty && series.isEmpty ? "Follow an author or series, save books, or mark a book as liked." : "Try another author or series, or explore a topic.").font(ListenerTypography.bodyMedium).foregroundStyle(palette.onSurfaceVariant)
                                    Button("Explore books") { mode = "Explore" }.buttonStyle(.borderedProminent).foregroundStyle(palette.onPrimary)
                                }.padding(24)
                            }
                            if !DiscoveryRules.hiddenKeys(store.discoveryFeedback).isEmpty { Button("Reset hidden and disliked books") { do { for key in DiscoveryRules.hiddenKeys(store.discoveryFeedback) { try store.clearFeedback(workKey: key) }; hidden = [] } catch { store.errorMessage = error.localizedDescription } }.font(ListenerTypography.labelLarge).foregroundStyle(palette.primary).padding(24) }
                        }
                    }.padding(.bottom, 24)
                }
            }
        }.listenerPage().navigationTitle("Discover")
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) { Menu("Languages", systemImage: "globe") { NavigationLink("Language Preferences") { LanguagePreferencesView() }; if languages.filter.active { Toggle("Show Hidden Languages", isOn: $revealLanguages) } } }
            if mode != "Lists" { ToolbarItem(placement: .topBarTrailing) { Button("Search", systemImage: "magnifyingglass") { searchOpen = true } } }
        }
        .task(id: refreshKey) { refresh() }.task(id: rankingKey) { await prepareRecommendations() }.onAppear { active = true }
        .task(id: refreshKey + String(discovery.candidates.count) + String(scenePhase == .active)) {
            guard scenePhase == .active else { return }
            let saved = store.books.map { ReleaseEvidence.Saved(book: $0.sourceSeed, listened: $0.finished || $0.trackIndex > 0 || $0.positionSeconds > 0 || $0.lastPlayedAt != nil) }
            let candidates = discovery.candidates, follows = store.follows, market = accounts.market
            let worker = Task.detached { ReleaseEvidence.observations(candidates: candidates, saved: saved, follows: follows, market: market) }
            let observations = await withTaskCancellationHandler { await worker.value } onCancel: { worker.cancel() }
            guard !Task.isCancelled else { return }
            releaseAgenda.observe(observations, follows: follows, enabled: catalog.enabledIDs, market: market.id)
        }
        .onChange(of: discovery.terminalEvent) { _, event in
            guard let event, active, selectedBook == nil, mode == "For you" || mode == "Following" else { return }
            announcements.finish(announcements.begin(), message: event.summary, visible: true)
        }.onDisappear { active = false; announcements.cancel(); discovery.cancel() }
        .navigationDestination(isPresented: Binding(get: { selectedBook != nil }, set: { if !$0 { selectedBook = nil } })) {
            if let book = selectedBook { SourceDetailView(group: SourceGroup(id: book.id, offers: [book]), catalog: catalog, store: store) }
        }
        .sheet(item: $seriesReadBook) { book in
            SeriesReadSelectionSheet(seed: book, known: preparedVisible + discovery.candidates + seriesReadCandidates, store: store, catalog: catalog) { incoming in
                var seen = Set<String>()
                seriesReadCandidates = (seriesReadCandidates + incoming).filter { seen.insert($0.id).inserted }
            }
        }
        .sheet(isPresented: Binding(get: { active && mode == "For you" && selectedBook == nil && seriesReadBook == nil && !showPlayer && !releaseAgenda.reveal.isEmpty }, set: { if !$0 { releaseAgenda.acknowledgeReveal() } }), onDismiss: {
            if let book = pendingReleaseBook { pendingReleaseBook = nil; selectedBook = book }
        }) {
            ReleaseDaySheet(entries: releaseAgenda.reveal, open: { entry in pendingReleaseBook = entry.book; releaseAgenda.acknowledgeReveal() }, done: { releaseAgenda.acknowledgeReveal() })
        }
    }
    private var status: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Button { detailsOpen.toggle() } label: { HStack { Text(discovery.loading ? "Finding books…" : discovery.errors.isEmpty ? "Suggestions from your sources" : "Catalog issues").lineLimit(1); if !discovery.errors.isEmpty { Image(systemName: detailsOpen ? "chevron.up" : "chevron.down") } }.font(ListenerTypography.bodySmall).foregroundStyle(palette.onSurfaceVariant) }.buttonStyle(.plain)
                Spacer(); ListenerIconButton(symbol: "arrow.clockwise", label: "Refresh discovery") { refresh() }
            }
            if discovery.loading { ProgressView().progressViewStyle(.linear).tint(palette.onSurfaceVariant) }
            if detailsOpen { ForEach(discovery.errors, id: \.self) { Text($0).font(ListenerTypography.bodySmall).foregroundStyle(palette.onSurfaceVariant) } }
            if let hiddenBook { HStack { Text("Hidden: " + hiddenBook.title).lineLimit(1); Spacer(); Button("Undo") { do { try store.clearFeedback(workKey: hiddenBook.workKey); hidden.remove(hiddenBook.workKey); self.hiddenBook = nil } catch { store.errorMessage = error.localizedDescription } } }.font(ListenerTypography.bodySmall) }
        }.padding(.leading, 24).padding(.trailing, 12).padding(.top, 4)
    }
    private var following: some View {
        FollowingCatalogView(library: store, catalog: catalog, player: player, showPlayer: $showPlayer, defaults: preferences)
    }
    @ViewBuilder private func discoverySection(_ title: String, books: [SourceBook], reason: String) -> some View {
        let unfiltered = DiscoveryProjection.recommendations(books, excluding: DiscoveryProjection.finishedWorkKeys(store))
        let visibleBooks = revealLanguages ? unfiltered : unfiltered.filter(languages.filter.accepts)
        if !visibleBooks.isEmpty {
            Text(title).font(ListenerTypography.serif(22)).padding(.leading, 24).padding(.top, 20).padding(.bottom, 8)
            ForEach(visibleBooks.prefix(24)) { book in
                HStack(spacing: 16) {
                    Button {
                        if let id = preparedLocalIDs[book.id], let local = store.books.first(where: { $0.id == id }) { openBook(local) }
                        else { selectedBook = book }
                    } label: {
                        HStack(spacing: 16) { BookArtwork(title: book.title, coverURL: book.coverURL, sourceID: book.sourceID).frame(width: 60, height: 80); VStack(alignment: .leading, spacing: 2) { Text(book.title).font(.headline).fixedSize(horizontal: false, vertical: true); Text(book.author).font(.subheadline).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true); if let release = book.releaseDate { Text(String(release.prefix(10))).font(ListenerTypography.bodySmall).foregroundStyle(palette.onSurfaceVariant) }; Text(relatedReasons[book.id] ?? reason).font(ListenerTypography.sans(12, weight: .medium)).foregroundStyle(palette.primary).padding(.top, 4) }.frame(maxWidth: .infinity, alignment: .leading) }
                    }.contentShape(Rectangle()).buttonStyle(.plain)
                    Menu {
                        Button("Mark finished", systemImage: "checkmark.circle") {
                            do { try store.markSeriesBooksRead([book]) }
                            catch { store.errorMessage = error.localizedDescription }
                        }
                        if !LibraryPresentation.seriesKey(book).isEmpty {
                            Button("Mark series finished…", systemImage: "checkmark.circle.fill") { seriesReadBook = book }.accessibilityIdentifier("series-mark-read")
                        }
                        Button("Hide recommendation", systemImage: "eye.slash") { hide(book) }
                    } label: {
                        Image(systemName: "ellipsis").frame(width: 44, height: 44).contentShape(Rectangle())
                    }.foregroundStyle(palette.onSurfaceVariant).accessibilityLabel("Options for " + book.title).accessibilityIdentifier((title == "Next in your series" ? "series-options-" : "recommendation-options-") + book.bookID)

                }.padding(.horizontal, 24).padding(.vertical, 8).frame(minHeight: 96)
            }
        }
    }
    private func hide(_ book: SourceBook) { do { try store.toggleFeedback(for: book, verdict: "hidden"); hidden.insert(book.workKey); hiddenBook = book } catch { store.errorMessage = error.localizedDescription } }
    private func refresh() { hidden = DiscoveryRules.hiddenKeys(store.discoveryFeedback); discovery.refresh(catalog: catalog, authors: authors, series: series, topics: suggestedTopics) }
}

struct MergedDiscoverProjection: Sendable {
    let visible: [SourceBook], next: [SourceBook], releases: [SourceBook], related: [SourceBook]
    let reasons: [String: String], localIDs: [String: String]
    let series: [String], topics: [String]
    static func make(candidates: [SourceBook], additional: [SourceBook], saved: [DiscoverySavedSnapshot], seeds: [SourceBook], taste: [DiscoveryTaste], follows: [LibraryFollow], hidden: Set<String>, metadataOnly: Set<String>, authors: [String]) throws -> Self {
        let excluded = hidden.union(saved.filter(\.finished).map { $0.book.workKey })
        var seen = Set<String>(), visible: [SourceBook] = []
        for book in saved.map(\.book) + additional + candidates {
            try Task.checkCancellation()
            let key = book.workKey
            if !excluded.contains(key), seen.insert(key).inserted { visible.append(book) }
        }
        let grouped = Dictionary(grouping: visible.filter { !LibraryPresentation.seriesKey($0).isEmpty }, by: { LibraryPresentation.seriesKey($0) })
        var next: [SourceBook] = []
        for key in grouped.keys.sorted() {
            try Task.checkCancellation()
            let local = saved.filter { LibraryPresentation.seriesKey($0.book) == key }
            guard !local.isEmpty else { continue }
            let anchor = local.filter(\.finished).compactMap { SearchRanking.shared.seriesPosition(series: $0.book.series)?.doubleValue }.max() ?? 0
            let matching = (grouped[key] ?? []).filter { SearchRanking.shared.seriesPosition(series: $0.series)?.doubleValue == anchor + 1 }
            if matching.count == 1, let book = matching.first,
               !local.contains(where: { $0.finished && book.matchesDetailOffer($0.book) }),
               !book.title.localizedCaseInsensitiveContains("collection"), !book.title.localizedCaseInsensitiveContains("omnibus") { next.append(book) }
        }
        let releases = DiscoveryProjection.releases(visible.filter { !metadataOnly.contains($0.sourceID) }, authors: Set(authors.flatMap(LibraryPresentation.authors)))
        let recommendations = DiscoveryRanking.rank(candidates: candidates, seeds: seeds, owned: saved.map(\.book), follows: follows, taste: taste)
        let used = Set((next + releases).map(\.workKey))
        let related = recommendations.map(\.book).filter { !used.contains($0.workKey) && !excluded.contains($0.workKey) }
        let localLookup = Dictionary(saved.map { ($0.book.workKey, $0.id) }, uniquingKeysWith: { first, _ in first })
        let localIDs = Dictionary(visible.compactMap { book in localLookup[book.workKey].map { (book.id, $0) } }, uniquingKeysWith: { first, _ in first })
        let reasons = Dictionary(recommendations.map { ($0.book.id, $0.reasons.first ?? "Matches your listening interests") }, uniquingKeysWith: { first, _ in first })
        let series = Array(Set(saved.compactMap { $0.book.series }.map { SearchRanking.shared.seriesName(series: $0) } + follows.filter { $0.kind == "series" }.map(\.name))).filter { !$0.isEmpty }.sorted()
        return Self(visible: visible, next: next, releases: releases, related: related, reasons: reasons, localIDs: localIDs, series: series, topics: DiscoveryRanking.topics(taste.filter { $0.verdict == "liked" }.map(\.book) + seeds))
    }
}

struct DiscoveryGoodreadsView: View {
    @State private var announcements = TerminalAccessibilityAnnouncer()
    @State private var active = false
    @State private var requestID = UUID()
    let seed: SourceBook
    let catalog: SourceCatalog
    @State private var session: SourceCatalog?
    @State private var visibleBooks: [SourceBook] = []
    @Bindable var store: LibraryStore
    @Bindable var player: PlaybackService
    @Binding var showPlayer: Bool
    @State private var result: GoodreadsRelatedResult?
    @State private var error: String?
    @State private var loading = false
    init(seed: SourceBook, catalog: SourceCatalog, store: LibraryStore, player: PlaybackService, showPlayer: Binding<Bool>) {
        self.seed = seed; self.store = store; self.player = player; self._showPlayer = showPlayer
        self.catalog = catalog
    }
    var body: some View {
        List {
            Section { Text("Readers also enjoyed · \(seed.title)").font(.headline); Text("Goodreads book relationships describe reader recommendations. Find audiobook recordings separately.").font(.footnote).foregroundStyle(.secondary) }
            if loading { ProgressView("Checking Goodreads…") }
            if let error { Text(error).foregroundStyle(.secondary) }
            if let result {
                if let warning = result.warning { Text(warning).foregroundStyle(.secondary) }
                ForEach(visibleBooks) { book in
                    NavigationLink { CatalogBrowseView(query: book.title + " " + book.author, kind: "related", catalog: catalog, store: store, player: player, showPlayer: $showPlayer) } label: {
                        HStack { BookArtwork(title: book.title, coverURL: book.coverURL).frame(width: 48, height: 66); VStack(alignment: .leading) { Text(book.title).font(.headline); Text(book.author).foregroundStyle(.secondary); Text("Find audiobook recordings").font(.caption) } }
                    }
                }
                Text("Up to 20 recommendations returned by Goodreads. Checked \(result.checkedAt.formatted(date: .abbreviated, time: .shortened)).").font(.caption).foregroundStyle(.secondary)
            }
        }.navigationTitle("Similar books").toolbar { Button("Refresh", systemImage: "arrow.clockwise") { Task { await load(force: true) } }.disabled(loading) }
        .task(id: catalog.enabledIDs.contains("goodreads")) { active = true; if session == nil { session = catalog.makeSession() }; await load(force: false) }.onAppear { active = true }.onDisappear { active = false; requestID = UUID(); announcements.cancel(); session?.cancel() }
    }
    private func load(force: Bool) async {
        guard let session else { return }
        guard catalog.enabledIDs.contains("goodreads") else { requestID = UUID(); announcements.cancel(); loading = false; result = nil; visibleBooks = []; error = "Enable Goodreads in Manage Sources to load similar books."; session.cancel(); return }
        let current = UUID(); requestID = current
        let operation = announcements.begin()
        loading = true; error = nil
        do {
            if DiscoveryGoodreads.legacyID(seed) == nil {
                session.search(seed.title + " " + seed.author, sourceID: "goodreads")
                while session.isLoading { try await Task.sleep(for: .milliseconds(100)); try Task.checkCancellation() }
            }
            result = try await DiscoveryGoodreads.shared.load(seed: seed, matches: session.books, force: force, cacheDirectory: store.audioRoot.deletingLastPathComponent().appendingPathComponent("Goodreads-" + store.audioRoot.lastPathComponent))
            let books = result?.books ?? [], hidden = DiscoveryRules.hiddenKeys(store.discoveryFeedback)
            let worker = Task.detached(priority: .userInitiated) { books.filter { !hidden.contains($0.workKey) } }
            let filtered = await withTaskCancellationHandler { await worker.value } onCancel: { worker.cancel() }
            guard !Task.isCancelled, requestID == current, active, catalog.enabledIDs.contains("goodreads") else { return }
            visibleBooks = filtered
            announcements.finish(operation, message: "\(filtered.count) similar books loaded.", visible: active)
        } catch is CancellationError { }
        catch {
            guard !Task.isCancelled, requestID == current, active, catalog.enabledIDs.contains("goodreads") else { return }
            self.error = error.localizedDescription
            announcements.finish(operation, message: "Similar books couldn’t be loaded. Try again.", visible: active)
        }
        guard requestID == current else { return }
        loading = false
    }
}
