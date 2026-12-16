import SwiftUI
import UniformTypeIdentifiers

struct LibraryFileDeletionView: View {
    @Environment(\.listenerPalette) private var palette
    let bookIDs: Set<String>
    @Bindable var library: LibraryStore
    @Environment(SourceCatalog.self) private var catalog
    @Environment(PlaybackService.self) private var player
    @Environment(DownloadStore.self) private var downloads
    @Environment(NativeTorrentStore.self) private var torrents
    @Environment(TorBoxTransferStore.self) private var cloud
    @State private var files: [AudioDeletionItem] = []
    @State private var selected = Set<UUID>()
    @State private var outcomes: [AudioDeletionOutcome] = []
    @State private var choosing = false
    @State private var confirm = false
    @State private var busy = false
    @State private var operation: Task<Void, Never>?
    @State private var grants = Set<URL>()
    @State private var failureMessage: String?
    init(bookID: String, library: LibraryStore) { self.bookIDs = [bookID]; self.library = library }
    init(bookIDs: Set<String>, library: LibraryStore) { self.bookIDs = bookIDs; self.library = library }
    var body: some View {
        ListenerList {
            Section {
                Text("Choose individual files to delete. Deleting an app copy keeps the book, duration, bookmarks and listening position. Original files require a separate Files selection.").foregroundStyle(palette.onSurfaceVariant)
                Button("Choose an Original File…") { choosing = true }.disabled(busy)
            }
            Section("Review Files") {
                ForEach(files) { file in
                    Toggle(isOn: Binding(get: { selected.contains(file.id) }, set: { if $0 { selected.insert(file.id) } else { selected.remove(file.id) } })) {
                        VStack(alignment: .leading) {
                            Text(file.url.lastPathComponent)
                            Text(file.blocked ?? (file.managed ? "App copy" : "Selected original — app copy stays"))
                                .font(.subheadline).foregroundStyle(palette.onSurfaceVariant)
                        }
                    }.disabled(busy || file.blocked != nil)
                }
                if files.isEmpty { Text("No deletable audio files were found.").foregroundStyle(palette.onSurfaceVariant) }
                Button("Delete Selected Files", role: .destructive) { confirm = true }
                    .foregroundStyle(.red).disabled(busy || selected.isEmpty)
            }
            if busy { Section { ProgressView("Deleting selected files…"); Button("Cancel Remaining") { operation?.cancel() } } }
            if !outcomes.isEmpty { Section("Results") { ForEach(outcomes) { result in VStack(alignment: .leading) { Text(result.name); Text(result.message).font(.subheadline).foregroundStyle(palette.onSurfaceVariant) } }; Button("Review Remaining Files") { review() } } }
            if let failureMessage { Section { Text(failureMessage).foregroundStyle(palette.onSurfaceVariant) } }
        }.navigationTitle("Delete Audio Files").navigationBarTitleDisplayMode(.inline)
            .onAppear { if files.isEmpty { review() } }
            .onDisappear { operation?.cancel(); release() }
            .alert("Permanently Delete Selected Files?", isPresented: $confirm) {
                Button(selected.count == 1 ? "Delete 1 File" : "Delete \(selected.count) Files", role: .destructive) { remove() }
                Button("Cancel", role: .cancel) {}
            } message: { Text(AudioFileDeletion.confirmation(files.filter { selected.contains($0.id) })) }
            .fileImporter(isPresented: $choosing, allowedContentTypes: [.audio], allowsMultipleSelection: false) { result in
                do {
                    guard let url = try result.get().first else { return }
                    let granted = url.startAccessingSecurityScopedResource()
                    if granted { grants.insert(url) }
                    busy = true
                    let copies = files.filter(\.managed)
                    operation = Task { @MainActor in
                        defer { busy = false }
                        do { let original = try await AudioFileDeletion.original(url, matching: copies, granted: granted); try Task.checkCancellation(); files.append(original) }
                        catch { failureMessage = "Original kept: \(error.localizedDescription)" }
                    }
                } catch { failureMessage = error.localizedDescription }
            }
    }
    private func review() { files = AudioFileDeletion.preview(bookIDs: bookIDs, library: library); selected = []; outcomes = []; failureMessage = nil; release() }
    private func release() { for url in grants { url.stopAccessingSecurityScopedResource() }; grants = [] }
    private func remove() {
        if let current = player.currentBookID, bookIDs.contains(current) { player.checkpointProgress(); player.stop() }
        for id in bookIDs {
            downloads.cancelForBook(id)
            torrents.cancelForBook(id)
            (catalog.provider("soulseek") as? SoulseekProvider)?.cancelForBook(id)
        }
        for draft in cloud.drafts where bookIDs.contains(draft.bookID) { cloud.cancel(id: draft.id) }
        let chosen = files.filter { selected.contains($0.id) }; busy = true; outcomes = []
        operation = Task { @MainActor in
            defer { busy = false }
            for file in chosen {
                guard !Task.isCancelled else { break }
                outcomes.append(AudioFileDeletion.execute(file, bookID: bookIDs.sorted().first ?? "", library: library, originals: grants, selectedBookIDs: bookIDs))
                await Task.yield()
            }
            selected = []
        }
    }
}
