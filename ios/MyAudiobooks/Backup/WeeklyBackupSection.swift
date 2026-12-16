import SwiftUI
import UniformTypeIdentifiers

struct WeeklyBackupSection: View {
    @Environment(\.listenerPalette) private var palette
    let manager: WeeklyBackupManager
    let exportRecovery: () -> Void
    @State private var choose = false
    @State private var picking = false
    @State private var selected: URL?
    @State private var confirmReplacement = false
    @State private var preparation: Task<Void, Never>?

    var body: some View {
        Section {
            Toggle("Weekly backup", isOn: Binding(get: { manager.enabled }, set: { enabled in
                if enabled { choose = true } else { manager.disable() }
            }))
            .disabled(manager.busy || (manager.hasRecovery && !manager.enabled))
            if let schedule = manager.schedule {
                VStack(alignment: .leading, spacing: 4) {
                    Text(schedule.destination.name)
                    Text("Last saved \(schedule.lastSuccess.formatted(date: .abbreviated, time: .shortened))")
                        .font(.subheadline).foregroundStyle(palette.onSurfaceVariant)
                }
            }
            if manager.isRunning { ProgressView("Saving backup…") }
            if let error = manager.errorMessage {
                Label(error, systemImage: "exclamationmark.triangle").font(.subheadline)
            }
            if manager.hasRecovery {
                Button("Save previous file…", action: exportRecovery)
            } else if manager.enabled {
                Button(manager.schedule?.error == nil ? "Back up now" : "Retry backup") {
                    Task { await manager.runNow() }
                }
                .disabled(manager.busy)
                Button("Change file…") { choose = true }.disabled(manager.busy)
            }
        } footer: {
            if manager.foregroundOnly {
                Text("Background backups are unavailable. Open Kvekk to update the file when it’s due.")
                    .foregroundStyle(palette.onSurfaceVariant)
            } else {
                Text("Saves now and updates the same file about once a week. iOS may delay a backup until you open Kvekk.")
                    .foregroundStyle(palette.onSurfaceVariant)
            }
        }
        .confirmationDialog("Choose a weekly backup file", isPresented: $choose, titleVisibility: .visible) {
            Button("Create file…") { pick(create: true) }
            Button("Use existing file…") { pick(create: false) }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("Each backup replaces the last one. Your file provider handles any cloud uploads.")
        }
        .sheet(isPresented: $picking, onDismiss: pickerDismissed) {
            WeeklyBackupPicker(draft: manager.draftURL) { url in
                selected = url
                picking = false
            }
        }
        .onDisappear { preparation?.cancel() }
        .alert("Replace this file?", isPresented: $confirmReplacement, presenting: selected) { url in
            Button("Replace and enable", role: .destructive) {
                selected = nil
                Task { await manager.finishSelection(url, overwriteConfirmed: true) }
            }
            Button("Cancel", role: .cancel) { selected = nil; manager.cancelSelection() }
        } message: { url in
            Text("Kvekk will replace “\(url.lastPathComponent)” now and on future backups. This won’t restore its contents.")
        }
    }

    private func pick(create: Bool) {
        selected = nil
        preparation = Task {
            defer { preparation = nil }
            guard await manager.beginSelection(create: create) else { return }
            guard !Task.isCancelled else { manager.cancelSelection(); return }
            picking = true
        }
    }

    private func pickerDismissed() {
        guard let url = selected else { manager.cancelSelection(); return }
        if manager.draftURL != nil {
            selected = nil
            Task { await manager.finishSelection(url) }
        } else {
            confirmReplacement = true
        }
    }
}

/// Move a new document or open an existing one in place. Copying would lose the editable URL.
private struct WeeklyBackupPicker: UIViewControllerRepresentable {
    let draft: URL?
    let selected: (URL?) -> Void

    func makeCoordinator() -> Coordinator { Coordinator(selected: selected) }

    func makeUIViewController(context: Context) -> UIDocumentPickerViewController {
        let picker: UIDocumentPickerViewController
        if let draft {
            picker = UIDocumentPickerViewController(forExporting: [draft], asCopy: false)
        } else {
            picker = UIDocumentPickerViewController(forOpeningContentTypes: [.json], asCopy: false)
        }
        picker.delegate = context.coordinator
        return picker
    }

    func updateUIViewController(_ picker: UIDocumentPickerViewController, context: Context) {}

    final class Coordinator: NSObject, UIDocumentPickerDelegate {
        let selected: (URL?) -> Void
        init(selected: @escaping (URL?) -> Void) { self.selected = selected }
        func documentPicker(_ controller: UIDocumentPickerViewController, didPickDocumentsAt urls: [URL]) {
            selected(urls.first)
        }
        func documentPickerWasCancelled(_ controller: UIDocumentPickerViewController) { selected(nil) }
    }
}
