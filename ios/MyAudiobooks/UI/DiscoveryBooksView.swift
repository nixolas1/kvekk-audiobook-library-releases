import SwiftUI
import SharedCore

struct DiscoveryBooksSection: View {
    @Environment(\.listenerPalette) private var palette
    let title: String
    let books: [SourceBook]
    var reasons: [String: String] = [:]
    @Bindable var catalog: SourceCatalog
    @Bindable var store: LibraryStore
    @Binding var notice: DiscoveryReadNotice?
    @Binding var seriesToFinish: SourceBook?
    @AppStorage(RecommendationArchive.storageKey) private var archive = RecommendationArchive()
    @Environment(\.listenerOpenBook) private var openBook
    @State private var selected: SourceBook?

    var body: some View {
        let visible = books.lazy.filter { !NativeSourceProviders.isHidden($0.sourceID) }.prefix(8)
        if !visible.isEmpty {
            VStack(alignment: .leading, spacing: 10) {
                Text(title).font(.headline)
                ForEach(Array(visible)) { book in
                    HStack(alignment: .top, spacing: 10) {
                        Button {
                            if let saved = uniqueSaved(book) { openBook(saved) }
                            else { selected = book }
                        } label: {
                            HStack(alignment: .top, spacing: 12) {
                                SourceCover(book: book, hosts: catalog.package(book.sourceID)?.hosts ?? [], allowsExternal: true, compactPlaceholder: true).frame(width: 42, height: 58)
                                VStack(alignment: .leading, spacing: 4) {
                                    Text(book.title).font(.subheadline.weight(.semibold)).lineLimit(2)
                                    Text(book.author).font(.caption).foregroundStyle(palette.onSurfaceVariant).lineLimit(1)
                                    if let reason = reasons[book.id], reason != title { Text(reason).font(.caption).foregroundStyle(palette.onSurfaceVariant).lineLimit(2) }
                                    if let date = book.releaseDate { Text(String(date.prefix(10))).font(.caption).foregroundStyle(palette.onSurfaceVariant) }
                                }
                            }.frame(maxWidth: .infinity, minHeight: 64, alignment: .leading).contentShape(Rectangle())
                        }.buttonStyle(.plain).contextMenu { actions(book) }
                        Menu { actions(book) } label: {
                            Image(systemName: "ellipsis").frame(width: 44, height: 44)
                        }.accessibilityLabel("Options for \(book.title)")
                    }
                    Divider()
                }
            }
            .navigationDestination(item: $selected) { book in
                SourceDetailView(group: SourceGroup(id: book.id, offers: [book]), catalog: catalog, store: store)
            }
        }
    }

    private func actions(_ book: SourceBook) -> some View {
        DiscoveryRecommendationActions(book: book, markRead: {
            do { notice = DiscoveryReadNotice(try store.setCatalogReadWithUndo(book, finished: true)) }
            catch { store.errorMessage = error.localizedDescription }
        }, markSeries: { seriesToFinish = book }, archive: { archive.archive(book) }, dislike: {
            do { try store.dislikeRecommendation(book) }
            catch { store.errorMessage = error.localizedDescription }
        }, finishedWording: true)
    }

    private func uniqueSaved(_ source: SourceBook) -> LibraryBook? {
        let matches = store.books.filter { source.matchesDetailOffer($0.sourceSeed) }
        return matches.count == 1 ? matches.first : nil
    }
}

struct RelatedDiscoveryView: View {
    let seed: SourceBook
    @Bindable var catalog: SourceCatalog
    @Bindable var store: LibraryStore
    @Bindable var player: PlaybackService
    @Binding var showPlayer: Bool
    @Environment(AudibleAccountService.self) private var accounts
    @Environment(LanguagePreferences.self) private var languages
    @AppStorage(RecommendationArchive.storageKey) private var archive = RecommendationArchive()
    @State private var discovery = PersonalDiscoveryStore()
    @State private var projection = RelatedBookProjection(next: [], similar: [])
    @State private var reasons: [String: String] = [:]
    @State private var notice: DiscoveryReadNotice?
    @State private var seriesToFinish: SourceBook?
    @State private var reveal = false
    @State private var hiddenByLanguage = 0

