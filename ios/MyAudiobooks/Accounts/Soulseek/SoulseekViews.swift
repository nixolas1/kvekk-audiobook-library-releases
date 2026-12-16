import SwiftUI

/// Filtered Discover may group multiple peer recordings of the same work.
/// Each line uses one offer's own labels and bytes, never the group aggregate.
struct SoulseekSearchFacts: View {
    @Environment(\.listenerPalette) private var palette
    let group: SourceGroup
    var body: some View {
        let offers = group.offers.filter { $0.sourceID == "soulseek" }
        ForEach(offers.prefix(3)) { book in
            let size = ByteCountFormatter.string(fromByteCount: book.sizeBytes, countStyle: .file)
            Text([book.availability, book.sizeBytes > 0 ? size : nil].compactMap { $0 }.joined(separator: " · "))
                .font(.caption).foregroundStyle(palette.onSurfaceVariant)
        }
        if offers.count > 3 {
            Text("\(offers.count - 3) more peer recordings").font(.caption).foregroundStyle(palette.onSurfaceVariant)
        }
    }
}

struct SoulseekAccountView: View {
    let provider: SoulseekProvider
    let catalog: SourceCatalog
    @State private var username = ""
    @State private var password = ""
    @State private var error: String?
    @State private var operation: Task<Void, Never>?

    var body: some View {
        ListenerFlow {
            if !catalog.enabledIDs.contains(provider.id), let source = catalog.package(provider.id) {
                Section {
                    SourceSelectionToggle(source: source, catalog: catalog, title: "Enable Soulseek",
                        enabled: Binding(get: { catalog.enabledIDs.contains(provider.id) },
                                         set: { catalog.setEnabled(provider.id, $0) }))
                }
            }
            if let username = provider.username {
                Section {
                    LabeledContent("Signed in as", value: username)
                    Button("Sign Out", role: .destructive) {
                        do { try provider.signOut(); error = nil }
                        catch { self.error = error.localizedDescription }
                    }.foregroundStyle(.red)
                } footer: {
                    Text("Signing out pauses peer downloads. Saved audio stays in your library.")
                }
            } else if catalog.enabledIDs.contains(provider.id) {
                Section {
                    TextField("Username", text: $username)
                        .textContentType(.username).textInputAutocapitalization(.never).autocorrectionDisabled()
                        .accessibilityIdentifier("soulseek-username")
                    SecureField("Password", text: $password)
                        .textContentType(.password).submitLabel(.go).onSubmit { signIn() }
                        .accessibilityIdentifier("soulseek-password")
                    if provider.signingIn {
                        ProgressView("Signing in…")
                    } else {
                        Button("Sign In") { signIn() }
                            .disabled(username.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || password.isEmpty)
                            .accessibilityIdentifier("soulseek-sign-in")
                    }
                } header: {
                    Text("Soulseek or Seeker account")
                } footer: {
                    Text("Soulseek sends your password without encryption. Use a unique password. Kvekk saves it in Keychain on this iPhone.")
                }
            }
            if let message = error ?? provider.accountError { Section { Text(message).foregroundStyle(.red) } }
            Section {
                Text("Search from a book’s details or select Soulseek in Discover. Peers see your IP address when you connect. Kvekk doesn’t share your files.")
            }
        }
        .listenerNavigationTitle("Soulseek")
        .onDisappear { operation?.cancel(); password = "" }
    }

    private func signIn() {
        guard !provider.signingIn, !password.isEmpty, !username.isEmpty else { return }
        error = nil
        let value = password
        password = ""
        operation = Task {
            do { try await provider.signIn(username: username, password: value) }
            catch is CancellationError { return }
            catch { self.error = error.localizedDescription }
        }
    }
}

struct SoulseekSearchButton: View {
    let provider: SoulseekProvider
    let seed: SourceBook
    let targetBookID: String?
    let catalog: SourceCatalog
    let store: LibraryStore
    @State private var showingSearch = false

    var body: some View {
        Button("Search Soulseek", systemImage: "magnifyingglass") { showingSearch = true }
            .buttonStyle(.bordered)
            .frame(minHeight: 44)
            .accessibilityIdentifier("soulseek-search-book")
            .sheet(isPresented: $showingSearch) {
                NavigationStack {
                    SoulseekSearchView(provider: provider, seed: seed, targetBookID: targetBookID,
                                       catalog: catalog, store: store)
                }
            }
    }
}

