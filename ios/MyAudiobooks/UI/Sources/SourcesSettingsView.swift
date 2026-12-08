import SwiftUI

struct SourcesSettingsView: View {
    @Bindable var catalog: SourceCatalog
    @Bindable var store: LibraryStore
    let preferences: UserDefaults
    @State private var removing: String?
    @Environment(AudibleAccountService.self) private var audible
    var body: some View {
        List {
            Section {
                NavigationLink("LibraryThing Recommendations") { LibraryThingConnectionView() }
                NavigationLink("Audiobookshelf Server") { AudiobookshelfAccountView() }
                NavigationLink { SourceMarketplaceView(catalog: catalog) } label: { Label("Add sources", systemImage: "plus") }
            }
            Section {
                if catalog.registry.isLoading { ProgressView("Loading sources…") }
                ForEach(catalog.registry.isLoading ? [] : catalog.packages) { source in
                    HStack(spacing: 12) {
                        NavigationLink { sourceDetails(source) } label: {
                            VStack(alignment: .leading, spacing: 4) {
                                Text(source.name)
                                Text(capability(source)).font(.caption).foregroundStyle(.secondary)
                            }.padding(.vertical, 4)
                        }
                        Toggle("Use \(source.name) in search and discovery", isOn: Binding(get: { catalog.enabledIDs.contains(source.id) }, set: { catalog.setEnabled(source.id, $0) })).labelsHidden()
                    }
                }
            } header: { Text("Search & discovery") } footer: {
                Text(catalog.enabledIDs.isEmpty ? "Turn on a source to find books. Saved books and audio stay available." : "Choose where to find books. Turning a source off keeps saved books, accounts, and audio.")
            }
            if !catalog.loadErrors.isEmpty { Section("Source errors") { ForEach(catalog.loadErrors, id: \.self) { Text($0).foregroundStyle(.red) } } }
        }.navigationTitle("Sources").navigationBarTitleDisplayMode(.inline)
        .confirmationDialog("Remove this source?", isPresented: Binding(get: { removing != nil }, set: { if !$0 { removing = nil } }), titleVisibility: .visible) {
            Button("Remove source", role: .destructive) {
                do { if let removing { try catalog.remove(removing) }; removing = nil }
                catch { store.errorMessage = error.localizedDescription }
            }
            Button("Cancel", role: .cancel) { removing = nil }
        } message: { Text("Your library, audio and download history stay in place. You can install the source again from its catalog.") }
    }
    private func capability(_ source: SourcePackage) -> String {
        if source.id == AudibleCatalog.sourceID { return audible.isSignedIn ? "Public catalog · account connected" : "Public catalog · optional account" }
        if source.metadataOnly { return "Book information · no audio downloads" }
        if LibbyCatalogAdapter.applies(source) { return "Borrow or place holds in Libby" }
        if source.raw["execution"].text == "declarative-html" { return "Torrent audio · choose files before downloading" }
        return source.canDownload ? "Audiobook search and audio downloads" : "Opens the source website"
    }
    private func sourceDetails(_ source: SourcePackage) -> some View {
        Form {
            Section {
                Text(source.summary)
                Text(capability(source)).foregroundStyle(.secondary)
                Toggle("Use in search and discovery", isOn: Binding(get: { catalog.enabledIDs.contains(source.id) }, set: { catalog.setEnabled(source.id, $0) }))
            } footer: { Text("This choice controls new searches and recommendations. Saved-book audio and account details are kept.") }
            if source.id == AudibleCatalog.sourceID {
                Section("Account") {
                    LabeledContent("This iPhone", value: audible.isSignedIn ? "Signed in" : "Not signed in")
                    NavigationLink(audible.isSignedIn ? "Manage Audible account" : "Sign in to Audible") { AudibleAccountView(service: audible, catalog: catalog, store: store) }
                }
            }
            if LibbyCatalogAdapter.applies(source) { Section { NavigationLink("Libby Connection and Loans") { LibbyAccountView() }; NavigationLink("Choose Libby library") { LibbyLibraryView(preferences: preferences) } } }
            if source.raw["execution"].text == "declarative-html", source.raw["capabilities"].strings.contains("account.sign-in") {
                Section { NavigationLink("Source account") { HTMLSourceAccountView(package: source) } }
            }
            if source.supportsPublicLibrary, let spec = try? PublicLibrarySpec(package: source) {
                Section { NavigationLink("Import public shelves") {
                    PublicShelfImportView(spec: spec, defaults: preferences, client: publicShelfClient) { entries in
                        try store.importPublicShelf(items: entries.map { PublicShelfImportItem(sourceID: $0.book.sourceID, sourceBookID: $0.book.bookID, title: $0.book.title, author: $0.book.author, summary: $0.book.summary, coverURL: $0.book.coverURL, series: $0.book.series, shelves: $0.shelves) })
                    }.id(source.id + ":" + source.version)
                } }
            }
            Section {
                DisclosureGroup("Website access") { ForEach(source.hosts.sorted(), id: \.self) { Text($0).font(.caption) } }
                LabeledContent("Version", value: source.version)
                if !catalog.isBuiltIn(source.id) { Button("Remove source", role: .destructive) { removing = source.id } }
            }
        }.navigationTitle(source.name).navigationBarTitleDisplayMode(.inline)
    }
    private var publicShelfClient: PublicShelfClient {
        #if DEBUG
        if ProcessInfo.processInfo.arguments.contains("-source-fixtures") { return PublicShelfClient(transport: FixtureSourceTransport(bundle: .main)) }
        #endif
        return PublicShelfClient()
    }
}
