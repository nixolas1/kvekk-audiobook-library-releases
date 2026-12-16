import SwiftUI

struct ManualAudioDownloadView: View {
    @Environment(\.listenerPalette) private var palette
    @Bindable var library: LibraryStore
    @Bindable var player: PlaybackService
    @Environment(ManualAudioStore.self) private var manual
    @Environment(DownloadStore.self) private var downloads
    @Environment(NativeTorrentStore.self) private var torrents
    @Environment(TorBoxTransferStore.self) private var cloud
    @Environment(\.dismiss) private var dismiss
    @State private var title = ""
    @State private var author = ""
    @State private var url = ""
    @State private var filename = ""
    @State private var format = "auto"
    @State private var submitting = false
    @State private var submission: Task<Void, Never>?
    @State private var generation = UUID()
    @State private var targetID: String
    @State private var confirmReplacement = false
    @State private var error: String?
    init(library: LibraryStore, player: PlaybackService, targetBookID: String? = nil) {
        self.library = library; self.player = player
        _targetID = State(initialValue: targetBookID ?? "new")
    }
    private var target: LibraryBook? { library.books.first { $0.id == targetID } }
    var body: some View {
        ListenerFlow {
            Section("Save audio to") {
                Picker("Book", selection: $targetID) {
                    Text("New book").tag("new")
                    ForEach(library.books.sorted { $0.title.localizedStandardCompare($1.title) == .orderedAscending }) { book in
                        Text(book.title).tag(book.id)
                    }
                }
                if targetID == "new" {
                    TextField("Book title (optional)", text: $title)
                    TextField("Author (optional)", text: $author)
                } else {
                    Text("This book’s title, listening position and history are kept. Only its audio is added or replaced.").font(.footnote).foregroundStyle(palette.onSurfaceVariant)
                }
            }
            Section("Audio or stream URL") {
                Picker("Format", selection: $format) {
                    Text("Automatic").tag("auto")
                    Text("Audio file").tag("audio")
                    Text("HLS audio").tag("hls")
                    Text("DASH audio").tag("dash")
                }
                TextField("Public HTTPS URL", text: $url, axis: .vertical)
                    .textInputAutocapitalization(.never).autocorrectionDisabled().keyboardType(.URL)
                if selectedFormat == .audio {
                    TextField("File name, if the URL has no audio extension", text: $filename)
                        .textInputAutocapitalization(.never).autocorrectionDisabled()
                }
                Text("Use an audio file such as MP3 or M4B, or a complete, unencrypted AAC stream in fragmented MP4.").font(.footnote).foregroundStyle(palette.onSurfaceVariant)
                DisclosureGroup("Supported stream playlists") {
                    Text("HLS media playlists need one MAP and an ENDLIST. DASH needs a static SegmentList. Live streams, encryption, HLS master playlists, MPEG-TS, DASH BaseURL and templates are unavailable.").font(.footnote).foregroundStyle(palette.onSurfaceVariant)
                }
                Text("Private URL tokens stay in this iPhone’s Keychain. They are excluded from backups and download history.").font(.footnote).foregroundStyle(palette.onSurfaceVariant)
            }
            if let reason = downloads.networkPolicy.blockReason { Section { Text(reason).font(.footnote).foregroundStyle(palette.onSurfaceVariant) } }
            Section {
                Button(submitting ? "Checking stream…" : "Download audio", systemImage: "arrow.down.circle.fill") {
                    if let target, library.hasAudio(target) { confirmReplacement = true }
                    else { enqueue(allowReplacement: false) }
                }.disabled(submitting || url.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            }
        }.disabled(submitting)
            .onDisappear { generation = UUID(); submission?.cancel(); submission = nil }
            .navigationTitle("Audio URL").navigationBarTitleDisplayMode(.inline)
            .confirmationDialog("Replace this book’s downloaded audio?", isPresented: $confirmReplacement, titleVisibility: .visible) {
                Button("Replace audio", role: .destructive) { enqueue(allowReplacement: true) }
                Button("Cancel", role: .cancel) {}
            } message: { Text("The downloaded audio replaces this book’s audio. Its identity, listening position and original files are kept.") }
            .alert("Audio URL", isPresented: Binding(get: { error != nil }, set: { if !$0 { error = nil } })) { Button("OK") { error = nil } } message: { Text(error ?? "") }
    }
    private var selectedFormat: ManualStreamFormat {
        if let explicit = ManualStreamFormat(rawValue: format) { return explicit }
        switch URL(string: url.trimmingCharacters(in: .whitespacesAndNewlines))?.pathExtension.lowercased() {
        case "m3u8": return .hls
        case "mpd": return .dash
        default: return .audio
        }
    }
    private func enqueue(allowReplacement: Bool) {
        let current = UUID(); generation = current
        let chosenTarget = targetID == "new" ? nil : targetID
        let chosenFormat = selectedFormat
        submitting = true
        submission = Task { @MainActor in
            defer { if generation == current { submitting = false; submission = nil } }
            do {
                let prepare: (String) -> Void = { id in
                    downloads.cancelForBook(id); torrents.cancelForBook(id)
                    for draft in cloud.drafts where draft.bookID == id { cloud.cancel(id: draft.id) }
                    if player.currentBookID == id { player.checkpointProgress(); player.stop() }
                }
                if chosenFormat == .audio {
                    _ = try manual.enqueue(url: url, filename: filename, title: title, author: author,
                        targetBookID: chosenTarget, allowReplacement: allowReplacement,
                        library: library, downloads: downloads, prepareTarget: prepare)
                } else {
                    _ = try await manual.enqueueStream(url: url, title: title, author: author, format: chosenFormat,
                        targetBookID: chosenTarget, allowReplacement: allowReplacement,
                        library: library, downloads: downloads, isCurrent: { generation == current }, prepareTarget: prepare)
                }
                guard !Task.isCancelled, generation == current else { return }
                dismiss()
            } catch is CancellationError { }
            catch { if generation == current { self.error = error.localizedDescription } }
        }
    }
}
