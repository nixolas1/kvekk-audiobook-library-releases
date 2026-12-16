import SwiftUI
import SharedCore

struct DiscoverView: View {
    @Bindable var store: LibraryStore
    @Bindable var player: PlaybackService
    @Bindable var catalog: SourceCatalog
    @Binding var showPlayer: Bool
    let preferences: UserDefaults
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
    @State private var localSearch = false
    @State private var searchSession: SourceCatalog?
    @State private var localQuery = ""
    @State private var exploreSession: ExploreDialState?
    @State private var readNotice: DiscoveryReadNotice?
    @State private var languageCount = 0
    @AppStorage(RecommendationArchive.storageKey) private var archive = RecommendationArchive()
    @State private var goodreadsLists = GoodreadsCollectionsStore()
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
        hash.combine(store.stateRevision)
        hash.combine(archive.keys)
        hash.combine(languages.filter.allowed)
        hash.combine(languages.filter.includeUnknown)
        hash.combine(revealLanguages)
        for book in store.books {
            hash.combine(book.id); hash.combine(book.title); hash.combine(book.author); hash.combine(book.series)
            hash.combine(book.summary); hash.combine(book.releaseDate); hash.combine(book.finished)
            hash.combine(book.lastPlayedAt != nil)
        }
        for row in store.discoveryFeedback { hash.combine(row.text("bookJson")); hash.combine(row.text("verdict")) }
        for follow in store.follows { hash.combine(follow.id) }
        hash.combine(accounts.market.id)
        hash.combine(catalog.enabledIDs)
        for package in catalog.packages { hash.combine(package.id); hash.combine(package.metadataOnly) }
        return hash.finalize()
    }
    private func prepareRecommendations() async {
        let candidates = discovery.candidates, additional = seriesReadCandidates
        let saved = store.books.map { DiscoverySavedSnapshot(id: $0.id, book: $0.sourceSeed, finished: $0.finished) }
        let seeds = store.books.sorted { ($0.lastPlayedAt ?? .distantPast) > ($1.lastPlayedAt ?? .distantPast) }.prefix(12).map(\.sourceSeed)
        let records = store.discoveryFeedback, follows = store.follows
        let releaseSaved = store.books.map { ReleaseEvidence.Saved(book: $0.sourceSeed, listened: $0.finished || $0.lastPlayedAt != nil || $0.positionSeconds > 0 || $0.trackIndex > 0) }
        let finished = store.books.filter(\.finished).sorted { ($0.lastPlayedAt ?? .distantPast) > ($1.lastPlayedAt ?? .distantPast) }.map(\.sourceSeed)
        let market = accounts.market
        let excluded = DiscoveryRules.hiddenKeys(records).union(archive.keys)
        let language = languages.filter, reveal = revealLanguages
        let metadataOnly = Set(catalog.packages.filter(\.metadataOnly).map(\.id)), authors = authors
        let worker = Task.detached(priority: .userInitiated) {
            let taste = DiscoveryTaste.decode(records)
            let result = try MergedDiscoverProjection.make(candidates: candidates, additional: additional, saved: saved, seeds: seeds, taste: taste, follows: follows, hidden: excluded, metadataOnly: metadataOnly, authors: authors)
            let evidence = ForYouEvidenceShelves.make(candidates: candidates, saved: releaseSaved, finished: finished,
                                                     follows: follows, taste: taste, market: market, hidden: excluded)
            let sections = [result.next, result.releases, result.related, evidence.causal, evidence.newAudible]
            let suppressed = Set(sections.joined().filter { !language.accepts($0) }.map(\.workKey))
            let visible = sections.map { books in reveal ? books : books.filter(language.accepts) }
            return (result, evidence.title, visible, suppressed.count)
        }
        let result = await withTaskCancellationHandler { try? await worker.value } onCancel: { worker.cancel() }
        guard !Task.isCancelled, let (result, title, visible, suppressed) = result else { return }
        preparedNext = visible[0]; preparedReleases = visible[1]; preparedRelated = visible[2]
        relatedReasons = result.reasons; preparedLocalIDs = result.localIDs; preparedVisible = result.visible
        preparedSeries = result.series; suggestedTopics = result.topics
        causalTitle = title; causalBooks = visible[3]; newAudible = visible[4]
        languageCount = suppressed
    }
    private var refreshKey: String {
        [authors.joined(separator: "|"), series.joined(separator: "|"),
         DiscoveryRules.catalogScope(catalog, market: accounts.market.id), suggestedTopics.joined(separator: "|")]
            .joined(separator: "::")
    }
    var body: some View {
        VStack(spacing: 0) {
            Picker("Discover", selection: $mode) {
                Text("For You").tag("For you"); Text("Following").tag("Following"); Text("Explore").tag("Explore"); Text("Lists").accessibilityLabel("Goodreads Lists").tag("Lists")
            }.pickerStyle(.segmented).padding(.horizontal).padding(.vertical, 8)
            if mode == "Lists" {
                GoodreadsCollectionsView(catalog: catalog, library: store, retainedStore: goodreadsLists, embedded: true)
            } else if mode == "Explore" {
                if let exploreSession {
                    ExploreDialView(library: store, catalog: catalog, player: player, showPlayer: $showPlayer,
                                    defaults: preferences, session: exploreSession)
                } else {
                    ProgressView().onAppear { exploreSession = ExploreDialState(library: store, defaults: preferences) }
                }
            } else {
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: 0) {
                        if mode == "Following" { following }
                        else {
                            NavigationLink { SeriesPicksView(library: store, catalog: catalog, player: player, defaults: preferences) } label: {
                                HStack { VStack(alignment: .leading, spacing: 2) { Text("Series picks").font(ListenerTypography.serif(20)); Text("Rank your LitRPG favourites. Find your next series.").font(ListenerTypography.bodySmall).foregroundStyle(palette.onSurfaceVariant) }; Spacer(); Image(systemName: "chevron.right").font(.system(size: 20)) }.padding(16).overlay { RoundedRectangle(cornerRadius: 14).stroke(palette.outlineVariant, lineWidth: 1) }
                            }.buttonStyle(.plain).padding(.horizontal, 24).padding(.vertical, 8)
                            status
                            DiscoveryLanguageReveal(count: languageCount, reveal: $revealLanguages).padding(.horizontal, 24)
                            NavigationLink { ReleaseAgendaView(catalog: catalog, library: store) } label: { Label("See Releases", systemImage: "calendar") }.padding(.horizontal, 24).padding(.vertical, 8)
                            NearestReleasePreview(catalog: catalog, library: store)
                            if let causalTitle { discoverySection(causalTitle, books: causalBooks, reason: "From a book you chose") }
                            discoverySection("New from Audible", books: newAudible, reason: "A relevant recording released in the last two months")
                            discoverySection("Next in your series", books: next, reason: "Next in your series")
                            discoverySection("Upcoming and recent audio", books: releases, reason: "From an author you follow")
                            discoverySection("For your next listen", books: related, reason: "Matches your listening interests")
                            if !discovery.loading && next.isEmpty && releases.isEmpty && related.isEmpty && causalBooks.isEmpty && newAudible.isEmpty && languageCount == 0 {
                                VStack(alignment: .leading, spacing: 12) {
                                    Text(authors.isEmpty && series.isEmpty ? "Make this shelf yours" : "No suggestions yet").font(ListenerTypography.serif(24))
                                    Text(authors.isEmpty && series.isEmpty ? "Follow an author or series, save books, or mark a book as liked." : "Try another author or series, or explore a topic.").font(ListenerTypography.bodyMedium).foregroundStyle(palette.onSurfaceVariant)
                                    Button("Explore books") { mode = "Explore" }.listenerProminent()
                                }.padding(24)
                            }
                            if !archive.keys.isEmpty {
                                Button("Restore archived recommendations") { archive = RecommendationArchive(); hiddenBook = nil }
                                    .padding(.horizontal, 24).frame(minHeight: 44)
                            }
                            if !resettableFeedback.isEmpty {
                                Button("Reset hidden suggestions and thumbs down") { resetSuggestions() }
                                    .padding(.horizontal, 24).frame(minHeight: 44)
                            }
                        }
                    }.padding(.bottom, 24)
                }
            }
        }.listenerPage().navigationTitle("Discover")
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) { NavigationLink { LanguagePreferencesView() } label: { Label("Languages", systemImage: "globe") } }
            if mode != "Lists" {
                ToolbarItem(placement: .topBarTrailing) {
                    Button("Search", systemImage: "magnifyingglass") {
                        searchSession = catalog.makeSession()
                        localQuery = ""
                        localSearch = true
                    }
                }
            }
        }
        .navigationDestination(isPresented: $localSearch) {
            if let searchSession {
                CatalogSearchView(catalog: searchSession, store: store, player: player, showPlayer: $showPlayer, query: $localQuery)
            }
        }
        .onChange(of: localSearch) { _, presented in
            if !presented { searchSession?.cancel(); searchSession = nil }
        }
        .discoveryReadNotice($readNotice, store: store)
        .onChange(of: languages.filter) { _, _ in revealLanguages = false }
        .task(id: refreshKey) { refresh(force: false) }.task(id: rankingKey) { await prepareRecommendations() }.onAppear { active = true }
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
            SeriesReadSelectionSheet(seed: book, known: preparedVisible + discovery.candidates + seriesReadCandidates, store: store, catalog: catalog, onSaved: { incoming in
                var seen = Set<String>()
                seriesReadCandidates = (seriesReadCandidates + incoming).filter { seen.insert($0.id).inserted }
            }, onUndoAvailable: { readNotice = DiscoveryReadNotice($0, message: "Books marked read") })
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
            if let hiddenBook {
                HStack {
                    Text("Archived " + hiddenBook.title).lineLimit(1)
                    Spacer()
                    Button("Undo") { archive.restore(hiddenBook); self.hiddenBook = nil }.frame(minWidth: 44, minHeight: 44)
                }.font(ListenerTypography.bodySmall)
            }
        }.padding(.leading, 24).padding(.trailing, 12).padding(.top, 4)
    }
    private var following: some View {
        FollowingCatalogView(library: store, catalog: catalog, player: player, showPlayer: $showPlayer, defaults: preferences)
    }
    @ViewBuilder private func discoverySection(_ title: String, books: [SourceBook], reason: String) -> some View {
        let visibleBooks = books
        if !visibleBooks.isEmpty {
            Text(title).font(ListenerTypography.serif(22)).padding(.leading, 24).padding(.top, 20).padding(.bottom, 8)
            ForEach(visibleBooks.prefix(24)) { book in
                HStack(spacing: 16) {
                    Button {
                        if let id = preparedLocalIDs[book.id], let local = store.books.first(where: { $0.id == id }) { openBook(local) }
                        else { selectedBook = book }
                    } label: {
                        HStack(spacing: 16) {
                            BookArtwork(title: book.title, coverURL: book.coverURL, sourceID: book.sourceID,
                                        compactPlaceholder: true).frame(width: 60, height: 80)
                            VStack(alignment: .leading, spacing: 2) {
                                Text(book.title).font(.headline).fixedSize(horizontal: false, vertical: true)
                                Text(book.author).font(.subheadline).foregroundStyle(palette.onSurfaceVariant)
                                    .fixedSize(horizontal: false, vertical: true)
                                if let release = book.releaseDate {
                                    Text(String(release.prefix(10))).font(ListenerTypography.bodySmall).foregroundStyle(palette.onSurfaceVariant)
                                }
                                let explanation = relatedReasons[book.id] ?? reason
                                if explanation != title {
                                    Text(explanation).font(ListenerTypography.sans(12, weight: .medium))
                                        .foregroundStyle(palette.primary).padding(.top, 4)
                                }
                            }.frame(maxWidth: .infinity, alignment: .leading)
                        }
                    }.contentShape(Rectangle()).buttonStyle(.plain)
                    .contextMenu { actions(book) }
                    Menu { actions(book) } label: {
                        Image(systemName: "ellipsis").frame(width: 44, height: 44).contentShape(Rectangle())
                    }.foregroundStyle(palette.onSurfaceVariant).accessibilityLabel("Options for " + book.title).accessibilityIdentifier((title == "Next in your series" ? "series-options-" : "recommendation-options-") + book.bookID)

                }.padding(.horizontal, 24).padding(.vertical, 8).frame(minHeight: 96)
            }
        }
    }
    private var resettableFeedback: [String] {
        store.discoveryFeedback.filter { ["hidden", "not-for-me"].contains($0.text("verdict")) }.map { $0.text("workKey") }
    }

    private func resetSuggestions() {
        do { for key in resettableFeedback { try store.clearFeedback(workKey: key) } }
        catch { store.errorMessage = error.localizedDescription }
    }

    private func actions(_ book: SourceBook) -> some View {
        DiscoveryRecommendationActions(book: book, markRead: {
            do { readNotice = DiscoveryReadNotice(try store.setCatalogReadWithUndo(book, finished: true)) }
            catch { store.errorMessage = error.localizedDescription }
        }, markSeries: { seriesReadBook = book }, archive: {
            archive.archive(book)
            hiddenBook = book
        }, dislike: {
            do { try store.dislikeRecommendation(book) }
            catch { store.errorMessage = error.localizedDescription }
        }, finishedWording: true)
    }

    private func refresh(force: Bool = true) {
        discovery.refresh(catalog: catalog, authors: authors, series: series, topics: suggestedTopics, force: force)
    }
}

