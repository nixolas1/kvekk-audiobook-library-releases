import SwiftUI

struct FollowingCatalogView: View {
    @Bindable var library: LibraryStore
    @Bindable var catalog: SourceCatalog
    @Bindable var player: PlaybackService
    @Binding var showPlayer: Bool
    @State private var following: FollowingCatalogStore
    @AppStorage("following.order.v1") private var order = "recent"
    @State private var reveal = false
    @Environment(AudibleAccountService.self) private var audible
    @Environment(LanguagePreferences.self) private var languages

    init(library: LibraryStore, catalog: SourceCatalog, player: PlaybackService, showPlayer: Binding<Bool>, defaults: UserDefaults) {
        self.library = library; self.catalog = catalog; self.player = player; _showPlayer = showPlayer
        _order = AppStorage(wrappedValue: "recent", "following.order.v1", store: defaults)
        _following = State(initialValue: FollowingCatalogStore(defaults: defaults))
    }
    private var scope: String {
        DiscoveryRules.catalogScope(catalog, market: audible.market.id)
    }
    private var key: String { scope + library.follows.map(\.id).joined(separator: "|") }
    private var shelves: [FollowingAuthorShelf] {
        following.shelves.sorted { order == "recent" && $0.newest != $1.newest ? $0.newest > $1.newest : $0.name.localizedStandardCompare($1.name) == .orderedAscending }
    }
    private var metadata: Set<String> { Set(catalog.enabledPackages.filter(\.metadataOnly).map(\.id)) }

    var body: some View {
        let follows = library.follows
        VStack(alignment: .leading, spacing: 16) {
            if follows.contains(where: { $0.kind == "author" }) {
                Picker("Following order", selection: $order) {
                    Text("Recent releases").tag("recent")
                    Text("Alphabetical").tag("alphabetical")
                }.pickerStyle(.menu)
                if following.loading {
                    ProgressView("Checking \(following.checked) of \(following.total) author catalogs…")
                } else if !following.errors.isEmpty {
                    HStack {
                        Text("Some catalogs couldn’t be checked. Available results are shown.")
                            .font(.footnote).foregroundStyle(.secondary)
                        Spacer()
                        Button("Retry") { load(force: true) }.frame(minHeight: 44)
                    }
                }
                let hidden = following.shelves.flatMap(\.books).filter { !languages.filter.accepts($0) }.count
                DiscoveryLanguageReveal(count: hidden, reveal: $reveal)
                ForEach(shelves) { shelf in authorShelf(shelf) }
            }
            ForEach(follows.filter { $0.kind == "series" }) { follow in
                NavigationLink {
                    SeriesOverviewView(seed: seriesSeed(follow), catalog: catalog, library: library,
                                       player: player, showPlayer: $showPlayer)
                } label: { followLabel(follow.name, symbol: "books.vertical") }
            }
            ForEach(follows.filter { $0.kind == "narrator" }) { follow in
                NavigationLink {
                    CatalogBrowseView(query: follow.name, kind: "narrator", catalog: catalog, store: library,
                                      player: player, showPlayer: $showPlayer)
                } label: { followLabel(follow.name, symbol: "waveform") }
            }
            if !following.loading && !following.shelves.isEmpty {
                if following.errors.isEmpty { Button("Refresh catalogs") { load(force: true) }.frame(minHeight: 44) }
                if following.hasMore { Button("Check more authors") { following.extend(); load() }.frame(minHeight: 44) }
            }
            if follows.isEmpty {
                Text("Follow an author or series to build this shelf.").foregroundStyle(.secondary)
            }
        }.padding(20)
        .onChange(of: languages.filter) { _, _ in reveal = false }
        .task(id: key) { load() }
        .onDisappear { following.cancel() }
    }

    private func followLabel(_ name: String, symbol: String) -> some View {
        HStack(spacing: 8) {
            Label(name, systemImage: symbol).font(.headline)
            Spacer()
            Image(systemName: "chevron.right").font(.subheadline)
        }.frame(minHeight: 44).contentShape(Rectangle())
    }

    private func authorShelf(_ shelf: FollowingAuthorShelf) -> some View {
        let books = reveal ? shelf.books : shelf.books.filter(languages.filter.accepts)
        let metadata = self.metadata
        return VStack(alignment: .leading, spacing: 8) {
            NavigationLink {
                CatalogBrowseView(query: shelf.name, kind: "author", catalog: catalog, store: library,
                                  player: player, showPlayer: $showPlayer)
            } label: { followLabel(shelf.name, symbol: "person") }
            if !books.isEmpty {
                ScrollView(.horizontal) {
                    LazyHStack(alignment: .top, spacing: 16) {
                        ForEach(books.prefix(8)) { book in
                            NavigationLink {
                                SourceDetailView(group: SourceGroup(id: book.id, offers: [book]), catalog: catalog, store: library)
                            } label: {
                                VStack(alignment: .leading, spacing: 4) {
                                    BookArtwork(title: book.title, coverURL: book.coverURL, sourceID: book.sourceID)
                                        .frame(width: 96, height: 120)
                                    Text(book.title).font(.caption).foregroundStyle(.primary).lineLimit(3)
                                    Text(FollowingShelfProjection.recordingDay(book, metadataOnly: metadata) ?? "Date unknown")
                                        .font(.caption2).foregroundStyle(.secondary)
                                }.frame(width: 104, alignment: .leading)
                            }.buttonStyle(.plain)
                        }
                    }
                }
            } else if !shelf.books.isEmpty {
                Text("Hidden by your language filter.").font(.footnote).foregroundStyle(.secondary)
            } else if following.checking.contains(shelf.name) {
                Text("Checking catalogs…").font(.footnote).foregroundStyle(.secondary)
            } else if following.failed.contains(shelf.name) {
                Button("Retry \(shelf.name)") { load(retryAuthor: shelf.name) }
                    .frame(minHeight: 44).disabled(following.loading)
            } else {
                Text(following.queried.contains(shelf.name) ? "No recordings found." : "Catalog not checked yet.")
                    .font(.footnote).foregroundStyle(.secondary)
            }
        }
    }

    private func seriesSeed(_ follow: LibraryFollow) -> SourceBook {
        let matches = library.books.map(\.sourceSeed).filter {
            SeriesOverviewProjection.matchesFollow(follow, name: SeriesOverviewProjection.name($0))
        }
        if Set(matches.map { LibraryPresentation.seriesKey($0) }).count == 1, let seed = matches.first { return seed }
        return SourceBook(sourceID: "discovery.series", bookID: follow.id, title: follow.name, author: "",
                          summary: "", coverURL: nil, series: follow.name, narrator: nil, releaseDate: nil,
                          durationSeconds: 0, sizeBytes: 0, price: nil, availability: nil, tags: [])
    }

    private func load(force: Bool = false, retryAuthor: String? = nil) {
        let packages = catalog.enabledPackages
        following.refresh(authors: library.follows.filter { $0.kind == "author" }.map(\.name),
                          scope: scope, metadataOnly: metadata, force: force, retryAuthor: retryAuthor) { author in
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
    }
}
