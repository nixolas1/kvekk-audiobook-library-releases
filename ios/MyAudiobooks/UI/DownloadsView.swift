import SwiftUI

struct DownloadsView: View {
    @Bindable var store: LibraryStore
    @Bindable var player: PlaybackService
    @Environment(DownloadStore.self) private var downloads
    @Environment(NativeTorrentStore.self) private var torrents
    @Environment(TorBoxTransferStore.self) private var cloud
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.listenerOpenPlayer) private var openPlayer
    @Environment(\.listenerPalette) private var palette
    @State private var showPlayer = false
    @State private var announcementsVisible = false
    @State private var expandedFiles: Set<String> = []
    @State private var error: String?
    @State private var deletingBookID: String?
    @State private var removingJobID: String?
    var body: some View {
        List {
            Section { Text("iOS may allow a started download to continue in the background. If paused, resume here; completed downloads are kept.").font(.footnote).foregroundStyle(.secondary) }
            Section { NavigationLink { ManualAudioDownloadView(library: store, player: player) } label: { Label("Add Audio URL", systemImage: "link") } }
            Section("Download Network") {
                Picker("Allowed Networks", selection: Binding(get: { downloads.networkPolicy.mode }, set: { mode in
                    do { try downloads.networkPolicy.setMode(mode) } catch { self.error = error.localizedDescription }
                })) {
                    Text("Any Network").tag(DownloadNetworkMode.any)
                    Text("Unmetered Only").tag(DownloadNetworkMode.unmetered)
                }
                Text("Applies to file, Audible, TorBox and direct torrent downloads.").font(.footnote).foregroundStyle(.secondary)
                if let reason = downloads.networkPolicy.blockReason { Text(reason).font(.footnote).foregroundStyle(.secondary) }
            }
            if entries.isEmpty && olderBooks.isEmpty {
                Text("No Downloads").font(ListenerTypography.serif(22))
                Text("Choose a book in Discover. Its download and playback will appear here.").font(ListenerTypography.sans(14)).foregroundStyle(palette.onSurfaceVariant)
            }
            ForEach(entries) { entry in
                switch entry {
                case .http(let job):
                Section {
                    HStack(spacing: 12) { Image(systemName: job.state == .ready ? "checkmark.circle.fill" : "arrow.down").foregroundStyle(palette.primary); Text(job.title).font(ListenerTypography.sans(14, weight: .semibold)); Spacer() }
                    Text(job.acquisitionProvider == "torbox" ? "TorBox · " + job.stageLabel : job.stageLabel).font(ListenerTypography.sans(14)).foregroundStyle(palette.primary)
                    if job.state == .ready { playButton(bookID: job.bookID) }
                    if job.streamFormat == nil { filesButton(id: job.id, names: job.descriptors.map(\.filename)) }
                    else if job.state == .ready { Text("1 saved audio file").font(ListenerTypography.sans(12)) }
                    else { Text("\(job.completedFiles) of \(job.fileCount) stream parts").font(ListenerTypography.sans(12)) }
                    if let continuation = downloads.continuationStatus(id: job.id) { Text(continuation.label).font(ListenerTypography.sans(12)).foregroundStyle(.secondary) }
                    if (job.streamKind == nil && job.streamFormat == nil) || job.state == .ready { Text("\(job.completedFiles) of \(job.fileCount) files · \(ByteCountFormatter.string(fromByteCount: job.downloadedBytes, countStyle: .file))").font(ListenerTypography.sans(12)).monospacedDigit() }
                    if job.streamKind != nil && [.downloading, .preparing].contains(job.state) { if let progress = job.preparationProgress { ProgressView("Offline Audio Preparation", value: progress).accessibilityValue("\(Int(progress * 100)) percent") } }
                    if job.state == .downloading && job.streamKind == nil { if let progress = job.progress { Text("Current \(job.streamFormat == nil ? "file" : "part"): \(Int(progress * 100))%").font(ListenerTypography.sans(12)).monospacedDigit(); ProgressView(job.streamFormat == nil ? "Current File" : "Current Stream Part", value: progress).accessibilityValue("\(Int(progress * 100)) percent") } else { ProgressView("Receiving Audio") } }
                    if job.state == .downloading { remainingTime(id: job.id, torrent: false) }
                    if let message = job.errorMessage { Text(message).font(ListenerTypography.sans(16)).foregroundStyle(.secondary) }
                    if job.state.isActive || job.state == .queued { Button("Pause") { downloads.pause(id: job.id) }; Button("Cancel", role: .destructive) { downloads.cancel(id: job.id) } }
                    else if [.paused, .failed, .cancelled].contains(job.state) { Button(job.state == .failed ? "Try Again" : "Resume") { Task { await downloads.retry(id: job.id) } } }
                    Divider().overlay(palette.outlineVariant)
                    if !job.state.isActive && job.state != .ready { Button("Remove Transfer", role: .destructive) { removingJobID = job.id }.frame(minHeight: 44) }
                }.listeningTerminalAnnouncement(job.listeningTerminalEvent, enabled: announcementsVisible && error == nil && deletingBookID == nil && removingJobID == nil && !showPlayer)
                case .torrent(let job):
                    Section {
                        NavigationLink { NativeTorrentDetailView(id: job.id) } label: {
                            VStack(alignment: .leading, spacing: 6) {
                                Text(job.title).font(ListenerTypography.sans(16, weight: .semibold))
                                Text("Direct torrent · " + (torrents.checkingSavedPieceIDs.contains(job.id) ? "Checking saved pieces" : job.pauseReason == .waitingForBackground ? "Waiting for background continuation" : torrentLabel(job.state))).font(ListenerTypography.sans(14)).foregroundStyle(.secondary)
                            }
                        }
                        if job.state == .ready { playButton(bookID: job.bookID) }
                        if let metadata = job.metadata {
                            let selected = metadata.files.filter { job.selectedIndices.contains($0.index) }
                            if selected.count > 3 {
                                DisclosureGroup("Selected files (\(selected.count))") {
                                    ForEach(selected, id: \.index) { file in Text(file.path).font(ListenerTypography.sans(12)).lineLimit(2) }
                                }
                            } else {
                                ForEach(selected, id: \.index) { file in Text(file.path).font(ListenerTypography.sans(12)).foregroundStyle(.secondary).lineLimit(2) }
                            }
                        }
                        if job.selectedBytes > 0 {
                            Text("\(torrents.checkingSavedPieceIDs.contains(job.id) ? "Previously verified" : "Verified") \(bytes(job.selectedCompletedBytes)) of \(bytes(job.selectedBytes))").font(ListenerTypography.sans(12)).monospacedDigit()
                            if let progress = job.progress { Text("\(torrents.checkingSavedPieceIDs.contains(job.id) ? "Previously verified selected audio" : "Selected audio verified"): \(Int(progress * 100))%").font(ListenerTypography.sans(12)).monospacedDigit(); ProgressView(torrents.checkingSavedPieceIDs.contains(job.id) ? "Previously Verified Selected Audio" : "Selected Audio Verified", value: progress).accessibilityValue("\(Int(progress * 100)) percent") }
                        }
                        if job.state == .downloading { remainingTime(id: job.id, torrent: true) }
                        if let message = job.errorMessage { Text(message).font(ListenerTypography.sans(16)).foregroundStyle(.secondary) }
                        }.listeningTerminalAnnouncement(job.listeningTerminalEvent, enabled: announcementsVisible && error == nil && deletingBookID == nil && removingJobID == nil && !showPlayer)
                case .cloud(let draft):
                    Section {
                        NavigationLink { TorBoxTransferDetailView(id: draft.id) } label: {
                            VStack(alignment: .leading, spacing: 6) {
                                Text(draft.title).font(ListenerTypography.sans(16, weight: .semibold))
                                Text("TorBox · " + cloudLabel(draft.state)).font(ListenerTypography.sans(14)).foregroundStyle(.secondary)
                            }
                        }
                        if draft.totalBytes > 0 { Text("Cloud: \(bytes(draft.cloudDownloadedBytes)) of \(bytes(draft.totalBytes))").font(ListenerTypography.sans(12)).monospacedDigit() }
                        if let message = draft.errorMessage { Text(message).font(ListenerTypography.sans(16)).foregroundStyle(.secondary) }
                    }.listeningTerminalAnnouncement(draft.listeningTerminalEvent, enabled: announcementsVisible && error == nil && deletingBookID == nil && removingJobID == nil && !showPlayer)
                }
            }
            ForEach(olderBooks) { book in
                VStack(alignment: .leading, spacing: 8) {
                    Label(book.title, systemImage: "checkmark.circle.fill").font(ListenerTypography.sans(14, weight: .semibold))
                    Text("Ready to play").font(ListenerTypography.sans(14)).foregroundStyle(palette.primary)
                    playButton(bookID: book.id)
                    filesButton(id: book.id, names: book.tracks.map(\.title))
                    Divider().overlay(palette.outlineVariant)
                }
            }
            if let message = downloads.errorMessage { Text(message).foregroundStyle(.red) }
        }
            .onAppear { announcementsVisible = true }
            .onDisappear { announcementsVisible = false }
            .onChange(of: showPlayer) { _, value in if value { showPlayer = false; openPlayer() } }
            .confirmationDialog("Delete this book’s downloaded audio?", isPresented: Binding(get: { deletingBookID != nil }, set: { if !$0 { deletingBookID = nil } }), titleVisibility: .visible) {
                Button("Delete Downloaded Audio", role: .destructive) {
                    defer { deletingBookID = nil }
                    guard let id = deletingBookID else { return }
                    do { try BookActionCoordinator.perform(.deleteAudio, bookIDs: [id], library: store, player: player, downloads: downloads, torrents: torrents, cloud: cloud) }
                    catch { self.error = error.localizedDescription }
                }
                Button("Cancel", role: .cancel) { deletingBookID = nil }
            } message: { Text("Keep the saved book, listening progress and imported originals. Pending transfers for this book will be cancelled.") }
            .confirmationDialog("Remove Transfer?", isPresented: Binding(get: { removingJobID != nil }, set: { if !$0 { removingJobID = nil } }), titleVisibility: .visible) {
                Button("Remove Transfer", role: .destructive) { if let id = removingJobID { do { try downloads.delete(id: id) } catch { self.error = error.localizedDescription } }; removingJobID = nil }
                Button("Cancel", role: .cancel) { removingJobID = nil }
            } message: { Text("Partial download files will be deleted. Saved library audio and imported originals are kept.") }
            .alert("Download Couldn’t Finish", isPresented: Binding(get: { error != nil }, set: { if !$0 { error = nil } })) { Button("OK") { error = nil } } message: { Text(error ?? "") }
    }
    private var olderBooks: [LibraryBook] {
        let represented = Set(downloads.jobs.map(\.bookID) + torrents.jobs.map(\.bookID))
        return store.books.filter { store.hasAudio($0) && !represented.contains($0.id) }
    }
    @ViewBuilder private func filesButton(id: String, names: [String]) -> some View {
        if !names.isEmpty {
            Button { if expandedFiles.contains(id) { expandedFiles.remove(id) } else { expandedFiles.insert(id) } } label: { Label(expandedFiles.contains(id) ? "Hide Files" : "Show Files (\(names.count))", systemImage: expandedFiles.contains(id) ? "chevron.up" : "chevron.down").font(ListenerTypography.sans(14, weight: .medium)).frame(minHeight: 44) }.buttonStyle(.plain).foregroundStyle(palette.primary)
            if expandedFiles.contains(id) { ForEach(Array(names.enumerated()), id: \.offset) { _, name in Text(name).font(ListenerTypography.sans(12)).foregroundStyle(palette.onSurfaceVariant) } }
        }
    }
    private enum Entry: Identifiable {
        case http(DownloadJob), torrent(NativeTorrentJob), cloud(TorBoxDraft)
        var id: String {
            switch self { case .http(let j): "http:" + j.id; case .torrent(let j): "torrent:" + j.id; case .cloud(let j): "cloud:" + j.id }
        }
        var createdAt: Date {
            switch self { case .http(let j): j.createdAt; case .torrent(let j): j.createdAt; case .cloud(let j): j.createdAt }
        }
    }
    private var entries: [Entry] {
        let local = downloads.jobs.map(Entry.http) + torrents.jobs.map(Entry.torrent)
        // Once handed to the local queue, a cloud draft is represented by that one local job.
        let handedOff = Set(downloads.jobs.compactMap(\.acquisitionRequestID))
        return (local + cloud.drafts.filter { !handedOff.contains($0.id) }.map(Entry.cloud)).sorted {
            $0.createdAt == $1.createdAt ? $0.id < $1.id : $0.createdAt > $1.createdAt
        }
    }
    @ViewBuilder private func playButton(bookID: String) -> some View {
        if let book = store.books.first(where: { $0.id == bookID }), store.hasAudio(book) {
            Button("Play", systemImage: "play.fill") {
                do {
                    try player.load(bookID: book.id, title: book.title, urls: store.urls(for: book), trackIndex: book.trackIndex, positionSeconds: book.positionSeconds, trackTitles: book.tracks.map(\.title))
                    player.play(); showPlayer = true
                } catch { self.error = error.localizedDescription }
            }
            .buttonStyle(.borderedProminent).foregroundStyle(palette.onPrimary)
            Button("Delete Downloaded Audio", systemImage: "trash") { deletingBookID = book.id }.buttonStyle(.plain).foregroundStyle(palette.primary).frame(minHeight: 44)
        } else {
            Text("Saved audio files are missing. Open the book in your library to relink or download them again.")
                .font(.footnote).foregroundStyle(.secondary)
        }
    }
    @ViewBuilder private func remainingTime(id: String, torrent: Bool) -> some View {
        if scenePhase == .active {
            TimelineView(.periodic(from: .now, by: 1)) { _ in
                if let seconds = torrent ? torrents.estimatedRemainingSeconds(id: id) : downloads.estimatedRemainingSeconds(id: id) {
                    Text("About " + DownloadRemainingTimeEstimator.durationLabel(seconds: seconds) + " left in this download step")
                        .font(ListenerTypography.sans(12)).foregroundStyle(.secondary)
                }
            }
        }
    }
    private func bytes(_ count: Int64) -> String { ByteCountFormatter.string(fromByteCount: count, countStyle: .file) }
    private func torrentLabel(_ state: NativeTorrentState) -> String {
        switch state {
        case .metadata: "Loading file list"
        case .choosing: "Choose audio files"
        case .queued: "Queued"
        case .downloading: "Downloading from peers"
        case .checking: "Checking downloaded pieces"
        case .saving: "Validating and saving audio"
        case .paused: "Paused"
        case .failed: "Needs attention"
        case .cancelled: "Cancelled"
        case .ready: "Ready to play"
        }
    }
    private func cloudLabel(_ state: TorBoxDraftState) -> String {
        switch state {
        case .creating: "Adding to cloud"
        case .waiting: "Preparing in cloud"
        case .choosing: "Choose audio files"
        case .failed: "Needs attention"
        case .cancelled: "Cancelled locally"
        case .queued: "Waiting for local transfer"
        }
    }

}
