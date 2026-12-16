import SwiftUI

struct NativeTorrentJobsView: View {
    @Environment(\.listenerPalette) private var palette
    var book: LibraryBook? = nil
    @Environment(NativeTorrentStore.self) private var torrents
    @State private var adding = false
    @State private var message: String?
    var body: some View {
        ListenerFlow {
            Section {
                Text("Download directly from torrent peers. First load the file list, then choose the audio to save on this phone.").foregroundStyle(palette.onSurfaceVariant)
                Text("iOS may allow a transfer to continue in the background. Otherwise it pauses; Resume rechecks saved pieces and continues.").font(ListenerTypography.sans(12)).foregroundStyle(palette.onSurfaceVariant)
            }
            Section("Torrent network") {
                Picker("Allowed networks", selection: Binding(get: { torrents.networkPolicy.mode }, set: { mode in
                    do { try torrents.networkPolicy.setMode(mode) }
                    catch { message = error.localizedDescription }
                })) {
                    Text("Any network").tag(DownloadNetworkMode.any)
                    Text("Unmetered only").tag(DownloadNetworkMode.unmetered)
                }.accessibilityIdentifier("native-torrent-network")
                Text("Applies to direct torrent downloads.").font(ListenerTypography.sans(12)).foregroundStyle(palette.onSurfaceVariant)
                if let reason = torrents.networkPolicy.blockReason { Text(reason).font(ListenerTypography.sans(12)).foregroundStyle(palette.onSurfaceVariant) }
            }
            if visibleJobs.isEmpty {
                ContentUnavailableView {
                    Label("No torrent downloads", systemImage: "arrow.down.circle")
                } description: { Text("Add a magnet link for an audiobook you can access.") }
                actions: { Button("Add magnet link") { adding = true } }
            }
            ForEach(visibleJobs) { job in
                NavigationLink { NativeTorrentDetailView(id: job.id) } label: {
                    VStack(alignment: .leading, spacing: 4) {
                        Text(job.title).font(ListenerTypography.sans(16, weight: .semibold))
                        Text(torrents.checkingSavedPieceIDs.contains(job.id) ? "Checking saved pieces" : nativeTorrentLabel(job, store: torrents)).font(ListenerTypography.sans(14)).foregroundStyle(palette.onSurfaceVariant)
                        if let progress = job.progress, job.state == .downloading { ProgressView(torrents.checkingSavedPieceIDs.contains(job.id) ? "Previously Verified Selected Audio" : "Selected Audio Verified", value: progress).accessibilityValue("\(Int(progress * 100)) percent") }
                    }
                }.accessibilityIdentifier("native-torrent-job-" + job.id)
            }
            if let error = torrents.errorMessage { Text(error).foregroundStyle(palette.onSurfaceVariant) }
        }.navigationTitle("Torrent Downloads").navigationBarTitleDisplayMode(.inline)
            .toolbar { Button("Add Torrent", systemImage: "plus") { adding = true }.accessibilityIdentifier("native-torrent-add") }
            .sheet(isPresented: $adding) { NavigationStack { NativeTorrentAddView(book: book) } }
            .alert("Torrent network", isPresented: Binding(get: { message != nil }, set: { if !$0 { message = nil } })) {
                Button("OK") { message = nil }
            } message: { Text(message ?? "") }
    }
    private var visibleJobs: [NativeTorrentJob] { torrents.jobs.filter { book == nil || $0.libraryRecordID == book?.persistentModelID } }
}

