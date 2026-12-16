import SwiftUI

/// Only the action area. The enclosing Sources row already names the provider,
/// reader, cash price and other edition-specific facts.
struct LibroOfferView: View {
    @Environment(\.listenerPalette) private var palette
    let provider: LibroProvider
    let catalog: SourceCatalog
    let store: LibraryStore
    let book: SourceBook
    let targetBookID: String?
    var onQueued: (() -> Void)? = nil

    @Environment(DownloadStore.self) private var downloads
    @Environment(PlaybackService.self) private var player
    @Environment(\.listenerOpenPlayer) private var openPlayer
    @Environment(\.openURL) private var openURL
    @State private var checkedRevision: UUID?
    @State private var access: LibroAccess?
    @State private var checkError: LibroError?
    @State private var notice: String?
    @State private var starting: Task<Void, Never>?
    @State private var showDownloads = false

    private var job: DownloadJob? {
        downloads.jobs.first { candidate in
            candidate.sourceID == provider.id && candidate.sourceBookID == book.bookID &&
                (targetBookID == nil || candidate.bookID == targetBookID) &&
                store.books.contains { $0.id == candidate.bookID && $0.persistentModelID == candidate.libraryRecordID }
        }
    }

    private var target: LibraryBook? {
        if let selected = targetBookID ?? job?.bookID { return store.books.first { $0.id == selected } }
        return store.books.first { $0.sourceID == provider.id && $0.sourceBookID == book.bookID }
    }

    private var onShelf: Bool { onQueued != nil }

    var body: some View {
        if onShelf { content }
        else {
            content.navigationDestination(isPresented: $showDownloads) {
                DownloadsView(store: store, player: player).navigationTitle("Downloads")
            }
        }
    }

