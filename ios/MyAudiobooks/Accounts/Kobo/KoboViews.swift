import SwiftUI

struct KoboAccountView: View {
    @Environment(\.listenerPalette) private var palette
    let provider: KoboProvider
    let catalog: SourceCatalog
    let store: LibraryStore
    @Environment(PlaybackService.self) private var player
    @State private var selected: SourceBook?
    @State private var showDownloads = false
    @State private var confirmDisconnect = false

    var body: some View {
        ListenerFlow {
            if let code = provider.account.code {
                Section("Connect your account") {
                    Text("Enter this code on Kobo, then return here.")
                    Text(code).font(.title.weight(.semibold)).monospacedDigit().textSelection(.enabled)
                        .privacySensitive().accessibilityLabel(code.map(String.init).joined(separator: " "))
                    Link("Open Kobo in Browser", destination: KoboURL.browser)
                    Button("Check Kobo Connection") { Task { await provider.checkActivation() } }
                        .disabled(provider.signingIn)
                    Button("Get a New Code") { Task { await provider.beginActivation() } }
                        .disabled(provider.signingIn)
                    Button("Cancel", role: .cancel) { provider.cancelActivation() }
                }
            } else if !provider.account.connected {
                Section {
                    Button("Connect Kobo Account") { Task { await provider.beginActivation() } }
                        .disabled(provider.signingIn)
                } footer: {
                    Text("Sign in on Kobo’s website to see supported audiobooks you own.")
                }
            }
            if provider.signingIn && !provider.syncing { ProgressView("Checking Kobo…") }
            if let message = provider.activationMessage {
                Text(message).font(.callout).foregroundStyle(palette.onSurfaceVariant)
            } else if provider.account.storageProblem {
                Text(KoboError.secretStore.localizedDescription).foregroundStyle(palette.onSurfaceVariant)
            }
            if provider.account.connected && provider.account.code == nil {
                Section {
                    if provider.syncing { ProgressView("Syncing Kobo library…") }
                    else { Button("Sync Kobo Library", systemImage: "arrow.clockwise") { Task { await provider.sync() } } }
                    if let message = provider.syncError {
                        Text(message).font(.callout).foregroundStyle(palette.onSurfaceVariant)
                        Button("Reconnect Kobo") { Task { await provider.beginActivation() } }
                            .disabled(provider.signingIn)
                    }
                }
                if provider.syncError == nil {
                    Section("Owned audiobooks") {
                        if provider.lastSync != nil && provider.books.isEmpty {
                            Text("No supported downloads found. Check the rest of your library on Kobo.")
                                .foregroundStyle(palette.onSurfaceVariant)
                        }
                        ForEach(provider.books) { book in
                            HStack(spacing: 12) {
                                Button { selected = book } label: {
                                    KoboRecordingLabel(book: book)
                                }.buttonStyle(.plain)
                                KoboQueueAction(provider: provider, book: book, targetBookID: nil, store: store,
                                                compact: true, showDownloads: $showDownloads)
                            }
                        }
                    }
                }
                Section {
                    Link("Open Library on Kobo", destination: KoboURL.library)
                    Button("Disconnect Kobo", role: .destructive) { confirmDisconnect = true }
                        .foregroundStyle(.red)
                }
            } else if provider.account.storageProblem {
                Button("Remove Saved Sign-In", role: .destructive) { confirmDisconnect = true }
                    .foregroundStyle(.red)
            }
        }
        .navigationTitle("Kobo")
        .navigationBarTitleDisplayMode(.inline)
        .task { await provider.sync(force: false) }
        .navigationDestination(item: $selected) { book in
            SourceDetailView(group: SourceGroup(id: book.id, offers: [book]), catalog: catalog, store: store)
        }
        .navigationDestination(isPresented: $showDownloads) {
            DownloadsView(store: store, player: player).navigationTitle("Downloads")
        }
        .confirmationDialog("Disconnect Kobo?", isPresented: $confirmDisconnect, titleVisibility: .visible) {
            Button("Disconnect", role: .destructive) { provider.disconnect() }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("Kobo downloads will pause. Saved books, downloaded audio and listening progress stay on this device.")
        }
    }
}

