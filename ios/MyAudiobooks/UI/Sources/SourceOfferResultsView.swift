import SwiftUI

/// Independent source search. A nonmatching candidate opens its own recording identity.
struct SourceOfferResultsView: View {
    let source: BookOfferSource
    let initialQuery: String
    let initialBooks: [SourceBook]
    @Bindable var catalog: SourceCatalog
    @Bindable var store: LibraryStore
    @Environment(\.listenerPalette) private var palette
    @Environment(\.listenerOpenPlayer) private var openPlayer
    @Environment(\.dismiss) private var dismiss
    @State private var announcements = TerminalAccessibilityAnnouncer()
    @State private var active = false
    @State private var session: SourceCatalog?
    @State private var query = ""
    @State private var selected: SourceBook?
    @State private var openPlayerAfterDetail = false

    var body: some View {
        Group {
            ListenerList {
                    if source.metadataOnly { Text("Book metadata only; this source does not supply audiobook downloads.").font(ListenerTypography.sans(12)).foregroundStyle(palette.onSurfaceVariant) }
                    if let session {
                        if session.isLoading { ProgressView("Checking \(source.name)…") }
                        if let error = session.errors[source.id], catalog.enabledIDs.contains(source.id) {
                            Text(error).font(ListenerTypography.sans(14)).foregroundStyle(palette.onSurfaceVariant)
                            if source.id == "kobo" {
                                KoboSearchFallback(query: session.searchedQuery, catalog: catalog, store: store)
                            }
                        }
                        if !session.enabledIDs.contains(source.id) { Text("This source is disabled.") }
                        else if session.books.isEmpty && !session.isLoading && session.errors[source.id] == nil { Text("No results found. Try a different title or author.").font(ListenerTypography.sans(14)) }
                    }
                    ForEach(catalog.enabledIDs.contains(source.id) ? (session.map { $0.enabledIDs.contains(source.id) ? $0.books : [] } ?? initialBooks) : []) { book in
                        Button { selected = book } label: {
                            HStack(alignment: .top, spacing: 12) {
                                SourceCover(book: book, hosts: catalog.package(book.sourceID)?.hosts ?? [], allowsExternal: catalog.package(book.sourceID)?.raw["coverPolicy"].text == "any-https").frame(width: 48, height: 64)
                                VStack(alignment: .leading, spacing: 4) {
                                    Text(book.title).font(ListenerTypography.serif(16))
                                    Text(book.author).font(ListenerTypography.sans(12)).foregroundStyle(palette.onSurfaceVariant)
                                    if let narrator = book.narrator { Text(narrator).font(ListenerTypography.sans(12)).foregroundStyle(palette.onSurfaceVariant) }
                                }.frame(maxWidth: .infinity, alignment: .leading)
                            }.frame(maxWidth: .infinity, minHeight: 64, alignment: .leading).contentShape(Rectangle())
                        }.buttonStyle(.automatic)
                    }
            }.listStyle(.plain).navigationTitle(source.name).navigationBarTitleDisplayMode(.inline)
                .searchable(text: $query, prompt: "Search This Source").onSubmit(of: .search, submit)
        }
        .task {
            guard session == nil else { return }
            query = initialQuery
            let isolated = catalog.makeSession()
            session = isolated
            isolated.search(query, sourceID: source.id)
        }
        .onAppear { active = true }
        .onChange(of: catalog.enabledIDs, initial: true) { _, enabled in
            guard !enabled.contains(source.id) else { return }
            session?.cancel()
            selected = nil
        }
        .onChange(of: session?.terminalSearch) { _, event in
            guard let event, active, selected == nil else { return }
            let summary = "\(event.bookCount) results from " + source.name + "." + (event.errorCount == 0 ? "" : " The source couldn’t be fully checked.")
            announcements.finish(announcements.begin(), message: summary, visible: true)
        }
        .onDisappear { active = false; announcements.cancel(); session?.cancel() }
        .navigationDestination(isPresented: Binding(get: { selected != nil }, set: { if !$0 { selected = nil } })) {
            if let book = selected { SourceDetailView(group: SourceGroup(id: book.id, offers: [book]), catalog: catalog, store: store) }
        }
    }
    private func submit() { session?.search(query, sourceID: source.id) }
}
