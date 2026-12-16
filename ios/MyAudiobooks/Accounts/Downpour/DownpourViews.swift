import SwiftUI
import UniformTypeIdentifiers
import WebKit

struct DownpourAccountView: View {
    @Environment(\.listenerPalette) private var palette
    let provider: DownpourProvider
    let catalog: SourceCatalog
    let store: LibraryStore
    @State private var browser: DownpourWebPage?
    @State private var disconnecting = false

    var body: some View {
        ListenerFlow {
            Section {
                if provider.checking || provider.verification == nil {
                    ProgressView("Checking Downpour…")
                } else {
                    Text(accountStatus).foregroundStyle(palette.onSurfaceVariant)
                }
                Button(provider.shelf.signedIn ? "Open Downpour library" : "Sign in on Downpour", systemImage: "books.vertical") {
                    browser = provider.openBrowser(catalog: catalog, store: store)
                }
                Button("Refresh library", systemImage: "arrow.clockwise") { provider.refresh() }
                    .disabled(provider.checking)
                if provider.shelf.signedIn {
                    Button("Disconnect", role: .destructive) { disconnecting = true }
                }
            } footer: {
                Text("Sign-in lasts for this Kvekk session. Only audiobooks shown on the current Downpour shelf appear here.")
            }
            let books = provider.shelf.books
            if !books.isEmpty {
                Section("Downpour library") {
                    ForEach(books) { book in
                        NavigationLink {
                            SourceDetailView(group: SourceGroup(id: book.workKey, offers: [book]), catalog: catalog, store: store)
                        } label: {
                            VStack(alignment: .leading, spacing: 4) {
                                Text(book.title).font(.headline).lineLimit(3)
                                if book.author != DownpourCatalog.unknownAuthor {
                                    Text(book.author).font(.subheadline).foregroundStyle(palette.onSurfaceVariant)
                                }
                            }.padding(.vertical, 4)
                        }
                    }
                }
            }
        }
        .navigationTitle("Downpour").navigationBarTitleDisplayMode(.inline)
        .task(id: provider.revision) { await provider.watch() }
        .sheet(item: $browser, onDismiss: { provider.finishBrowser() }) { page in
            DownpourBrowserView(page: page, book: nil)
        }
        .confirmationDialog("Disconnect Downpour?", isPresented: $disconnecting, titleVisibility: .visible) {
            Button("Disconnect", role: .destructive) { provider.disconnect() }
            Button("Cancel", role: .cancel) { }
        } message: { Text("Pending Downpour transfers will pause. Your saved books and audio stay on this iPhone.") }
    }

    private var accountStatus: String {
        switch provider.shelf {
        case .unverified: "Couldn’t verify your library. Open Downpour to check your sign-in."
        case .signedOut: "Signed out"
        case .empty: "Downpour shows an empty library."
        case .loaded: "Signed in to Downpour"
        }
    }
}

struct DownpourOfferView: View {
    @Environment(\.listenerPalette) private var palette
    let provider: DownpourProvider
    let book: SourceBook
    let targetBookID: String?
    let catalog: SourceCatalog
    let store: LibraryStore
    @Environment(DownloadStore.self) private var downloads
    @Environment(NativeTorrentStore.self) private var torrents
    @Environment(TorBoxTransferStore.self) private var cloud
    @Environment(PlaybackService.self) private var player
    @State private var browser: DownpourWebPage?
    @State private var importTarget: DownpourProvider.Target?
    @State private var choosingFiles = false
    @State private var message: String?

    private var saved: LibraryBook? {
        if let targetBookID { return store.books.first { $0.id == targetBookID } }
        return store.books.first { $0.sourceID == provider.id && $0.sourceBookID == book.bookID }
    }

    private var job: DownloadJob? {
        guard let saved else { return nil }
        return downloads.jobs.first { $0.bookID == saved.id && $0.libraryRecordID == saved.persistentModelID &&
            $0.sourceID == provider.id && $0.sourceBookID == book.bookID && $0.state != .ready }
    }

    private var canAttach: Bool {
        guard catalog.enabledIDs.contains(provider.id) else { return false }
        guard let saved else { return targetBookID == nil }
        return DownpourDelivery.accepts(book, target: saved) && !transferring(saved)
    }

    private func transferring(_ target: LibraryBook) -> Bool {
        downloads.jobs.contains { $0.bookID == target.id && ($0.state.isActive || $0.state == .queued) } ||
            torrents.jobs.contains { $0.bookID == target.id && $0.state.isActive } ||
            cloud.drafts.contains { $0.bookID == target.id && [.creating, .waiting, .choosing].contains($0.state) }
    }

    private var status: String {
        switch provider.access(for: book) {
        case .unverified: "Access to this edition is unverified."
        case .signedOut: "Signed out of Downpour"
        case .empty: "Downpour shows an empty library."
        case .unowned: "Downpour says this edition isn’t in your library."
        case .playOnly: "You can play this edition on Downpour. No file download is shown."
        case .appOnly: "Listen in the Downpour app. This edition is app-only."
        case .downloadable: "In your Downpour library"
        }
    }

