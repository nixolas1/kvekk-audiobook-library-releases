import SwiftUI
import UniformTypeIdentifiers

struct BackupAudioReconnectView: View {
    @Environment(\.listenerPalette) private var palette
    @Bindable var library: LibraryStore
    @State private var choosing = false
    @State private var root: URL?
    @State private var access = false
    @State private var candidates: [BackupReconnectCandidate] = []
    @State private var selected = Set<String>()
    @State private var operation: Task<Void, Never>?
    @State private var busy = false
    @State private var message: String?
    var body: some View {
        ListenerList {
            Section {
                Text("Choose the folder containing your original audio. Only complete, unambiguous filename, size and duration matches are offered; files are copied into the app.").foregroundStyle(palette.onSurfaceVariant)
                Button("Choose Audio Folder", systemImage: "folder") { choosing = true }.disabled(busy)
            }
            if busy { Section { ProgressView("Checking audio…"); Button("Cancel") { operation?.cancel() } } }
            if !candidates.isEmpty {
                Section("Review Matches") {
                    ForEach(candidates) { candidate in
                        Toggle(isOn: Binding(get: { selected.contains(candidate.id) }, set: { if $0 { selected.insert(candidate.id) } else { selected.remove(candidate.id) } })) {
                            VStack(alignment: .leading) { Text(candidate.title); Text("\(candidate.files.count) audio files").font(.subheadline).foregroundStyle(palette.onSurfaceVariant) }
                        }.disabled(busy)
                    }
                    Button("Reconnect Selected Audio") { reconnect() }.disabled(busy || selected.isEmpty)
                }
            }
            if let message { Section { Text(message) } }
        }.navigationTitle("Reconnect Backup Audio").navigationBarTitleDisplayMode(.inline)
            .fileImporter(isPresented: $choosing, allowedContentTypes: [.folder]) { result in
                do {
                    let url = try result.get(); release(); access = url.startAccessingSecurityScopedResource(); root = url
                    busy = true; candidates = []; message = nil
                    operation = Task { @MainActor in
                        defer { busy = false }
                        do { let values = try await BackupAudioReconnect.review(root: url, library: library); try Task.checkCancellation(); candidates = values; selected = Set(values.map(\.id)); if values.isEmpty { message = "No complete, unambiguous recordings matched. Your library was kept." } }
                        catch is CancellationError { message = "Checking cancelled. Your library was kept." }
                        catch { message = error.localizedDescription }
                    }
                } catch { message = error.localizedDescription }
            }.onDisappear { operation?.cancel(); release() }
    }
    private func release() { if access, let root { root.stopAccessingSecurityScopedResource() }; access = false; root = nil }
    private func reconnect() {
        busy = true
        let chosen = candidates.filter { selected.contains($0.id) }
        operation = Task { @MainActor in
            var completed = 0
            defer { busy = false }
            do {
                for candidate in chosen { try Task.checkCancellation(); try await BackupAudioReconnect.reconnect(candidate, library: library); completed += 1 }
                message = "Reconnected \(completed) books. Listening positions and bookmarks were kept."
                candidates.removeAll { selected.contains($0.id) }; selected = []
            } catch { message = "Reconnected \(completed) books. Remaining audio was kept: \(error.localizedDescription)" }
        }
    }
}
