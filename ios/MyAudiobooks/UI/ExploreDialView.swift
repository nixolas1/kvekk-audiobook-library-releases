import SwiftUI

struct ExploreDialView: View {
    @Bindable var library: LibraryStore
    @Bindable var catalog: SourceCatalog
    @Bindable var player: PlaybackService
    @Binding var showPlayer: Bool
    @State private var feed: ExploreDialStore
    @State private var community: SeriesPicksStore
    @State private var tiers: [String: Int] = [:]
    @State private var ratings: DiscoveryRatingActions
    @State private var distance: ExploreDistance = .close
    @State private var fresh = false
    @State private var genre = "Fantasy"
    @State private var limit = 6
    @State private var preview: SourceBook?
    @State private var reveal = false
    @State private var showRatingNotice = false
    @State private var ratingLimit = 18
    @State private var ratingSnapshot: [ExploreRatingBook] = []
    @State private var topicWarning: String?
    @State private var topicLoading = false
    @State private var interestedKeys = Set<String>()
    @State private var feedbackSnapshot: [String: String] = [:]
    @Environment(LibraryThingService.self) private var libraryThing
    @Environment(LanguagePreferences.self) private var languages
    @Environment(AudibleAccountService.self) private var audible
    let defaults: UserDefaults
    init(library: LibraryStore, catalog: SourceCatalog, player: PlaybackService, showPlayer: Binding<Bool>, defaults: UserDefaults) {
        self.library = library; self.catalog = catalog; self.player = player; _showPlayer = showPlayer; self.defaults = defaults
        _community = State(initialValue: SeriesPicksStore(defaults: defaults, cacheURL: library.audioRoot.deletingLastPathComponent().appending(path: "series-picks-v0.1.6.json")))
        _distance = State(initialValue: ExploreDistance(rawValue: defaults.string(forKey: "explore.distance.v1") ?? "") ?? (library.books.isEmpty ? .close : .stepOut))
        _feed = State(initialValue: ExploreDialStore(defaults: defaults)); _ratings = State(initialValue: DiscoveryRatingActions(library: library))
    }
    private var scope: String { catalog.enabledPackages.map { $0.id + $0.version }.sorted().joined(separator: "|") + audible.market.id }
    private var signals: String { library.discoveryFeedback.map { $0.text("workKey") + $0.text("verdict") + $0.integer("updatedAt").description }.joined() + library.books.map { $0.id + String($0.finished) }.joined() + library.interestedBooks.map(\.id).joined() }
    private var rankingKey: String {
        let ranks = tiers.sorted { $0.key < $1.key }.map { $0.key + String($0.value) }.joined()
        let values = [signals, scope, distance.rawValue, String(fresh), genre, String(limit), String(feed.poolRevision), String(describing: languages.filter), String(reveal), ranks]
        return values.joined(separator: "|")
    }
    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 20) {
                NavigationLink { ratingPage } label: { Label("Rate Books You’ve Finished", systemImage: "hand.thumbsup") }.buttonStyle(.bordered)
                HStack {
                    NavigationLink("Interested") { collectionPage(interested: true) }
                    Spacer()
                    NavigationLink("Rated Books") { collectionPage(interested: false) }
                }
                NavigationLink { SourceTopicBrowserView(catalog: catalog, library: library, player: player, showPlayer: $showPlayer) } label: { Label("Browse Topics", systemImage: "square.grid.2x2") }
                dialControls
                if topicLoading { ProgressView("Checking This Genre’s Source Topics…") }
                if let topicWarning { Text(topicWarning).font(.footnote).foregroundStyle(.secondary) }
                recommendationsContent
                if let warning = feed.warning { Text(warning).font(.footnote).foregroundStyle(.secondary); Button("Retry Sources") { feed.loadMore(catalog: catalog, taste: DiscoveryTaste.decode(library.discoveryFeedback), force: true) } }
                if feed.loading { ProgressView("Checking Enabled Sources…") }
                else if feed.hasMore { Button("Check More Books") { feed.loadMore(catalog: catalog, taste: DiscoveryTaste.decode(library.discoveryFeedback)) } }
            }.padding(20)
        }
        .task {
            await community.load()
            tiers = (defaults.dictionary(forKey: "series-picks.ranks.v1") ?? [:]).reduce(into: [:]) { result, item in if let value = item.value as? Int, (0...5).contains(value) { result[item.key] = value } }
        }
        .task(id: scope + signals) {
            feed.configure(catalog: catalog, saved: library.books.map(\.sourceSeed), taste: DiscoveryTaste.decode(library.discoveryFeedback), context: scope)
            updateRatingSnapshot()
            if feed.feed.count <= 8 { feed.loadMore(catalog: catalog, taste: DiscoveryTaste.decode(library.discoveryFeedback)) }
        }
        .task(id: rankingKey) {
            await feed.rerank(saved: library.books.map(\.sourceSeed), follows: library.follows, taste: DiscoveryTaste.decode(library.discoveryFeedback), interested: library.interestedBooks, distance: distance, freshGenre: fresh ? genre : nil, language: languages.filter, reveal: reveal, limit: limit, community: community.engine, tiers: tiers)
            updateRatingSnapshot()
        }
        .task(id: scope + signals + libraryThing.revision.uuidString) {
            let taste = DiscoveryTaste.decode(library.discoveryFeedback), revision = libraryThing.revision
            feed.clearLibraryThing(taste: taste)
            let result = await libraryThing.load(liked: taste.filter { $0.verdict == "liked" }.map(\.book), metadataEnabled: catalog.enabledIDs.contains("org.openlibrary.metadata"))
            guard !Task.isCancelled, revision == libraryThing.revision else { return }
            feed.applyLibraryThing(result, taste: taste)
        }
        .task(id: scope + String(fresh) + genre) {
            guard fresh else { topicWarning = nil; return }
            topicLoading = true; topicWarning = nil
            var found = false
            for package in catalog.enabledPackages {
                do {
                    let topics = try await catalog.topicReferences(sourceID: package.id, market: audible.market)
                    let target = LibraryProjection.normalize(genre)
                    let matched = topics.filter { LibraryProjection.normalize($0.label) == target }
                    for topic in matched.prefix(2) {
                        let books = try await catalog.topicBooks(topic, market: audible.market)
                        try Task.checkCancellation()
                        found = true; feed.addTopicCandidates(books, label: genre, taste: DiscoveryTaste.decode(library.discoveryFeedback))
                    }
                } catch is CancellationError { return } catch { continue }
            }
            guard !Task.isCancelled else { return }
            topicLoading = false
            if !found { topicWarning = "No matching real topic filter was returned by enabled sources. Existing explicitly tagged books are shown." }
        }
        .onChange(of: ratings.undo?.event) { _, event in if event != nil { showRatingNotice = true } }
        .onChange(of: distance) { _, value in defaults.set(value.rawValue, forKey: "explore.distance.v1") }
        .onChange(of: feed.feedRevision) { _, _ in updateRatingSnapshot() }
        .onDisappear { feed.cancel() }
        .navigationDestination(item: $preview) { book in DiscoveryBookPreview(book: book, catalog: catalog, library: library) }
        .alert("Rating Couldn’t Be Saved", isPresented: Binding(get: { ratings.error != nil }, set: { if !$0 { ratings.clearError() } })) { Button("OK") { ratings.clearError() } } message: { Text(ratings.error ?? "") }
    }
    private var dialControls: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack { Text(fresh ? "Fresh Start" : "Find Your Next Listen").font(.title2.weight(.semibold)); Spacer(); Toggle("Fresh Start", isOn: $fresh).labelsHidden().accessibilityLabel("Fresh Start") }
            if fresh { Picker("Genre", selection: $genre) { ForEach(["Fantasy", "Science fiction", "Mystery", "Romance", "History", "Thriller"], id: \.self) { Text($0) } }.pickerStyle(.menu) }
            else { Picker("Discovery Distance", selection: $distance) { ForEach(ExploreDistance.allCases, id: \.self) { Text($0.title).tag($0) } }.pickerStyle(.segmented) }
            Text(fresh ? "Ignores your habits for this session. Disliked books remain excluded." : distance == .close ? "Familiar authors and themes, using available evidence." : distance == .stepOut ? "A different direction with something in common." : "Different writers, supported by ratings and a shared connection.").font(.footnote).foregroundStyle(.secondary)
            if languages.filter.active { Toggle("Show Hidden Languages", isOn: $reveal) }
        }
    }
    @ViewBuilder private var recommendationsContent: some View {
        if feed.picks.isEmpty && !feed.loading { Text("No supported recommendations in this batch. Rate a few books or check more sources.").foregroundStyle(.secondary) }
        ForEach(feed.picks) { pick in
            Button { preview = pick.book } label: {
                HStack(alignment: .top, spacing: 12) { BookArtwork(title: pick.book.title, coverURL: pick.book.coverURL).frame(width: 72, height: 96); VStack(alignment: .leading, spacing: 6) { Text(pick.book.title).font(.headline).foregroundStyle(.primary); Text(pick.book.author).font(.subheadline).foregroundStyle(.secondary); Text(pick.reason).font(.caption).foregroundStyle(.secondary) }; Spacer(); Image(systemName: "chevron.right") }.frame(minHeight: 96).contentShape(Rectangle())
            }.buttonStyle(.plain)
            Button(interestedKeys.contains(pick.id) ? "Interested" : "Mark Interested", systemImage: "bookmark") { do { try library.toggleInterested(pick.book) } catch { library.errorMessage = error.localizedDescription } }.buttonStyle(.borderless)
        }
        if !feed.picks.isEmpty { Button("More Recommendations") { limit += 6 } }
    }
    private var ratingPage: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                Text("Tap a cover to like a finished book. Hold for Not for Me, or use the buttons. Previewing never rates a book.").font(.footnote).foregroundStyle(.secondary)
                NavigationLink("See Recommendations") { ExploreRecommendationPage { VStack(alignment: .leading, spacing: 20) { dialControls; recommendationsContent }.padding(20) } }
                DiscoveryCoverWall(books: Array(ratingSnapshot.prefix(ratingLimit)), verdict: { key in ratings.overrides.keys.contains(key) ? ratings.overrides[key]?.verdict : feedbackSnapshot[key] }, rate: { book, verdict in ratings.rate(book, verdict: verdict) }, preview: { preview = $0 }, viewed: feed.markViewed)
                if ratingLimit < ratingSnapshot.count { Button("More Books to Rate") { ratingLimit += 18 } }
                else if feed.hasMore { Button("Load More Books") { feed.loadMore(catalog: catalog, taste: DiscoveryTaste.decode(library.discoveryFeedback)) } }
                NavigationLink("Community Series Scoring") { SeriesPicksView(library: library, catalog: catalog, player: player, defaults: defaults) }
            }.padding(20)
        }.navigationTitle("Rate Finished Books")
        .safeAreaInset(edge: .bottom) {
            if showRatingNotice, ratings.undo != nil { HStack { Text(ratings.overrides.values.contains(where: \.pending) ? "Saving Rating…" : "Rating Saved").font(.subheadline); Spacer(); Button("Undo") { ratings.undoLast(); showRatingNotice = false }; Button("Dismiss") { showRatingNotice = false } }.padding(.horizontal).frame(minHeight: 44).background(.bar) }
        }
    }
    private func collectionPage(interested: Bool) -> some View {
        let books = interested ? library.interestedBooks : DiscoveryTaste.decode(library.discoveryFeedback).filter { ["liked", "disliked"].contains($0.verdict) }.map(\.book)
        return List(books) { book in NavigationLink { DiscoveryBookPreview(book: book, catalog: catalog, library: library) } label: { VStack(alignment: .leading) { Text(book.title); Text(book.author).font(.caption).foregroundStyle(.secondary) }.frame(minHeight: 44) } }.navigationTitle(interested ? "Interested" : "Rated Books")
    }
    private func updateRatingSnapshot() {
        interestedKeys = Set(library.interestedBooks.map(\.workKey))
        feedbackSnapshot = Dictionary(library.discoveryFeedback.map { ($0.text("workKey"), $0.text("verdict")) }, uniquingKeysWith: { _, last in last })
        ratingSnapshot = feed.feed.filter { reveal || languages.filter.accepts($0.book) }
    }
}

private struct ExploreRecommendationPage<Content: View>: View {
    let content: Content
    @Environment(\.dismiss) private var dismiss
    init(@ViewBuilder content: () -> Content) { self.content = content() }
    var body: some View {
        ScrollView { content }.navigationTitle("Recommendations")
            .toolbar { ToolbarItem(placement: .topBarTrailing) { Button("Rate More") { dismiss() } } }
    }
}