struct MergedDiscoverProjection: Sendable {
    let visible: [SourceBook], next: [SourceBook], releases: [SourceBook], related: [SourceBook]
    let reasons: [String: String], localIDs: [String: String]
    let series: [String], topics: [String]
    static func make(candidates: [SourceBook], additional: [SourceBook], saved: [DiscoverySavedSnapshot], seeds: [SourceBook], taste: [DiscoveryTaste], follows: [LibraryFollow], hidden: Set<String>, metadataOnly: Set<String>, authors: [String]) throws -> Self {
        let excluded = hidden.union(taste.filter { $0.verdict != "liked" }.map { $0.book.workKey })
        let owned = saved.map(\.book)
        let ownership = DiscoveryOwnership(owned)
        var seen = Set<String>(), visible: [SourceBook] = []
        for book in additional + candidates {
            try Task.checkCancellation()
            let key = book.workKey
            if !excluded.contains(key), !ownership.excludesRecommendation(book), seen.insert(key).inserted { visible.append(book) }
        }

        // The continuation shelf may point into the listener's library. It is distinct from
        // recommendations, which never offer the listener a work they already own.
        let members = Dictionary(grouping: saved.filter { !LibraryPresentation.seriesKey($0.book).isEmpty },
                                 by: { LibraryPresentation.seriesKey($0.book) })
        let grouped = Dictionary(grouping: visible.filter { !LibraryPresentation.seriesKey($0).isEmpty },
                                 by: { LibraryPresentation.seriesKey($0) })
        let followed = Set(follows.filter { $0.kind == "series" }.map { SearchRanking.shared.seriesName(series: $0.name) })
        var next: [SourceBook] = []
        for key in Set(members.keys).union(grouped.keys).sorted() {
            try Task.checkCancellation()
            let local = members[key] ?? []
            let incoming = grouped[key] ?? []
            guard let seed = local.first?.book ?? incoming.first else { continue }
            if local.isEmpty {
                let name = SeriesOverviewProjection.name(seed)
                guard followed.contains(name), grouped.keys.filter({ $0.hasPrefix(name + "|") }).count == 1 else { continue }
            }
            let snapshot = local.map { (book: $0.book, id: $0.id, finished: $0.finished, audio: false) }
            let series = SeriesOverviewProjection.make(seed: seed, candidates: incoming, saved: snapshot)
            if let item = series.works.first(where: { $0.id == series.nextID }), !excluded.contains(item.preferred.workKey) {
                next.append(item.preferred)
            }
        }
        let releases = DiscoveryProjection.releases(visible.filter { !metadataOnly.contains($0.sourceID) }, authors: Set(authors.flatMap(LibraryPresentation.authors)))
        let recommendations = DiscoveryRanking.rank(candidates: candidates, seeds: seeds, owned: owned, follows: follows, taste: taste)
        let used = Set((next + releases).map(\.workKey))
        let related = recommendations.map(\.book).filter { !used.contains($0.workKey) && !excluded.contains($0.workKey) }
        let localIDs = Dictionary(saved.map { ($0.book.id, $0.id) }, uniquingKeysWith: { first, _ in first })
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
    @State private var wall = true
    @State private var reveal = false
    @State private var hiddenCount = 0
    @State private var preview: SourceBook?
    @AppStorage(RecommendationArchive.storageKey) private var archive = RecommendationArchive()
    @Environment(LanguagePreferences.self) private var languages
    @Bindable var store: LibraryStore
    @Bindable var player: PlaybackService
    @Binding var showPlayer: Bool
    @Environment(\.listenerPalette) private var palette
    @State private var result: GoodreadsRelatedResult?
    @State private var error: String?
    @State private var loading = false
    init(seed: SourceBook, catalog: SourceCatalog, store: LibraryStore, player: PlaybackService, showPlayer: Binding<Bool>) {
        self.seed = seed; self.store = store; self.player = player; self._showPlayer = showPlayer
        self.catalog = catalog
    }
    var body: some View {
        ListenerList {
            Section { Text("Readers also enjoyed · \(seed.title)").font(.headline); Text("Goodreads book relationships describe reader recommendations. Find audiobook recordings separately.").font(.footnote).foregroundStyle(palette.onSurfaceVariant) }
            if loading { ProgressView("Checking Goodreads…") }
            if let error { Text(error).foregroundStyle(palette.onSurfaceVariant) }
            if let result {
                if let warning = result.warning { Text(warning).foregroundStyle(palette.onSurfaceVariant) }
                DiscoveryLanguageReveal(count: hiddenCount, reveal: $reveal)
                Toggle("Show cover wall", isOn: $wall)
                if wall {
                    LazyVGrid(columns: [GridItem(.adaptive(minimum: 128), spacing: 16)], alignment: .leading, spacing: 16) {
                        ForEach(visibleBooks) { book in
                            Button { preview = book } label: {
                                VStack(alignment: .leading, spacing: 4) {
                                    BookArtwork(title: book.title, coverURL: book.coverURL).frame(height: 160)
                                    Text(book.title).font(.headline).fixedSize(horizontal: false, vertical: true)
                                    Text(book.author).font(.caption).foregroundStyle(palette.onSurfaceVariant)
                                }.frame(maxWidth: .infinity, alignment: .leading).contentShape(Rectangle())
                            }.buttonStyle(.plain)
                        }
                    }
                } else {
                    ForEach(visibleBooks) { book in
                        NavigationLink {
                            CatalogBrowseView(query: book.title + " " + book.author, kind: "related", catalog: catalog,
                                              store: store, player: player, showPlayer: $showPlayer)
                        } label: {
                            HStack {
                                BookArtwork(title: book.title, coverURL: book.coverURL, compactPlaceholder: true).frame(width: 48, height: 66)
                                VStack(alignment: .leading) {
                                    Text(book.title).font(.headline)
                                    Text(book.author).foregroundStyle(palette.onSurfaceVariant)
                                    Text("Find audiobook recordings").font(.caption)
                                }
                            }
                        }
                    }
                }
                if !loading && visibleBooks.isEmpty && hiddenCount == 0 {
                    Text("No new recommendations for this book.").foregroundStyle(palette.onSurfaceVariant)
                }
                Text("Up to 20 recommendations returned by Goodreads. Checked \(result.checkedAt.formatted(date: .abbreviated, time: .shortened)).").font(.caption).foregroundStyle(palette.onSurfaceVariant)
            }
        }.navigationTitle("Similar books").toolbar { Button("Refresh", systemImage: "arrow.clockwise") { Task { await load(force: true) } }.disabled(loading) }
        .navigationDestination(item: $preview) { book in DiscoveryBookPreview(book: book, catalog: catalog, library: store) }
        .onChange(of: languages.filter) { _, _ in reveal = false }
        .task(id: projectionKey) { await project() }
        .task(id: catalog.enabledIDs.contains("goodreads")) { active = true; if session == nil { session = catalog.makeSession() }; await load(force: false) }.onAppear { active = true }.onDisappear { active = false; requestID = UUID(); announcements.cancel(); session?.cancel() }
    }
    private var projectionKey: Int {
        var hash = Hasher()
        hash.combine(result?.books)
        hash.combine(store.stateRevision)
        hash.combine(store.books.map(\.id))
        hash.combine(languages.filter.allowed)
        hash.combine(languages.filter.includeUnknown)
        hash.combine(archive.keys)
        hash.combine(reveal)
        return hash.finalize()
    }
    private func project() async {
        let books = result?.books ?? []
        let hidden = DiscoveryRules.hiddenKeys(store.discoveryFeedback).union(archive.keys)
        let saved = store.books.map(\.sourceSeed) + [seed]
        let filter = languages.filter, reveal = self.reveal
        let worker = Task.detached(priority: .userInitiated) {
            let ownership = DiscoveryOwnership(saved)
            var seen = Set<String>()
            let eligible = books.filter { !hidden.contains($0.workKey) && !ownership.excludesRecommendation($0) }
            let visible = eligible.filter { (reveal || filter.accepts($0)) && seen.insert($0.workKey).inserted }
            let count = Set(eligible.map(\.workKey)).subtracting(eligible.filter(filter.accepts).map(\.workKey)).count
            return (visible, count)
        }
        let projected = await withTaskCancellationHandler { await worker.value } onCancel: { worker.cancel() }
        guard !Task.isCancelled else { return }
        visibleBooks = projected.0
        hiddenCount = projected.1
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
            let loaded = try await DiscoveryGoodreads.shared.load(seed: seed, matches: session.books, force: force, cacheDirectory: store.audioRoot.deletingLastPathComponent().appendingPathComponent("Goodreads-" + store.audioRoot.lastPathComponent))
            guard !Task.isCancelled, requestID == current, active, catalog.enabledIDs.contains("goodreads") else { return }
            result = loaded
            announcements.finish(operation, message: "\(loaded.books.count) similar books returned by Goodreads.", visible: active)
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
