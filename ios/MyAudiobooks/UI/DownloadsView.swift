import SwiftData
import SwiftUI

struct DownloadsView: View {
    @Bindable var store: LibraryStore
    @Bindable var player: PlaybackService
    @Environment(DownloadStore.self) private var downloads
    @Environment(SourceCatalog.self) private var catalog: SourceCatalog?
    @Environment(\.libbyDownloads) private var libbyDownloads
    @Environment(\.audiobookshelfDownloads) private var absDownloads
    @Environment(\.audiobookshelfUploader) private var absUploader
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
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
        let transfers = entries
        let saved = olderBooks(in: transfers)
        List {
            if let message = downloads.errorMessage { Text(message).foregroundStyle(.red).listRowBackground(palette.surface) }
            if transfers.isEmpty && saved.isEmpty && otherQueuesEmpty && downloads.errorMessage == nil {
                Section {
                    VStack(alignment: .leading, spacing: 8) {
                        Text("No Downloads").font(ListenerTypography.serif(22))
                        Text("Choose a recording in Discover to download it here.")
                            .font(.subheadline).foregroundStyle(palette.onSurfaceVariant)
                    }
                }.listRowBackground(palette.surface)
            }
            LibbyDownloadsSection().listRowBackground(palette.surface)
            AudiobookshelfTransfersSection().listRowBackground(palette.surface)
            if let soulseek { SoulseekDownloadsSection(provider: soulseek, store: store).listRowBackground(palette.surface) }
            ForEach(transfers) { entry in
                switch entry {
                case .http(let job):
                    downloadRow(job)
                case .torrent(let job):
                    Section {
                        NavigationLink { NativeTorrentDetailView(id: job.id) } label: {
                            VStack(alignment: .leading, spacing: 6) {
                                Text(job.title).font(ListenerTypography.sans(16, weight: .semibold))
                                Text("Direct torrent · " + torrentLabel(job)).font(.subheadline).foregroundStyle(.secondary)
                            }
                        }
                        if job.state == .ready { playButton(bookID: job.bookID, recordID: job.libraryRecordID) }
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
                        if job.selectedBytes > 0, job.selectedCompletedBytes > 0 {
                            Text("\(torrents.checkingSavedPieceIDs.contains(job.id) ? "Previously verified" : "Verified") \(bytes(job.selectedCompletedBytes)) of \(bytes(job.selectedBytes))")
                                .font(.footnote).monospacedDigit()
                        }
                        if job.state == .downloading {
                            let progress = BookTransferPresentation.nativeProgress(state: job.state, byteProgress: job.progress)
                            progressBar(progress, label: "Selected audio verified")
                            if progress != nil { torrentRemainingTime(id: job.id) }
                        }
                        if let message = job.errorMessage { Text(message).font(ListenerTypography.sans(16)).foregroundStyle(.secondary) }
                    }.listRowBackground(palette.surface)
                    .listeningTerminalAnnouncement(job.listeningTerminalEvent, enabled: announcementsVisible && error == nil && deletingBookID == nil && removingJobID == nil && !showPlayer)
                case .cloud(let draft):
                    Section {
                        NavigationLink { TorBoxTransferDetailView(id: draft.id) } label: {
                            VStack(alignment: .leading, spacing: 6) {
                                Text(draft.title).font(ListenerTypography.sans(16, weight: .semibold))
                                Text("TorBox · " + cloudLabel(draft.state)).font(ListenerTypography.sans(14)).foregroundStyle(.secondary)
                            }
                        }
                        if draft.totalBytes > 0 && draft.cloudDownloadedBytes > 0 { Text("Cloud: \(bytes(draft.cloudDownloadedBytes)) of \(bytes(draft.totalBytes))").font(ListenerTypography.sans(12)).monospacedDigit() }
                        if let message = draft.errorMessage { Text(message).font(ListenerTypography.sans(16)).foregroundStyle(.secondary) }
                    }.listRowBackground(palette.surface)
                    .listeningTerminalAnnouncement(draft.listeningTerminalEvent, enabled: announcementsVisible && error == nil && deletingBookID == nil && removingJobID == nil && !showPlayer)
                }
            }
            Section {
                NavigationLink { ManualAudioDownloadView(library: store, player: player) } label: {
                    Label("Add Audio URL", systemImage: "link")
                }
                Picker("Allowed Networks", selection: Binding(get: { downloads.networkPolicy.mode }, set: { mode in
                    do { try downloads.networkPolicy.setMode(mode) } catch { self.error = error.localizedDescription }
                })) {
                    Text("Any Network").tag(DownloadNetworkMode.any)
                    Text("Unmetered Only").tag(DownloadNetworkMode.unmetered)
                }
                if let reason = downloads.networkPolicy.blockReason { Text(reason).font(.footnote).foregroundStyle(.secondary) }
            } header: {
                Text("Download Settings")
            } footer: {
                Text("Applies to file, Audible, TorBox and direct torrent downloads. If iOS pauses a download in the background, resume it here.")
            }.listRowBackground(palette.surface)
            ForEach(saved) { book in
                VStack(alignment: .leading, spacing: 8) {
                    Label(book.title, systemImage: "checkmark.circle.fill").font(ListenerTypography.sans(14, weight: .semibold))
                    Text("Ready to play").font(ListenerTypography.sans(14)).foregroundStyle(palette.primary)
                    playButton(bookID: book.id, recordID: book.persistentModelID)
                    filesButton(id: book.id, names: book.tracks.map(\.title))
                    Divider().overlay(palette.outlineVariant)
                }.listRowBackground(palette.surface)
            }
        }
            .listenerPage()
            .onAppear { announcementsVisible = true }
            .onDisappear { announcementsVisible = false }
            .onChange(of: showPlayer) { _, value in if value { showPlayer = false; openPlayer() } }
            .confirmationDialog("Delete this book’s downloaded audio?", isPresented: Binding(get: { deletingBookID != nil }, set: { if !$0 { deletingBookID = nil } }), titleVisibility: .visible) {
                Button("Delete Downloaded Audio", role: .destructive) {
                    defer { deletingBookID = nil }
                    guard let id = deletingBookID else { return }
                    do { try BookActionCoordinator.perform(.deleteAudio, bookIDs: [id], library: store, player: player, downloads: downloads, torrents: torrents, cloud: cloud, catalog: catalog) }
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
    private var soulseek: SoulseekProvider? { catalog?.provider("soulseek") as? SoulseekProvider }
    private var otherQueuesEmpty: Bool {
        soulseek?.jobs.isEmpty != false && soulseek?.transferError == nil && soulseek?.transfers?.errorMessage == nil &&
        libbyDownloads?.jobs.isEmpty != false && libbyDownloads?.recoveryError == nil &&
        absDownloads?.visibleJobs.isEmpty != false && absDownloads?.recoveryError == nil && absUploader?.visibleBookID == nil
    }
    private func olderBooks(in entries: [Entry]) -> [LibraryBook] {
        // A failed or replaced request must not hide another recording that actually plays.
        let ready = Set(entries.compactMap(\.readyRecordID))
        let represented = (soulseek?.representedBookIDs ?? [])
            .union(libbyDownloads?.jobs.map(\.bookID) ?? [])
            .union(absDownloads?.visibleJobs.map(\.bookID) ?? [])
        return store.books.filter { !ready.contains($0.persistentModelID) && !represented.contains($0.id) && store.hasAudio($0) }
    }
    private func downloadRow(_ job: DownloadJob) -> some View {
        let target = store.books.first { $0.id == job.bookID && $0.persistentModelID == job.libraryRecordID }
        let playable = job.state == .ready && target.map({ store.hasAudio($0) }) == true
        let blocked = downloads.retryBlockReason(for: job)
        let title = target?.title ?? job.title
        let stage = job.state == .ready && !playable ? "Downloaded audio is missing" : job.stageLabel
        let tracks = playable ? (target?.tracks ?? []) : []
        let names = playable ? tracks.map { $0.originalFilename ?? $0.title } :
            (job.streamFormat == nil && job.streamKind == nil ? job.descriptors.map(\.filename) : [])
        return Section {
            VStack(alignment: .leading, spacing: 12) {
                HStack(alignment: .top, spacing: 8) {
                    VStack(alignment: .leading, spacing: 4) {
                        Text(title).font(.headline).fixedSize(horizontal: false, vertical: true)
                        Text(job.providerName.map { stage.contains($0) ? stage : $0 + " · " + stage } ?? stage)
                            .font(.subheadline).foregroundStyle(palette.onSurfaceVariant)
                        if playable, tracks.allSatisfy({ $0.sizeBytes > 0 }) {
                            Text("\(bytes(DownloadJob.safeByteTotal(tracks.map(\.sizeBytes)))) on device")
                                .font(.footnote).foregroundStyle(palette.onSurfaceVariant)
                        }
                    }.frame(maxWidth: .infinity, alignment: .leading)
                    if playable, let target {
                        playAction(target)
                    } else if job.state.isActive || job.state == .queued {
                        Button("Pause", systemImage: "pause.fill") { downloads.pause(id: job.id) }
                            .labelStyle(.iconOnly).buttonStyle(.bordered).controlSize(.large)
                            .accessibilityLabel("Pause \(title)")
                    } else if blocked == nil && job.state != .ready {
                        Button(job.state == .failed ? "Retry" : "Resume") { Task { await downloads.retry(id: job.id) } }
                            .buttonStyle(.bordered).fixedSize().frame(minHeight: 44)
                            .accessibilityLabel(job.state == .failed ? "Retry \(title)" : "Resume \(title)")
                    }
                    downloadOptions(job, title: title, names: names, playable: playable)
                }
                if job.state.isActive { progressBar(job.progress, label: job.stageLabel) }
                if job.state == .downloading && job.receivedBytes > 0 && scenePhase == .active {
                    TimelineView(.periodic(from: .now, by: 1)) { _ in
                        measurements(job.progressSummary(bytesPerSecond: downloads.measuredBytesPerSecond(id: job.id),
                                                         remainingSeconds: downloads.estimatedRemainingSeconds(id: job.id)))
                    }
                } else {
                    measurements(job.progressSummary())
                }
                if let continuation = downloads.continuationStatus(id: job.id) {
                    Text(continuation.label).font(.caption).foregroundStyle(.secondary)
                }
                if let message = blocked ?? job.errorMessage {
                    Text(message).font(.subheadline).foregroundStyle(job.state == .failed ? Color.red : palette.onSurfaceVariant)
                } else if job.state == .ready && !playable {
                    Text(target == nil ? "This book was removed. You can remove this transfer." : "Open the book in your library and choose Relink Audio to restore its files.")
                        .font(.subheadline).foregroundStyle(palette.onSurfaceVariant)
                }
                if expandedFiles.contains(job.id) { fileList(names) }
            }
            .padding(.vertical, 4)
            .listRowBackground(palette.surface)
        }.listeningTerminalAnnouncement(job.listeningTerminalEvent, enabled: announcementsVisible && error == nil && deletingBookID == nil && removingJobID == nil && !showPlayer)
    }
    private func downloadOptions(_ job: DownloadJob, title: String, names: [String], playable: Bool) -> some View {
        Menu {
            if !names.isEmpty {
                Button(expandedFiles.contains(job.id) ? "Hide Files" : "Show Files (\(names.count))", systemImage: "music.note.list") {
                    toggleFiles(id: job.id)
                }
            }
            if playable {
                Button("Delete Downloaded Audio", systemImage: "trash", role: .destructive) { deletingBookID = job.bookID }
            } else if job.state.isActive || job.state == .queued {
                Button("Cancel Download", systemImage: "xmark.circle", role: .destructive) { downloads.cancel(id: job.id) }
            } else {
                Button("Remove Transfer", systemImage: "trash", role: .destructive) { removingJobID = job.id }
            }
        } label: {
            Image(systemName: "ellipsis").frame(width: 44, height: 44).contentShape(Rectangle())
        }.buttonStyle(.borderless).accessibilityLabel("Download options for \(title)")
    }
    @ViewBuilder private func progressBar(_ progress: Double?, label: String) -> some View {
        if let progress {
            ProgressView(value: progress).progressViewStyle(.linear).tint(palette.primary)
                .animation(reduceMotion ? nil : .easeOut(duration: 0.2), value: progress)
                .accessibilityLabel(label)
        } else {
            ProgressView().progressViewStyle(.linear).tint(palette.primary).accessibilityLabel(label)
        }
    }
    @ViewBuilder private func measurements(_ text: String?) -> some View {
        if let text { Text(text).font(.footnote).monospacedDigit().foregroundStyle(palette.onSurfaceVariant) }
    }
    private func toggleFiles(id: String) {
        if expandedFiles.contains(id) { expandedFiles.remove(id) } else { expandedFiles.insert(id) }
    }
    private func fileList(_ names: [String]) -> some View {
        ForEach(Array(names.enumerated()), id: \.offset) { _, name in
            Text(name).font(.footnote).foregroundStyle(palette.onSurfaceVariant)
        }
    }
    @ViewBuilder private func filesButton(id: String, names: [String]) -> some View {
        if !names.isEmpty {
            Button { toggleFiles(id: id) } label: { Label(expandedFiles.contains(id) ? "Hide Files" : "Show Files (\(names.count))", systemImage: expandedFiles.contains(id) ? "chevron.up" : "chevron.down").font(ListenerTypography.sans(14, weight: .medium)).frame(minHeight: 44) }.buttonStyle(.plain).foregroundStyle(palette.primary)
            if expandedFiles.contains(id) { fileList(names) }
        }
    }
    private enum Entry: Identifiable {
        case http(DownloadJob), torrent(NativeTorrentJob), cloud(TorBoxDraft)
        var id: String {
            switch self { case .http(let j): "http:" + j.id; case .torrent(let j): "torrent:" + j.id; case .cloud(let j): "cloud:" + j.id }
        }
        var readyRecordID: PersistentIdentifier? {
            switch self {
            case .http(let job) where job.state == .ready: return job.libraryRecordID
            case .torrent(let job) where job.state == .ready: return job.libraryRecordID
            default: return nil
            }
        }
        var createdAt: Date {
            switch self { case .http(let j): j.createdAt; case .torrent(let j): j.createdAt; case .cloud(let j): j.createdAt }
        }
    }
    private var entries: [Entry] {
        let http = downloads.jobs.filter { $0.isVisible(in: store) }
        let native = torrents.jobs.filter { $0.state != .ready || torrents.isCurrentTransfer($0) }
        let local = http.map(Entry.http) + native.map(Entry.torrent)
        // Once handed to the local queue, a cloud draft is represented by that one local job.
        let handedOff = Set(downloads.jobs.compactMap(\.acquisitionRequestID))
        // A re-download supersedes an older completed row for the same saved record.
        var represented = Set<PersistentIdentifier>()
        return (local + cloud.drafts.filter { !handedOff.contains($0.id) }.map(Entry.cloud)).sorted {
            $0.createdAt == $1.createdAt ? $0.id < $1.id : $0.createdAt > $1.createdAt
        }.filter { entry in
            guard let recordID = entry.readyRecordID else { return true }
            return represented.insert(recordID).inserted
        }
    }
    private func playAction(_ book: LibraryBook) -> some View {
        Button {
            do {
                try BookTransferPresentation.play(book, store: store, player: player)
                showPlayer = true
            } catch { self.error = error.localizedDescription }
        } label: {
            HStack(spacing: 6) {
                Image(systemName: "play.fill")
                Text("Play")
            }.font(.headline)
        }
        .listenerProminent().controlSize(.large)
        .fixedSize().frame(minHeight: 44).accessibilityLabel("Play \(book.title)")
    }
    @ViewBuilder private func playButton(bookID: String, recordID: PersistentIdentifier) -> some View {
        if let book = store.books.first(where: { $0.id == bookID && $0.persistentModelID == recordID }), store.hasAudio(book) {
            playAction(book)
            Button("Delete Downloaded Audio", systemImage: "trash", role: .destructive) { deletingBookID = book.id }
                .buttonStyle(.plain).font(.subheadline).foregroundStyle(palette.onSurfaceVariant).frame(minHeight: 44)
        } else {
            Text("Saved audio files are missing. Open the book in your library to relink or download them again.")
                .font(.footnote).foregroundStyle(.secondary)
        }
    }
    @ViewBuilder private func torrentRemainingTime(id: String) -> some View {
        if scenePhase == .active {
            TimelineView(.periodic(from: .now, by: 1)) { _ in
                if let seconds = torrents.estimatedRemainingSeconds(id: id) {
                    Text("About " + DownloadRemainingTimeEstimator.durationLabel(seconds: seconds) + " left in this download step")
                        .font(ListenerTypography.sans(12)).foregroundStyle(.secondary)
                }
            }
        }
    }
    private func bytes(_ count: Int64) -> String { ByteCountFormatter.string(fromByteCount: count, countStyle: .file) }
    private func torrentLabel(_ job: NativeTorrentJob) -> String {
        if torrents.checkingSavedPieceIDs.contains(job.id) { return "Checking saved pieces" }
        if job.pauseReason == .waitingForBackground { return "Waiting for background continuation" }
        if job.state == .ready, let book = store.books.first(where: { $0.persistentModelID == job.libraryRecordID }),
           !store.hasAudio(book) { return "Saved audio is missing" }
        if job.state == .downloading && job.downloadedBytes == 0 && job.selectedCompletedBytes == 0 { return "Connecting to peers…" }
        return switch job.state {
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