    private var content: some View {
        VStack(alignment: .leading, spacing: 8) {
            if let target, !target.canReceiveNewAudio {
                if store.hasAudio(target) {
                    if onShelf {
                        Button("Play", systemImage: "play.fill") { play(target) }.frame(minHeight: 44)
                    } else { Text("This book already has audio.").font(.footnote).foregroundStyle(palette.onSurfaceVariant) }
                } else {
                    Text("Review the saved audio in Library before downloading this edition.").font(.footnote)
                }
            } else if let job, job.state != .ready {
                NavigationLink {
                    DownloadsView(store: store, player: player).navigationTitle("Downloads")
                } label: {
                    Label("View in Downloads", systemImage: "arrow.down.circle").frame(minHeight: 44)
                }
            } else if targetBookID != nil && target == nil {
                Text(LibroError.unavailableTarget.localizedDescription).font(.footnote)
            } else if let target, (target.sourceID == provider.id && target.sourceBookID != book.bookID) || !target.matchesRedownload(book) {
                Text("A different edition is saved to this book.").font(.footnote).foregroundStyle(palette.onSurfaceVariant)
            } else {
                let revision = provider.revision
                actions(revision: revision)
                    .task(id: revision) { await check(revision: revision) }
            }
            if let notice { Text(notice).font(.footnote).foregroundStyle(.red) }
            if !onShelf { booksellerNotes }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .onDisappear { starting?.cancel() }
    }

    @ViewBuilder private func actions(revision: UUID) -> some View {
        if starting != nil {
            ProgressView("Preparing download…")
        } else if checkedRevision != revision {
            ProgressView("Checking library…")
        } else if let checkError {
            Text(checkError.localizedDescription).font(.footnote).foregroundStyle(palette.onSurfaceVariant)
            if !onShelf && (checkError == .expired || checkError == .keychain) { signInLink }
            else { checkButton }
        } else {
            switch access {
            case .signedOut:
                signInLink
                productButton
            case .notOwned:
                Text(LibroError.notOwned.localizedDescription).font(.footnote).foregroundStyle(palette.onSurfaceVariant)
                productButton
                checkButton
            case .ready:
                Button(action: download) {
                    Label("Download M4B", systemImage: "arrow.down.circle")
                        .frame(maxWidth: .infinity, minHeight: 36)
                }
                .listenerProminent()
                .accessibilityIdentifier("libro-download-\(book.bookID)")
            case .files:
                Text("No M4B is available for this edition. Check Files for other formats.")
                    .font(.footnote).foregroundStyle(palette.onSurfaceVariant)
                Button("Open Libro.fm Files", systemImage: "arrow.up.right.square") { open(LibroRecording.libraryURL) }
                    .frame(minHeight: 44)
                checkButton
            case nil: ProgressView("Checking library…")
            }
        }
    }

    private var checkButton: some View {
        Button("Check library", systemImage: "arrow.clockwise") { provider.invalidateLibrary() }
            .frame(minHeight: 44).accessibilityIdentifier("libro-check-library-\(book.bookID)")
    }

    private var signInLink: some View {
        NavigationLink("Sign in to Libro.fm") {
            LibroAccountView(provider: provider, catalog: catalog, store: store)
        }.frame(minHeight: 44)
    }

    @ViewBuilder private var productButton: some View {
        if let url = try? LibroRecording.product(book.bookID) {
            Button(book.price == nil ? "View on Libro.fm" : "Buy on Libro.fm", systemImage: "arrow.up.right.square") {
                open(url)
            }
            .buttonStyle(.bordered).frame(minHeight: 44)
            .accessibilityIdentifier("libro-product-\(book.bookID)")
        }
    }

    @ViewBuilder private var booksellerNotes: some View {
        let notes = provider.recommendations(for: book.bookID)
        if !notes.isEmpty {
            DisclosureGroup("Bookseller recommendations") {
                ForEach(notes, id: \.self) { note in
                    VStack(alignment: .leading, spacing: 4) {
                        Text(verbatim: note.text)
                        Text("\(note.reviewer), \(note.bookshop)").font(.caption).foregroundStyle(palette.onSurfaceVariant)
                    }.frame(maxWidth: .infinity, alignment: .leading).padding(.vertical, 4)
                }
            }.font(.footnote)
        }
    }

    private func check(revision: UUID) async {
        checkedRevision = nil
        notice = nil
        checkError = nil
        access = nil
        do {
            let result = try await provider.check(book)
            guard !Task.isCancelled, revision == provider.revision else { return }
            access = result
        } catch is CancellationError { return }
        catch {
            guard !Task.isCancelled, revision == provider.revision else { return }
            checkError = error as? LibroError ?? .library
        }
        checkedRevision = revision
    }

    private func download() {
        guard starting == nil, access == .ready, checkedRevision == provider.revision else { return }
        notice = nil
        starting = Task { @MainActor in
            defer { starting = nil }
            do {
                _ = try await provider.enqueue(book, targetBookID: targetBookID)
                if let onQueued { onQueued() }
                else { showDownloads = true }
            } catch is CancellationError { }
            catch let error as LibroError {
                switch error {
                case .files: access = .files
                case .notOwned: access = .notOwned
                default: checkError = error
                }
            } catch {
                notice = (error as? DownloadFailure)?.localizedDescription ?? "Couldn’t start this download. Please try again."
            }
        }
    }

    private func open(_ url: URL) {
        notice = nil
        openURL(url) { accepted in
            if !accepted { notice = "Couldn’t open Libro.fm. Check your browser and try again." }
        }
    }

    private func play(_ saved: LibraryBook) {
        do {
            if player.currentBookID != saved.id {
                try player.load(bookID: saved.id, title: saved.title, urls: store.urls(for: saved),
                    trackIndex: saved.trackIndex, positionSeconds: saved.positionSeconds, trackTitles: saved.tracks.map(\.title))
            }
            player.play()
            openPlayer()
        } catch { notice = "Couldn’t play this book. Check the saved files in Library." }
    }
}
