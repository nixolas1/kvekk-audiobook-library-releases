import SwiftUI

struct TorBoxTransfersView: View {
    @Environment(\.listenerPalette) private var palette
    @Environment(TorBoxAccountService.self) private var account
    @Environment(TorBoxTransferStore.self) private var transfers
    @Environment(DownloadStore.self) private var downloads
    @State private var adding = false
    var body: some View {
        ListenerFlow {
            Section {
                Text("TorBox prepares files in the cloud. Choose audio files here, then follow their local transfer in Downloads.").foregroundStyle(palette.onSurfaceVariant)
            }
            if transfers.drafts.isEmpty {
                ContentUnavailableView("No TorBox transfers", systemImage: "cloud", description: Text("Add a magnet link for an audiobook you can access."))
            }
            ForEach(transfers.drafts) { draft in
                NavigationLink { TorBoxTransferDetailView(id: draft.id) } label: {
                    VStack(alignment: .leading, spacing: 4) {
                        Text(draft.title).font(ListenerTypography.sans(16, weight: .semibold))
                        Text(torBoxStateLabel(draft.acceptedJob(in: downloads.jobs) == nil ? draft.state : .queued)).font(ListenerTypography.sans(14)).foregroundStyle(palette.onSurfaceVariant)
                    }
                }
            }
            if let error = transfers.errorMessage { Text(error).foregroundStyle(palette.onSurfaceVariant) }
        }.navigationTitle("TorBox Transfers").navigationBarTitleDisplayMode(.inline)
            .toolbar { Button("Add Transfer", systemImage: "plus") { adding = true }.disabled(!account.isSignedIn).accessibilityIdentifier("torbox-add-download") }
            .sheet(isPresented: $adding) { NavigationStack { TorBoxAddDownloadView() } }
    }
}

struct TorBoxTransferDetailView: View {
    @Environment(\.listenerPalette) private var palette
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
        ListenerFlow {
            if let draft = transfers.drafts.first(where: { $0.id == id }) {
                let job = draft.acceptedJob(in: downloads.jobs)
                let submitted = draft.state == .queued || job != nil
                Section {
                    Text(draft.title).font(ListenerTypography.sans(16, weight: .semibold))
                    if !submitted { Text(torBoxStateLabel(draft.state)).foregroundStyle(palette.onSurfaceVariant) }
                    if !submitted, draft.totalBytes > 0 {
                        ProgressView("Cloud File Data", value: min(1, max(0, Double(draft.cloudDownloadedBytes) / Double(draft.totalBytes))))
                            .accessibilityValue("\(ByteCountFormatter.string(fromByteCount: draft.cloudDownloadedBytes, countStyle: .file)) of \(ByteCountFormatter.string(fromByteCount: draft.totalBytes, countStyle: .file))")
                    }
                    if !submitted, let error = draft.errorMessage { Text(error).foregroundStyle(palette.onSurfaceVariant) }
                    if !submitted && draft.state != .cancelled { Button(checking ? "Checking…" : "Check Cloud Status") {
                        checking = true
                        checkGeneration = UUID(); let token = checkGeneration
                        checkTask = Task { await transfers.check(id: id); if checkGeneration == token { checking = false } }
                    }.disabled(checking || draft.reference == nil).frame(minHeight: 44).accessibilityIdentifier("torbox-check-status") }
                    if checking {
                        ProgressView("Checking Cloud Files")
                        Button("Stop Checking", role: .cancel) { checkGeneration = UUID(); checkTask?.cancel(); checking = false }.frame(minHeight: 44)
                    }
                }
                if submitted {
                    submittedFiles(draft, job: job)
                } else if !draft.files.isEmpty, draft.state == .choosing {
                    Section("Choose Audio Files") {
                        let eligible = Set(draft.files.filter { $0.isAudio && $0.expectedBytes > 0 }.map(\.id))
                        let reviewed = selected.intersection(eligible)
                        Text("\(reviewed.count) of \(eligible.count) Audio Files Selected")
                            .font(.subheadline).foregroundStyle(palette.onSurfaceVariant)
                        HStack {
                            Button { selected = eligible } label: { Text("Select All").frame(minHeight: 44).contentShape(Rectangle()) }.buttonStyle(.borderless).disabled(reviewed == eligible)
                            Spacer()
                            Button { selected = [] } label: { Text("Deselect All").frame(minHeight: 44).contentShape(Rectangle()) }.buttonStyle(.borderless).disabled(reviewed.isEmpty)
                        }
                        ForEach(draft.files.filter { $0.isAudio && $0.expectedBytes > 0 }, id: \.id) { file in
                            Toggle(isOn: Binding(get: { selected.contains(file.id) }, set: { value in
                                if value { selected.insert(file.id) } else { selected.remove(file.id) }
                            })) {
                                VStack(alignment: .leading, spacing: 4) {
                                    Text(file.sourcePath).font(.body)
                                    Text(ByteCountFormatter.string(fromByteCount: file.expectedBytes, countStyle: .file)).font(.caption).foregroundStyle(palette.onSurfaceVariant)
                                }.fixedSize(horizontal: false, vertical: true)
                            }.frame(minHeight: 44)
                        }
                        let bytes = draft.files.filter { reviewed.contains($0.id) }.reduce(Int64(0)) { $0 + $1.expectedBytes }
                        Text("Selected: \(ByteCountFormatter.string(fromByteCount: bytes, countStyle: .file))").font(ListenerTypography.sans(14))
                        Button(reviewed.count == 1 ? "Download 1 Selected File" : "Download \(reviewed.count) Selected Files") {
                            do { _ = try transfers.enqueue(id: id, selectedFileIDs: reviewed, downloads: downloads); message = nil }
                            catch { message = error.localizedDescription }
                        }.disabled(reviewed.isEmpty).accessibilityIdentifier("torbox-enqueue")
                    }
                }
                if !submitted && draft.state != .cancelled {
                    Section {
                        Button("Cancel Local Transfer", role: .destructive) { transfers.cancel(id: id) }
                            .foregroundStyle(.red)
                    } footer: {
                        Text("This does not delete a remote TorBox transfer or any library audio.")
                            .foregroundStyle(palette.onSurfaceVariant)
                    }
                }
            } else { Text("This transfer is no longer available.") }
            if let message { Section { Text(message).accessibilityIdentifier("torbox-transfer-error") } }
        }.listeningTerminalAnnouncement(transfers.drafts.first(where: { $0.id == id })?.listeningTerminalEvent)
            .navigationTitle("Transfer").navigationBarTitleDisplayMode(.inline)
            .onDisappear { checkGeneration = UUID(); checkTask?.cancel() }
    }

    @ViewBuilder private func submittedFiles(_ draft: TorBoxDraft, job: DownloadJob?) -> some View {
        Section {
            Text("Added to Downloads. \(status(for: job))")
                .font(.body.weight(.medium))
                .accessibilityIdentifier("torbox-transfer-status")
            NavigationLink("View Downloads") { DownloadsView(store: library, player: player) }
                .accessibilityIdentifier("torbox-view-downloads")
        }
        if let files = job?.torBoxAcquisition?.selected, !files.isEmpty {
            Section("Selected Audio") {
                let eligible = draft.files.filter { $0.isAudio && $0.expectedBytes > 0 }
                if files.allSatisfy({ eligible.contains($0) }) {
                    Text("\(files.count) of \(eligible.count) Audio Files Selected")
                        .font(.subheadline).foregroundStyle(palette.onSurfaceVariant)
                }
                ForEach(files, id: \.id) { file in
                    VStack(alignment: .leading, spacing: 4) {
                        Text(file.sourcePath)
                        Text(ByteCountFormatter.string(fromByteCount: file.expectedBytes, countStyle: .file))
                            .font(.caption).foregroundStyle(palette.onSurfaceVariant)
                    }
                }
                let bytes = files.reduce(Int64(0)) { $0 + $1.expectedBytes }
                Text("Selected: \(ByteCountFormatter.string(fromByteCount: bytes, countStyle: .file))").font(.subheadline)
            }
        }
    }

    private func status(for job: DownloadJob?) -> String {
        guard let job else { return "The download record is unavailable." }
        if job.state == .ready {
            guard job.isVisible(in: library),
                  let book = library.books.first(where: { $0.persistentModelID == job.libraryRecordID }),
                  library.hasAudio(book) else { return "This copy is no longer available." }
        }
        return job.stageLabel
    }
}

