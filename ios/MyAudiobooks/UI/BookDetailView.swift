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
    @State private var showTorrents = false
    @State private var relink = false
    @State private var requestingDownload = false
    @State private var finishingDownload = false
    @State private var showDownloads = false
    @State private var cloudTransferID: String?
    @State private var sourceTorrentJobID: String?
    @Environment(AudibleAccountService.self) private var accounts
    @Environment(\.dismiss) private var dismiss
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(\.listenerPalette) private var palette
    @Environment(NativeTorrentStore.self) private var torrents
    @Environment(TorBoxAccountService.self) private var torBox
    @Environment(DownloadStore.self) private var downloads
    @Environment(TorBoxTransferStore.self) private var cloud
    @State private var reviewFileDeletion = false
    @State private var removal: Removal?
    enum Removal: String, Identifiable {
        case audio, record
        var id: String { rawValue }
    }
    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                VStack(spacing: 24) {
                    BookArtwork(title: book.title, coverURL: validatedCover, sourceID: book.sourceID, bookID: book.id).frame(width: 150, height: 200)
                    BookDetailMetadata(book: book.sourceSeed, catalog: catalog, store: store, player: player, showPlayer: $showPlayer)
                }.padding(.top, 8).padding(.bottom, 24)
                if store.hasAudio(book) {
                    Button {
                        do {
                            if player.currentBookID != book.id {
                                try player.load(bookID: book.id, title: book.title, urls: store.urls(for: book),
                                                trackIndex: book.trackIndex, positionSeconds: book.positionSeconds, trackTitles: book.tracks.map(\.title))
                            }
                            if book.finished { player.seek(trackIndex: 0, positionSeconds: 0) }
                            player.play(); showPlayer = true
                        } catch { store.errorMessage = error.localizedDescription }
                    } label: { Label(book.finished ? "Listen again" : book.positionSeconds > 0 || book.trackIndex > 0 ? "Continue listening" : "Play", systemImage: "play.fill").frame(maxWidth: .infinity).padding(.vertical, 6) }
                    .buttonStyle(.borderedProminent).foregroundStyle(palette.onPrimary)
                } else {
                    if let transfer = currentTransfer {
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
                                }.buttonStyle(.borderedProminent).foregroundStyle(palette.onPrimary).disabled(finishingDownload)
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
                    } else {
                        Label(book.tracks.isEmpty ? "Find audio from your sources below" : "Audio is missing", systemImage: book.tracks.isEmpty ? "headphones" : "exclamationmark.circle").foregroundStyle(.secondary)
                    }
                    DisclosureGroup("Other ways to add audio") {
                        Button("Download with torrent", systemImage: "arrow.down.circle") { showTorrents = true }
                        if torBox.isSignedIn { Button("Add TorBox transfer", systemImage: "cloud") { showTorBox = true } }
                        Button("Relink audio", systemImage: "link") { relink = true }
                    }
                }

                if book.finished && store.hasAudio(book) { Button("Delete Audio Files…", systemImage: "trash") { reviewFileDeletion = true }.font(ListenerTypography.sans(14)) }

                if book.sourceID == "audible.owned" || (book.sourceID == "audible" && accounts.isSignedIn && book.sourceMarketplace == accounts.market.id && accounts.library.contains(where: { $0.id == book.sourceBookID })) {
                    VStack(spacing: 8) {
                    Button { requestAudibleDownload(alternate: false) } label: {
                        Label(requestingDownload ? "Checking download…" : "Download from Audible", systemImage: "arrow.down.circle")
                            .frame(maxWidth: .infinity, minHeight: 48).contentShape(Rectangle())
                    }.buttonStyle(.borderedProminent).disabled(requestingDownload)
                    Button { requestAudibleDownload(alternate: true) } label: {
                        Text("Try alternate download").frame(maxWidth: .infinity, minHeight: 48).contentShape(Rectangle())
                    }.disabled(requestingDownload)
                    if let asin = book.sourceBookID,
                       let market = book.sourceMarketplace ?? (accounts.library.contains(where: { $0.id == asin }) ? accounts.market.id : nil) {
                        AudibleDownloadEstimate(asin: asin, marketID: market, account: accounts)
                    } else { Text("Download size unavailable").font(.caption).foregroundStyle(.secondary) }
                    PortableAudioFormatHelp()
                    }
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
                HStack(spacing: 8) {
                    BookSaveAction(book: book.sourceSeed, store: store, saved: book)
                    bookOptions
                }
                BookCompactActions(book: book.sourceSeed, store: store, target: book)
                if catalog == nil {
                    if let narrator = book.narrator { LabeledContent("Narrator", value: narrator) }
                    if let series = book.series { LabeledContent("Series", value: series) }
                }
                if let catalog {
                    SourceOffersView(seed: book.sourceSeed, targetBookID: book.id, catalog: catalog, store: store, displayedDurationSeconds: book.durationSeconds)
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
                                    Text("\(index + 1)").monospacedDigit().foregroundStyle(.secondary).frame(minWidth: 24)
                                    Text(track.title).multilineTextAlignment(.leading)
                                    Spacer()
                                    Text(durationLabel(track.duration)).font(ListenerTypography.sans(12)).foregroundStyle(.secondary)
                                }.frame(minHeight: 44).contentShape(Rectangle()).padding(.vertical, 8)
                            }.buttonStyle(.plain).disabled(!store.hasAudio(book))
                            Divider()
                        }
                    }
                }
            }.padding(20)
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
        .sheet(isPresented: $changingCover) { CoverSelectionView(bookID: book.id, store: store) }
        .sheet(isPresented: $showTorBox) { NavigationStack { TorBoxAddDownloadView(book: book) } }
        .fileImporter(isPresented: $relink, allowedContentTypes: [.audio], allowsMultipleSelection: true) { result in
            do {
                let urls = try result.get()
                torrents.cancelForBook(book.id)
                downloads.cancelForBook(book.id)
                for draft in cloud.drafts where draft.bookID == book.id { cloud.cancel(id: draft.id) }
                if player.currentBookID == book.id { player.checkpointProgress(); player.stop() }
                Task { await store.importAudio(urls, relinkBookID: book.id) }
            } catch { store.errorMessage = error.localizedDescription }
        }
        .sheet(isPresented: $reviewFileDeletion) { NavigationStack { LibraryFileDeletionView(bookID: book.id, library: store).toolbar { ToolbarItem(placement: .cancellationAction) { Button("Close") { reviewFileDeletion = false } } } } }
        .confirmationDialog(removal == .audio ? "Delete this app’s audio copy?" : "Remove this book from your library?",
                            isPresented: Binding(get: { removal != nil }, set: { if !$0 { removal = nil } }), titleVisibility: .visible) {
            Button(removal == .audio ? "Delete audio" : "Remove book", role: .destructive) {
                let audio = removal == .audio
                do {
                    try BookActionCoordinator.perform(audio ? .deleteAudio : .removeLibrary, bookIDs: [book.id], library: store, player: player, downloads: downloads, torrents: torrents, cloud: cloud)
                    if !audio { dismiss() }
                } catch { store.errorMessage = error.localizedDescription }
                removal = nil
            }
        } message: {
            Text(removal == .audio ? "Your book and listening position stay in the library. Your original files are kept." : "Audio files are kept. This book’s saved listening position is removed.")
        }
    }
    private func processingStage(for transfer: BookTransferPresentation) -> String? {
        guard case .torrent(let id) = transfer.route else { return nil }
        return torrents.localProcessingStage(id: id)
    }
    private var bookOptions: some View {
            Menu("Book options", systemImage: "ellipsis") {
                Button("Change cover art", systemImage: "photo") { changingCover = true }
                Button(book.finished ? "Mark Listening Unfinished" : "Mark Finished Listening", systemImage: "checkmark.circle") {
                    if !book.finished && player.currentBookID == book.id { player.pause() }
                    store.setFinished(book, !book.finished)
                }
                Button("Delete Audio Files…", systemImage: "trash", role: .destructive) { reviewFileDeletion = true }
                    .disabled(!store.hasAudio(book))
                Button("Remove from library", systemImage: "minus.circle", role: .destructive) { removal = .record }
            }.labelStyle(.iconOnly).frame(width: 48, height: 48)
    }
    private var currentTransfer: BookTransferPresentation? {
        let http = downloads.jobs.filter { $0.state != .cancelled }.map {
            BookTransferPresentation.Entry(bookID: $0.bookID, recordID: $0.libraryRecordID, createdAt: $0.createdAt, route: .http, stage: $0.stageLabel, progress: $0.progress, ready: $0.state == .ready, failure: $0.state == .failed ? ($0.errorMessage ?? "The download couldn’t be saved. Review its progress for details.") : nil)
        }
        let native = torrents.jobs.filter { $0.state != .cancelled }.map {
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
        let remote = cloud.drafts.filter { $0.state != .cancelled }.map {
            BookTransferPresentation.Entry(bookID: $0.bookID, recordID: $0.libraryRecordID, createdAt: $0.createdAt, route: .cloud($0.id), stage: "TorBox · " + $0.state.rawValue.capitalized, progress: $0.totalBytes > 0 ? min(1, max(0, Double($0.cloudDownloadedBytes) / Double($0.totalBytes))) : nil, ready: false, failure: $0.state == .failed ? ($0.errorMessage ?? "The cloud transfer needs attention.") : nil)
        }
        return BookTransferPresentation.select(bookID: book.id, recordID: book.persistentModelID, hasAudio: false, entries: http + native + remote)
    }
    private var validatedCover: String? {
        guard let raw = book.coverURL, let url = URL(string: raw), url.scheme == "https", let host = url.host else { return nil }
        let package = catalog?.package(book.sourceID ?? "")
        let hosts = package?.raw["coverPolicy"].text == "any-https" || book.sourceID == "audible.owned" ? Set([host]) : package?.hosts ?? []
        return try? SourceURLPolicy.validate(url, hosts: hosts).absoluteString
    }
    @MainActor private func requestSourceTorrent(_ catalog: SourceCatalog) {
        guard let sourceID = book.sourceID, let bookID = book.sourceBookID else { return }
        requestingDownload = true
        Task {
            defer { requestingDownload = false }
            do {
                let seed = SourceBook(sourceID: sourceID, bookID: bookID, title: book.title, author: book.author,
                    summary: book.summary, coverURL: book.coverURL, series: book.series, narrator: book.narrator,
                    releaseDate: book.releaseDate, durationSeconds: book.durationSeconds, sizeBytes: book.recordingSizeBytes,
                    price: nil, availability: nil, tags: [])
                guard case .torrent(let acquisition) = try await catalog.resolve(seed) else { throw SourceError.invalid("This recording does not offer a torrent download.") }
                sourceTorrentJobID = try await SourceTorrentAcquisitionAdapter.start(acquisition: acquisition, book: seed, store: store, torrents: torrents, allowLocalTorrentFixture: SourceFixturePolicy.localTorrentAllowed)
            } catch { store.errorMessage = error.localizedDescription }
        }
    }

    @MainActor private func requestAudibleDownload(alternate: Bool) {
        requestingDownload = true
        Task { @MainActor in
            defer { requestingDownload = false }
            do {
                try downloads.networkPolicy.requireTransferAllowed()
                let plan = try await AudibleDownloadAdapter.plan(book: book, store: store, account: accounts, alternate: alternate)
                try downloads.networkPolicy.requireTransferAllowed()
                if player.currentBookID == book.id { player.checkpointProgress(); player.stop() }
                _ = try downloads.enqueue(bookID: book.id, title: book.title, files: plan.files, allowedHosts: plan.allowedHosts)
                showDownloads = true
            } catch { store.errorMessage = error.localizedDescription }
        }
    }

}

private struct LibraryRecordingSearch: View {
    let book: LibraryBook
    @State private var session: SourceCatalog
    @State private var query: String
    @Bindable var store: LibraryStore
    @Bindable var player: PlaybackService
    @Binding var showPlayer: Bool
    init(book: LibraryBook, catalog: SourceCatalog, store: LibraryStore, player: PlaybackService, showPlayer: Binding<Bool>) {
        self.book = book; self.store = store; self.player = player; self._showPlayer = showPlayer
        self._session = State(initialValue: catalog.makeSession()); self._query = State(initialValue: book.title)
    }
    var body: some View {
        CatalogSearchView(catalog: session, store: store, player: player, showPlayer: $showPlayer, query: $query)
            .task { session.search(query) }
    }
}
