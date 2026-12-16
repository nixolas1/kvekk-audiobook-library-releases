import SwiftUI

struct SoulseekDownloadsSection: View {
    let provider: SoulseekProvider
    let store: LibraryStore

    var body: some View {
        if let message = provider.transferError ?? provider.transfers?.errorMessage {
            Section { Text(message).foregroundStyle(.red) }
        }
        if let transfers = provider.transfers {
            ForEach(transfers.jobs) { job in
                SoulseekTransferRow(job: job, transfers: transfers, store: store)
            }
        }
    }
}

private struct SoulseekTransferRow: View {
    let job: SoulseekJob
    let transfers: SoulseekTransferStore
    let store: LibraryStore
    @Environment(PlaybackService.self) private var player
    @Environment(DownloadStore.self) private var downloads
    @Environment(NativeTorrentStore.self) private var torrents
    @Environment(TorBoxTransferStore.self) private var cloud
    @Environment(SourceCatalog.self) private var catalog: SourceCatalog?
    @Environment(\.listenerPalette) private var palette
    @Environment(\.listenerOpenPlayer) private var openPlayer
    @State private var expanded = false
    @State private var removing = false
    @State private var deleting = false
    @State private var error: String?

    private var fileCount: String { "\(job.index + 1) of \(job.offer.files.count)" }
    private var active: Bool { job.state.isActive || job.state == .queued }
    private var stage: String {
        switch job.state {
        case .queued: return "Queued"
        case .resolving:
            if transfers.activeID == job.id, let place = transfers.queuePosition, place > 0 {
                return "Number \(place) in the peer’s queue"
            }
            return "Connecting to \(job.offer.username)"
        case .downloading: return "Downloading file \(fileCount)"
        case .preparing, .checking: return "Checking file \(fileCount)"
        case .saving: return "Saving to library"
        case .paused: return "Paused"
        case .cancelled: return "Cancelled"
        case .failed: return "Download needs attention"
        case .ready: return "Ready to play"
        }
    }
    private var measurements: String {
        var result = "\(bytes(job.received)) of \(bytes(job.offer.bytes))"
        if job.state == .downloading, transfers.activeID == job.id, let speed = transfers.bytesPerSecond, speed > 0 {
            result += " · \(bytes(speed))/s"
        }
        return result
    }
    private func bytes(_ value: Int64) -> String { ByteCountFormatter.string(fromByteCount: value, countStyle: .file) }
    private var announcement: ListeningTerminalEvent {
        let message: String? = job.state == .ready ? "\(job.title). Download ready to play." :
            job.state == .failed ? "\(job.title). Download couldn’t finish. Review the transfer to retry." : nil
        return ListeningTerminalEvent(operation: job.generation.uuidString, message: message, recordID: job.id.uuidString,
                                      active: active || job.state == .ready || job.state == .failed)
    }

