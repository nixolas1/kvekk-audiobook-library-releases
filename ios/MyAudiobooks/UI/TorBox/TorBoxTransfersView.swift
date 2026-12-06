import SwiftUI

struct TorBoxTransfersView: View {
    @Environment(TorBoxAccountService.self) private var account
    @Environment(TorBoxTransferStore.self) private var transfers
    @Environment(DownloadStore.self) private var downloads
    @State private var adding = false
    var body: some View {
        Form {
            Section {
                Text("TorBox prepares files in the cloud. Choose audio files here, then follow their local transfer in Downloads.").foregroundStyle(.secondary)
            }
            if transfers.drafts.isEmpty {
                ContentUnavailableView("No TorBox transfers", systemImage: "cloud", description: Text("Add a magnet link for an audiobook you can access."))
            }
            ForEach(transfers.drafts) { draft in
                NavigationLink { TorBoxTransferDetailView(id: draft.id) } label: {
                    VStack(alignment: .leading, spacing: 4) {
                        Text(draft.title).font(ListenerTypography.sans(16, weight: .semibold))
                        Text(torBoxStateLabel(draft.state)).font(ListenerTypography.sans(14)).foregroundStyle(.secondary)
                    }
                }
            }
            if let error = transfers.errorMessage { Text(error).foregroundStyle(.secondary) }
        }.navigationTitle("TorBox Transfers").navigationBarTitleDisplayMode(.inline)
            .toolbar { Button("Add Transfer", systemImage: "plus") { adding = true }.disabled(!account.isSignedIn).accessibilityIdentifier("torbox-add-download") }
            .sheet(isPresented: $adding) { NavigationStack { TorBoxAddDownloadView() } }
    }
}

struct TorBoxTransferDetailView: View {
    let id: String
    @Environment(LibraryStore.self) private var library
    @Environment(PlaybackService.self) private var player
    @Environment(TorBoxTransferStore.self) private var transfers
    @Environment(DownloadStore.self) private var downloads
    @State private var selected = Set<Int64>()
    @State private var message: String?
    @State private var checking = false
    @State private var checkTask: Task<Void, Never>?
    @State private var checkGeneration = UUID()
    var body: some View {
        Form {
            if let draft = transfers.drafts.first(where: { $0.id == id }) {
                Section {
                    Text(draft.title).font(ListenerTypography.sans(16, weight: .semibold))
                    Text(torBoxStateLabel(draft.state)).foregroundStyle(.secondary)
                    if draft.totalBytes > 0 {
                        ProgressView("Cloud File Data", value: min(1, max(0, Double(draft.cloudDownloadedBytes) / Double(draft.totalBytes))))
                            .accessibilityValue("\(ByteCountFormatter.string(fromByteCount: draft.cloudDownloadedBytes, countStyle: .file)) of \(ByteCountFormatter.string(fromByteCount: draft.totalBytes, countStyle: .file))")
                    }
                    if let error = draft.errorMessage { Text(error).foregroundStyle(.secondary) }
                    if draft.state == .queued { NavigationLink("View Downloads") { DownloadsView(store: library, player: player) } }
                    if draft.state != .queued { Button(checking ? "Checking…" : "Check Cloud Status") {
                        checking = true
                        checkGeneration = UUID(); let token = checkGeneration
                        checkTask = Task { await transfers.check(id: id); if checkGeneration == token { checking = false } }
                    }.disabled(checking || draft.reference == nil).frame(minHeight: 44).accessibilityIdentifier("torbox-check-status") }
                    if checking {
                        ProgressView("Checking Cloud Files")
                        Button("Stop Checking", role: .cancel) { checkGeneration = UUID(); checkTask?.cancel(); checking = false }.frame(minHeight: 44)
                    }
                }
                if !draft.files.isEmpty {
                    Section("Choose Audio Files") {
                        let eligible = Set(draft.files.filter { $0.isAudio && $0.expectedBytes > 0 }.map(\.id))
                        Text("\(selected.intersection(eligible).count) of \(eligible.count) Audio Files Selected")
                            .font(.subheadline).foregroundStyle(.secondary)
                        HStack {
                            Button { selected = eligible } label: { Text("Select All").frame(minHeight: 44).contentShape(Rectangle()) }.buttonStyle(.borderless).disabled(draft.state == .queued || selected == eligible)
                            Spacer()
                            Button { selected = [] } label: { Text("Deselect All").frame(minHeight: 44).contentShape(Rectangle()) }.buttonStyle(.borderless).disabled(draft.state == .queued || selected.isEmpty)
                        }
                        ForEach(draft.files.filter { $0.isAudio && $0.expectedBytes > 0 }, id: \.id) { file in
                            Toggle(isOn: Binding(get: { selected.contains(file.id) }, set: { value in
                                if value { selected.insert(file.id) } else { selected.remove(file.id) }
                            })) {
                                VStack(alignment: .leading, spacing: 4) {
                                    Text(file.sourcePath).font(.body)
                                    Text(ByteCountFormatter.string(fromByteCount: file.expectedBytes, countStyle: .file)).font(.caption).foregroundStyle(.secondary)
                                }.fixedSize(horizontal: false, vertical: true)
                            }.disabled(draft.state == .queued).frame(minHeight: 44)
                        }
                        let bytes = draft.files.filter { selected.contains($0.id) }.reduce(Int64(0)) { $0 + $1.expectedBytes }
                        Text("Selected: \(ByteCountFormatter.string(fromByteCount: bytes, countStyle: .file))").font(ListenerTypography.sans(14))
                        Button(selected.count == 1 ? "Download 1 Selected File" : "Download \(selected.count) Selected Files") {
                            do { _ = try transfers.enqueue(id: id, selectedFileIDs: selected, downloads: downloads); message = "Added to Downloads. Cloud preparation may still be in progress." }
                            catch { message = error.localizedDescription }
                        }.disabled(selected.isEmpty || draft.state == .queued).accessibilityIdentifier("torbox-enqueue")
                    }
                }
                if draft.state != .queued { Section { Button("Cancel Local Transfer", role: .destructive) { transfers.cancel(id: id) } } }
                Section { Text("This does not delete a remote TorBox transfer or any library audio.").font(ListenerTypography.sans(12)).foregroundStyle(.secondary) }
            } else { Text("This transfer is no longer available.") }
            if let message { Section { Text(message).accessibilityIdentifier("torbox-transfer-status") } }
        }.listeningTerminalAnnouncement(transfers.drafts.first(where: { $0.id == id })?.listeningTerminalEvent)
            .navigationTitle("Transfer").navigationBarTitleDisplayMode(.inline)
            .onDisappear { checkGeneration = UUID(); checkTask?.cancel() }
    }
}

