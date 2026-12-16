import SwiftUI

struct CatalogBrowseView: View {
    let query: String
    var kind: String = "author"
    @Bindable var catalog: SourceCatalog
    @Bindable var store: LibraryStore
    @Bindable var player: PlaybackService
    @Binding var showPlayer: Bool
    @State private var session: SourceCatalog?
    @State private var searchQuery = ""
    var body: some View {
        Group {
            if let session {
                CatalogSearchView(catalog: session, store: store, player: player, showPlayer: $showPlayer, query: $searchQuery)
            } else { ProgressView() }
        }
        .navigationTitle(query)
        .toolbar {
            if ["author", "series"].contains(kind) { Button(following ? "Unfollow" : "Follow", systemImage: following ? "checkmark.circle.fill" : "plus.circle") {
                do { if following { try store.unfollow(kind: kind, name: query) } else { try store.follow(kind: kind, name: query) } }
                catch { store.errorMessage = error.localizedDescription }
            } }
        }
        .task { guard session == nil else { return }; searchQuery = query; let selected = catalog.makeSession(); session = selected; selected.search(query) }
    }
    private var following: Bool { store.follows.contains { $0.kind == kind && $0.name == query } }
}

struct SourceFeedbackButtons: View {
    let book: SourceBook
    @Bindable var store: LibraryStore
    var body: some View {
        HStack(spacing: 16) {
            button("liked", label: "Like", icon: "hand.thumbsup")
            button("disliked", label: "Dislike", icon: "hand.thumbsdown")
        }
    }
    private func button(_ verdict: String, label: String, icon: String) -> some View {
        Button {
            do { try store.toggleFeedback(for: book, verdict: verdict) } catch { store.errorMessage = error.localizedDescription }
        } label: { Image(systemName: icon + (store.feedback(for: book) == verdict ? ".fill" : "")).frame(minWidth: 44, minHeight: 44) }
        .buttonStyle(.borderless).accessibilityLabel(label).accessibilityValue(store.feedback(for: book) == verdict ? "Selected" : "Not selected")
    }
}

struct SavedRecordingSourcesView: View {
    @Environment(\.listenerPalette) private var palette
    let book: LibraryBook
    @Bindable var store: LibraryStore
    @Bindable var player: PlaybackService
    @Binding var showPlayer: Bool
    @State private var session: SourceCatalog
    @State private var expanded: Bool
    init(book: LibraryBook, catalog: SourceCatalog, store: LibraryStore, player: PlaybackService, showPlayer: Binding<Bool>) {
        self.book = book; self.store = store; self.player = player; self._showPlayer = showPlayer
        _session = State(initialValue: catalog.makeSession())
        _expanded = State(initialValue: (DiscoveryRules.releaseDate(book.releaseDate) ?? .distantPast) <= Date())
    }
    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack {
                Button { expanded.toggle() } label: { Label("Sources", systemImage: expanded ? "chevron.up" : "chevron.down").font(.headline) }
                Spacer()
                Button("Refresh sources", systemImage: "arrow.clockwise") { session.search(book.title) }.labelStyle(.iconOnly).disabled(session.isLoading)
            }
            if expanded {
                if session.isLoading { ProgressView("Comparing recordings…") }
                ForEach(matches) { group in
                    NavigationLink { SourceDetailView(group: group, catalog: session, store: store) } label: {
                        VStack(alignment: .leading, spacing: 4) {
                            Text(group.book.title).font(.subheadline.bold())
                            Text(group.offers.map { session.package($0.sourceID)?.name ?? $0.sourceID }.joined(separator: " · ")).font(.caption).foregroundStyle(palette.onSurfaceVariant)
                        }.frame(maxWidth: .infinity, alignment: .leading).padding(.vertical, 6)
                    }
                }
                if !session.isLoading && matches.isEmpty { Text("No matching recordings returned. More results may include other editions.").font(.footnote).foregroundStyle(palette.onSurfaceVariant) }
                ForEach(session.errors.keys.sorted(), id: \.self) { id in Text("\(session.package(id)?.name ?? id): \(session.errors[id] ?? "")").font(.footnote).foregroundStyle(palette.onSurfaceVariant) }
                NavigationLink("More results") { CatalogBrowseView(query: book.title, catalog: session, store: store, player: player, showPlayer: $showPlayer) }
            }
        }.task { if session.searchedQuery.isEmpty { session.search(book.title) } }
        .onDisappear { session.cancel() }
    }
    private var matches: [SourceGroup] {
        let identity = SourceBook(library: book).workKey
        return session.groups.filter { $0.book.workKey == identity }
    }
}

struct CreditBrowseLinks: View {
    let text: String
    let kind: String
    var seed: SourceBook? = nil
    @Bindable var catalog: SourceCatalog
    @Bindable var store: LibraryStore
    @Bindable var player: PlaybackService
    @Binding var showPlayer: Bool
    @State private var selected: Credit?
    private struct Credit: Identifiable, Hashable { let name: String; var id: String { name } }
    var body: some View {
        Text(links).font(.subheadline).fontWeight(.medium).multilineTextAlignment(.center).frame(maxWidth: .infinity)
            .environment(\.openURL, OpenURLAction { url in
                guard url.scheme == "credit", let value = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems?.first(where: { $0.name == "name" })?.value else { return .systemAction }
                selected = Credit(name: value); return .handled
            })
            .navigationDestination(item: $selected) { credit in
                if kind == "series", let seed {
                    SeriesOverviewView(seed: seed, catalog: catalog, library: store, player: player, showPlayer: $showPlayer)
                } else { CatalogBrowseView(query: credit.name, kind: kind, catalog: catalog, store: store, player: player, showPlayer: $showPlayer) }
            }
    }
    private var links: AttributedString {
        var result = AttributedString()
        let names = CreditBrowseProjection.names(text, kind: kind)
        for (index, name) in names.enumerated() {
            if index > 0 { result += AttributedString(", ") }
            var part = AttributedString(name)
            var url = URLComponents(); url.scheme = "credit"; url.host = "browse"; url.queryItems = [URLQueryItem(name: "name", value: name)]
            if name.caseInsensitiveCompare("Unknown author") == .orderedSame || name.caseInsensitiveCompare("Unknown narrator") == .orderedSame {
                part.foregroundColor = .secondary
            } else { part.link = url.url }
            result += part
        }
        return result
    }
}


enum CreditBrowseProjection {
    static func names(_ text: String, kind: String) -> [String] {
        let names = (kind == "series" ? [text] : text.components(separatedBy: ","))
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }.filter { !$0.isEmpty }
        return kind == "narrator" ? Array(names.prefix(3)) : names
    }
}