private struct SoulseekSearchView: View {
    let provider: SoulseekProvider
    let seed: SourceBook
    let targetBookID: String?
    let catalog: SourceCatalog
    let store: LibraryStore
    @Environment(\.dismiss) private var dismiss
    @Environment(\.listenerPalette) private var palette
    @State private var query = ""
    @State private var submitted: String?
    @State private var operation: Task<Void, Never>?
    @State private var generation = UUID()
    @State private var results: [SoulseekOffer] = []
    @State private var error: String?
    @FocusState private var editing: Bool

    var body: some View {
        let variants = SoulseekQuery.variants(for: seed)
        let alternatives = variants.filter { $0 != submitted }
        ListenerList {
            Section {
                HStack(spacing: 12) {
                    TextField("Title and author", text: $query, axis: .vertical)
                        .lineLimit(1...3).focused($editing)
                        .autocorrectionDisabled().submitLabel(.search).onSubmit { search(query) }
                        .accessibilityIdentifier("soulseek-query")
                    Button("Search") { search(query) }
                        .buttonStyle(.borderless).frame(minHeight: 44)
                        .disabled(SoulseekQuery.clean(query).isEmpty || (operation != nil && submitted == query))
                }
                if !alternatives.isEmpty {
                    Menu("Other searches", systemImage: "text.magnifyingglass") {
                        ForEach(alternatives, id: \.self) { term in Button(term) { search(term) } }
                    }.buttonStyle(.borderless).frame(minHeight: 44)
                }
            } footer: {
                Text("Downloads attach to “\(seed.title)”. Check the folder and files before choosing.")
            }
            if operation != nil {
                Section { ProgressView("Searching peers…") }
            } else if let error {
                Section { Text(error).foregroundStyle(.red) }
            } else if results.isEmpty && submitted != nil {
                Section {
                    Text("No matching audio folders").font(.headline)
                    Text("Try a shorter title or the author’s last name.").foregroundStyle(palette.onSurfaceVariant)
                }
            }
            ForEach(results) { offer in
                Section {
                    SoulseekFolderView(provider: provider, offer: offer, seed: seed,
                                       targetBookID: targetBookID, store: store)
                }
            }
        }
        .navigationTitle("Soulseek").navigationBarTitleDisplayMode(.inline)
        .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Done") { dismiss() } } }
        .onAppear {
            // This sheet only exists after the explicit Search Soulseek action.
            // Returning from Downloads must not issue another peer search.
            if submitted == nil, let first = variants.first { search(first) }
        }
        .onDisappear { operation?.cancel(); operation = nil }
        .onChange(of: catalog.enabledIDs) { _, enabled in if !enabled.contains(provider.id) { dismiss() } }
        .onChange(of: provider.scope) { _, _ in dismiss() }
    }

    private func search(_ text: String) {
        let term = SoulseekQuery.clean(text)
        guard !term.isEmpty, catalog.enabledIDs.contains(provider.id), provider.isSignedIn else { return }
        operation?.cancel()
        editing = false
        let token = UUID()
        generation = token
        query = term
        submitted = term
        results = []
        error = nil
        operation = Task {
            defer { if generation == token { operation = nil } }
            do {
                let choices = try await provider.searchOffers(term, targetBookID: targetBookID)
                try Task.checkCancellation()
                guard generation == token, catalog.enabledIDs.contains(provider.id) else { return }
                results = choices
            } catch is CancellationError { return }
            catch { if generation == token && !Task.isCancelled { self.error = error.localizedDescription } }
        }
    }
}

struct SoulseekCatalogOffer: View {
    let provider: SoulseekProvider
    let book: SourceBook
    let targetBookID: String?
    let catalog: SourceCatalog
    let store: LibraryStore

    var body: some View {
        if catalog.enabledIDs.contains(provider.id) {
            if !provider.isSignedIn {
                NavigationLink("Sign In to Soulseek") { SoulseekAccountView(provider: provider, catalog: catalog) }
            } else if let offer = provider.cachedOffer(book.bookID) {
                SoulseekFolderView(provider: provider, offer: offer, seed: nil, targetBookID: targetBookID, store: store)
            } else {
                SoulseekSearchButton(provider: provider, seed: book, targetBookID: targetBookID, catalog: catalog, store: store)
            }
        }
    }
}