struct NativeTorrentAddView: View {
    @Environment(\.listenerPalette) private var palette
    var book: LibraryBook? = nil
    @Environment(\.dismiss) private var dismiss
    @Environment(NativeTorrentStore.self) private var torrents
    @State private var submitting = false
    @State private var title = ""
    @State private var magnet = ""
    @State private var error: String?
    var body: some View {
        ListenerFlow {
            Section {
                if let book { Text(book.title).font(ListenerTypography.sans(16, weight: .semibold)) }
                else { TextField("Book Title", text: $title).autocorrectionDisabled().accessibilityIdentifier("native-torrent-title") }
                TextField("Magnet Link", text: $magnet, axis: .vertical).keyboardType(.URL).privacySensitive()
                    .textInputAutocapitalization(.never).autocorrectionDisabled().lineLimit(3...6)
                    .accessibilityIdentifier("native-torrent-magnet")
                Text("The link contacts torrent peers to request file information. No audio is saved until you select files.").font(ListenerTypography.sans(12)).foregroundStyle(palette.onSurfaceVariant)
            }
            Button("Load File List") {
                submitting = true
                Task { [book, title, magnet] in
                    defer { submitting = false }
                    do {
                        try await torrents.startManual(book: book, title: title, magnet: magnet)
                        dismiss()
                    } catch { self.error = error.localizedDescription }
                }
            }.disabled(submitting || magnet.isEmpty || (book == nil && title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty))
                .accessibilityIdentifier("native-torrent-load")
            if let error { Text(error).foregroundStyle(palette.onSurfaceVariant) }
        }.navigationTitle("Add Torrent").navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } } }
            .onDisappear { magnet = "" }
    }
}

