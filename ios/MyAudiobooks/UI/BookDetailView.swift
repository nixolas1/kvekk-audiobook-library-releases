import SwiftUI
import UniformTypeIdentifiers

struct BookDetailView: View {
    let book: LibraryBook
    @Bindable var store: LibraryStore
    @Bindable var player: PlaybackService
    @Binding var showPlayer: Bool
    var catalog: SourceCatalog? = nil
    @State private var showTorBox = false
    @State private var changingCover = false
    @State private var choosingLists = false
    @State private var showTorrents = false
    @State private var relink = false
    @State private var comparedOffers: [SourceBook] = []
    @State private var finishingDownload = false
    @State private var showDownloads = false
    @State private var cloudTransferID: String?
    @State private var sourceTorrentJobID: String?
    @Environment(AudibleAccountService.self) private var accounts
    @Environment(\.audiobookshelf) private var abs
    @Environment(\.audiobookshelfProgress) private var progress
    @Environment(\.dismiss) private var dismiss
    @Environment(\.listenerPalette) private var palette
    @Environment(NativeTorrentStore.self) private var torrents
    @Environment(TorBoxAccountService.self) private var torBox
    @Environment(DownloadStore.self) private var downloads
    @Environment(TorBoxTransferStore.self) private var cloud
    @State private var reviewFileDeletion = false
    @State private var removal: BookActionReview?
    var body: some View {
        let playable = store.hasAudio(book)
        let transfer = playable ? nil : currentTransfer
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                VStack(spacing: 24) {
                    BookArtwork(title: book.title, coverURL: validatedCover, sourceID: book.sourceID, bookID: book.id).frame(width: 150, height: 200)
                    BookDetailMetadata(book: book.sourceSeed, catalog: catalog, store: store, player: player, showPlayer: $showPlayer, offers: comparedOffers)
                }.padding(.top, 8).padding(.bottom, 24)
                if playable {
                    SavedBookPlayback(book: book, store: store, player: player, showPlayer: $showPlayer,
                                      catalog: catalog, offers: comparedOffers)
                } else if let transfer {
                    VStack(alignment: .leading, spacing: 8) {
                        if case .torrent(let id) = transfer.route, torrents.shouldOfferManualFinalization(id: id) {
                            Text(transfer.failure == nil ? "Downloaded audio needs to be verified and saved." : transfer.stage).foregroundStyle(.secondary)
                            if let failure = transfer.failure { Text(failure).font(.subheadline).foregroundStyle(.secondary) }
                            Button(finishingDownload ? "Verifying and Saving…" : transfer.failure == nil ? "Finish Download" : "Retry Saving", systemImage: "checkmark.circle") {
                                finishingDownload = true
                                Task {
                                    defer { finishingDownload = false }
                                    do { try await torrents.finalizeLocally(id: id) }
                                    catch { store.errorMessage = error.localizedDescription }
                                }
                            }.listenerProminent().disabled(finishingDownload)
                        } else if case .torrent(let id) = transfer.route, torrents.willAutomaticallyFinalize(id: id) {
                            Label("Preparing to verify and save downloaded audio…", systemImage: "checkmark.circle").foregroundStyle(.secondary)
                        } else {
                            Text(processingStage(for: transfer) ?? transfer.stage).foregroundStyle(.secondary)
                            if let failure = transfer.failure { Text(failure).font(.subheadline).foregroundStyle(.secondary) }
                        }
                        if let progress = transfer.progress { ProgressView(value: progress).accessibilityLabel("Download Progress") }
                        else if transfer.processing { ProgressView().accessibilityLabel(processingStage(for: transfer) ?? transfer.stage) }
                        Button("See Progress", systemImage: "arrow.down.circle") {
                            switch transfer.route {
                            case .http: showDownloads = true
                            case .torrent(let id): sourceTorrentJobID = id
                            case .cloud(let id): cloudTransferID = id
                            }
                        }.buttonStyle(.bordered)
                        if transfer.audioMissing { Button("Relink Audio", systemImage: "link") { relink = true } }
                    }
                } else if abs?.mapping(bookID: book.id) == nil && !book.canReceiveNewAudio {
                    Label("Audio is missing", systemImage: "exclamationmark.circle").foregroundStyle(.secondary)
                }
                AudiobookshelfBookActions(book: book).environment(\.listenerOpenPlayer, { showPlayer = true })
                if store.libraryFinished(book) && playable {
                    Button("Delete Audio Files…", systemImage: "trash") { reviewFileDeletion = true }
                        .font(ListenerTypography.sans(14)).frame(minHeight: 44)
                }
                #if DEBUG
                if AudibleDownloadEstimate.previewMode != nil && !["audible", "audible.owned"].contains(book.sourceID ?? "") {
                    VStack(alignment: .leading, spacing: 4) {
                        Text("Synthetic Audible estimate preview").font(.caption).foregroundStyle(.secondary)
                        AudibleDownloadEstimate(asin: "B012345678", marketID: "us", account: accounts)
                        PortableAudioFormatHelp()
                    }
                }
                #endif
                if let catalog {
                    SourceOffersView(seed: book.sourceSeed, targetBookID: book.id, catalog: catalog, store: store,
                                     displayedDurationSeconds: book.durationSeconds, hasTransfer: transfer != nil,
                                     comparedOffers: $comparedOffers) { savedControls }
                        .environment(\.listenerOpenPlayer, { showPlayer = true })
                } else { savedControls }
                if !playable {
                    DisclosureGroup("Other ways to add audio") {
                        Button("Download with torrent", systemImage: "arrow.down.circle") { showTorrents = true }
                        if torBox.isSignedIn { Button("Add TorBox transfer", systemImage: "cloud") { showTorBox = true } }
                        Button("Relink audio", systemImage: "link") { relink = true }
                    }
                }
                if let catalog {
                    RelatedDiscoveryView(seed: book.sourceSeed, catalog: catalog, store: store, player: player, showPlayer: $showPlayer)
                }
                if !book.summary.isEmpty { CompactBookSummary(text: book.summary) }
                if !book.tracks.isEmpty {
                    VStack(alignment: .leading, spacing: 12) {
                        Text("Files").font(ListenerTypography.serif(22))
                        ForEach(Array(book.tracks.enumerated()), id: \.offset) { index, track in
                            Button {
                                do {
                                    try player.load(bookID: book.id, title: book.title, urls: store.urls(for: book), trackIndex: index, trackTitles: book.tracks.map(\.title))
                                    showPlayer = true
                                } catch { store.errorMessage = error.localizedDescription }
                            } label: {
                                HStack {
                                    Text("\(index + 1)").monospacedDigit().foregroundStyle(palette.onSurfaceVariant).frame(minWidth: 24)
                                    Text(track.title).multilineTextAlignment(.leading)
                                    Spacer()
                                    Text(durationLabel(track.duration)).font(ListenerTypography.sans(12)).foregroundStyle(palette.onSurfaceVariant)
                                }.frame(minHeight: 44).contentShape(Rectangle()).padding(.vertical, 8)
                            }.buttonStyle(.plain).disabled(!store.hasAudio(book))
                            .accessibilityIdentifier("book-file-\(index)")
                            Divider()
                        }
                    }
                }
            }.padding(24)
        }
        .listenerPage().navigationTitle("").navigationBarTitleDisplayMode(.inline)
        .navigationDestination(isPresented: $showDownloads) { DownloadsView(store: store, player: player).navigationTitle("Downloads") }
        .navigationDestination(isPresented: $showTorrents) { NativeTorrentJobsView(book: book) }
        .navigationDestination(isPresented: Binding(get: { sourceTorrentJobID != nil }, set: { if !$0 { sourceTorrentJobID = nil } })) {
            if let sourceTorrentJobID { NativeTorrentDetailView(id: sourceTorrentJobID) }
        }
        .navigationDestination(isPresented: Binding(get: { cloudTransferID != nil }, set: { if !$0 { cloudTransferID = nil } })) {
            if let cloudTransferID { TorBoxTransferDetailView(id: cloudTransferID) }
        }
        .sheet(isPresented: $choosingLists) { LibraryBookListPicker(store: store, bookID: book.id) }
        .sheet(isPresented: $changingCover) { CoverSelectionView(bookID: book.id, store: store) }
        .sheet(isPresented: $showTorBox) { NavigationStack { TorBoxAddDownloadView(book: book) } }
        .fileImporter(isPresented: $relink, allowedContentTypes: [.audio], allowsMultipleSelection: true) { result in
            do {
                let urls = try result.get()
                Task {
                    do {
                        try store.requireCurrent(book)
                        (catalog?.provider("soulseek") as? SoulseekProvider)?.cancelForBook(book.id)
                        torrents.cancelForBook(book.id)
                        downloads.cancelForBook(book.id)
                        for draft in cloud.drafts where draft.bookID == book.id { cloud.cancel(id: draft.id) }
                        if player.currentBookID == book.id { player.checkpointProgress(); player.stop() }
                        await store.importAudio(urls, relinkBookID: book.id)
                    } catch { store.errorMessage = error.localizedDescription }
                }
            } catch { store.errorMessage = error.localizedDescription }
        }
        .sheet(isPresented: $reviewFileDeletion) { NavigationStack { LibraryFileDeletionView(bookID: book.id, library: store).toolbar { ToolbarItem(placement: .cancellationAction) { Button("Close") { reviewFileDeletion = false } } } } }
        .confirmationDialog(removal?.ids.count == 2 ? "Remove both library records for this book?" : "Remove this book from your library?",
                            isPresented: Binding(get: { removal != nil }, set: { if !$0 { removal = nil } }), titleVisibility: .visible) {
            if let review = removal {
                Button("Remove book", role: .destructive) {
                    do {
                        try review.validate(in: store)
                        try BookActionCoordinator.perform(review.action, bookIDs: review.ids, library: store, player: player, downloads: downloads, torrents: torrents, cloud: cloud, catalog: catalog)
                        dismiss()
                    } catch { store.errorMessage = error.localizedDescription }
                    removal = nil
                }
            }
        } message: {
            Text("Saved progress, bookmarks and player events for this book are removed. Audio files and listening activity stay on this device.")
        }
    }
    private func processingStage(for transfer: BookTransferPresentation) -> String? {
        guard case .torrent(let id) = transfer.route else { return nil }
        return torrents.localProcessingStage(id: id)
    }
    @ViewBuilder private var savedControls: some View {
        HStack(alignment: .bottom, spacing: 8) {
            BookSaveAction(book: book.sourceSeed, store: store, saved: book, showsLists: false)
            bookOptions
        }.padding(.trailing, -24)
        BookCompactActions(book: book.sourceSeed, store: store, target: book)
    }
    private var bookOptions: some View {
        Menu {
            Button("Edit lists", systemImage: "text.badge.checkmark") { choosingLists = true }
            Button("Change cover art", systemImage: "photo") { changingCover = true }
            Button(store.libraryFinished(book) ? "Mark as not finished" : "Mark Finished Listening", systemImage: "checkmark.circle") {
                do { try BookActionCoordinator.toggleFinished(book, library: store, player: player, progress: progress) }
                catch { store.errorMessage = error.localizedDescription }
            }
            Button("Delete Audio Files…", systemImage: "trash", role: .destructive) { reviewFileDeletion = true }
                .disabled(!store.hasAudio(book))
            Button("Remove from library", systemImage: "minus.circle", role: .destructive) {
                do { removal = try BookActionReview(.removeLibrary, books: [book], library: store) }
                catch { store.errorMessage = error.localizedDescription }
            }
        } label: {
            Label("Book options", systemImage: "ellipsis").labelStyle(.iconOnly)
                .frame(width: 48, height: 48).contentShape(Rectangle())
        }
    }
    private var currentTransfer: BookTransferPresentation? {
        let http = downloads.jobs.filter { $0.state != .cancelled && $0.bookID == book.id && $0.isVisible(in: store) }.map {
            BookTransferPresentation.Entry(bookID: $0.bookID, recordID: $0.libraryRecordID, createdAt: $0.createdAt, route: .http, stage: $0.stageLabel, progress: $0.progress, ready: $0.state == .ready, failure: $0.state == .failed ? ($0.errorMessage ?? "The download couldn’t be saved. Review its progress for details.") : nil, processing: $0.state.isActive)
        }
        let native = torrents.jobs.filter { $0.bookID == book.id && torrents.isCurrentTransfer($0) }.map {
            let stage: String
            switch $0.state {
            case .metadata: stage = "Loading File List"
            case .choosing: stage = "Choose Audio Files"
            case .downloading: stage = "Downloading from Peers"
            case .checking: stage = "Checking Downloaded Pieces"
            case .saving: stage = "Validating and Saving Audio"
            case .failed: stage = "Torrent Needs Attention"
            default: stage = $0.state.rawValue.capitalized
            }
            return BookTransferPresentation.Entry(bookID: $0.bookID, recordID: $0.libraryRecordID, createdAt: $0.createdAt, route: .torrent($0.id), stage: stage, progress: BookTransferPresentation.nativeProgress(state: $0.state, byteProgress: $0.progress), ready: $0.state == .ready, failure: $0.state == .failed ? ($0.errorMessage ?? "The download couldn’t be saved. Review its progress for details.") : nil, processing: [.checking, .saving].contains($0.state))
        }
        let remote = cloud.drafts.filter { $0.state != .cancelled && $0.bookID == book.id }.map {
            BookTransferPresentation.Entry(bookID: $0.bookID, recordID: $0.libraryRecordID, createdAt: $0.createdAt, route: .cloud($0.id), stage: "TorBox · " + $0.state.rawValue.capitalized, progress: $0.totalBytes > 0 ? min(1, max(0, Double($0.cloudDownloadedBytes) / Double($0.totalBytes))) : nil, ready: false, failure: $0.state == .failed ? ($0.errorMessage ?? "The cloud transfer needs attention.") : nil)
        }
        return BookTransferPresentation.select(bookID: book.id, recordID: book.persistentModelID, hasAudio: false, entries: http + native + remote)
    }
    private var validatedCover: String? {
        guard let raw = store.libraryCoverURL(book), let url = URL(string: raw), url.scheme == "https", let host = url.host else { return nil }
        let owner = book.coverURL == nil ? store.libraryCompanions[book.id] ?? book : book
        let package = catalog?.package(SourceOrder.canonical(owner.sourceID ?? ""))
        let hosts = package?.raw["coverPolicy"].text == "any-https" || package?.isNativeDeclaration == true || owner.sourceID == "audible.owned" ? Set([host]) : package?.hosts ?? []
        return try? SourceURLPolicy.validate(url, hosts: hosts).absoluteString
    }
}