    var body: some View {
        if let product = DownpourCatalog.product(book.bookID) {
            VStack(alignment: .leading, spacing: 8) {
                if provider.isChecking(book) || provider.verification == nil { ProgressView("Checking Downpour…").font(.footnote) }
                else { Text(status).font(.footnote).foregroundStyle(palette.onSurfaceVariant) }
                HStack(spacing: 8) {
                    Button {
                        browser = provider.openBrowser(book: book, targetBookID: targetBookID, catalog: catalog, store: store)
                    } label: {
                        if provider.access(for: book) == .downloadable && canAttach {
                            Label(job == nil ? "Download" : "Refresh link", systemImage: "arrow.down.circle")
                        } else if provider.access(for: book) == .signedOut {
                            Label("Sign in", systemImage: "person.crop.circle")
                        } else {
                            Label("Check library", systemImage: "books.vertical")
                        }
                    }
                    .buttonStyle(.bordered).controlSize(.large).font(.subheadline)
                    .accessibilityHint("Opens your Downpour library. Select the full audiobook there to start a transfer.")
                    Spacer(minLength: 0)
                    Link(destination: product) {
                        Image(systemName: "arrow.up.right.square").frame(minWidth: 44, minHeight: 44)
                    }.accessibilityLabel("View this edition on Downpour")
                    Menu {
                        Link("Open library in Safari", destination: DownpourCatalog.library)
                        if canAttach {
                            Button("Import audio from Files", systemImage: "folder") {
                                importTarget = DownpourProvider.Target(book: book, targetBookID: targetBookID, store: store)
                                choosingFiles = true
                            }
                        }
                    } label: {
                        Image(systemName: "ellipsis.circle").frame(minWidth: 44, minHeight: 44)
                    }.accessibilityLabel("More Downpour options")
                }
                if let job {
                    NavigationLink {
                        DownloadsView(store: store, player: player)
                    } label: {
                        Label(job.state == .failed ? "Review failed download" : "View in Downloads", systemImage: "arrow.down.circle")
                            .font(.subheadline).frame(minHeight: 44)
                    }
                } else if let saved, !saved.canReceiveNewAudio {
                    Text(store.hasAudio(saved) ? "Audio is on this iPhone." : "Relink your existing files from the saved book.")
                        .font(.footnote).foregroundStyle(palette.onSurfaceVariant)
                } else if let saved, !DownpourDelivery.accepts(book, target: saved) {
                    Text("Select the original Downpour edition for this saved book.").font(.footnote).foregroundStyle(palette.onSurfaceVariant)
                }
                if let message { Text(message).font(.footnote).foregroundStyle(palette.onSurfaceVariant) }
            }
            .task(id: provider.revision) { await provider.watch(book) }
            .sheet(item: $browser, onDismiss: { provider.finishBrowser() }) { page in
                DownpourBrowserView(page: page, book: book)
            }
            .fileImporter(isPresented: $choosingFiles, allowedContentTypes: [.audio], allowsMultipleSelection: true) { result in
                guard let target = importTarget else { return }
                importTarget = nil
                guard case .success(let urls) = result, !urls.isEmpty else { return }
                Task { @MainActor in
                    do {
                        let offer = try DownpourProvider.publicRecording(book)
                        let selected = try target.saved(for: offer, in: store)
                        guard !transferring(selected) else { throw DownloadFailure.invalid("Manage the active transfer in Downloads before importing audio.") }
                        message = await store.importAudio(urls, relinkBookID: selected.id) == nil ? "The import failed. Choose an ordinary audio file from Files." : nil
                    } catch let problem as DownloadFailure { message = problem.localizedDescription }
                    catch { message = DownpourDelivery.changed }
                }
            }
        } else {
            Text("Search Downpour again to select a valid edition.").font(.footnote).foregroundStyle(palette.onSurfaceVariant)
        }
    }
}

private extension DownpourProvider {
    func watch(_ book: SourceBook? = nil) async {
        while !Task.isCancelled {
            await check(book)
            do { try await Task.sleep(for: .seconds(DownpourVerification.lifetime + 1)) }
            catch { return }
        }
    }
}

private struct DownpourBrowserView: View {
    let page: DownpourWebPage
    let book: SourceBook?
    @Environment(\.dismiss) private var dismiss
    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                if page.preparing {
                    ProgressView("Checking audio…").padding(12)
                } else if let message = page.message {
                    Text(message).font(.footnote).padding(12)
                } else if let book {
                    VStack(alignment: .leading, spacing: 4) {
                        Text(book.title).font(.subheadline.weight(.semibold)).lineLimit(2)
                        Text("Tap Download on the full audiobook in your library.").font(.footnote)
                    }.frame(maxWidth: .infinity, alignment: .leading).padding(12)
                }
                DownpourWebView(webView: page.webView)
            }
            .navigationTitle("Downpour").navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Link(destination: DownpourCatalog.library) { Image(systemName: "safari") }
                        .accessibilityLabel("Open Downpour library in Safari")
                }
                ToolbarItem(placement: .primaryAction) {
                    Button("Library", systemImage: "books.vertical") { page.open(DownpourCatalog.library) }
                        .disabled(page.preparing)
                }
                ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } }
            }
            .onChange(of: page.queued) { _, added in if added { dismiss() } }
            .onDisappear { page.stop() }
        }
    }
}

private struct DownpourWebView: UIViewRepresentable {
    let webView: WKWebView
    func makeUIView(context: Context) -> WKWebView { webView }
    func updateUIView(_ uiView: WKWebView, context: Context) { }
}
