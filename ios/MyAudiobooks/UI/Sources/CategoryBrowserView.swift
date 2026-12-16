import SwiftUI

struct CategoryBrowserView: View {
    @Bindable var catalog: SourceCatalog
    @Bindable var store: LibraryStore
    @Bindable var player: PlaybackService
    @Binding var showPlayer: Bool
    @Environment(AudibleAccountService.self) private var accounts
    @State private var announcements = TerminalAccessibilityAnnouncer()
    @State private var active = false
    @State private var loading = false
    @State private var retry = 0
    @State private var nodes: [DiscoveryCategory] = []
    @State private var query = ""
    @State private var visibleNodes: [DiscoveryCategory] = []
    @State private var error: String?
    @Environment(\.listenerPalette) private var palette
    @Environment(\.dismiss) private var dismiss
    var body: some View {
        ListenerList {
            Text("Browse Audible’s category catalog in your selected marketplace. Other sources can be searched by topic.").font(ListenerTypography.bodySmall).foregroundStyle(palette.onSurfaceVariant)
            if !catalog.enabledIDs.contains("audible") { Text("Enable Audible in Sources to browse categories.") }
            else {
                if let error { Text(error).foregroundStyle(palette.onSurfaceVariant) }
                if loading { ProgressView("Loading categories…") }
                if !loading && nodes.isEmpty && error == nil { Text("No categories were returned.") }
                if !loading && (error != nil || nodes.isEmpty) { Button("Try Again") { retry += 1 } }
                ForEach(visibleNodes) { category in
                    NavigationLink { CategoryBooksView(category: category, market: accounts.market, catalog: catalog, store: store, player: player, showPlayer: $showPlayer) } label: {
                        VStack(alignment: .leading) { Text(category.name); if !category.ancestors.isEmpty { Text(category.ancestors.joined(separator: " › ")).font(ListenerTypography.bodySmall).foregroundStyle(palette.onSurfaceVariant) } }
                    }
                }
            }
        }.listStyle(.plain).navigationTitle("Categories").navigationBarTitleDisplayMode(.inline)
        .searchable(text: $query, prompt: "Find a Genre")
        .task(id: query + nodes.map(\.id).joined(separator: "|")) {
            let nodes = nodes, query = query
            let worker = Task.detached(priority: .userInitiated) {
                guard !query.isEmpty else { return nodes }
                let normalized = LibraryProjection.normalize(query)
                let matching = nodes.filter { LibraryProjection.normalize($0.name).contains(normalized) }
                if let exact = DiscoveryCategory.match(query, nodes: nodes) { return [exact] + matching.filter { $0.id != exact.id } }
                return matching
            }
            let found = await withTaskCancellationHandler { await worker.value } onCancel: { worker.cancel() }
            guard !Task.isCancelled else { return }; visibleNodes = found
        }
        .onAppear { active = true }.onDisappear { active = false; announcements.cancel() }
        .task(id: accounts.market.id + ":" + String(catalog.enabledIDs.contains("audible")) + ":" + String(retry)) {
            announcements.cancel(); nodes = []; error = nil; loading = false
            guard catalog.enabledIDs.contains("audible") else { return }
            let operation = announcements.begin()
            loading = true
            let market = accounts.market
            do {
                let found = try await AudibleCatalogClient().categories(market: market)
                try Task.checkCancellation()
                guard accounts.market == market, catalog.enabledIDs.contains("audible") else { return }; nodes = found
                loading = false
                announcements.finish(operation, message: "\(found.count) categories loaded.", visible: active)
            } catch is CancellationError { } catch {
                guard !Task.isCancelled, accounts.market == market, catalog.enabledIDs.contains("audible") else { return }
                self.error = error.localizedDescription; loading = false
                announcements.finish(operation, message: "Categories couldn’t be loaded. Try again.", visible: active)
            }
        }
    }

}
private struct CategoryBooksView: View {
    let category: DiscoveryCategory
    let market: AudibleMarket
    @Bindable var catalog: SourceCatalog
    @Bindable var store: LibraryStore
    @Bindable var player: PlaybackService
    @Binding var showPlayer: Bool
    @Environment(AudibleAccountService.self) private var accounts
    @State private var announcements = TerminalAccessibilityAnnouncer()
    @State private var active = false
    @State private var retry = 0
    @State private var books: [SourceBook] = []
    @State private var error: String?
    @State private var loading = true
    @Environment(\.listenerPalette) private var palette
    @Environment(\.dismiss) private var dismiss
    var body: some View {
        ListenerList {
            if loading { ProgressView("Loading audiobooks…") }
            if let error { Text(error).foregroundStyle(palette.onSurfaceVariant) }
            ForEach(books) { book in
                NavigationLink { SourceDetailView(group: SourceGroup(id: book.id, offers: [book]), catalog: catalog, store: store) } label: {
                    HStack { BookArtwork(title: book.title, coverURL: book.coverURL).frame(width: 48, height: 66); VStack(alignment: .leading) { Text(book.title).font(ListenerTypography.serif(16, weight: .medium)); Text(book.author).foregroundStyle(palette.onSurfaceVariant) } }
                }
            }
            if !loading && books.isEmpty && error == nil { Text("No audiobooks were returned.") }
            if !loading && (error != nil || books.isEmpty) { Button("Try Again") { retry += 1 } }
            if !loading { Text("The first category result page returned by Audible. Search a title to compare other sources.").font(ListenerTypography.bodySmall).foregroundStyle(palette.onSurfaceVariant) }
        }.listStyle(.plain).navigationTitle(category.name).navigationBarTitleDisplayMode(.inline) .onAppear { active = true }.onDisappear { active = false; announcements.cancel() }
        .task(id: accounts.market.id + ":" + String(catalog.enabledIDs.contains("audible")) + ":" + String(retry)) {
            announcements.cancel(); books = []; error = nil; loading = false
            guard catalog.enabledIDs.contains("audible") else { error = "Enable Audible in Manage Sources to browse this category."; return }
            let currentMarket = accounts.market
            let operation = announcements.begin(); loading = true
            do {
                let found = try await AudibleCatalogClient().browse(categoryID: category.id, market: currentMarket)
                try Task.checkCancellation()
                guard accounts.market == currentMarket, catalog.enabledIDs.contains("audible") else { return }
                books = found; loading = false
                announcements.finish(operation, message: "\(found.count) audiobooks loaded.", visible: active)
            } catch is CancellationError { }
            catch {
                guard !Task.isCancelled, accounts.market == currentMarket, catalog.enabledIDs.contains("audible") else { return }
                self.error = error.localizedDescription; loading = false
                announcements.finish(operation, message: "Audiobooks couldn’t be loaded. Try again.", visible: active)
            }
        }
    }
}
