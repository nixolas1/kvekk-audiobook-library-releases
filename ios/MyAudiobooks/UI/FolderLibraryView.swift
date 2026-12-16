import SwiftUI
import UniformTypeIdentifiers

struct FolderLibraryView: View {
    @Bindable var library: LibraryStore
    @Environment(PlaybackService.self) private var player
    @Environment(DownloadStore.self) private var downloads
    @Environment(NativeTorrentStore.self) private var torrents
    @Environment(TorBoxTransferStore.self) private var cloud
    @State private var service: FolderImportService
    @State private var choosing = false
    @State private var terminal = TerminalAccessibilityAnnouncer()
    @State private var announcementVisible = false
    @Environment(\.scenePhase) private var scenePhase
    @State private var replacingID: String?
    @State private var relinking: FolderImportCandidate?
    init(library: LibraryStore) { self.library = library; _service = State(initialValue: FolderImportService(library: library)) }
    @Environment(\.listenerPalette) private var palette
    @Environment(\.dismiss) private var dismiss
    var body: some View {
        ListenerList {
            Section {
                Button("Choose audiobook folder", systemImage: "folder.badge.plus") { replacingID = nil; choosing = true }.disabled(service.isWorking || library.isImporting)
                Text("Audio is copied into this app. Root audio files become individual books; nested folders containing audio become one book; original files are kept. Rescanning finds new folders without replacing existing recordings.").font(ListenerTypography.bodySmall).foregroundStyle(palette.onSurfaceVariant)
            }
            if !service.folders.isEmpty {
                Section("Saved folders") {
                    ForEach(service.folders) { folder in
                        VStack(alignment: .leading, spacing: 8) {
                            Text(folder.name).font(ListenerTypography.serif(16, weight: .medium))
                            ViewThatFits(in: .horizontal) {
                                HStack {
                                Button("Rescan", systemImage: "arrow.clockwise") { Task { await announcedOperation { await service.scan(id: folder.id) } } }
                                Spacer()
                                Button("Choose again") { replacingID = folder.id; choosing = true }
                                }
                                VStack(alignment: .leading, spacing: 12) {
                                    Button("Rescan", systemImage: "arrow.clockwise") { Task { await announcedOperation { await service.scan(id: folder.id) } } }
                                    Button("Choose again") { replacingID = folder.id; choosing = true }
                                }
                            }.buttonStyle(.borderless)
                        }.disabled(service.isWorking || library.isImporting)
                    }
                }
            }
            if service.isWorking { ProgressView("Reading or importing audio…") }
            if let message = service.message { Text(message).font(ListenerTypography.bodyMedium).foregroundStyle(palette.onSurfaceVariant) }
            if let error = service.errorMessage { Text(error).foregroundStyle(.red) }
            if !service.candidates.isEmpty {
                Section("Audiobook folders") {
                    Button("Import selected (\(service.selected.count))", systemImage: "square.and.arrow.down") { Task { await announcedOperation { await service.importSelected() } } }
                        .disabled(service.selected.isEmpty || service.isWorking || library.isImporting)
                    ForEach(service.candidates) { candidate in
                        VStack(alignment: .leading, spacing: 6) {
                            if candidate.state == .new || candidate.state == .removed {
                                Toggle(isOn: Binding(get: { service.selected.contains(candidate.id) }, set: { if $0 { service.selected.insert(candidate.id) } else { service.selected.remove(candidate.id) } })) {
                                    Text(candidate.group.title).font(ListenerTypography.serif(16, weight: .medium))
                                }
                            } else { Text(candidate.group.title).font(ListenerTypography.serif(16, weight: .medium)) }
                            Text("\(candidate.group.files.count) audio file\(candidate.group.files.count == 1 ? "" : "s") · " + stateLabel(candidate.state)).font(ListenerTypography.bodySmall).foregroundStyle(palette.onSurfaceVariant)
                            if candidate.state == .changed || candidate.state == .missingCopy {
                                Text("Review the original chapter filenames. Relinking requires the same chapter count and names to retain your position.").font(ListenerTypography.bodySmall).foregroundStyle(palette.onSurfaceVariant)
                                Button("Relink this recording", systemImage: "link") { relinking = candidate }
                            }
                        }.disabled(service.isWorking || library.isImporting).padding(.vertical, 4)
                    }
                }
            }
            if !service.warnings.isEmpty {
                DisclosureGroup("Skipped items and import errors") { ForEach(Array(service.warnings.enumerated()), id: \.offset) { _, warning in Text(warning).font(ListenerTypography.bodySmall).foregroundStyle(palette.onSurfaceVariant) } }
            }
        }.navigationTitle("Folder library").navigationBarTitleDisplayMode(.inline)
        .onAppear { announcementVisible = true }
        .onDisappear { announcementVisible = false; terminal.cancel() }
        .onChange(of: scenePhase) { _, phase in if phase != .active { terminal.cancel() } }
        .fileImporter(isPresented: $choosing, allowedContentTypes: [.folder], allowsMultipleSelection: false) { result in
            do { if let url = try result.get().first { Task { await announcedOperation { await service.choose(url, replacing: replacingID) } } } }
            catch { library.errorMessage = error.localizedDescription }
        }
        .confirmationDialog("Relink this book’s audio?", isPresented: Binding(get: { relinking != nil }, set: { if !$0 { relinking = nil } }), titleVisibility: .visible) {
            if let candidate = relinking {
                Button("Relink audio") {
                    relinking = nil
                    Task { await announcedOperation { await service.relink(candidate) { id in
                        downloads.cancelForBook(id); torrents.cancelForBook(id)
                        for draft in cloud.drafts where draft.bookID == id { cloud.cancel(id: draft.id) }
                        if player.currentBookID == id { player.checkpointProgress(); player.stop() }
                    } } }
                }
                Button("Cancel", role: .cancel) { relinking = nil }
            }
        } message: { Text("The app copies the selected folder’s chapters. Listening position and original files are kept; playback and related downloads stop first.") }
    }
    private func announcedOperation(_ work: @MainActor () async -> Void) async {
        let token = terminal.begin()
        await work()
        if let message = service.errorMessage == nil ? service.message : "Folder import couldn’t finish. Review the error and try again." {
            terminal.finish(token, message: message, visible: announcementVisible && scenePhase == .active && !choosing && relinking == nil)
        }
    }
    private func stateLabel(_ state: FolderCandidateState) -> String {
        switch state {
        case .new: return "New book"
        case .unchanged: return "Already imported"
        case .changed: return "Files changed; review before relinking"
        case .missingCopy: return "App audio copy missing; relink available"
        case .removed: return "Removed from library; select explicitly to import again"
        }
    }
}
