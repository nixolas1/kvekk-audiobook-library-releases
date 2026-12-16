import SwiftUI

/// Uses the same local recording and account environment as the rest of Book details.
struct AudiobookshelfBookActions: View {
    @Environment(\.listenerPalette) private var palette
    let book: LibraryBook
    @Environment(\.audiobookshelf) private var service
    @Environment(\.audiobookshelfDownloads) private var downloads
    @Environment(\.audiobookshelfUploader) private var uploader
    @Environment(\.listenerOpenPlayer) private var openPlayer
    @Environment(PlaybackService.self) private var player
    @State private var loading: Task<Void, Never>?
    @State private var message: String?

    var body: some View {
        if let service, let scope = service.scope {
            let local = service.library.hasAudio(book)
            let mapping = service.mapping(bookID: book.id)
            let receipt = service.receipt(bookID: book.id)
            if !local, mapping != nil {
                VStack(alignment: .leading, spacing: 8) {
                    Button {
                        message = nil
                        let request = player.beginManualPlayRequest()
                        loading = Task {
                            defer { loading = nil }
                            do {
                                try service.requireCurrent(scope)
                                try await service.play(book: book, player: player, request: request)
                                openPlayer()
                            } catch is CancellationError { }
                            catch { if scope == service.scope { message = service.safe(error) } }
                        }
                    } label: {
                        Label(loading == nil ? "Stream from Audiobookshelf" : "Opening server audio…", systemImage: "play.fill")
                            .frame(maxWidth: .infinity, minHeight: 44)
                    }.listenerProminent().disabled(loading != nil)
                    if let downloads, service.connection?.canDownload == true {
                        if let job = downloads.visibleJobs.first(where: { $0.bookID == book.id && $0.state.isActive }) {
                            ProgressView("Downloading audio · \(job.completedTracks) tracks saved")
                            Button("Pause Download") { downloads.pause(job.id) }
                        } else {
                            Button("Download for Offline Listening", systemImage: "arrow.down.circle") {
                                do { try service.requireCurrent(scope); _ = try downloads.start(bookID: book.id) }
                                catch { message = service.safe(error) }
                            }.buttonStyle(.bordered)
                        }
                    }
                    if let message { Text(message).font(.footnote).foregroundStyle(.red) }
                }
                .onDisappear { loading?.cancel() }
            } else if local, let uploader, receipt != nil || (mapping == nil && service.connection?.canUpload == true),
                      AudiobookshelfArchivePlan.isPortable(book, library: service.library) {
                AudiobookshelfUploadAction(book: book, service: service, uploader: uploader)
            } else if !local, let receipt {
                Text(receipt.message).font(.footnote).foregroundStyle(palette.onSurfaceVariant)
            }
        }
    }
}

struct AudiobookshelfUploadAction: View {
    @Environment(\.listenerPalette) private var palette
    let book: LibraryBook
    let service: AudiobookshelfService
    let uploader: AudiobookshelfUploader
    @State private var review: AudiobookshelfArchivePlan?
    @State private var failure: String?

    private var action: String {
        if let receipt = service.receipt(bookID: book.id) {
            if book.finished && [.verified, .accepted, .removed].contains(receipt.status) { return "Verify and Delete Local Audio…" }
            return "Check Server Copy…"
        }
        return book.finished ? "Upload and Delete Local Audio…" : "Upload to Audiobookshelf…"
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            if uploader.visibleBookID == book.id, uploader.busy {
                AudiobookshelfUploadProgress(uploader: uploader)
            } else {
                if let info = failure ?? (uploader.visibleBookID == book.id ? uploader.result : nil) ?? service.receipt(bookID: book.id)?.message {
                    Text(info).font(.footnote).foregroundStyle(palette.onSurfaceVariant)
                }
                Button(action, systemImage: "icloud.and.arrow.up") {
                    failure = nil
                    do { review = try AudiobookshelfArchivePlan(book: book, service: service) }
                    catch { failure = service.safe(error) }
                }.disabled(uploader.busy)
            }
        }
        .sheet(item: $review) { plan in
            AudiobookshelfUploadReview(plan: plan, service: service, uploader: uploader)
        }
    }
}