struct TorBoxAddDownloadView: View {
    @Environment(\.listenerPalette) private var palette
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
        ListenerFlow {
            Section {
                if let book { Text(book.title).font(ListenerTypography.sans(16, weight: .semibold)) }
                else { TextField("Book Title", text: $title).accessibilityIdentifier("torbox-book-title") }
                TextField("Magnet Link", text: $magnet, axis: .vertical).keyboardType(.URL).privacySensitive().textInputAutocapitalization(.never).autocorrectionDisabled().lineLimit(3...5).accessibilityIdentifier("torbox-magnet")
                Text("Creates one cloud transfer. If a request is interrupted, check TorBox before adding the link again.").font(ListenerTypography.sans(12)).foregroundStyle(palette.onSurfaceVariant)
            }
            Button(working ? "Adding…" : "Add Transfer") {
                working = true; error = nil
                creationTask = Task {
                    defer { working = false }
                    do {
                        try Task.checkCancellation()
                        let hash = try TorBoxAccountService.infoHash(magnet)
                        if let book, !library.books.contains(where: { $0.persistentModelID == book.persistentModelID }) {
                            throw LibraryError.missingBook
                        }
                        if try transfers.reusableDraft(infoHash: hash, targetBookID: book?.id, acquisitionBook: nil) != nil {
                            dismiss()
                            return
                        }
                        if let queued = downloads.jobs.first(where: { $0.state != .cancelled && $0.torBoxAcquisition?.remote.infoHash == hash && $0.isVisible(in: library) }) {
                            guard queued.libraryRecordID == book?.persistentModelID else { throw NativeTorrentError.conflictingDestination }
                            throw SourceError.invalid("This torrent is already in Downloads.")
                        }
                        try downloads.networkPolicy.requireTransferAllowed()
                        let target = try book ?? library.createLocalBook(title: title.trimmingCharacters(in: .whitespacesAndNewlines), author: "Unknown author")
                        submitted = true
                        _ = try await transfers.start(bookID: target.id, title: target.title, magnet: magnet)
                        dismiss()
                    } catch { self.error = error.localizedDescription }
                }
            }.disabled(working || submitted || (book == nil && title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty) || magnet.isEmpty).accessibilityIdentifier("torbox-create-transfer")
            if working { ProgressView("Adding Transfer to TorBox") }
            if let error { Text(error).foregroundStyle(palette.onSurfaceVariant) }
            if submitted && !working { Text("Close this form and check the saved transfer. Do not add the magnet again until its cloud status is known.").foregroundStyle(palette.onSurfaceVariant) }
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
