import SwiftUI
import UIKit

struct LibraryRecoveryView: View {
    let source: LibraryRecoverySource?
    // Recovery is mounted before RootView can provide the library's appearance.
    @AppStorage(ListenerAppearance.key) private var appearance = ListenerAppearance.system
    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.colorSchemeContrast) private var contrast
    private var palette: ListenerPalette { appearance.palette(system: colorScheme, contrast: contrast) }
    @State private var confirming = false
    @State private var preparing = false
    @State private var presenting = false
    @State private var draft: LibraryRecoveryCopy?
    @State private var message: String?

    var body: some View {
        NavigationStack {
            ListenerList {
                Section {
                    Label("Your library could not open", systemImage: "externaldrive.badge.exclamationmark")
                        .font(.title2.bold()).accessibilityAddTraits(.isHeader)
                    Text("Keep Kvekk installed. Deleting the app can remove your library and audio.")
                    Text("To retry, unlock your iPhone, check available storage, then close Kvekk from the app switcher and open it again.")
                }
                Section("Private recovery copy") {
                    Text("If reopening fails, save the library database and its journal files before seeking help. Your original files stay in place.")
                    Text("This ZIP can contain titles, listening history and other private data. It leaves out your audio files, account keychain and folder permissions. Backup and restore can’t import it.")
                    if source != nil {
                        Button("Save recovery copy", systemImage: "square.and.arrow.down") { confirming = true }
                            .disabled(preparing || presenting)
                            .accessibilityIdentifier("library-recovery-save")
                        if preparing { ProgressView("Preparing private copy…") }
                    } else {
                        Text("Kvekk couldn’t identify the library file for this installation. Reopen the app to try again.")
                    }
                    if let message { Text(message).foregroundStyle(palette.onSurfaceVariant) }
                }
            }
            .navigationTitle("Library recovery").navigationBarTitleDisplayMode(.inline)
            .confirmationDialog("Prepare a private recovery ZIP?", isPresented: $confirming, titleVisibility: .visible) {
                Button("Prepare and choose a location") { message = nil; preparing = true }
                Button("Cancel", role: .cancel) {}
            } message: {
                Text("The ZIP is unencrypted. Choose a private location in Files. Never attach it to a public issue. Nothing goes to Kvekk support.")
            }
            .task(id: preparing) {
                guard preparing, let source else { return }
                defer { preparing = false }
                let worker = Task.detached(priority: .userInitiated) { try source.prepare() }
                do {
                    let copy = try await withTaskCancellationHandler {
                        try await worker.value
                    } onCancel: { worker.cancel() }
                    guard !Task.isCancelled else { copy.discard(); return }
                    draft = copy
                    presenting = true
                } catch is CancellationError {
                    return
                } catch {
                    message = (error as? LibraryRecoveryError ?? .storage).localizedDescription
                }
            }
            .sheet(isPresented: $presenting, onDismiss: discardDraft) {
                if let draft {
                    FilesCopyPicker(file: draft.url) { saved in
                        message = saved ? "Recovery copy saved. Keep it private." : nil
                        presenting = false
                    }
                }
            }
        }
        .environment(\.listenerPalette, palette)
        .tint(palette.primary)
        .preferredColorScheme(appearance.scheme)
    }

    private func discardDraft() {
        draft?.discard()
        draft = nil
    }
}

/// Export a copy via Files. No folder access, retained grant or sharing sheet.
struct FilesCopyPicker: UIViewControllerRepresentable {
    let file: URL
    let finished: (Bool) -> Void

    func makeCoordinator() -> Coordinator { Coordinator(finished) }
    func makeUIViewController(context: Context) -> UIDocumentPickerViewController {
        let picker = UIDocumentPickerViewController(forExporting: [file], asCopy: true)
        picker.delegate = context.coordinator
        return picker
    }
    func updateUIViewController(_ controller: UIDocumentPickerViewController, context: Context) {}

    final class Coordinator: NSObject, UIDocumentPickerDelegate {
        private let finished: (Bool) -> Void
        init(_ finished: @escaping (Bool) -> Void) { self.finished = finished }
        func documentPicker(_ controller: UIDocumentPickerViewController, didPickDocumentsAt urls: [URL]) {
            finished(!urls.isEmpty)
        }
        func documentPickerWasCancelled(_ controller: UIDocumentPickerViewController) { finished(false) }
    }
}