private struct AudiobookshelfUploadReview: View {
    @Environment(\.listenerPalette) private var palette
    let plan: AudiobookshelfArchivePlan
    let service: AudiobookshelfService
    let uploader: AudiobookshelfUploader
    @Environment(PlaybackService.self) private var player
    @Environment(\.dismiss) private var dismiss
    @State private var folderID = ""
    @State private var failure: String?

    private var destination: AudiobookshelfLibrary? { service.libraries.first { $0.id == plan.scope.libraryID } }
    private var canRemove: Bool {
        plan.finished && (plan.prior == nil || plan.prior.map { [.accepted, .verified, .removed].contains($0.status) } == true)
    }
    private var canSend: Bool {
        !uploader.busy && service.scope == plan.scope && destination?.folders.contains(where: { $0.id == folderID }) == true
    }

    var body: some View {
        NavigationStack {
            ListenerFlow {
                Section {
                    Text(plan.title).font(.headline)
                    Text("\(plan.files.count) \(plan.files.count == 1 ? "file" : "files") · \(ByteCountFormatter.string(fromByteCount: plan.bytes, countStyle: .file))")
                        .foregroundStyle(palette.onSurfaceVariant)
                    if let user = service.connection {
                        LabeledContent("Account", value: user.username)
                        LabeledContent("Server", value: user.endpoint.host ?? "")
                    }
                }
                Section(destination?.name ?? "Destination") {
                    if service.busy { ProgressView("Finding folders…") }
                    else if let selected = destination, !selected.folders.isEmpty {
                        ForEach(selected.folders) { folder in
                            Button {
                                folderID = folder.id
                            } label: {
                                HStack {
                                    Text(folder.name).multilineTextAlignment(.leading)
                                    Spacer()
                                    if folder.id == folderID { Image(systemName: "checkmark") }
                                }.frame(minHeight: 36).contentShape(Rectangle())
                            }
                            .disabled(plan.prior != nil && plan.prior?.folderID != folder.id)
                            .accessibilityAddTraits(folderID == folder.id ? .isSelected : [])
                        }
                    } else { Text("No folders available. Check your server library and permissions.") }
                }
                Section {
                    if canRemove {
                        Button(plan.prior == nil ? "Upload and Delete Local Audio" : "Verify and Delete Local Audio", role: .destructive) {
                            submit(removing: true)
                        }
                    }
                    Button(plan.prior == nil ? "Upload and Keep Local Audio" : "Check and Keep Local Audio") {
                        submit(removing: false)
                    }
                } footer: {
                    if canRemove {
                        Text("Kvekk removes only the app’s copies after matching every file on the server. Your Library entry, progress and history stay on this phone.")
                    } else {
                        Text("Your local audio stays on this phone. A server scan can take a few minutes.")
                    }
                }.disabled(!canSend)
                if let message = failure ?? service.error { Text(message).foregroundStyle(.red) }
            }
            .navigationTitle(plan.prior == nil ? "Review Upload" : "Check Server Copy")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } } }
            .task {
                if service.libraries.isEmpty { await service.refreshLibraries() }
                guard plan.scope == service.scope, !Task.isCancelled else { return }
                if let prior = plan.prior { folderID = prior.folderID }
                else if let folders = destination?.folders, folders.count == 1 { folderID = folders[0].id }
            }
            .onChange(of: service.generation) { _, _ in dismiss() }
        }
    }

    private func submit(removing: Bool) {
        do {
            try plan.validate(service, removing: removing)
            if removing && player.currentBookID == plan.bookID && player.isPlaying { throw AudiobookshelfArchiveError.playing }
            uploader.send(plan: plan, folderID: folderID, removeLocal: removing) {
                guard player.currentBookID == plan.bookID else { return }
                guard !player.isPlaying else { throw AudiobookshelfArchiveError.playing }
                player.stop()
            }
            dismiss()
        } catch { failure = service.safe(error) }
    }
}

