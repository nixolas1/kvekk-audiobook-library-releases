import SwiftUI
import PhotosUI
import UniformTypeIdentifiers

struct CoverSelectionView: View {
    let bookID: String
    let store: LibraryStore
    @Environment(\.userCovers) private var covers
    @Environment(\.dismiss) private var dismiss
    @State private var photo: PhotosPickerItem?
    @State private var choosingFile = false
    @State private var busy = false
    @State private var error: String?
    var body: some View {
        NavigationStack {
            Form {
                Section {
                    PhotosPicker(selection: $photo, matching: .images) { Label("Choose from Photos", systemImage: "photo") }
                    Button("Choose Image File", systemImage: "folder") { choosingFile = true }
                    if covers?.coverURL(bookID: bookID) != nil {
                        Button("Use Original Cover", role: .destructive) { do { try store.retainForIndependentAction(bookID: bookID); try covers?.remove(bookID: bookID); dismiss() } catch { self.error = error.localizedDescription } }
                    }
                }.disabled(busy || covers == nil || covers?.recoveryError != nil)
                if let recovery = covers?.recoveryError { Text(recovery).foregroundStyle(.red) }
                Text("Your image is saved privately on this iPhone. The recording’s original artwork stays unchanged.").font(.footnote).foregroundStyle(.secondary)
                if busy { ProgressView("Saving cover…") }
                if let error { Text(error).foregroundStyle(.red) }
            }.navigationTitle("Cover Art").navigationBarTitleDisplayMode(.inline)
                .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() }.disabled(busy) } }
                .interactiveDismissDisabled(busy)
                .fileImporter(isPresented: $choosingFile, allowedContentTypes: [.image]) { result in
                    Task {
                        do {
                            let url = try result.get(), scoped = url.startAccessingSecurityScopedResource()
                            defer { if scoped { url.stopAccessingSecurityScopedResource() } }
                            busy = true
                            let data = try await Task.detached(priority: .userInitiated) {
                                let size = try url.resourceValues(forKeys: [.fileSizeKey]).fileSize ?? 0
                                guard size > 0, size <= 20 * 1024 * 1024 else { throw UserCoverStore.Failure.invalid }
                                return try Data(contentsOf: url)
                            }.value
                            await saveAsync(data)
                        } catch { self.error = error.localizedDescription; busy = false }
                    }
                }
                .onChange(of: photo) { _, value in
                    guard let value else { return }; busy = true
                    Task { do { guard let data = try await value.loadTransferable(type: Data.self) else { throw UserCoverStore.Failure.invalid }; await saveAsync(data) } catch { self.error = error.localizedDescription; busy = false } }
                }
        }
    }
    @MainActor private func saveAsync(_ data: Data) async {
        defer { busy = false }
        do { guard let covers else { throw UserCoverStore.Failure.invalid }; try store.retainForIndependentAction(bookID: bookID); try await covers.replace(data: data, bookID: bookID, stillExists: { store.books.contains { $0.id == bookID } }); dismiss() }
        catch { self.error = error.localizedDescription }
    }
}