private struct KoboRecordingLabel: View {
    @Environment(\.listenerPalette) private var palette
    let book: SourceBook
    var body: some View {
        HStack(alignment: .center, spacing: 12) {
            BookArtwork(title: book.title, coverURL: book.coverURL, sourceID: book.sourceID)
                .frame(width: 44, height: 60)
            VStack(alignment: .leading, spacing: 4) {
                Text(book.title).font(.headline).lineLimit(3)
                Text(book.author).font(.subheadline).foregroundStyle(palette.onSurfaceVariant)
                if let narrator = book.narrator {
                    Text("Narrated by \(narrator)").font(.footnote).foregroundStyle(palette.onSurfaceVariant)
                }
            }.frame(maxWidth: .infinity, alignment: .leading)
        }.frame(minHeight: 64).contentShape(Rectangle())
    }
}

struct KoboOfferView: View {
    @Environment(\.listenerPalette) private var palette
    let provider: KoboProvider
    let book: SourceBook
    let targetBookID: String?
    let catalog: SourceCatalog
    let store: LibraryStore
    @Environment(PlaybackService.self) private var player
    @State private var showDownloads = false

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            if let saved = provider.savedBook(revision: book.bookID, targetBookID: targetBookID), !saved.canReceiveNewAudio {
                Text(store.hasAudio(saved) ? "Audio is on this device" : "Check this book’s existing files in your library.")
                    .font(.subheadline).foregroundStyle(palette.onSurfaceVariant)
                if store.hasAudio(saved), let receipt = provider.copyReceipt(for: book, saved: saved) {
                    KoboCopyAction(provider: provider, owned: book, savedID: saved.id, compact: false)
                        .id(receipt.id)
                }
            } else {
                switch provider.ownership(of: book) {
                case .checking:
                    ProgressView("Checking your Kobo library…")
                case .signedOut:
                    manage("Connect Kobo to Check Ownership")
                    storefront
                case .unavailable:
                    Text("Couldn’t check your Kobo library.").foregroundStyle(palette.onSurfaceVariant)
                    manage("Sync or Reconnect Kobo")
                    storefront
                case .unverified:
                    Text("No verified download for this edition.").foregroundStyle(palette.onSurfaceVariant)
                    storefront
                    manage("Check Kobo Library")
                case .exact(let owned):
                    KoboQueueAction(provider: provider, book: owned, targetBookID: targetBookID,
                                    store: store, compact: false, showDownloads: $showDownloads)
                case .alternatives(let editions):
                    storefront
                    Text("Other editions in your Kobo library").font(.subheadline.weight(.semibold))
                    ForEach(editions) { edition in
                        KoboRecordingLabel(book: edition)
                        KoboQueueAction(provider: provider, book: edition, targetBookID: targetBookID,
                                        store: store, compact: false, showDownloads: $showDownloads)
                    }
                }
            }
        }
        .task(id: book.id) { await provider.sync(force: false) }
        .navigationDestination(isPresented: $showDownloads) {
            DownloadsView(store: store, player: player).navigationTitle("Downloads")
        }
    }

    private func manage(_ title: String) -> some View {
        NavigationLink {
            KoboAccountView(provider: provider, catalog: catalog, store: store)
        } label: {
            Label(title, systemImage: "person.crop.circle").frame(minHeight: 44)
        }
    }

    @ViewBuilder private var storefront: some View {
        if let raw = book.sourceURL, let url = KoboCatalog.productURL(raw), url.lastPathComponent == book.bookID {
            Link(destination: url) { Label("View This Edition on Kobo", systemImage: "arrow.up.right").frame(minHeight: 44) }
        }
    }
}

/// Both the account shelf and recording comparison use the same action. Once
/// queued, the shared Downloads screen owns progress, cancellation and retry.
private struct KoboQueueAction: View {
    let provider: KoboProvider
    let book: SourceBook
    let targetBookID: String?
    let store: LibraryStore
    let compact: Bool
    @Binding var showDownloads: Bool
    @Environment(PlaybackService.self) private var player
    @Environment(\.listenerOpenPlayer) private var openPlayer
    @State private var work: Task<Void, Never>?
    @State private var problem: String?