    var body: some View {
        let playable = job.playable(in: store)
        let title = job.target(in: store)?.title ?? job.title
        let missing = job.state == .ready && playable == nil
        Section {
            VStack(alignment: .leading, spacing: 12) {
                HStack(alignment: .top, spacing: 8) {
                    VStack(alignment: .leading, spacing: 4) {
                        Text(title).font(.headline).fixedSize(horizontal: false, vertical: true)
                        Text("Soulseek · \(missing ? "Saved audio is missing" : stage)")
                            .font(.subheadline).foregroundStyle(palette.onSurfaceVariant)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    if let playable {
                        Button("Play", systemImage: "play.fill") { play(playable) }
                            .listenerProminent()
                            .fixedSize().frame(minHeight: 44).accessibilityLabel("Play \(title)")
                    } else if active {
                        Button("Pause", systemImage: "pause.fill") { transfers.pause(job.id) }
                            .labelStyle(.iconOnly).buttonStyle(.bordered).controlSize(.large)
                            .accessibilityLabel("Pause \(title)")
                    } else if !missing {
                        Button(job.state == .failed ? "Retry" : "Resume") {
                            do { try transfers.retry(job.id) } catch { self.error = error.localizedDescription }
                        }
                        .buttonStyle(.bordered).fixedSize().frame(minHeight: 44)
                        .disabled(transfers.activeID == job.id)
                        .accessibilityLabel(job.state == .failed ? "Retry \(title)" : "Resume \(title)")
                    }
                    options(title, playable: playable != nil)
                }
                if job.state == .downloading {
                    ProgressView(value: Double(job.received) / Double(job.offer.bytes))
                        .tint(palette.primary).accessibilityLabel("Downloaded audio")
                } else if job.state.isActive {
                    ProgressView().progressViewStyle(.linear).tint(palette.primary).accessibilityLabel(stage)
                }
                if let playable {
                    let total = DownloadJob.safeByteTotal(playable.tracks.map(\.sizeBytes))
                    if total > 0 { Text("\(bytes(total)) on device").font(.footnote).foregroundStyle(palette.onSurfaceVariant) }
                } else if job.received > 0 && !missing {
                    Text(measurements).font(.footnote).monospacedDigit().foregroundStyle(palette.onSurfaceVariant)
                }
                if let message = job.message {
                    Text(message).font(.subheadline).foregroundStyle(job.state == .failed ? Color.red : palette.onSurfaceVariant)
                }
                if expanded { SoulseekFileList(offer: job.offer) }
            }
            .padding(.vertical, 4)
            .listRowBackground(palette.surface)
        }
        .listeningTerminalAnnouncement(announcement, enabled: error == nil && !deleting && !removing)
        .confirmationDialog("Remove this transfer?", isPresented: $removing, titleVisibility: .visible) {
            Button("Remove Transfer", role: .destructive) { transfers.remove(job.id) }
        } message: { Text("Partial files will be deleted. Saved books and library audio are kept.") }
        .confirmationDialog("Delete downloaded audio?", isPresented: $deleting, titleVisibility: .visible) {
            Button("Delete Downloaded Audio", role: .destructive) { deleteAudio() }
        } message: { Text("Keep the saved book, listening progress and original files. Other transfers for this book will be cancelled.") }
        .alert("Soulseek", isPresented: Binding(get: { error != nil }, set: { if !$0 { error = nil } })) {
            Button("OK") { error = nil }
        } message: { Text(error ?? "") }
    }
    private func options(_ title: String, playable: Bool) -> some View {
        Menu {
            Button(expanded ? "Hide Files" : "Show Files (\(job.offer.files.count))", systemImage: "music.note.list") {
                expanded.toggle()
            }
            if playable {
                Button("Delete Downloaded Audio", systemImage: "trash", role: .destructive) { deleting = true }
            } else if active {
                Button("Cancel Download", systemImage: "xmark.circle", role: .destructive) {
                    transfers.pause(job.id, cancelled: true)
                }
            } else {
                Button("Remove Transfer", systemImage: "trash", role: .destructive) { removing = true }
            }
        } label: {
            Image(systemName: "ellipsis").frame(width: 44, height: 44).contentShape(Rectangle())
        }.buttonStyle(.borderless).accessibilityLabel("Download options for \(title)")
    }
    private func play(_ book: LibraryBook) {
        do {
            guard job.playable(in: store) != nil else { throw SoulseekError.missingTarget }
            try BookTransferPresentation.play(book, store: store, player: player)
            openPlayer()
        } catch { self.error = error.localizedDescription }
    }
    private func deleteAudio() {
        do {
            guard let book = job.playable(in: store) else { throw SoulseekError.missingTarget }
            try BookActionCoordinator.perform(.deleteAudio, bookIDs: [book.id], library: store, player: player,
                                              downloads: downloads, torrents: torrents, cloud: cloud, catalog: catalog)
        } catch { self.error = error.localizedDescription }
    }
}
