import SwiftUI

struct ExploreDialView: View {
    @Environment(\.listenerPalette) private var palette
    enum Stage { case explore, rating, recommendations }
    @Bindable var library: LibraryStore
    @Bindable var catalog: SourceCatalog
    @Bindable var player: PlaybackService
    @Binding var showPlayer: Bool
    let defaults: UserDefaults
    let stage: Stage
    @State private var session: ExploreDialState
    @State private var preview: SourceBook?
    @State private var seriesRead: SourceBook?
    @State private var readNotice: DiscoveryReadNotice?
    @State private var topicWarning: String?
    @State private var topicLoading = false
    @State private var freshOpen = false
    @State private var screenID = UUID()
    @AppStorage(RecommendationArchive.storageKey) private var archive = RecommendationArchive()
    @Environment(LibraryThingService.self) private var libraryThing
    @Environment(LanguagePreferences.self) private var languages
    @Environment(AudibleAccountService.self) private var audible
    @Environment(\.dismiss) private var dismiss

    init(library: LibraryStore, catalog: SourceCatalog, player: PlaybackService, showPlayer: Binding<Bool>,
         defaults: UserDefaults, stage: Stage = .explore, session: ExploreDialState? = nil, privateMode: Bool = false) {
        self.library = library
        self.catalog = catalog
        self.player = player
        _showPlayer = showPlayer
        self.defaults = defaults
        self.stage = stage
        _session = State(initialValue: session ?? ExploreDialState(library: library, defaults: defaults, privateMode: privateMode))
    }

    private var feed: ExploreDialStore { session.feed }
    private var privateMode: Bool { session.privateMode }
    private var scope: String {
        DiscoveryRules.catalogScope(catalog, market: audible.market.id)
    }
    private var inputs: Int {
        var hash = Hasher()
        hash.combine(session.id)
        hash.combine(scope)
        hash.combine(session.privateRevision)
        hash.combine(library.stateRevision)
        for book in library.books {
            hash.combine(book.id)
            hash.combine(book.finished)
            hash.combine(book.title)
            hash.combine(book.series)
        }
        hash.combine(languages.filter.allowed)
        hash.combine(languages.filter.includeUnknown)
        hash.combine(session.reveal)
        return hash.finalize()
    }
    private var rankingKey: Int {
        var hash = Hasher()
        hash.combine(session.id)
        hash.combine(session.snapshot)
        hash.combine(feed.poolRevision)
        hash.combine(session.distance)
        hash.combine(session.genre)
        hash.combine(session.limit)
        hash.combine(session.community.ranks)
        hash.combine(session.community.engine != nil)
        hash.combine(privateMode ? session.privateRatings.archived : archive.keys)
        return hash.finalize()
    }

    var body: some View {
        content
            .listenerPage()
            .onAppear { session.activeScreen = screenID }
            .onChange(of: languages.filter) { _, _ in session.reveal = false }
            .onDisappear { if session.activeScreen == screenID { feed.cancel() } }
            .task(id: inputs) {
                await session.synchronize(library: library, catalog: catalog, context: scope, language: languages.filter)
            }
            .task(id: rankingKey) {
                guard stage != .rating, session.snapshot > 0 else { return }
                await feed.rerank(saved: session.saved, follows: session.follows, taste: session.taste,
                                  interested: session.interested, distance: session.distance,
                                  freshGenre: session.genre, language: languages.filter, reveal: session.reveal,
                                  limit: session.limit, community: session.community.engine, tiers: session.community.ranks,
                                  archived: privateMode ? session.privateRatings.archived : archive.keys)
            }
            .task(id: session.id) {
                if !privateMode { await session.community.load() }
            }
            .task(id: scope + libraryThing.revision.uuidString + String(session.snapshot)) {
                guard !privateMode, session.snapshot > 0 else { return }
                let revision = libraryThing.revision
                let taste = session.taste
                feed.clearLibraryThing(taste: taste)
                let result = await libraryThing.load(liked: taste.filter { $0.verdict == "liked" }.map(\.book),
                                                     metadataEnabled: catalog.enabledIDs.contains("org.openlibrary.metadata"))
                guard !Task.isCancelled, revision == libraryThing.revision else { return }
                feed.applyLibraryThing(result, taste: session.taste)
            }
            .task(id: scope + (session.genre ?? "") + session.id.uuidString) { await loadGenre() }
            .navigationDestination(item: $preview) { book in
                DiscoveryBookPreview(book: book, catalog: catalog, library: library, privateMode: privateMode)
            }
            .navigationDestination(isPresented: $freshOpen) {
                ExploreDialView(library: library, catalog: catalog, player: player, showPlayer: $showPlayer,
                                defaults: defaults, stage: .rating, privateMode: true)
            }
            .sheet(item: $seriesRead) { book in
                SeriesReadSelectionSheet(seed: book, known: feed.knownBooks, store: library, catalog: catalog,
                                         onUndoAvailable: { confirmRead($0, series: true) })
            }
            .discoveryReadNotice($readNotice, store: library, onUndo: feed.restore)
            .alert("Rating couldn’t be saved", isPresented: Binding(get: { session.ratings.error != nil },
                   set: { if !$0 { session.ratings.clearError() } })) {
                Button("OK") { session.ratings.clearError() }
            } message: { Text(session.ratings.error ?? "") }
    }

