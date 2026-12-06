import SwiftUI

struct FollowingCatalogView: View {
    @Bindable var library: LibraryStore
    @Bindable var catalog: SourceCatalog
    @Bindable var player: PlaybackService
    @Binding var showPlayer: Bool
    @State private var following: FollowingCatalogStore
    @AppStorage("following.order.v1") private var order = "recent"
    @State private var retry = 0
    @Environment(AudibleAccountService.self) private var audible
    @Environment(LanguagePreferences.self) private var languages
    init(library: LibraryStore, catalog: SourceCatalog, player: PlaybackService, showPlayer: Binding<Bool>, defaults: UserDefaults) {
        self.library = library; self.catalog = catalog; self.player = player; _showPlayer = showPlayer
        _order = AppStorage(wrappedValue: "recent", "following.order.v1", store: defaults)
        _following = State(initialValue: FollowingCatalogStore(defaults: defaults))
    }
    private var scope: String { catalog.enabledPackages.map { $0.id + $0.version }.sorted().joined(separator: "|") + ":" + audible.market.id }
    private var key: String { scope + library.follows.map(\.id).joined() + String(retry) }
    private var shelves: [FollowingAuthorShelf] {
        following.shelves.sorted { order == "recent" && $0.newest != $1.newest ? $0.newest > $1.newest : $0.name.localizedStandardCompare($1.name) == .orderedAscending }
    }
    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            Picker("Following Order", selection: $order) { Text("Recent Releases").tag("recent"); Text("Alphabetical").tag("alphabetical") }.pickerStyle(.menu)
            Text(following.loading ? "Checking \(following.checked) of \(following.total) author catalogs…" : following.errors.isEmpty ? "Observed recordings from your enabled catalogs." : "Some catalogs couldn’t be checked. Saved results are shown.").font(.footnote).foregroundStyle(.secondary)
            ForEach(shelves) { shelf in
                VStack(alignment: .leading, spacing: 8) {
                    NavigationLink { CatalogBrowseView(query: shelf.name, kind: "author", catalog: catalog, store: library, player: player, showPlayer: $showPlayer) } label: { Label(shelf.name, systemImage: "person") }.font(.headline)
                    ScrollView(.horizontal) {
                        HStack(alignment: .top, spacing: 14) {
                            ForEach(shelf.books.filter(languages.filter.accepts).prefix(8)) { book in
                                NavigationLink { SourceDetailView(group: SourceGroup(id: book.id, offers: [book]), catalog: catalog, store: library) } label: {
                                    VStack(alignment: .leading) { BookArtwork(title: book.title, coverURL: book.coverURL).frame(width: 90, height: 120); Text(book.title).font(.caption).foregroundStyle(.primary).frame(width: 100, alignment: .leading); if let date = book.releaseDate { Text(String(date.prefix(10))).font(.caption2).foregroundStyle(.secondary) } }
                                }.buttonStyle(.plain)
                            }
                        }
                    }
                    if shelf.books.isEmpty { Text("No observed recordings yet.").font(.footnote).foregroundStyle(.secondary) }
                }
            }
            ForEach(library.follows.filter { $0.kind == "series" }) { follow in
                let seed = library.books.map(\.sourceSeed).first { $0.series?.localizedCaseInsensitiveContains(follow.name) == true }
                if let seed { NavigationLink(follow.name) { SeriesOverviewView(seed: seed, catalog: catalog, library: library, player: player, showPlayer: $showPlayer) } }
                else { NavigationLink(follow.name) { SeriesOverviewView(seed: SourceBook(sourceID: "discovery.series", bookID: follow.id, title: follow.name, author: "", summary: "", coverURL: nil, series: follow.name, narrator: nil, releaseDate: nil, durationSeconds: 0, sizeBytes: 0, price: nil, availability: nil, tags: []), catalog: catalog, library: library, player: player, showPlayer: $showPlayer) } }
            }
            if !following.loading {
                Button("Refresh Catalogs") { retry += 1 }
                if following.hasMore { Button("Check More Authors") { following.extend(); retry += 1 } }
            }
            if library.follows.isEmpty { Text("Follow an author or series to build this shelf.").foregroundStyle(.secondary) }
        }.padding(20)
        .task(id: key) {
            let packages = catalog.enabledPackages, scoped = scope
            following.refresh(authors: library.follows.filter { $0.kind == "author" }.map(\.name), scope: scoped, metadataOnly: Set(packages.filter(\.metadataOnly).map(\.id)), force: retry > 0) { author in
                var result: [SourceBook] = []
                var failures: [String] = []
                for package in packages {
                    try Task.checkCancellation()
                    do { result += try await catalog.searchBooks(author, sourceID: package.id) }
                    catch is CancellationError { throw CancellationError() }
                    catch { failures.append(package.name) }
                }
                if !failures.isEmpty { throw FollowingPartialResult(books: result, warning: "Some enabled catalogs couldn’t be checked.") }
                return result
            }
        }.onDisappear { following.cancel() }
    }
}
