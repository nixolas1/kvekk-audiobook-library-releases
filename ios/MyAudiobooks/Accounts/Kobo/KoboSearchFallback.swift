import SwiftUI

/// Capture the submitted search on presentation. Search-field edits in the
/// parent must not change the browser destination while the sheet is open.
struct KoboSearchFallback: View {
    let query: String
    let catalog: SourceCatalog
    let store: LibraryStore
    var targetBookID: String? = nil
    @State private var search: Search?

    private struct Search: Identifiable {
        let id: URL
        let query: String
    }

    var body: some View {
        if let destination = KoboCatalog.searchURL(query) ?? KoboCatalog.productURL(query) {
            Button {
                search = Search(id: destination, query: query)
            } label: {
                Label("Search on Kobo", systemImage: "safari").frame(minHeight: 44)
            }
            .buttonStyle(.borderless)
            .sheet(item: $search) { choice in
                KoboProductLookup(destination: choice.id, query: choice.query, catalog: catalog,
                                  store: store, targetBookID: targetBookID)
            }
        }
    }
}

private struct KoboProductLookup: View {
    @Environment(\.listenerPalette) private var palette
    let destination: URL
    let query: String
    let catalog: SourceCatalog
    let store: LibraryStore
    let targetBookID: String?
    @Environment(\.dismiss) private var dismiss
    @State private var link = ""
    @State private var selected: SourceBook?
    @State private var lookup: Task<Void, Never>?
    @State private var problem: String?

    var body: some View {
        NavigationStack {
            ListenerFlow {
                Section {
                    Link(destination: destination) {
                        Label("Open Kobo in Browser", systemImage: "arrow.up.right")
                    }
                } header: {
                    if KoboCatalog.searchURL(query) != nil { Text(query).textCase(nil) }
                } footer: {
                    Text("Copy the audiobook’s product link on Kobo and paste it below.")
                }
                Section {
                    TextField("Kobo audiobook link", text: $link)
                        .keyboardType(.URL).textInputAutocapitalization(.never).autocorrectionDisabled()
                        .privacySensitive().disabled(lookup != nil)
                    if lookup != nil { ProgressView("Checking this edition…") }
                    else { Button("Open Recording", action: submit).disabled(link.isEmpty || !catalog.enabledIDs.contains("kobo")) }
                    if let problem { Text(problem).font(.callout).foregroundStyle(palette.onSurfaceVariant) }
                }
            }
            .navigationTitle("Kobo")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Done") { dismiss() } } }
            .navigationDestination(item: $selected) { book in
                if let targetBookID, let saved = store.books.first(where: { $0.id == targetBookID }),
                   saved.sourceSeed.matchesDetailOffer(book), let provider = catalog.provider("kobo") {
                    ListenerList {
                        Section {
                            Text(book.title).font(.headline)
                            Text(book.author)
                            if let narrator = book.narrator { Text("Narrated by \(narrator)") }
                            if let price = book.price { Text(price) }
                            provider.offerView(book: book, targetBookID: targetBookID, catalog: catalog, store: store)
                        }
                    }.navigationTitle("Kobo")
                } else {
                    SourceDetailView(group: SourceGroup(id: book.id, offers: [book]), catalog: catalog, store: store)
                }
            }
        }
        .onDisappear { lookup?.cancel(); link = "" }
    }

    private func submit() {
        guard let url = KoboCatalog.productURL(link) else { problem = KoboError.product.localizedDescription; return }
        link = url.absoluteString
        problem = nil
        lookup = Task {
            defer { lookup = nil }
            do {
                let results = try await catalog.searchBooks(url.absoluteString, sourceID: "kobo")
                try Task.checkCancellation()
                guard let book = results.first(where: { $0.sourceID == "kobo" && $0.bookID == url.lastPathComponent }) else {
                    throw KoboError.product
                }
                selected = book
            } catch is CancellationError {}
            catch { problem = KoboError.message(error) }
        }
    }
}