private struct SoulseekFolderView: View {
    let provider: SoulseekProvider
    let offer: SoulseekOffer
    let seed: SourceBook?
    let targetBookID: String?
    let store: LibraryStore
    @Environment(PlaybackService.self) private var player
    @Environment(\.listenerPalette) private var palette
    @State private var error: String?
    @State private var confirm = false

    private var current: SoulseekJob? {
        provider.jobs.first { job in
            job.offer.id == offer.id && (targetBookID == nil || job.bookID == targetBookID) &&
                (job.state != .ready || job.playable(in: store) != nil)
        }
    }
    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            if seed != nil {
                Text(offer.title).font(.headline).fixedSize(horizontal: false, vertical: true)
                if !offer.author.isEmpty { Text(offer.author).font(.subheadline) }
                Text(offer.facts).font(.subheadline).foregroundStyle(palette.onSurfaceVariant)
                Text("\(offer.username) · \(offer.availability)").font(.footnote).foregroundStyle(palette.onSurfaceVariant)
            } else {
                Text("Shared by \(offer.username)").font(.footnote).foregroundStyle(palette.onSurfaceVariant)
            }
            DisclosureGroup(offer.files.count == 1 ? "Show file" : "\(offer.files.count) files") {
                SoulseekFileList(offer: offer)
            }.font(.subheadline)
            if let job = current {
                NavigationLink {
                    DownloadsView(store: store, player: player)
                } label: {
                    Text(job.state == .ready ? "Ready in Downloads" : "View in Downloads")
                }.frame(minHeight: 44)
            } else if let targetBookID, let book = store.books.first(where: { $0.id == targetBookID }), !book.canReceiveNewAudio {
                Text(store.hasAudio(book) ? "Audio already on this iPhone" : "Review the book’s existing audio before downloading.")
                    .font(.subheadline).foregroundStyle(palette.onSurfaceVariant)
            } else if let targetBookID, let book = store.books.first(where: { $0.id == targetBookID }), !book.matchesRedownload(offer.book) {
                Text("This folder doesn’t match the saved edition.").font(.subheadline).foregroundStyle(palette.onSurfaceVariant)
            } else {
                Button("Download", systemImage: "arrow.down.circle") {
                    if let seed, !seed.matchesDetailOffer(offer.book) { confirm = true }
                    else { enqueue() }
                }
                .listenerProminent()
                .frame(minHeight: 44)
                .accessibilityLabel("Download \(offer.title) from \(offer.username)")
                .accessibilityIdentifier("soulseek-download-\(offer.id)")
            }
            if let error { Text(error).font(.subheadline).foregroundStyle(.red) }
        }
        .padding(.vertical, 4)
        .confirmationDialog("Use this folder for “\(seed?.title ?? "")”?", isPresented: $confirm, titleVisibility: .visible) {
            Button("Download and Attach") { enqueue() }
            Button("Cancel", role: .cancel) {}
        } message: { Text("The peer’s title or author differs. Check that “\(offer.title)” is the recording you want.") }
    }
    private func enqueue() {
        do {
            try provider.enqueue(offer, seed: seed, targetBookID: targetBookID, store: store)
            error = nil
        } catch { self.error = error.localizedDescription }
    }
}

struct SoulseekFileList: View {
    let offer: SoulseekOffer
    @Environment(\.listenerPalette) private var palette

    var body: some View {
        LazyVStack(alignment: .leading, spacing: 8) {
            if offer.folder != offer.files.first?.normalized {
                Text(offer.folder).font(.footnote).foregroundStyle(palette.onSurfaceVariant)
                    .fixedSize(horizontal: false, vertical: true)
            }
            ForEach(offer.files, id: \.path) { file in
                let path = file.normalized
                let label = path.hasPrefix(offer.folder + "/") ? String(path.dropFirst(offer.folder.count + 1)) : file.filename
                VStack(alignment: .leading, spacing: 4) {
                    Text(label).font(.subheadline).fixedSize(horizontal: false, vertical: true)
                    Text(ByteCountFormatter.string(fromByteCount: file.size, countStyle: .file) +
                         (file.bitrate.map { " · \($0) kbps" } ?? ""))
                        .font(.footnote).foregroundStyle(palette.onSurfaceVariant)
                }
            }
        }.frame(maxWidth: .infinity, alignment: .leading)
    }
}
