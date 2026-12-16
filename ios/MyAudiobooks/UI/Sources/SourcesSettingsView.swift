import SwiftUI

struct SourcesSettingsView: View {
    @Bindable var catalog: SourceCatalog
    @Bindable var store: LibraryStore
    let preferences: UserDefaults
    @State private var removing: String?
    @State private var reordering = false
    @Environment(AudibleAccountService.self) private var audible
    @Environment(\.listenerPalette) private var palette
    @Environment(\.openURL) private var openURL
    @State private var requestLinkFailed = false

    private enum Row: Identifiable {
        case package(SourcePackage)
        case audiobookshelf
        case libraryThing

        var id: String {
            switch self {
            case .package(let source): source.id
            case .audiobookshelf: "audiobookshelf"
            case .libraryThing: "librarything"
            }
        }
        var name: String {
            switch self {
            case .package(let source): source.name
            case .audiobookshelf: "Audiobookshelf"
            case .libraryThing: "LibraryThing"
            }
        }
        var metadata: Bool {
            switch self {
            case .package(let source): source.metadataOnly
            case .audiobookshelf: false
            case .libraryThing: true
            }
        }
    }

    var body: some View {
        let all = catalog.packages.map(Row.package) + [.audiobookshelf, .libraryThing]
        let rows = catalog.sourceOrder.sorted(all, id: { $0.id }, metadata: { $0.metadata })
        List {
            if reordering {
                Section {
                    Button("Reset source order", systemImage: "arrow.counterclockwise") { catalog.resetSourceOrder() }
                        .disabled(catalog.sourceOrder.preferred.isEmpty)
                } footer: {
                    Text("Drag a source within its section. This order also applies to search filters and recording choices.")
                }.listRowBackground(palette.surface)
            } else {
                NavigationLink { SourceMarketplaceView(catalog: catalog) } label: { Label("Add sources", systemImage: "plus") }
                    .listRowBackground(palette.surface)
            }
            if catalog.registry.isLoading { ProgressView("Loading sources…").listRowBackground(palette.surface) }
            else {
                sourceSection("Audiobook sources", rows: rows.filter { !$0.metadata })
                sourceSection("Metadata & recommendations", rows: rows.filter(\.metadata))
            }
            if !catalog.loadErrors.isEmpty {
                Section("Source errors") {
                    ForEach(catalog.loadErrors, id: \.self) { Text($0).foregroundStyle(.red) }
                }.listRowBackground(palette.surface)
            }
            if !reordering {
                Section {
                    Button("Request a source", systemImage: "arrow.up.right.square") {
                        openURL(KvekkSupportLinks.sourceRequests) { accepted in requestLinkFailed = !accepted }
                    }.accessibilityHint("Opens source requests on GitHub")
                    if requestLinkFailed { Text("Couldn’t open GitHub. Try again or use the project link in About and Help.").foregroundStyle(palette.onSurfaceVariant) }
                } footer: {
                    Text("Turning off a source keeps your saved books, accounts and audio.")
                }.listRowBackground(palette.surface)
            }
        }
        .listenerPage()
        .environment(\.editMode, .constant(reordering ? .active : .inactive))
        .navigationTitle("Sources").navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Button { withAnimation { reordering.toggle() } } label: {
                    if reordering { Text("Done") }
                    else { Label("Reorder sources", systemImage: "arrow.up.arrow.down").labelStyle(.iconOnly) }
                }
                .disabled(catalog.registry.isLoading)
            }
        }
        .confirmationDialog("Remove this source?", isPresented: Binding(get: { removing != nil }, set: { if !$0 { removing = nil } }), titleVisibility: .visible) {
            Button("Remove source", role: .destructive) {
                do { if let removing { try catalog.remove(removing) }; removing = nil }
                catch { store.errorMessage = error.localizedDescription }
            }
            Button("Cancel", role: .cancel) { removing = nil }
        } message: { Text("Your library, audio and download history stay in place. You can install the source again from its catalog.") }
    }

    private func sourceSection(_ title: String, rows: [Row]) -> some View {
        let ids = rows.map(\.id)
        return Section(title) {
            ForEach(rows) { row in
                Group {
                    if reordering { reorderRow(row, ids: ids) }
                    else { sourceRow(row) }
                }.moveDisabled(!reordering).listRowBackground(palette.surface)
            }
            .onMove { indices, destination in catalog.moveSources(visible: ids, from: indices, to: destination) }
        }
    }

    private func reorderRow(_ row: Row, ids: [String]) -> some View {
        let index = ids.firstIndex(of: row.id) ?? 0
        let canMoveUp = index > 0, canMoveDown = index < ids.count - 1
        let moveUp = { if canMoveUp { catalog.moveSources(visible: ids, from: IndexSet(integer: index), to: index - 1) } }
        let moveDown = { if canMoveDown { catalog.moveSources(visible: ids, from: IndexSet(integer: index), to: index + 2) } }
        return HStack(spacing: 12) {
            SourceMark(id: row.id)
            Text(row.name).frame(maxWidth: .infinity, alignment: .leading)
                .accessibilityValue("\(index + 1) of \(ids.count)")
                .accessibilityActions {
                    if canMoveUp { Button("Move up", action: moveUp) }
                    if canMoveDown { Button("Move down", action: moveDown) }
                }
            Menu {
                Button("Move up", systemImage: "arrow.up", action: moveUp).disabled(!canMoveUp)
                Button("Move down", systemImage: "arrow.down", action: moveDown).disabled(!canMoveDown)
            } label: {
                Label("Move " + row.name, systemImage: "ellipsis").labelStyle(.iconOnly).frame(minWidth: 44, minHeight: 44)
            }.buttonStyle(.borderless)
        }.frame(minHeight: 48)
    }

    @ViewBuilder private func sourceRow(_ row: Row) -> some View {
        switch row {
        case .audiobookshelf:
            NavigationLink { AudiobookshelfAccountView() } label: { rowLabel(row, detail: "Server and library") }
        case .libraryThing:
            NavigationLink { LibraryThingConnectionView() } label: { rowLabel(row, detail: "Recommendations") }
        case .package(let source):
            HStack(spacing: 12) {
                NavigationLink { sourceDetails(source) } label: { rowLabel(row, detail: capability(source)) }
                SourceSelectionToggle(source: source, catalog: catalog, title: "Enable " + source.name, enabled: selection(source))
                    .labelsHidden().fixedSize()
            }
        }
    }

    private func rowLabel(_ row: Row, detail: String) -> some View {
        HStack(spacing: 12) {
            SourceMark(id: row.id)
            VStack(alignment: .leading, spacing: 4) {
                Text(row.name)
                Text(detail).font(.caption).foregroundStyle(palette.onSurfaceVariant)
            }.padding(.vertical, 4)
        }.frame(maxWidth: .infinity, minHeight: 48, alignment: .leading)
    }

    private func selection(_ source: SourcePackage) -> Binding<Bool> {
        Binding(get: { catalog.enabledIDs.contains(source.id) }, set: { enabled in
            let wasEnabled = catalog.enabledIDs.contains(source.id)
            catalog.setEnabled(source.id, enabled)
            if FrogReward.earnsSource(id: source.id, wasEnabled: wasEnabled, isEnabled: catalog.enabledIDs.contains(source.id)) {
                store.frogRewards?.earn(.enableSource)
            }
        })
    }

    private func capability(_ source: SourcePackage) -> String {
        switch source.id {
        case AudibleCatalog.sourceID: return audible.isSignedIn ? "Account connected" : "Catalog and library"
        case "goodreads": return "Ratings and public shelves"
        case "soulseek": return "Peer search on request"
        case "downpour", "librofm", "kobo": return "Catalog and purchases"
        default: break
        }
        if source.metadataOnly { return "Book information" }
        if LibbyCatalogAdapter.applies(source) { return "Library cards and loans" }
        if source.isHTML { return "Torrent files" }
        return source.canDownload ? "Search and download" : "Opens the source website"
    }

    private func sourceDetails(_ source: SourcePackage) -> some View {
        Form {
            Section {
                Text(source.summary)
                SourceSelectionToggle(source: source, catalog: catalog,
                    title: source.id == "soulseek" ? "Enable peer search" : "Use in search and discovery",
                    enabled: selection(source))
            } footer: { Text("Turning this off keeps your saved books, audio and account.") }
            .listRowBackground(palette.surface)
            if let provider = catalog.provider(source.id) {
                Section {
                    NavigationLink("Manage " + source.name) { provider.accountView(catalog: catalog, store: store) }
                }.listRowBackground(palette.surface)
            }
            if source.id == AudibleCatalog.sourceID {
                Section("Account") {
                    LabeledContent("This iPhone", value: audible.isSignedIn ? "Signed in" : "Not signed in")
                    NavigationLink(audible.isSignedIn ? "Manage Audible account" : "Sign in to Audible") { AudibleAccountView(service: audible, catalog: catalog, store: store) }
                }.listRowBackground(palette.surface)
            }
            if LibbyCatalogAdapter.applies(source) {
                Section {
                    NavigationLink("Libby accounts and loans") { LibbyAccountView() }
                    NavigationLink("Manage Libby libraries") { LibbyLibraryView(preferences: preferences) }
                }.listRowBackground(palette.surface)
            }
            if source.supportsPublicLibrary, let spec = try? PublicLibrarySpec(package: source) {
                Section {
                    NavigationLink("Import public shelves") {
                        PublicShelfImportView(spec: spec, defaults: preferences, client: publicShelfClient) { entries in
                            try store.importPublicShelf(items: entries.map { PublicShelfImportItem(sourceID: $0.book.sourceID, sourceBookID: $0.book.bookID, title: $0.book.title, author: $0.book.author, summary: $0.book.summary, coverURL: $0.book.coverURL, series: $0.book.series, shelves: $0.shelves) })
                        }.id(source.id + ":" + source.version)
                    }
                } footer: { Text("Public profiles only. No password needed.") }
                .listRowBackground(palette.surface)
            } else if source.isHTML, source.raw["capabilities"].strings.contains("account.sign-in") {
                Section { NavigationLink("Source account") { HTMLSourceAccountView(package: source) } }
                    .listRowBackground(palette.surface)
            }
            Section {
                if !source.hosts.isEmpty { DisclosureGroup("Website access") { ForEach(source.hosts.sorted(), id: \.self) { Text($0).font(.caption) } } }
                LabeledContent("Version", value: source.version)
                if !catalog.isBuiltIn(source.id) { Button("Remove source", role: .destructive) { removing = source.id } }
            }.listRowBackground(palette.surface)
        }.listenerPage().navigationTitle(source.name).navigationBarTitleDisplayMode(.inline)
    }

    private var publicShelfClient: PublicShelfClient {
        #if DEBUG
        if ProcessInfo.processInfo.arguments.contains("-source-fixtures") { return PublicShelfClient(transport: FixtureSourceTransport(bundle: .main)) }
        #endif
        return PublicShelfClient()
    }
}
