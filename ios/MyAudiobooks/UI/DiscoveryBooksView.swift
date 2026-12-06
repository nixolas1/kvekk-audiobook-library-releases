import SwiftUI
import SharedCore

struct DiscoveryBooksSection: View {
    let title: String
    let books: [SourceBook]
    var reasons: [String: String] = [:]
    @Bindable var catalog: SourceCatalog
    @Bindable var store: LibraryStore
    @Bindable var player: PlaybackService
    @Binding var showPlayer: Bool
    @Binding var hidden: Set<String>
    @Environment(\.listenerOpenBook) private var openBook
    @Environment(\.listenerOpenPlayer) private var openPlayer
    @State private var selected: SourceBook?
    @State private var playAfterDetail = false
    @State private var seriesToFinish: SourceBook?
    private var visibleBooks: [SourceBook] { DiscoveryProjection.recommendations(books, excluding: DiscoveryProjection.finishedWorkKeys(store)) }
    var body: some View {
        if !visibleBooks.isEmpty {
            VStack(alignment: .leading, spacing: 10) {
                Text(title).font(.headline)
                ForEach(visibleBooks.prefix(8)) { book in
                    HStack(alignment: .top, spacing: 10) {
                        Button {
                            if let saved = uniqueSaved(book) { openBook(saved) }
                            else { selected = book }
                        } label: {
                            HStack(alignment: .top, spacing: 12) {
                                SourceCover(book: book, hosts: catalog.package(book.sourceID)?.hosts ?? [], allowsExternal: true).frame(width: 42, height: 58)
                                VStack(alignment: .leading, spacing: 4) {
                                    Text(book.title).font(.subheadline.weight(.semibold)).lineLimit(2)
                                    Text(book.author).font(.caption).foregroundStyle(.secondary).lineLimit(1)
                                    if let reason = reasons[book.workKey] { Text(reason).font(.caption).foregroundStyle(.secondary).lineLimit(2) }
                                    if let date = book.releaseDate { Text(String(date.prefix(10))).font(.caption).foregroundStyle(.secondary) }
                                }
                            }.frame(maxWidth: .infinity, minHeight: 64, alignment: .leading).contentShape(Rectangle())
                        }.buttonStyle(.plain)
                        Menu {
                            Button("Mark finished", systemImage: "checkmark.circle") {
                                do { try store.markSeriesBooksRead([book]) }
                                catch { store.errorMessage = error.localizedDescription }
                            }
                            if !LibraryPresentation.seriesKey(book).isEmpty {
                                Button("Mark series finished…", systemImage: "checkmark.circle.fill") { seriesToFinish = book }
                            }
                            Button("Hide recommendation", systemImage: "eye.slash") {
                                hidden.insert(book.workKey)
                                do {
                                    let encoded: [String: Any] = ["sourceId": book.sourceID, "id": book.bookID, "title": book.title, "author": book.author, "description": book.summary, "tags": book.tags]
                                    let json = String(data: try JSONSerialization.data(withJSONObject: encoded), encoding: .utf8) ?? "{}"
                                    try store.setFeedback(workKey: book.workKey, bookJSON: json, verdict: "hidden")
                                } catch { hidden.remove(book.workKey); store.errorMessage = error.localizedDescription }
                            }
                        } label: { Image(systemName: "ellipsis").frame(width: 44, height: 44) }.accessibilityLabel("Options for \(book.title)")
                    }
                    Divider()
                }
            }
            .sheet(item: $seriesToFinish) { book in
                SeriesReadSelectionSheet(seed: book, known: books + catalog.books, store: store, catalog: catalog)
            }
            .navigationDestination(isPresented: Binding(get: { selected != nil }, set: { if !$0 { selected = nil } })) {
                if let book = selected { SourceDetailView(group: SourceGroup(id: book.id, offers: [book]), catalog: catalog, store: store) }
            }
        }
    }
    private func uniqueSaved(_ source: SourceBook) -> LibraryBook? {
        let matches = store.books.filter { source.matchesDetailOffer($0.sourceSeed) }; return matches.count == 1 ? matches.first : nil
    }
}

struct RelatedDiscoveryView: View {
    let seed: SourceBook
    @Bindable var catalog: SourceCatalog
    @Bindable var store: LibraryStore
    @Bindable var player: PlaybackService
    @Binding var showPlayer: Bool
    @Environment(AudibleAccountService.self) private var accounts
    @State private var discovery = PersonalDiscoveryStore()
    @State private var hidden = Set<String>()
    @State private var projection = RelatedBookProjection(next: [], similar: [])
    @State private var ranked: [DiscoveryRecommendation] = []
    var body: some View {
        let request = RelatedBookProjectionRequest(seed: seed, candidates: store.books.map(\.sourceSeed) + discovery.candidates, hidden: hidden.union(DiscoveryProjection.hiddenKeys(store)))
        VStack(alignment: .leading, spacing: 20) {
            DiscoveryBooksSection(title: "Next up in series", books: projection.next, catalog: catalog, store: store, player: player, showPlayer: $showPlayer, hidden: $hidden)
            DiscoveryBooksSection(title: "Similar books", books: ranked.map(\.book).filter { book in !hidden.contains(book.workKey) && !DiscoveryProjection.hiddenKeys(store).contains(book.workKey) && !projection.next.contains(where: { $0.workKey == book.workKey }) }, reasons: Dictionary(ranked.map { ($0.id, $0.reasons.first ?? "") }, uniquingKeysWith: { first, _ in first }), catalog: catalog, store: store, player: player, showPlayer: $showPlayer, hidden: $hidden)
            if discovery.loading { ProgressView("Finding related books…").font(.caption) }
            if discovery.hasMore { Button("More related books") { discovery.loadMore() }.disabled(discovery.loading) }
        }
        .task(id: request) {
            let worker = Task.detached(priority: .userInitiated) { try RelatedBookProjection.make(request) }
            let result = await withTaskCancellationHandler {
                try? await worker.value
            } onCancel: { worker.cancel() }
            guard !Task.isCancelled, let result else { return }
            projection = result
        }
        .task(id: request) {
            let candidates = discovery.candidates, owned = store.books.map(\.sourceSeed), follows = store.follows, taste = DiscoveryTaste.decode(store.discoveryFeedback), seed = seed
            let result = await Task.detached(priority: .userInitiated) { DiscoveryRanking.rank(candidates: candidates, seeds: [seed], owned: owned, follows: follows, taste: taste, relatedTo: seed) }.value
            guard !Task.isCancelled else { return }; ranked = result
        }
        .task(id: seed.id + accounts.market.id + catalog.enabledIDs.sorted().joined(separator: "|") + catalog.packages.map { $0.id + $0.version }.joined(separator: "|")) { hidden = DiscoveryProjection.hiddenKeys(store); discovery.refresh(catalog: catalog, authors: [seed.author], series: seed.series.map { [SearchRanking.shared.seriesName(series: $0)] } ?? [], topics: DiscoveryRanking.topics([seed])) }
        .onDisappear { discovery.cancel() }
    }
}