private struct AudiobookshelfUploadProgress: View {
    let uploader: AudiobookshelfUploader
    var body: some View {
        if uploader.total > 0 && uploader.sent < uploader.total {
            ProgressView(uploader.phase, value: Double(uploader.sent), total: Double(uploader.total))
        } else { ProgressView(uploader.phase) }
        Button("Cancel Upload", role: .cancel) { uploader.cancel() }.buttonStyle(.borderless)
    }
}

/// Shared between Downloads and the account page. Jobs from a different account or a
/// removed Library record cannot leak their titles or control another user's transfer.
struct AudiobookshelfTransfersSection: View {
    @Environment(\.listenerPalette) private var palette
    @Environment(\.audiobookshelf) private var service
    @Environment(\.audiobookshelfDownloads) private var downloads
    @Environment(\.audiobookshelfUploader) private var uploader
    @Environment(\.listenerOpenPlayer) private var openPlayer
    @Environment(PlaybackService.self) private var player
    @State private var failure: String?

    var body: some View {
        if let service {
            if let downloads, let recovery = downloads.recoveryError { Text(recovery).foregroundStyle(.red) }
            if let uploader, let id = uploader.visibleBookID, let book = service.library.books.first(where: { $0.id == id }) {
                Section("Audiobookshelf Upload") {
                    Text(book.title).font(.headline)
                    if uploader.busy { AudiobookshelfUploadProgress(uploader: uploader) }
                    else if service.library.hasAudio(book) {
                        AudiobookshelfUploadAction(book: book, service: service, uploader: uploader)
                    } else if let message = uploader.result ?? service.receipt(bookID: id)?.message {
                        Text(message).font(.footnote).foregroundStyle(palette.onSurfaceVariant)
                    }
                }
            }
            if let downloads, !downloads.visibleJobs.isEmpty {
                Section("Audiobookshelf Downloads") {
                    ForEach(downloads.visibleJobs) { job in
                        if let book = service.library.books.first(where: { $0.id == job.bookID }) {
                            VStack(alignment: .leading, spacing: 6) {
                                Text(job.title).font(.headline)
                                if job.state == .ready && service.library.hasAudio(book) {
                                    Button("Play", systemImage: "play.fill") {
                                        do {
                                            try player.load(bookID: book.id, title: book.title, urls: service.library.urls(for: book),
                                                trackIndex: book.trackIndex, positionSeconds: book.positionSeconds, trackTitles: book.tracks.map(\.title))
                                            player.play(); openPlayer()
                                        } catch { failure = error.localizedDescription }
                                    }
                                } else {
                                    Text(job.state == .ready ? "Local audio removed" : job.state.rawValue.capitalized)
                                    if let error = job.error { Text(error).foregroundStyle(.red) }
                                    if job.state.isActive {
                                        Text("\(job.completedTracks) tracks saved · \(ByteCountFormatter.string(fromByteCount: job.received, countStyle: .file))")
                                            .font(.footnote).foregroundStyle(palette.onSurfaceVariant)
                                        HStack(spacing: 24) {
                                            Button("Pause") { downloads.pause(job.id) }
                                            Button("Cancel", role: .destructive) { downloads.pause(job.id, cancel: true) }
                                        }
                                    } else if job.state == .paused || job.state == .failed {
                                        Button(job.state == .paused ? "Resume" : "Retry") { downloads.resume(job.id) }
                                    } else if job.state == .ready {
                                        Button("Download Again") {
                                            do { _ = try downloads.start(bookID: book.id) } catch { failure = service.safe(error) }
                                        }
                                    }
                                }
                            }.buttonStyle(.borderless).padding(.vertical, 4)
                        }
                    }
                    if let failure { Text(failure).foregroundStyle(.red) }
                }
            }
        }
    }
}

extension AudiobookshelfService {
    @MainActor func play(book: LibraryBook, player: PlaybackService, request: UUID) async throws {
        guard let mapping = mapping(bookID: book.id), liveBook(for: mapping) === book else {
            throw AudiobookshelfError.staleAccount
        }
        try await BookPlaybackCommand.play(book, library: library, player: player, server: self, request: request)
    }
}
