import SwiftUI

struct SeriesPicksView: View {
    @Bindable var library: LibraryStore
    @Bindable var catalog: SourceCatalog
    @Bindable var player: PlaybackService
    @Environment(\.listenerPalette) private var palette
    @Environment(\.listenerOpenPlayer) private var openPlayer
    @Environment(\.dismiss) private var dismiss
    @State private var about = false
    @State private var picks: SeriesPicksStore
    @State private var tab = "picks"
    @State private var query = ""
    @State private var scope = "all"
    @State private var mood = ""
    @State private var completion = "all"
    @State private var ranking: RankableSeries?
    @State private var searching: SeriesSearchTarget?
    @State private var showPlayer = false
    @State private var message: String?
    @State private var preparedRows: [SeriesPick] = []
    @State private var matchingBookIDs: [String: String] = [:]
    @State private var preparing = false
    @State private var moods: [String] = []
    @State private var statuses: [String] = []
    init(library: LibraryStore, catalog: SourceCatalog, player: PlaybackService, defaults: UserDefaults) {
        self.library = library; self.catalog = catalog; self.player = player
        _picks = State(initialValue: SeriesPicksStore(defaults: defaults, cacheURL: library.audioRoot.deletingLastPathComponent().appendingPathComponent("series-picks-v0.1.6.json"), legacyCacheURL: library.audioRoot.deletingLastPathComponent().appendingPathComponent("SeriesPicks-" + library.audioRoot.lastPathComponent).appendingPathComponent("series-picks-0.1.6.json")))
    }
    private var projectionKey: String {
        let filters = [picks.engine?.catalog.builtAt ?? "", tab, query, scope, mood, completion].joined(separator: "|")
        let ranks = picks.ranks.keys.sorted().map { $0 + String(picks.ranks[$0] ?? 0) }.joined(separator: "|")
        let books = library.books.map { book in
            let listened = book.finished || book.positionSeconds > 0 || book.trackIndex > 0 || book.lastPlayedAt != nil
            return [book.id, book.sourceID ?? "", book.sourceBookID ?? "", book.series ?? "", book.author, String(listened)].joined(separator: "|")
        }.joined(separator: "|")
        return [filters, ranks, books].joined(separator: "|")
    }
    private func prepareRows() async {
        guard let engine = picks.engine else { preparedRows = []; return }
        preparing = true
        let ranks = picks.ranks
        let books = library.books.map { SeriesLibrarySnapshot(id: $0.id, sourceID: $0.sourceID, sourceBookID: $0.sourceBookID, series: $0.series, author: $0.author, played: $0.lastPlayedAt ?? .distantPast, listened: $0.finished || $0.positionSeconds > 0 || $0.trackIndex > 0 || $0.lastPlayedAt != nil) }
        let tab = tab, query = query, scope = scope, mood = mood, completion = completion
        let result = await Task.detached(priority: .userInitiated) { () -> ([SeriesPick], [String: String], [String], [String]) in
            let matched = books.compactMap { book in engine.match(sourceID: book.sourceID, sourceBookID: book.sourceBookID, series: book.series, author: book.author).map { ($0.id, book) } }
            let libraryIDs = Set(matched.map { $0.0 }), listened = Set(matched.filter { $0.1.listened }.map { $0.0 })
            var matches: [String: String] = [:]
            for (series, book) in matched.sorted(by: { $0.1.played > $1.1.played }) where matches[series] == nil { matches[series] = book.id }
            let rows: [SeriesPick]
            switch tab {
            case "rank": rows = engine.browse(ranks: ranks, query: query, libraryIDs: scope == "library" ? libraryIDs : nil, myTiers: scope == "tiers")
            case "community": rows = engine.communityRows
            default: rows = engine.recommend(ranks: ranks, listened: listened)
            }
            let needle = query.trimmingCharacters(in: .whitespacesAndNewlines)
            let visible = rows.filter {
                (needle.isEmpty || ($0.series.title + " " + $0.series.authors.joined(separator: " ")).localizedCaseInsensitiveContains(needle))
                && (mood.isEmpty || $0.series.tags.contains(mood)) && (completion == "all" || ["complete", "standalone"].contains($0.series.status))
            }
            return (visible, matches, Array(Set(engine.catalog.works.flatMap(\.tags))).sorted(), Array(Set(engine.catalog.works.map(\.status))).sorted())
        }.value
        guard !Task.isCancelled else { return }; preparedRows = result.0; matchingBookIDs = result.1; moods = result.2; statuses = result.3; preparing = false
    }
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    var body: some View {
        VStack(spacing: 0) {
            Picker("Series Picks", selection: $tab) { Text("Picks").tag("picks"); Text("Rank").tag("rank"); Text("Community").tag("community") }.pickerStyle(.segmented).padding()
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 12) {
                    if let engine = picks.engine {
                        VStack(alignment: .leading, spacing: 8) {
                            Text(tab == "rank" ? "Your taste, from S to F" : tab == "community" ? "The community’s favourites" : picks.ranks.isEmpty ? "Start with a few favourites" : "What to listen to next").font(ListenerTypography.serif(22))
                            Text(tab == "rank" ? "S is a favourite; F is not for you. Owning or finishing a book never gives it a rating." : tab == "community" ? "Based on \(engine.catalog.lists.count) public tier lists. This is a dated snapshot, not a live chart." : picks.ranks.isEmpty ? "LitRPG and progression fantasy, starting with community picks. Rank series you know to make these personal." : "\(picks.ranks.count) ranked · Saved on this phone. Ranked series and series you’ve started are left out.").font(ListenerTypography.bodyMedium).foregroundStyle(palette.onSurfaceVariant)
                            if tab == "picks" && picks.ranks.isEmpty { Button("Rank your favourites") { tab = "rank"; scope = matchingBookIDs.isEmpty ? "all" : "library" }.buttonStyle(.borderedProminent).foregroundStyle(palette.onPrimary) }
                            if tab == "rank" {
                                ListenerSearchField(text: $query, placeholder: "Search series or author", submit: {})
                                ScrollView(.horizontal, showsIndicators: false) { HStack(spacing: 8) { ForEach([("all", "All series"), ("library", "In library"), ("tiers", "My tiers")], id: \.0) { key, label in ListenerChip(title: label, selected: scope == key) { scope = key } } } }
                                if scope == "library" { Text("Matched by Audible ID or series and author; some books may not match.").font(ListenerTypography.bodySmall).foregroundStyle(palette.onSurfaceVariant) }
                            }
                            if tab == "picks" {
                                ScrollView(.horizontal, showsIndicators: false) { HStack(spacing: 8) { ForEach([("", "Any mood"), ("story:cultivation", "Cultivation"), ("story:time loop", "Time loops"), ("story:dungeon core", "Dungeon core"), ("tone:cozy", "Cozy"), ("tone:comedic", "Funny"), ("lead:female lead", "Female lead")], id: \.0) { key, label in ListenerChip(title: label, selected: mood == key) { mood = key } } } }
                                ListenerChip(title: "Marked complete", selected: completion == "complete") { completion = completion == "all" ? "complete" : "all" }
                                if !mood.isEmpty || completion != "all" { Text("Tags and completion are upstream estimates and may be incomplete.").font(ListenerTypography.bodySmall).foregroundStyle(palette.onSurfaceVariant) }
                            }
                            Button("About these picks · " + String(engine.catalog.builtAt.prefix(10))) { about = true }.font(ListenerTypography.labelLarge).foregroundStyle(palette.primary).padding(.vertical, 8)
                        }
                        if preparing { ProgressView().progressViewStyle(.linear) }
                        if preparedRows.isEmpty && !preparing { Text("No matches. Try another search or clear the filters.").font(ListenerTypography.bodyMedium).foregroundStyle(palette.onSurfaceVariant).padding(.vertical, 16) }
                        ForEach(preparedRows.prefix(100)) { pick in
                            VStack(alignment: .leading, spacing: 6) {
                                ListenerAdaptiveRow {
                                    VStack(alignment: .leading, spacing: 2) { Text(pick.series.title).font(ListenerTypography.serif(16, weight: .medium)); Text(pick.series.authors.joined(separator: ", ")).font(ListenerTypography.bodySmall).foregroundStyle(palette.onSurfaceVariant) }
                                    Spacer()
                                    Button(picks.ranks[pick.id].map { SeriesPicksEngine.tiers[$0] } ?? "Rank") { ranking = pick.series }.buttonStyle(.bordered).accessibilityLabel("Rank " + pick.series.title).accessibilityValue(picks.ranks[pick.id].map { SeriesPicksEngine.tiers[$0] } ?? "Not Ranked")
                                }
                                if tab != "rank" { ForEach(pick.reasons.prefix(2), id: \.self) { Text($0).font(ListenerTypography.bodySmall).foregroundStyle(palette.onSurfaceVariant) } }
                                ListenerAdaptiveRow {
                                    Button("Find audiobooks") { searching = SeriesSearchTarget(title: pick.series.title) }.font(ListenerTypography.labelLarge).foregroundStyle(palette.primary)
                                    if let id = matchingBookIDs[pick.id], let saved = library.books.first(where: { $0.id == id }) { NavigationLink("In your library") { BookDetailView(book: saved, store: library, player: player, showPlayer: Binding(get: { false }, set: { if $0 { openPlayer() } }), catalog: catalog) }.font(ListenerTypography.labelLarge).foregroundStyle(palette.primary) }
                                }.frame(minHeight: 44)
                                Rectangle().fill(palette.outlineVariant).frame(height: 1)
                            }
                        }
                    } else {
                        Text("Series picks").font(ListenerTypography.serif(22))
                        Text("Rank favourite series from S to F, then find recommendations from story tags and community lists.").font(ListenerTypography.bodyMedium).foregroundStyle(palette.onSurfaceVariant)
                        Text("Load the community catalog once. Rankings and recommendations work offline afterward.").font(ListenerTypography.bodyMedium).foregroundStyle(palette.onSurfaceVariant)
                        Button("Load community catalog") { Task { await picks.load(download: true) } }.buttonStyle(.borderedProminent).foregroundStyle(palette.onPrimary).disabled(picks.isLoading)
                    }
                    if picks.isLoading { ProgressView("Loading community catalog…") }
                    if let error = picks.errorMessage { Text(error).foregroundStyle(.red) }
                }.padding(24)
            }
        }.listenerPage().navigationTitle("Series Picks").navigationBarTitleDisplayMode(.inline)
        .task { await picks.load() }.task(id: projectionKey) { await prepareRows() }
        .confirmationDialog(ranking?.title ?? "Rank series", isPresented: Binding(get: { ranking != nil }, set: { if !$0 { ranking = nil } }), titleVisibility: .visible) {
            if let ranking { ForEach(Array(SeriesPicksEngine.tiers.enumerated()), id: \.offset) { index, label in Button(label) { rate(ranking.id, index) } }; Button("Remove ranking", role: .destructive) { rate(ranking.id, nil) } }
        }
        .navigationDestination(item: $searching) { target in CatalogBrowseView(query: target.title, kind: "series", catalog: catalog, store: library, player: player, showPlayer: Binding(get: { false }, set: { if $0 { openPlayer() } })) }
        .sheet(isPresented: $about) {
            ScrollView { VStack(alignment: .leading, spacing: 16) { Text("About these picks").font(ListenerTypography.serif(24)); Text("Picks combine community rankings, your S–F tiers and story tags. This is a dated snapshot; recordings are found through your enabled sources."); Link("Loot Table and MIT attribution", destination: URL(string: "https://github.com/Feanaroo/loot-table")!); if let url = Bundle.main.url(forResource: "LootTable-LICENSE", withExtension: "txt"), let text = try? String(contentsOf: url) { Text(text).font(ListenerTypography.bodySmall) }; Button("Close", systemImage: "xmark") { about = false } }.padding(24) }.listenerPage().environment(\.listenerPalette, palette)
        }
        .alert("Series picks", isPresented: Binding(get: { message != nil }, set: { if !$0 { message = nil } })) { Button("OK") { message = nil } } message: { Text(message ?? "") }
    }
    private func rate(_ id: String, _ tier: Int?) { do { try picks.rate(id: id, tier: tier); ranking = nil } catch { message = error.localizedDescription } }
    private func play(_ book: LibraryBook) {
        do {
            if player.currentBookID != book.id { try player.load(bookID: book.id, title: book.title, urls: library.urls(for: book), trackIndex: book.trackIndex, positionSeconds: book.positionSeconds, trackTitles: book.tracks.map(\.title)) }
            player.play(); openPlayer()
        } catch { message = error.localizedDescription }
    }
}
private struct SeriesSearchTarget: Identifiable, Hashable { let title: String; var id: String { title } }
private struct SeriesLibrarySnapshot: Sendable { let id: String; let sourceID: String?; let sourceBookID: String?; let series: String?; let author: String; let played: Date; let listened: Bool }