struct TorBoxAddDownloadView: View {
    var book: LibraryBook? = nil
    @Environment(\.dismiss) private var dismiss
    @Environment(TorBoxTransferStore.self) private var transfers
    @Environment(DownloadStore.self) private var downloads
    @Environment(LibraryStore.self) private var library
    @State private var title = ""
    @State private var magnet = ""
    @State private var working = false
    @State private var error: String?
    @State private var submitted = false
    @State private var creationTask: Task<Void, Never>?
    var body: some View {
        Form {
            Section {
                if let book { Text(book.title).font(ListenerTypography.sans(16, weight: .semibold)) }
                else { TextField("Book Title", text: $title).accessibilityIdentifier("torbox-book-title") }
                TextField("Magnet Link", text: $magnet, axis: .vertical).keyboardType(.URL).privacySensitive().textInputAutocapitalization(.never).autocorrectionDisabled().lineLimit(3...5).accessibilityIdentifier("torbox-magnet")
                Text("Creates one cloud transfer. If a request is interrupted, check TorBox before adding the link again.").font(ListenerTypography.sans(12)).foregroundStyle(.secondary)
            }
            Button(working ? "Adding…" : "Add Transfer") {
                working = true; error = nil
                creationTask = Task {
                    defer { working = false }
                    do {
                        try Task.checkCancellation()
                        _ = try TorBoxAccountService.infoHash(magnet)
                        let target = try book ?? library.createLocalBook(title: title.trimmingCharacters(in: .whitespacesAndNewlines), author: "Unknown author")
                        submitted = true
                        _ = try await transfers.start(bookID: target.id, title: target.title, magnet: magnet)
                        dismiss()
                    } catch { self.error = error.localizedDescription }
                }
            }.disabled(working || submitted || (book == nil && title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty) || magnet.isEmpty).accessibilityIdentifier("torbox-create-transfer")
            if working { ProgressView("Adding Transfer to TorBox") }
            if let error { Text(error).foregroundStyle(.secondary) }
            if submitted && !working { Text("Close this form and check the saved transfer. Do not add the magnet again until its cloud status is known.").foregroundStyle(.secondary) }
        }.navigationTitle("Add Transfer").navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { creationTask?.cancel(); dismiss() } } }
            .interactiveDismissDisabled(working)
            .onDisappear { creationTask?.cancel(); magnet = "" }
    }
}

private func torBoxStateLabel(_ state: TorBoxDraftState) -> String {
    switch state {
    case .creating: "Adding to TorBox"
    case .waiting: "Preparing in the cloud"
    case .choosing: "Choose Audio Files"
    case .failed: "Needs attention"
    case .cancelled: "Cancelled locally"
    case .queued: "Added to Downloads"
    }
}