struct NativeTorrentDetailView: View {
    @Environment(\.listenerPalette) private var palette
    let id: String
    @Environment(\.dismiss) private var dismiss
    @Environment(NativeTorrentStore.self) private var torrents
    @Environment(LibraryStore.self) private var library
    @Environment(PlaybackService.self) private var player
    @State private var selected = Set<Int>()
    @Environment(\.listenerOpenPlayer) private var openPlayer
    @State private var message: String?
    @State private var confirmingRemoval = false
    @State private var checkingSpace = false
    @State private var finishingSavedAudio = false
    @State private var confirmingRedownload = false
    var body: some View {
        ListenerFlow {
            if let job = torrents.jobs.first(where: { $0.id == id }) {
                Section {
                    Text(job.title).font(ListenerTypography.sans(16, weight: .semibold))
                    Text(torrents.localProcessingStage(id: id) ?? (torrents.checkingSavedPieceIDs.contains(job.id) ? "Checking saved pieces" : nativeTorrentLabel(job, store: torrents))).accessibilityIdentifier("native-torrent-state")
                    if let status = torrents.continuation?.statuses[job.id] {
                        Text(status.label).font(ListenerTypography.sans(12)).foregroundStyle(palette.onSurfaceVariant)
                    }
                    if job.state == .metadata {
                        ProgressView("Finding Peers and File Information")
                        Text("This can take up to 90 seconds. You can pause or cancel at any time.").font(.footnote).foregroundStyle(palette.onSurfaceVariant)
                    }
                    if job.state != .ready, let status = torrents.discoveryStatuses[job.id] {
                        Text(status.userFacingSummary).font(.footnote).foregroundStyle(palette.onSurfaceVariant)
                    }
                    if [.checking, .saving].contains(job.state) || torrents.checkingSavedPieceIDs.contains(job.id) {
                        ProgressView().accessibilityLabel(torrents.localProcessingStage(id: id) ?? "Checking Downloaded Audio")
                    } else if job.state == .downloading, let progress = job.progress {
                        ProgressView("Selected Audio Downloaded", value: progress).accessibilityValue("\(Int(progress * 100)) percent")
                    }
                    DisclosureGroup("Transfer Details") {
                        if job.state == .ready, let status = torrents.discoveryStatuses[job.id] {
                            Text(status.userFacingSummary).font(.footnote).foregroundStyle(palette.onSurfaceVariant)
                        }
                        if job.totalBytes > 0 { LabeledContent("Torrent Size", value: bytes(job.totalBytes)) }
                        if job.selectedBytes > 0 {
                            LabeledContent("Selected Audio", value: bytes(job.selectedBytes))
                            LabeledContent("Verified Selected Data", value: bytes(job.selectedCompletedBytes))
                            LabeledContent("Received from Peers", value: bytes(job.downloadedBytes))
                        }
                        if torrents.checkingSavedPieceIDs.contains(job.id) { Text("Saved pieces are being checked, not downloaded again.").font(.footnote).foregroundStyle(palette.onSurfaceVariant) }
                    }
                    if let error = job.errorMessage { Text(error).foregroundStyle(palette.onSurfaceVariant) }
                }
                if job.state == .choosing, let metadata = job.metadata {
                    Section("Choose Audio Files") {
                        let eligible = TorrentAudioSelection.eligible(metadata.files)
                        Text("\(selected.intersection(eligible).count) of \(eligible.count) Audio Files Selected")
                            .font(.subheadline).foregroundStyle(palette.onSurfaceVariant)
                        HStack {
                            Button { selected = eligible } label: { Text("Select All").frame(minHeight: 44).contentShape(Rectangle()) }.buttonStyle(.borderless)
                                .disabled(checkingSpace || selected == eligible)
                            Spacer()
                            Button { selected = [] } label: { Text("Deselect All").frame(minHeight: 44).contentShape(Rectangle()) }.buttonStyle(.borderless)
                                .disabled(checkingSpace || selected.isEmpty)
                        }
                        ForEach(NativeTorrentOrdering.sorted(metadata.files.filter { $0.isAudio && $0.bytes > 0 }), id: \.index) { file in
                            Toggle(isOn: Binding(get: { selected.contains(file.index) }, set: { value in
                                if value { selected.insert(file.index) } else { selected.remove(file.index) }
                            })) {
                                VStack(alignment: .leading, spacing: 4) {
                                    Text(file.path).font(.body)
                                    Text(bytes(file.bytes)).font(.caption).foregroundStyle(palette.onSurfaceVariant)
                                }.fixedSize(horizontal: false, vertical: true)
                            }.disabled(checkingSpace).frame(minHeight: 44).accessibilityIdentifier("native-torrent-file-" + String(file.index))
                        }
                        Text("Selected: " + bytes(metadata.files.filter { selected.contains($0.index) }.reduce(0) { $0 + $1.bytes })).font(ListenerTypography.sans(14))
                        Button(checkingSpace ? "Checking Storage…" : selected.count == 1 ? "Download 1 Selected File" : "Download \(selected.count) Selected Files") {
                            checkingSpace = true
                            Task {
                                defer { checkingSpace = false }
                                do { try await torrents.select(id: id, fileIndices: selected) }
                                catch { message = error.localizedDescription }
                            }
                        }.disabled(selected.isEmpty || checkingSpace).accessibilityIdentifier("native-torrent-download")
                    }.onAppear { selected = TorrentAudioSelection.sanitized(selected, files: metadata.files) }
                     .onChange(of: metadata.files) { _, files in selected = TorrentAudioSelection.sanitized(selected, files: files) }
                }
                Section("Download") {
                    if torrents.willAutomaticallyFinalize(id: id) { Text("Preparing to verify and save downloaded audio…").foregroundStyle(palette.onSurfaceVariant) }
                    if torrents.shouldOfferManualFinalization(id: id), torrents.canReceiveAudio(for: job) {
                        Button(finishingSavedAudio ? "Saving Audio…" : job.state == .failed ? "Retry Saving" : "Finish Download") {
                            finishingSavedAudio = true
                            Task { defer { finishingSavedAudio = false }; do { try await torrents.finalizeLocally(id: id) } catch { message = error.localizedDescription } }
                        }.disabled(finishingSavedAudio)
                    }
                    if job.state == .ready || (job.state == .failed && torrents.canFinalizeLocally(id: id)), torrents.canReceiveAudio(for: job) {
                        Text("Audio is not attached to this library record. Existing transfer files will be verified before saving.").foregroundStyle(palette.onSurfaceVariant)
                        Button("Download Again") { confirmingRedownload = true }.disabled(finishingSavedAudio)
                    }
                    if job.state.isActive || job.state == .queued || job.pauseReason == .waitingForBackground { Button("Pause") { torrents.pause(id: id) }.accessibilityIdentifier("native-torrent-pause") }
                    if [.paused, .failed, .cancelled].contains(job.state) && job.pauseReason != .waitingForBackground && !torrents.canFinalizeLocally(id: id), torrents.canReceiveAudio(for: job) {
                        Button("Resume") { Task { await torrents.resume(id: id) } }.accessibilityIdentifier("native-torrent-resume")
                    }
                    if job.state == .ready, let book = torrents.attachedBook(for: job) {
                        Button("Play", systemImage: "play.fill") {
                            do {
                                guard torrents.attachedBook(for: job) != nil else { throw NativeTorrentError.staleBook }
                                try player.load(bookID: book.id, title: book.title, urls: library.urls(for: book), trackIndex: book.trackIndex,
                                                positionSeconds: book.positionSeconds, trackTitles: book.tracks.map(\.title))
                                player.play(); openPlayer()
                            } catch { message = error.localizedDescription }
                        }.accessibilityIdentifier("native-torrent-play")
                    }
                }
                Section("Manage Transfer") {
                    if job.state != .cancelled && job.state != .ready {
                        Button("Cancel Torrent", role: .destructive) { torrents.cancel(id: id) }
                            .foregroundStyle(.red)
                    }
                    if !job.state.isActive && job.state != .queued {
                        Button("Remove Transfer", role: .destructive) { confirmingRemoval = true }
                            .foregroundStyle(.red)
                            .accessibilityIdentifier("native-torrent-remove")
                    }
                    Text(job.state == .ready ? "Removing this transfer keeps audio saved to your library." : "Your original files and attached library audio are kept when a torrent is cancelled.").font(ListenerTypography.sans(12)).foregroundStyle(palette.onSurfaceVariant)
                }
            } else { Text("This torrent record is no longer available.") }
            if let message { Section("Transfer Needs Attention") { Text(message).foregroundStyle(palette.onSurfaceVariant) } }
        }.listeningTerminalAnnouncement(torrents.jobs.first(where: { $0.id == id })?.listeningTerminalEvent)
            .navigationTitle("Torrent").navigationBarTitleDisplayMode(.inline)
            .confirmationDialog("Download this audio again?", isPresented: $confirmingRedownload, titleVisibility: .visible) {
                Button("Download Again") { Task { do { try await torrents.downloadAgain(id: id) } catch { message = error.localizedDescription } } }
                Button("Cancel", role: .cancel) {}
            } message: { Text("Contact peers again using this transfer’s saved file selection. The same library record and listening progress are kept.") }
            .confirmationDialog("Remove Transfer?", isPresented: $confirmingRemoval, titleVisibility: .visible) {
                Button("Remove Transfer", role: .destructive) {
                    Task {
                        do { try await torrents.remove(id: id); dismiss() }
                        catch { message = error.localizedDescription }
                    }
                }
                Button("Cancel", role: .cancel) {}
            } message: {
                Text("Removes this transfer and its partial files. Audio already saved to Library is kept.")
            }
    }
    private func bytes(_ count: Int64) -> String { ByteCountFormatter.string(fromByteCount: count, countStyle: .file) }
}

@MainActor private func nativeTorrentLabel(_ job: NativeTorrentJob, store: NativeTorrentStore) -> String {
    if job.state == .ready && store.attachedBook(for: job) == nil { return "Audio unavailable" }
    return job.pauseReason == .waitingForBackground ? "Waiting for Background Continuation" : nativeTorrentLabel(job.state)
}

private func nativeTorrentLabel(_ state: NativeTorrentState) -> String {
    switch state {
    case .metadata: "Loading file list"
    case .choosing: "Choose Audio Files"
    case .queued: "Queued"
    case .downloading: "Downloading from peers"
    case .checking: "Checking downloaded pieces"
    case .saving: "Validating and saving audio"
    case .paused: "Paused"
    case .failed: "Torrent needs attention"
    case .cancelled: "Cancelled"
    case .ready: "Ready to play"
    }
}