    @ViewBuilder private var content: some View {
        switch stage {
        case .explore:
            recommendations
        case .rating:
            ratingPage.id(session.id)
                .navigationTitle(privateMode ? "Fresh start" : "Rate finished books")
                .navigationBarTitleDisplayMode(.inline)
        case .recommendations:
            recommendations.navigationTitle(privateMode ? "Fresh start picks" : "Your recommendations")
                .navigationBarTitleDisplayMode(.inline)
                .toolbar { ToolbarItem(placement: .topBarTrailing) { Button("Rate more") { dismiss() } } }
        }
    }

    private func destination(_ stage: Stage) -> some View {
        ExploreDialView(library: library, catalog: catalog, player: player, showPlayer: $showPlayer,
                        defaults: defaults, stage: stage, session: session)
    }

    private var recommendations: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 16) {
                if stage == .explore {
                    NavigationLink { destination(.rating) } label: {
                        Label("Rate books you’ve finished", systemImage: "hand.thumbsup")
                    }.buttonStyle(.bordered)
                    HStack {
                        NavigationLink("Interested") { collectionPage(interested: true) }
                        Spacer()
                        NavigationLink("Rated books") { collectionPage(interested: false) }
                    }.frame(minHeight: 44)
                    NavigationLink {
                        SourceTopicBrowserView(catalog: catalog, library: library, player: player, showPlayer: $showPlayer)
                    } label: { Label("Browse topics", systemImage: "square.grid.2x2") }
                }
                dialControls
                if topicLoading { ProgressView("Checking genre catalogs…") }
                if let topicWarning { Text(topicWarning).font(.footnote).foregroundStyle(palette.onSurfaceVariant) }
                if feed.picks.isEmpty {
                    if !feed.ranked || feed.ranking || feed.loading || topicLoading {
                        placeholders
                    } else {
                        Text("No supported recommendations in this batch. Rate a few books or check more sources.")
                            .foregroundStyle(palette.onSurfaceVariant)
                    }
                }
                ForEach(feed.picks) { pick in
                    ExploreDialRecommendation(pick: pick, detailed: stage == .recommendations,
                        privateMode: privateMode, catalog: catalog, library: library, player: player,
                        showPlayer: $showPlayer, preview: { preview = pick.book },
                        add: { add(pick) }, interested: { markInterested(pick) },
                        read: { markRead(pick) }, readSeries: { seriesRead = pick.book },
                        archive: { dismissPick(pick, dislike: false) }, dislike: { dismissPick(pick, dislike: true) })
                }
                if feed.remaining > 0 {
                    Button("Show \(min(feed.remaining, 6)) more recommendations") { session.limit += 6 }
                        .frame(minHeight: 44)
                }
                sourceActions
            }.padding(20)
        }
    }

    private var dialControls: some View {
        @Bindable var session = session
        return VStack(alignment: .leading, spacing: 12) {
            if privateMode { Label("Private session · ratings stay here", systemImage: "lock").font(.subheadline) }
            HStack {
                Text(session.genre == nil ? "Find your next listen" : "By genre").font(ListenerTypography.serif(22))
                Spacer()
                Button(session.genre == nil ? "Browse a genre" : "End") {
                    session.genre = session.genre == nil ? "Fantasy" : nil
                    session.limit = 6
                }.frame(minHeight: 44)
            }
            if session.genre != nil {
                Picker("Genre", selection: $session.genre) {
                    ForEach(["Fantasy", "Science fiction", "Mystery", "Romance", "History", "Thriller", "Literary", "Nonfiction"], id: \.self) {
                        Text($0).tag(Optional($0))
                    }
                }.pickerStyle(.menu).onChange(of: session.genre) { _, _ in session.limit = 6 }
                Text("Genre picks ignore listening habits. Disliked books stay hidden.").font(.footnote).foregroundStyle(palette.onSurfaceVariant)
            } else {
                Picker("Discovery distance", selection: Binding(get: { session.distance }, set: session.changeDistance)) {
                    ForEach(ExploreDistance.allCases, id: \.self) { Text($0.title).tag($0) }
                }.pickerStyle(.segmented)
                Text(distanceHint).font(.footnote).foregroundStyle(palette.onSurfaceVariant)
            }
            DiscoveryLanguageReveal(count: feed.hiddenByLanguage, reveal: $session.reveal)
        }
    }

    private var distanceHint: String {
        let thin = !session.taste.contains { $0.verdict == "liked" } && session.follows.isEmpty &&
            session.interested.isEmpty && (privateMode || session.saved.isEmpty)
        if thin { return "Close shows catalog picks. Like a book to explore further." }
        switch session.distance {
        case .close: return "Familiar writers and series."
        case .stepOut: return "Different writers with something in common."
        case .far: return "A different direction with a shared connection and strong ratings."
        }
    }

    private var placeholders: some View {
        VStack(spacing: 16) {
            ForEach(0..<3, id: \.self) { _ in
                HStack(spacing: 12) {
                    RoundedRectangle(cornerRadius: 8).fill(.quaternary).frame(width: 80, height: 106)
                    VStack(alignment: .leading, spacing: 8) {
                        Text("Checking your recommendations").font(.headline)
                        Text("Author and recording").font(.subheadline)
                    }.redacted(reason: .placeholder)
                    Spacer()
                }
            }
        }.accessibilityElement(children: .ignore).accessibilityLabel("Checking recommendations")
    }

    @ViewBuilder private var sourceActions: some View {
        if let warning = feed.warning {
            Text(warning).font(.footnote).foregroundStyle(palette.onSurfaceVariant)
            Button("Retry sources") { feed.loadMore(catalog: catalog, taste: session.taste, force: true) }.disabled(feed.loading)
        }
        if feed.loading { ProgressView("Checking enabled sources…") }
        else if feed.hasMore { Button("Check more books") { feed.loadMore(catalog: catalog, taste: session.taste) }.frame(minHeight: 44) }
    }

    private var ratingPage: some View {
        @Bindable var session = session
        return ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                HStack {
                    if privateMode {
                        Button("Reset") { restartFresh() }
                        Spacer()
                        Button("End fresh start") { dismiss() }
                    } else {
                        Text("\(session.verdicts.count) rated").foregroundStyle(palette.onSurfaceVariant)
                        Spacer()
                        Button("Fresh start") { freshOpen = true }
                    }
                }.frame(minHeight: 44)
                Text(privateMode ? "Tap to like or hold to dislike. Ratings stay here. Only Add to library saves a book."
                     : "Tap to like a finished book or hold to dislike. Tap the title to preview.")
                    .font(.footnote).foregroundStyle(palette.onSurfaceVariant)
                NavigationLink("See recommendations") { destination(.recommendations) }.listenerProminent()
                DiscoveryLanguageReveal(count: feed.hiddenRatings, reveal: $session.reveal)
                DiscoveryCoverWall(books: Array(feed.feed.prefix(session.ratingLimit)), verdict: session.verdict,
                                   rate: { session.rate($0, verdict: $1) }, preview: { preview = $0 },
                                   viewed: feed.markViewed, privateMode: privateMode)
                if session.ratingLimit < feed.feed.count { Button("More books to rate") { session.ratingLimit += 18 } }
                else { sourceActions }
                if !privateMode {
                    NavigationLink("Community series scoring") {
                        SeriesPicksView(library: library, catalog: catalog, player: player, defaults: defaults)
                    }
                }
            }.padding(20).padding(.bottom, 56)
        }
        .overlay(alignment: .bottom) {
            if session.ratingNotice && (privateMode || session.ratings.undo != nil || session.ratings.overrides.values.contains(where: \.pending)) {
                HStack(spacing: 12) {
                    Text(privateMode ? "Session rating" : session.ratings.overrides.values.contains(where: \.pending) ? "Saving rating…" : "Rating saved")
                        .font(.subheadline)
                    Spacer()
                    Button("Undo") { session.undoRating() }.frame(minWidth: 44, minHeight: 44)
                    Button("Dismiss") { session.ratingNotice = false }.frame(minHeight: 44)
                }.padding(.horizontal).padding(.vertical, 4).background(.bar)
            }
        }
    }

    private func collectionPage(interested: Bool) -> some View {
        let books = interested ? session.interested : session.taste.filter { ["liked", "disliked"].contains($0.verdict) }.map(\.book)
        return List(books) { book in
            NavigationLink { DiscoveryBookPreview(book: book, catalog: catalog, library: library) } label: {
                VStack(alignment: .leading) {
                    Text(book.title)
                    Text(book.author).font(.caption).foregroundStyle(palette.onSurfaceVariant)
                }.frame(minHeight: 44)
            }.listRowBackground(palette.surface)
        }.listenerPage().navigationTitle(interested ? "Interested" : "Rated books")
    }

    private func loadGenre() async {
        topicWarning = nil
        guard stage != .rating, let genre = session.genre else { topicLoading = false; return }
        topicLoading = true
        defer { if !Task.isCancelled { topicLoading = false } }
        var found = false
        let target = LibraryProjection.normalize(genre)
        for package in catalog.enabledPackages {
            do {
                let topics = try await catalog.topicReferences(sourceID: package.id, market: audible.market)
                for topic in topics.filter({ LibraryProjection.normalize($0.label) == target }).prefix(2) {
                    let books = try await catalog.topicBooks(topic, market: audible.market)
                    try Task.checkCancellation()
                    guard !books.isEmpty else { continue }
                    found = true
                    feed.addTopicCandidates(books, label: genre, taste: session.taste)
                }
            } catch is CancellationError { return } catch { continue }
        }
        if !found && !Task.isCancelled { topicWarning = "No matching source topic was found. Showing books with matching catalog tags." }
    }

    private func restartFresh() {
        guard privateMode else { return }
        feed.cancel()
        session = ExploreDialState(library: library, defaults: defaults, privateMode: true)
        session.activeScreen = screenID
    }

    private func add(_ pick: ExploreDialPick) {
        do {
            _ = try library.acquisitionTarget(for: pick.book)
            feed.remove([pick.id])
        } catch { library.errorMessage = error.localizedDescription }
    }
    private func markInterested(_ pick: ExploreDialPick) {
        guard !privateMode else { return }
        do {
            try library.toggleInterested(pick.book)
            feed.remove([pick.id])
        } catch { library.errorMessage = error.localizedDescription }
    }
    private func markRead(_ pick: ExploreDialPick) {
        guard !privateMode else { return }
        do { confirmRead(try library.setCatalogReadWithUndo(pick.book, finished: true), series: false) }
        catch { library.errorMessage = error.localizedDescription }
    }
    private func confirmRead(_ undo: RatingUndo, series: Bool) {
        let touched = Set(undo.changes.compactMap { $0.after?.id })
        let keys = Set(library.books.filter { touched.contains($0.id) }.map { $0.sourceSeed.workKey })
        feed.remove(keys, after: undo)
        readNotice = DiscoveryReadNotice(undo, message: series ? "Books marked read" : "Marked read")
    }
    private func dismissPick(_ pick: ExploreDialPick, dislike: Bool) {
        do {
            if privateMode {
                session.privateRatings.dismiss(pick.book, dislike: dislike)
                session.privateRevision += 1
            } else if dislike {
                try library.dislikeRecommendation(pick.book)
            } else { archive.archive(pick.book) }
            feed.remove([pick.id])
        } catch { library.errorMessage = error.localizedDescription }
    }
}
