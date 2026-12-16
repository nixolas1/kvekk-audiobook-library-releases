import SwiftUI

struct DownloadLinkView: View {
    @Environment(\.listenerPalette) private var palette
    @Bindable var store: LibraryStore
    @Bindable var player: PlaybackService
    @Environment(DownloadStore.self) private var downloads
    @Environment(NativeTorrentStore.self) private var torrents
    @State private var terminal = TerminalAccessibilityAnnouncer()
    @State private var terminalToken: UUID?
    @State private var announcementVisible = false
    @Environment(\.scenePhase) private var scenePhase
    @State private var locator = ""
    @State private var title = ""
    @State private var error: String?
    @State private var busy = false
    @State private var queued = false
    @State private var lookupTask: Task<Void, Never>?
    @State private var lookupGeneration = UUID()
    var body: some View {
        ListenerFlow {
            Section("Book") { TextField("Book Title (Optional)", text: $title).textInputAutocapitalization(.words) }
            Section {
                TextField("Audio or Torrent Link", text: $locator, axis: .vertical).lineLimit(3...6).keyboardType(.URL).textInputAutocapitalization(.never).autocorrectionDisabled().privacySensitive()
                if !locator.isEmpty { Button("Clear Link", systemImage: "xmark.circle") { locator = "" }.frame(minHeight: 44) }
            } header: { Text("Download Link") } footer: { Text("Use an HTTPS audio, HLS/DASH, or torrent link. Links can contain private access tokens and are kept in this device’s private storage.") }
            Section {
                if busy {
                    ProgressView("Checking Audio Link")
                    Button("Cancel Check", role: .cancel) { terminal.cancel(); terminalToken = nil; lookupGeneration = UUID(); lookupTask?.cancel(); busy = false }.frame(minHeight: 44)
                } else {
                    Button("Download", systemImage: "arrow.down") { terminalToken = terminal.begin(); lookupGeneration = UUID(); let token = lookupGeneration; lookupTask = Task { await enqueue(generation: token) } }.frame(minHeight: 44).disabled(locator.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                }
                if let error { Text(error).foregroundStyle(palette.onSurfaceVariant).accessibilityLabel("Download error. \(error)") }
            }
        }.navigationTitle("Download from a Link").navigationBarTitleDisplayMode(.inline)
            .navigationDestination(isPresented: $queued) { DownloadsView(store: store, player: player) }
            .onAppear { announcementVisible = true }
            .onChange(of: scenePhase) { _, phase in if phase != .active { terminal.cancel(); terminalToken = nil } }
            .onDisappear { announcementVisible = false; terminal.cancel(); terminalToken = nil; lookupGeneration = UUID(); lookupTask?.cancel() }
    }
    private func enqueue(generation: UUID) async {
        busy = true; error = nil; defer { if lookupGeneration == generation { busy = false } }
        do {
            guard let url = URL(string: locator.trimmingCharacters(in: .whitespacesAndNewlines)), url.scheme?.lowercased() == "https" || url.scheme?.lowercased() == "magnet" else { throw SourceError.invalid("Enter an HTTPS audio link or magnet link.") }
            let name = title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? url.deletingPathExtension().lastPathComponent : title.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !name.isEmpty else { throw SourceError.invalid("Enter a book title.") }
            let hosts = Set(url.host.map { [$0.lowercased()] } ?? [])
            let seed = SourceBook(sourceID: "direct", bookID: UUID().uuidString, title: name, author: "Unknown author", summary: "", coverURL: nil, series: nil, narrator: nil, releaseDate: nil, durationSeconds: 0, sizeBytes: 0, price: nil, availability: nil, tags: [], audioURL: url.absoluteString, audioKind: "auto")
            let resolved = try await SourceOperationDeadline.run(seconds: 20) { try await SourceReferenceAcquisition.resolve(seed, hosts: hosts, transport: URLSessionSourceTransport()) }
            try Task.checkCancellation(); guard lookupGeneration == generation else { return }; try downloads.networkPolicy.requireTransferAllowed()
            let book = try store.createLocalBook(title: name)
            switch resolved {
            case .files, .stream: _ = try downloads.enqueueDirect(bookID: book.id, title: name, locator: url)
            case .torrent(let torrent): _ = try await torrents.start(bookID: book.id, title: name, magnet: torrent.magnet.absoluteString)
            case .external, .unavailable: throw SourceError.invalid("This link does not provide downloadable audio.")
            }
            try Task.checkCancellation(); guard lookupGeneration == generation else { return }; queued = true
        } catch is CancellationError {} catch { if lookupGeneration == generation { self.error = error.localizedDescription
            if let token = terminalToken { terminal.finish(token, message: "Download link couldn’t be checked. Review the error and try again.", visible: announcementVisible && scenePhase == .active); terminalToken = nil }
        } }
    }
}