    private var key: Int {
        var hash = Hasher()
        hash.combine(store.stateRevision)
        hash.combine(seed)
        hash.combine(discovery.candidates)
        hash.combine(archive.keys)
        hash.combine(languages.filter.allowed)
        hash.combine(languages.filter.includeUnknown)
        hash.combine(reveal)
        for book in store.books { hash.combine(book.id); hash.combine(book.finished) }
        return hash.finalize()
    }
    var body: some View {
        VStack(alignment: .leading, spacing: 20) {
            DiscoveryLanguageReveal(count: hiddenByLanguage, reveal: $reveal)
            DiscoveryBooksSection(title: "Next up in series", books: projection.next,
                                  catalog: catalog, store: store, notice: $notice, seriesToFinish: $seriesToFinish)
            DiscoveryBooksSection(title: "Similar books", books: projection.similar, reasons: reasons,
                                  catalog: catalog, store: store, notice: $notice, seriesToFinish: $seriesToFinish)
            if catalog.enabledIDs.contains("goodreads") {
                NavigationLink {
                    DiscoveryGoodreadsView(seed: seed, catalog: catalog, store: store, player: player, showPlayer: $showPlayer)
                } label: {
                    Label("Similar books on Goodreads", systemImage: "square.grid.2x2").frame(minHeight: 44)
                }
            }
            if discovery.loading { ProgressView("Finding related books…").font(.caption) }
            if discovery.hasMore { Button("More related books") { discovery.loadMore() }.disabled(discovery.loading) }
        }
        .onChange(of: languages.filter) { _, _ in reveal = false }
        .task(id: key) { await prepare() }
        .task(id: seed.id + DiscoveryRules.catalogScope(catalog, market: accounts.market.id)) {
            discovery.refresh(catalog: catalog, authors: [seed.author],
                              series: seed.series.map { [SearchRanking.shared.seriesName(series: $0)] } ?? [],
                              topics: DiscoveryRanking.topics([seed]), force: false)
        }
        .sheet(item: $seriesToFinish) { book in
            SeriesReadSelectionSheet(seed: book, known: discovery.candidates + catalog.books, store: store, catalog: catalog,
                                     onUndoAvailable: { notice = DiscoveryReadNotice($0, message: "Books marked read") })
        }
        .discoveryReadNotice($notice, store: store)
        .onDisappear { discovery.cancel() }
    }

    private func prepare() async {
        let candidates = discovery.candidates, owned = store.books.map(\.sourceSeed)
        let finished = store.books.filter(\.finished).map(\.sourceSeed)
        let follows = store.follows, records = store.discoveryFeedback, seed = self.seed
        let hidden = archive.keys.union(DiscoveryRules.hiddenKeys(records))
        let language = languages.filter, reveal = self.reveal
        let worker = Task.detached(priority: .userInitiated) {
            let request = RelatedBookProjectionRequest(seed: seed, candidates: owned + candidates,
                                                       hidden: hidden.union(finished.map(\.workKey)))
            let next = try RelatedBookProjection.make(request).next
            let used = hidden.union(next.map(\.workKey))
            let ranked = DiscoveryRanking.rank(candidates: candidates, seeds: [seed], owned: owned, follows: follows,
                                                taste: DiscoveryTaste.decode(records), relatedTo: seed)
                .filter { !used.contains($0.id) }
            let reasons = Dictionary(ranked.map { ($0.book.id, $0.reasons.first ?? "") }, uniquingKeysWith: { first, _ in first })
            let similar = ranked.map(\.book)
            let hiddenCount = (next + similar).filter { !language.accepts($0) }.count
            let projection = RelatedBookProjection(next: reveal ? next : next.filter(language.accepts),
                                                   similar: reveal ? similar : similar.filter(language.accepts))
            return (projection, reasons, hiddenCount)
        }
        let result = await withTaskCancellationHandler { try? await worker.value } onCancel: { worker.cancel() }
        guard !Task.isCancelled, let result else { return }
        projection = result.0
        reasons = result.1
        hiddenByLanguage = result.2
    }
}
