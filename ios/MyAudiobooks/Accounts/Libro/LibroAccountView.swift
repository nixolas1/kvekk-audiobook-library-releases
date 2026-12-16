import SwiftUI

/// Account management and the listener's existing shelf. Public search stays in Explore.
struct LibroAccountView: View {
    @Environment(\.listenerPalette) private var palette
    let provider: LibroProvider
    let catalog: SourceCatalog
    let store: LibraryStore
    @Environment(PlaybackService.self) private var player
    @Environment(\.scenePhase) private var scenePhase
    @State private var email = ""
    @State private var password = ""
    @State private var signingIn = false
    @State private var login: Task<Void, Never>?
    @State private var loginError: String?
    @State private var confirmingDisconnect = false
    @State private var checking = false
    @State private var loadedRevision: UUID?
    @State private var reconnecting = false
    @State private var syncError: LibroError?
    @State private var books: [SourceBook] = []
    @State private var query = ""
    @State private var expandedISBN: String?
    @State private var showDownloads = false

    private var visibleBooks: [SourceBook] {
        let value = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !value.isEmpty else { return books }
        return books.filter { $0.title.localizedStandardContains(value) || $0.author.localizedStandardContains(value) }
    }

    var body: some View {
        let revision = provider.revision
        ListenerFlow {
            if provider.keychainUnavailable {
                Section {
                    Text(LibroError.keychain.localizedDescription)
                    Button("Try again") { provider.restoreSignIn() }
                    disconnectButton
                }
            } else {
                if !provider.isSignedIn || syncError == .expired || reconnecting { signInSection }
                if provider.isSignedIn {
                    Section {
                        if checking { ProgressView("Checking library…") }
                        else {
                            Button("Sync library", systemImage: "arrow.clockwise") { provider.invalidateLibrary() }
                                .accessibilityIdentifier("libro-sync-library")
                        }
                        if let syncError, syncError != .expired {
                            Text(syncError.localizedDescription).foregroundStyle(palette.onSurfaceVariant)
                        }
                        if syncError != .expired {
                            Button(reconnecting ? "Cancel sign-in" : "Sign in again") {
                                password = ""
                                loginError = nil
                                reconnecting.toggle()
                            }.disabled(signingIn)
                        }
                        Link("Open my Libro.fm library", destination: LibroRecording.libraryURL)
                        disconnectButton
                    }
                    if syncError == nil, loadedRevision == revision { shelf }
                }
            }
            if let loginError { Text(loginError).foregroundStyle(.red) }
        }
        .navigationTitle("Libro.fm")
        .navigationBarTitleDisplayMode(.inline)
        .task(id: revision) { await loadLibrary(revision: revision) }
        .onChange(of: scenePhase) { _, phase in
            // The shared catalog only refreshes enabled search sources.
            if phase == .active && !catalog.enabledIDs.contains(provider.id) { provider.sceneBecameActive() }
        }
        .onDisappear { login?.cancel(); password = "" }
        .navigationDestination(isPresented: $showDownloads) {
            DownloadsView(store: store, player: player).navigationTitle("Downloads")
        }
        .confirmationDialog("Disconnect Libro.fm?", isPresented: $confirmingDisconnect, titleVisibility: .visible) {
            Button("Disconnect", role: .destructive) {
                do {
                    try provider.disconnect()
                    loginError = nil
                    reconnecting = false
                    email = ""
                    password = ""
                    query = ""
                    expandedISBN = nil
                    books = []
                } catch { loginError = LibroError.keychain.localizedDescription }
            }
            Button("Cancel", role: .cancel) {}
        } message: { Text("Saved books and audio stay on this iPhone. Unfinished Libro.fm downloads will pause.") }
    }

    private var signInSection: some View {
        Section {
            if syncError == .expired { Text(LibroError.expired.localizedDescription).foregroundStyle(palette.onSurfaceVariant) }
            TextField("Email", text: $email)
                .textContentType(.username).keyboardType(.emailAddress)
                .textInputAutocapitalization(.never).autocorrectionDisabled()
                .accessibilityIdentifier("libro-email")
            SecureField("Password", text: $password)
                .textContentType(.password).onSubmit { signIn() }
                .accessibilityIdentifier("libro-password")
            if signingIn { ProgressView("Signing in…") }
            else {
                Button("Sign in to Libro.fm") { signIn() }
                    .disabled(!canSignIn).accessibilityIdentifier("libro-sign-in")
            }
        } footer: {
            Text("Sign in to download books you own. Kvekk keeps your sign-in token in Keychain and discards your password.")
        }
        .disabled(signingIn)
    }

    private var disconnectButton: some View {
        Button("Disconnect", role: .destructive) { confirmingDisconnect = true }
            .disabled(signingIn).accessibilityIdentifier("libro-disconnect")
    }

    private var shelf: some View {
        Section("Your Libro.fm library") {
            if books.isEmpty {
                Text("No audiobooks in this account yet. Sync your library after a purchase.").foregroundStyle(palette.onSurfaceVariant)
            } else {
                if books.count > 8 || !query.isEmpty {
                    TextField("Filter by title or author", text: $query).autocorrectionDisabled()
                }
                let results = visibleBooks
                if results.isEmpty { Text("No matching audiobooks.").foregroundStyle(palette.onSurfaceVariant) }
                ForEach(results) { book in
                    DisclosureGroup(isExpanded: Binding(get: { expandedISBN == book.bookID }, set: {
                        expandedISBN = $0 ? book.bookID : nil
                    })) {
                        if expandedISBN == book.bookID {
                            LibroOfferView(provider: provider, catalog: catalog, store: store, book: book,
                                targetBookID: nil, onQueued: { showDownloads = true })
                                .buttonStyle(.borderless)
                        }
                    } label: {
                        HStack(spacing: 12) {
                            SourceCover(book: book, hosts: provider.hosts).frame(width: 52, height: 52)
                            VStack(alignment: .leading, spacing: 4) {
                                Text(book.title).font(.headline)
                                Text(book.author).font(.subheadline).foregroundStyle(palette.onSurfaceVariant)
                                if let narrator = book.narrator {
                                    Text("Read by \(narrator)").font(.footnote).foregroundStyle(palette.onSurfaceVariant)
                                }
                            }
                        }.padding(.vertical, 4)
                    }
                }
            }
        }
    }

    private var canSignIn: Bool {
        !signingIn && !email.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty &&
            !password.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    private func signIn() {
        guard canSignIn else { return }
        let enteredEmail = email, enteredPassword = password
        password = ""
        signingIn = true
        loginError = nil
        login = Task { @MainActor in
            defer { signingIn = false; login = nil }
            do {
                try await provider.signIn(email: enteredEmail, password: enteredPassword)
                reconnecting = false
                email = ""
                query = ""
                books = []
                expandedISBN = nil
            } catch is CancellationError { }
            catch { loginError = ((error as? LibroError) ?? .signIn).localizedDescription }
        }
    }

    private func loadLibrary(revision: UUID) async {
        syncError = nil
        checking = provider.isSignedIn
        guard provider.isSignedIn else { books = []; return }
        defer { if revision == provider.revision { checking = false } }
        do {
            let result = try await provider.library()
            guard revision == provider.revision, !Task.isCancelled else { return }
            books = result
            loadedRevision = revision
        } catch is CancellationError { }
        catch {
            guard revision == provider.revision, !Task.isCancelled else { return }
            books = []
            syncError = error as? LibroError ?? .library
        }
    }
}