    var body: some View {
        let saved = provider.savedBook(revision: book.bookID, targetBookID: targetBookID)
        let playable = saved.map { store.hasAudio($0) } ?? false
        let job = provider.job(revision: book.bookID, targetBookID: targetBookID)
        let blocked = !playable && saved?.canReceiveNewAudio == false
        let title = blocked ? "Check Existing Files" : playable ? "Play" : job == nil ? "Download from Kobo" : "View in Downloads"
        let icon = blocked ? "exclamationmark.circle" : playable ? "play.fill" : job == nil ? "arrow.down.circle" : "list.bullet"
        Button {
            if blocked { problem = "Check this book’s existing files in your library before downloading again." }
            else if playable, let saved { play(saved) }
            else if job != nil { showDownloads = true }
            else { start() }
        } label: {
            Group {
                if work != nil { ProgressView() }
                else if compact { Image(systemName: icon).imageScale(.large) }
                else { Label(title, systemImage: icon) }
            }
            .frame(minWidth: 44, minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.borderless)
        .accessibilityLabel((work == nil ? title : "Checking recording") + ", " + book.title)
        .disabled(work != nil)
        .onDisappear { work?.cancel(); work = nil }
        .alert("Kobo", isPresented: Binding(get: { problem != nil }, set: { if !$0 { problem = nil } })) {
            Button("OK", role: .cancel) {}
        } message: { Text(problem ?? "") }
        if playable, let saved, let receipt = provider.copyReceipt(for: book, saved: saved) {
            KoboCopyAction(provider: provider, owned: book, savedID: saved.id, compact: compact)
                .id(receipt.id)
        }
    }

    private func start() {
        guard work == nil else { return }
        work = Task {
            defer { work = nil }
            do {
                try await provider.enqueue(book, targetBookID: targetBookID)
                if !Task.isCancelled { showDownloads = true }
            } catch is CancellationError {}
            catch let error as DownloadFailure { problem = error.localizedDescription }
            catch let error as LibraryError { problem = error.localizedDescription }
            catch { problem = KoboError.message(error) }
        }
    }

    private func play(_ saved: LibraryBook) {
        do {
            try player.load(bookID: saved.id, title: saved.title, urls: store.urls(for: saved),
                            trackIndex: saved.trackIndex, positionSeconds: saved.positionSeconds,
                            trackTitles: saved.tracks.map(\.title))
            player.play()
            openPlayer()
        } catch { problem = "Couldn’t open this audio. Check the files in your library." }
    }
}

/// Only the Files picker receives the staged folder. Closing it or leaving
/// the recording drops the draft without changing the library or its queue.
private struct KoboCopyAction: View {
    let provider: KoboProvider
    let owned: SourceBook
    let savedID: String
    let compact: Bool
    @State private var preparing = false
    @State private var presenting = false
    @State private var draft: KoboCopyDraft?
    @State private var progress = ""
    @State private var message: String?

    var body: some View {
        VStack(spacing: 4) {
            if preparing {
                Button("Cancel Copy", systemImage: "xmark.circle") { preparing = false }
                    .accessibilityValue(progress)
                if !compact { ProgressView(progress) }
            } else {
                Button {
                    progress = "Checking local audio…"
                    preparing = true
                } label: {
                    if compact { Image(systemName: "square.and.arrow.up").imageScale(.large) }
                    else { Label("Save a Copy to Files", systemImage: "square.and.arrow.up") }
                }
                .accessibilityLabel("Save a Copy to Files, " + owned.title)
                .disabled(presenting)
            }
        }
        .frame(minWidth: 44, minHeight: 44)
        .buttonStyle(.borderless)
        .task(id: preparing) {
            guard preparing else { return }
            defer { if !Task.isCancelled { preparing = false } }
            do {
                let request = try provider.localCopy(for: owned, savedID: savedID)
                let copy = try await request.prepare { index, count in
                    progress = "Preparing file \(index) of \(count)…"
                }
                guard !Task.isCancelled, preparing,
                      (try? provider.localCopy(for: owned, savedID: savedID)) == request else {
                    copy.discard()
                    if !Task.isCancelled && preparing { message = KoboCopyError.unavailable.localizedDescription }
                    return
                }
                draft = copy
                presenting = true
            } catch is CancellationError {
                return
            } catch {
                if !Task.isCancelled { message = (error as? KoboCopyError ?? .storage).localizedDescription }
            }
        }
        .sheet(isPresented: $presenting, onDismiss: discard) {
            if let draft {
                FilesCopyPicker(file: draft.folder) { saved in
                    presenting = false
                    if saved { message = "A copy of the numbered audio files was saved in Files. Your library is unchanged." }
                }
            }
        }
        .alert("Kobo Audio", isPresented: Binding(get: { message != nil }, set: { if !$0 { message = nil } })) {
            Button("OK", role: .cancel) {}
        } message: { Text(message ?? "") }
        .onDisappear { if !presenting { discard() } }
    }

    private func discard() {
        draft?.discard()
        draft = nil
    }
}
