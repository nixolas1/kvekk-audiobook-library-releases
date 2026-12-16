import SwiftUI

struct SourceTopicBrowserView: View {
    @Bindable var catalog: SourceCatalog
    @Bindable var library: LibraryStore
    @Bindable var player: PlaybackService
    @Binding var showPlayer: Bool
    @State private var suggestions: [ExploreTopicSuggestion] = []
    @State private var topics: [SourceTopicReference] = []
    @State private var loading = false
    @State private var issues: [String] = []
    @State private var retry = 0
    @State private var query = ""
    @Environment(AudibleAccountService.self) private var audible
    @Environment(\.listenerPalette) private var palette
    private var context: String { catalog.enabledPackages.map { $0.id + $0.version }.sorted().joined() + audible.market.id + catalog.topicLibrary.key + String(retry) }
    var body: some View {
        List {
            Section {
                Text("Observed source topics. AudiobookBay is a bounded sample, and library counts describe only your selected library.").font(.footnote).foregroundStyle(palette.onSurfaceVariant)
                if loading { ProgressView("Reading Source Topics…") }
                if !issues.isEmpty { Text("Some sources don’t provide topics or couldn’t be checked. You can still search them.").font(.footnote).foregroundStyle(palette.onSurfaceVariant) }
                Button("Refresh Topics") { retry += 1 }.disabled(loading)
            }.listRowBackground(palette.surface)
            ForEach(["Your Tags", "Related Tags", "Browse More"], id: \.self) { section in
                let matching = suggestions.filter { $0.section == section && (query.isEmpty || $0.label.localizedCaseInsensitiveContains(query)) }
                if !matching.isEmpty { Section(section) {
                    ForEach(matching) { suggestion in
                        NavigationLink { SourceTopicResultsView(refs: suggestion.refs, title: suggestion.label, catalog: catalog, library: library) } label: {
                            VStack(alignment: .leading) { Text(suggestion.label); Text(suggestion.personalCount > 0 ? "\(suggestion.personalCount) matched works from your library and follows" : suggestion.relatedCount > 0 ? "Co-occurs with your tags on \(suggestion.relatedCount) observed works" : suggestion.providerCount.map { "\($0) titles in the selected library" } ?? "Observed source topic").font(.caption).foregroundStyle(palette.onSurfaceVariant) }
                        }
                    }
                }.listRowBackground(palette.surface) }
            }
            ForEach(catalog.enabledPackages) { source in
                Section(source.name) {
                    let matching = topics.filter { $0.sourceID == source.id && (query.isEmpty || $0.label.localizedCaseInsensitiveContains(query)) }
                    ForEach(matching) { topic in
                        NavigationLink { SourceTopicResultsView(refs: [topic], title: topic.label, catalog: catalog, library: library) } label: { HStack { Text(topic.label); Spacer(); if let count = topic.count { Text(count.formatted()).foregroundStyle(palette.onSurfaceVariant) } } }
                    }
                    if matching.isEmpty && !loading { NavigationLink("Search This Source") { SourceTopicSearchView(catalog: catalog, library: library, player: player, showPlayer: $showPlayer, sourceID: source.id) } }
                }.listRowBackground(palette.surface)
            }
        }.listenerPage().navigationTitle("Browse Topics").navigationBarTitleDisplayMode(.inline).searchable(text: $query, prompt: "Find a Source Topic")
        .task(id: context) {
            loading = true; topics = []; issues = []
            // Sequential provider taxonomy checks keep this finite and cancellation-owned.
            for source in catalog.enabledPackages {
                do { let found = try await catalog.topicReferences(sourceID: source.id, market: audible.market, force: retry > 0); try Task.checkCancellation(); topics += found }
                catch is CancellationError { return }
                catch { issues.append(source.name) }
                guard !Task.isCancelled else { return }
            }
            let taxonomy = topics, saved = library.books.map(\.sourceSeed), follows = library.follows
            let metadata = catalog.books + saved + DiscoveryTaste.decode(library.discoveryFeedback).map(\.book)
            let worker = Task.detached { ExploreTopicSuggestions.make(taxonomy: taxonomy, saved: saved, follows: follows, metadata: metadata) }
            let projected = await withTaskCancellationHandler { await worker.value } onCancel: { worker.cancel() }
            guard !Task.isCancelled else { return }
            suggestions = projected; loading = false
        }
    }
}
struct SourceTopicResultsView: View {
    let refs: [SourceTopicReference]
    let title: String
    @Bindable var catalog: SourceCatalog
    @Bindable var library: LibraryStore
    @State private var books: [SourceBook] = []
    @State private var loading = false
    @State private var issue: String?
    @State private var wall = true
    @State private var reveal = false
    @State private var preview: SourceBook?
    @State private var retry = 0
    @Environment(LanguagePreferences.self) private var languages
    @Environment(AudibleAccountService.self) private var audible
    @Environment(\.listenerPalette) private var palette
    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                if loading { ProgressView("Loading Topic Books…") }
                if let issue { Text(issue).foregroundStyle(palette.onSurfaceVariant); Button("Try Again") { retry += 1 } }
                Toggle("Show Cover Wall", isOn: $wall)
                if languages.filter.active { Toggle("Show Hidden Languages", isOn: $reveal) }
                let visible = reveal ? books : books.filter(languages.filter.accepts)
                if wall {
                    LazyVGrid(columns: [GridItem(.adaptive(minimum: 130))], alignment: .leading, spacing: 16) {
                        ForEach(visible) { book in Button { preview = book } label: { VStack(alignment: .leading) { BookArtwork(title: book.title, coverURL: book.coverURL).frame(height: 160); Text(book.title).font(.headline).foregroundStyle(.primary); Text(catalog.package(book.sourceID)?.name ?? book.sourceID).font(.caption).foregroundStyle(palette.onSurfaceVariant) }.frame(minHeight: 44).contentShape(Rectangle()) }.buttonStyle(.plain) }
                    }
                } else {
                    ForEach(visible) { book in Button { preview = book } label: { VStack(alignment: .leading) { Text(book.title); Text(book.author).foregroundStyle(palette.onSurfaceVariant) }.frame(minHeight: 44).contentShape(Rectangle()) }.buttonStyle(.plain) }
                }
                if !loading && visible.isEmpty { Text("No books returned for these observed topic filters.").foregroundStyle(palette.onSurfaceVariant) }
            }.padding(20)
        }.listenerPage().navigationTitle(title).navigationBarTitleDisplayMode(.inline)
        .task(id: catalog.enabledIDs.sorted().joined() + audible.market.id + catalog.topicLibrary.key + String(retry)) {
            loading = true; issue = nil; books = []
            var seen = Set<String>()
            for ref in refs where catalog.enabledIDs.contains(ref.sourceID) {
                do { let found = try await catalog.topicBooks(ref, market: audible.market); try Task.checkCancellation(); books += found.filter { seen.insert($0.id).inserted } }
                catch is CancellationError { return } catch { issue = "This topic couldn’t be fully checked. Results from other sources remain available." }
            }
            guard !Task.isCancelled else { return }; loading = false
        }
        .navigationDestination(item: $preview) { book in DiscoveryBookPreview(book: book, catalog: catalog, library: library) }
    }
}

private struct SourceTopicSearchView: View {
    let catalog: SourceCatalog
    let library: LibraryStore
    let player: PlaybackService
    @Binding var showPlayer: Bool
    let sourceID: String
    @State private var session: SourceCatalog?
    @State private var query = ""
    var body: some View {
        Group {
            if let session { CatalogSearchView(catalog: session, store: library, player: player, showPlayer: $showPlayer, query: $query, focusedSourceID: sourceID) }
            else { ProgressView("Opening Search…") }
        }.task { if session == nil { session = catalog.makeSession() } }
        .onDisappear { session?.cancel() }
    }
}
