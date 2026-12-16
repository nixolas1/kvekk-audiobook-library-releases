import SwiftUI
import UniformTypeIdentifiers

struct SourceMarketplaceView: View {
    @Environment(\.listenerPalette) private var palette
    @Bindable var catalog: SourceCatalog
    var initialURL: URL? = nil
    @State private var catalogURL = ""
    @FocusState private var editingCatalogURL: Bool
    @State private var listings: [SourceListing] = []
    @State private var bundled = true
    @State private var communityRevision = 0
    @State private var requests = SourceRequestLifecycle()
    private var busy: Bool { requests.busy }
    @State private var importing = false
    @State private var preview: SourceInstallPreview?
    @State private var message: String?
    @State private var installError: String?
    var body: some View {
        ListenerFlow {
            Section("Catalog") {
                TextField("HTTPS catalog URL", text: $catalogURL).keyboardType(.URL).textInputAutocapitalization(.never).autocorrectionDisabled()
                    .focused($editingCatalogURL)
                Button("Load Catalog") { load() }.disabled(busy || catalogURL.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                Button("Official · Included Source Catalog") { loadBundled() }.disabled(busy)
                Button("Import Source Package…", systemImage: "doc.badge.plus") { editingCatalogURL = false; requests.cancel(); importing = true }
                Text("Sources are declarative data. Review website access and capabilities before installing or updating.").font(ListenerTypography.sans(12)).foregroundStyle(palette.onSurfaceVariant)
            }
            if !savedCatalogs.isEmpty {
                Section("Community Catalogs") {
                    ForEach(savedCatalogs, id: \.self) { url in
                        Button(url) { catalogURL = url; load() }.disabled(busy)
                    }.onDelete { offsets in
                        var saved = savedCatalogs; saved.remove(atOffsets: offsets); catalog.savedCatalogURLs = saved; communityRevision += 1
                    }
                    Text("Community publishers control their packages. Review each source’s website access before installing.").font(ListenerTypography.sans(12)).foregroundStyle(palette.onSurfaceVariant)
                }
            }
            if !listings.isEmpty { Section { Text(bundled ? "Official Sources" : "Community Sources").font(ListenerTypography.sans(16, weight: .semibold)) } }
            if busy {
                Section {
                    ProgressView("Reading source…")
                    Button("Stop Reading", role: .cancel) { requests.cancel() }
                }
            }
            ForEach(listings) { listing in
                Section(listing.name) {
                    Text(listing.summary).font(ListenerTypography.sans(16))
                    LabeledContent("Catalog Version", value: listing.version)
                    if let current = catalog.package(listing.id) { LabeledContent("Installed Version", value: current.version) }
                    if !listing.kind.isEmpty { Text(listing.kind).font(ListenerTypography.sans(12)).foregroundStyle(palette.onSurfaceVariant) }
                    Button(catalog.package(listing.id) == nil ? "Preview Installation…" : "Preview Update…") { inspect(listing) }.disabled(busy)
                }
            }
        }.navigationTitle("Source Marketplace")
            .task {
                if let initialURL { catalogURL = initialURL.absoluteString; load() }
                else { loadBundled() }
            }
            .onDisappear { requests.cancel() }
            .onChange(of: preview?.id) { _, _ in installError = nil }
            .sheet(item: $preview, onDismiss: { installError = nil }) { selected in
                NavigationStack {
                    ListenerFlow {
                        Section(selected.package.name) {
                            Text(selected.package.summary)
                            LabeledContent("Version", value: selected.package.version)
                            if let current = catalog.package(selected.package.id) { LabeledContent("Replaces Version", value: current.version) }
                        }
                        Section("Website Access") {
                            ForEach(selected.package.hosts.sorted(), id: \.self) { Text($0) }
                            if selected.package.raw["coverPolicy"].text == "any-https" { Text("Cover images may also load from any public HTTPS site.").font(ListenerTypography.sans(12)).foregroundStyle(palette.onSurfaceVariant) }
                        }
                        Section("Capabilities") { ForEach(selected.package.raw["capabilities"].strings, id: \.self) { Text(capabilityLabel($0)) } }
                        if !selected.previousHosts.isEmpty {
                            Section("Permission Changes") {
                                Text(selected.addedHosts.isEmpty ? "No new websites" : "New websites: " + selected.addedHosts.joined(separator: ", "))
                                Text(selected.addedCapabilities.isEmpty ? "No new capabilities" : "New capabilities: " + selected.addedCapabilities.map(capabilityLabel).joined(separator: ", "))
                            }
                        }
                        Section {
                            Text("No credentials or executable scripts are included. Existing library records and downloaded audio are kept.").font(ListenerTypography.sans(12))
                            Text("SHA-256 " + selected.sha256).font(.caption.monospaced()).textSelection(.enabled)
                            Button("Install Reviewed Source") {
                                do {
                                    try catalog.install(selected)
                                    installError = nil
                                    preview = nil
                                    message = catalog.enabledIDs.contains(selected.package.id)
                                        ? "Source installed and enabled."
                                        : "Source installed. It stays off until you enable it in Manage Sources."
                                }
                                catch { installError = error.localizedDescription }
                            }
                        }
                    }.navigationTitle("Review Source").navigationBarTitleDisplayMode(.inline)
                        .toolbar {
                            ToolbarItem(placement: .cancellationAction) {
                                Button("Cancel", systemImage: "xmark") { requests.cancel(); installError = nil; preview = nil }
                                    .accessibilityIdentifier("source-review-cancel")
                            }
                        }
                }
                .alert("Source Couldn’t Be Installed", isPresented: Binding(get: { installError != nil }, set: { if !$0 { installError = nil } })) {
                    Button("OK") { installError = nil }
                } message: { Text(installError ?? "") }
            }
            .fileImporter(isPresented: $importing, allowedContentTypes: [.json], allowsMultipleSelection: false) { result in
                do {
                    guard let url = try result.get().first else { return }
                    requests.start(operation: {
                        await catalog.registry.ready()
                        return try await SourceParsing.run {
                            let access = url.startAccessingSecurityScopedResource()
                            defer { if access { url.stopAccessingSecurityScopedResource() } }
                            guard (try url.resourceValues(forKeys: [.fileSizeKey]).fileSize ?? 0) <= 64 * 1024 else { throw SourceError.tooLarge }
                            let data = try Data(contentsOf: url)
                            return (data, try SourceRegistry.parse(data))
                        }
                    }) { outcome in
                        do { let (data, package) = try outcome.get(); preview = try catalog.registry.preview(data, parsedPackage: package) }
                        catch { message = error.localizedDescription }
                    }
                } catch { message = error.localizedDescription }
            }
            .alert("Source Marketplace", isPresented: Binding(get: { message != nil }, set: { if !$0 { message = nil } })) { Button("OK") { message = nil } } message: { Text(message ?? "") }
    }
    private func capabilityLabel(_ value: String) -> String {
        switch value {
        case "catalog.search": "Search book catalog"
        case "catalog.details": "Read book details"
        case "acquisition.resolve": "Find download options"
        case "account.sign-in": "Sign in to source"
        case "library.public": "Import public shelves"
        default: value
        }
    }
    private var savedCatalogs: [String] { let _ = communityRevision; return catalog.savedCatalogURLs }
    private func loadBundled() {
        editingCatalogURL = false
        do {
            guard let url = Bundle.main.url(forResource: "marketplace", withExtension: "json") else { throw SourceError.invalid("The included catalog could not open.") }
            listings = try SourceMarketplace.parse(Data(contentsOf: url), baseURL: URL(string: "https://bundled.sources.example/marketplace.json")!)
            bundled = true
        } catch { message = error.localizedDescription }
    }
    private func load() {
        editingCatalogURL = false
        let submitted = catalogURL
        requests.start(operation: {
            await catalog.registry.ready()
            let url = try SourceMarketplace.catalogURL(submitted)
            let data: Data
            #if DEBUG
            let arguments = ProcessInfo.processInfo.arguments
            if arguments.contains("-source-fixtures"), let index = arguments.firstIndex(of: "-qa-library"),
               arguments.indices.contains(index + 1), UUID(uuidString: arguments[index + 1]) != nil {
                data = try await FixtureSourceTransport(bundle: .main).fetch(url, hosts: [url.host!])
            } else { data = try await URLSessionSourceTransport().fetch(url, hosts: [url.host!]) }
            #else
            data = try await URLSessionSourceTransport().fetch(url, hosts: [url.host!])
            #endif
            return try await SourceParsing.run { () throws -> (URL, Data, [SourceListing]?, SourcePackage?) in
                guard data.count <= 256 * 1024 else { throw SourceError.tooLarge }
                let root = try JSONDecoder().decode(SourceJSON.self, from: data)
                if root["catalogVersion"].text != nil { return (url, data, try SourceMarketplace.parse(data, baseURL: url), nil) }
                return (url, data, nil, try SourceRegistry.parse(data))
            }
        }) { result in
            do {
                let (url, data, loaded, package) = try result.get()
                if let loaded {
                    listings = loaded; bundled = false
                    catalogURL = url.absoluteString
                    catalog.savedCatalogURLs = [url.absoluteString] + savedCatalogs.filter { $0 != url.absoluteString }
                    communityRevision += 1
                } else if let package { preview = try catalog.registry.preview(data, parsedPackage: package) }
            } catch { message = error.localizedDescription }
        }
    }
    private func inspect(_ listing: SourceListing) {
        editingCatalogURL = false
        let included = bundled
        requests.start(operation: {
            await catalog.registry.ready()
            let data: Data
            if included {
                guard let url = Bundle.main.url(forResource: listing.packageURL.deletingPathExtension().lastPathComponent, withExtension: "json") else { throw SourceError.invalid("This included source requires an iPhone runtime that is not available yet.") }
                data = try Data(contentsOf: url)
                try SourceMarketplace.verify(data, listing: listing)
            } else { data = try await SourceMarketplace().package(listing) }
            return try await SourceParsing.run { (data, try SourceRegistry.parse(data)) }
        }) { result in
            do { let (data, package) = try result.get(); preview = try catalog.registry.preview(data, parsedPackage: package) }
            catch { message = error.localizedDescription }
        }
    }
}
