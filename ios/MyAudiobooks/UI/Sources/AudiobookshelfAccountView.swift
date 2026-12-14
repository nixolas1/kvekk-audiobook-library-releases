import SwiftUI

struct AudiobookshelfAccountView: View {
    @Environment(\.audiobookshelf) private var service
    @Environment(\.audiobookshelfDownloads) private var downloads
    @Environment(\.audiobookshelfProgress) private var progress
    @Environment(\.audiobookshelfUploader) private var uploader
    @State private var uploadBookID = ""
    @State private var uploadFolderID = ""
    @State private var confirmUpload = false
    @Environment(LibraryStore.self) private var library
    @Environment(PlaybackService.self) private var player
    @Environment(\.listenerOpenPlayer) private var openPlayer
    @State private var endpoint = ""
    @State private var username = ""
    @State private var password = ""
    @State private var apiKey = ""
    @State private var query = ""
    @State private var task: Task<Void, Never>?
    @State private var disconnect = false
    @State private var localError: String?
    var body: some View {
        Form {
            if let service {
                if let connection = service.connection {
                    Section("Connection") {
                        LabeledContent("Server", value: connection.endpoint.host ?? "")
                        LabeledContent("Account", value: connection.username)
                        Button("Refresh Libraries") { run { await service.refreshLibraries() } }
                        Button("Disconnect", role: .destructive) { disconnect = true }
                    }
                    Section("Book Library") {
                        ForEach(service.libraries) { item in
                            Button { do { try service.selectLibrary(item.id); run { await service.browse(query: "") } } catch { localError = error.localizedDescription } } label: {
                                HStack { Text(item.name); Spacer(); if connection.libraryID == item.id { Image(systemName: "checkmark") } }
                            }
                        }
                        if service.libraries.isEmpty && !service.busy { Text("No book libraries were returned. Check this account’s access and add media on your server.") }
                    }
                    if let progress {
                        Section("Listening Progress") {
                            Button("Sync Progress") { run { await progress.sync(activeBookID: player.currentBookID); await progress.refreshIdle(activeBookID: player.currentBookID) } }.disabled(progress.syncing)
                            if let error = progress.error { Text(error).foregroundStyle(.red) }
                            ForEach(progress.pending.filter { $0.conflict != nil }) { entry in
                                VStack(alignment: .leading) {
                                    Text(library.books.first(where: { $0.id == entry.bookID })?.title ?? "Saved book").font(.headline)
                                    Text("Phone: \(displaySeconds(entry.position)) seconds · Server: \(displaySeconds(entry.conflict?.position ?? 0)) seconds")
                                    HStack {
                                        Button("Use Phone") { do { try progress.resolve(id: entry.id, usePhone: true) } catch { localError = error.localizedDescription } }
                                        Button("Use Server") {
                                            if player.currentBookID == entry.bookID && player.isPlaying { localError = "Pause this book before applying server progress." }
                                            else { do { try progress.resolve(id: entry.id, usePhone: false) } catch { localError = error.localizedDescription } }
                                        }
                                    }
                                }
                            }
                            Text("Only confirmed listening is counted as session time. Conflicting positions require your choice; syncing is not an atomic server lock.").font(.footnote)
                        }
                    }
                    if connection.canUpload, let uploader, let selected = service.libraries.first(where: { $0.id == connection.libraryID }) {
                        Section("Send Local Audio to Server") {
                            Picker("Book", selection: $uploadBookID) {
                                Text("Choose a Book").tag("")
                                ForEach(library.books.filter { library.hasAudio($0) }) { Text($0.title).tag($0.id) }
                            }
                            Picker("Destination Folder", selection: $uploadFolderID) {
                                Text("Choose a Folder").tag("")
                                ForEach(selected.folders) { Text($0.name).tag($0.id) }
                            }
                            Button("Review Upload") { confirmUpload = true }.disabled(uploadBookID.isEmpty || uploadFolderID.isEmpty || uploader.busy)
                            if uploader.busy { ProgressView(value: Double(uploader.sent), total: Double(max(1, uploader.total))); Button("Cancel Upload", role: .cancel) { uploader.cancel() } }
                            if let result = uploader.result { Text(result) }
                        }
                    }
                    if connection.libraryID != nil {
                        Section("Browse Books") {
                            TextField("Search This Library", text: $query).onSubmit { run { await service.browse(query: query) } }
                            Button("Search") { run { await service.browse(query: query) } }
                            if service.books.isEmpty && !service.busy { Text(query.isEmpty ? "This library has no books to show." : "No books match this search.") }
                            ForEach(service.books) { book in
                                VStack(alignment: .leading, spacing: 8) {
                                    HStack(alignment: .top) {
                                        AudiobookshelfCoverView(service: service, itemID: book.id)
                                        VStack(alignment: .leading) { Text(book.title).font(.headline); Text(book.author).foregroundStyle(.secondary) }
                                    }
                                    Button("Stream") {
                                        run {
                                            do {
                                                let saved = try service.importItem(book)
                                                if player.currentBookID != saved.id || !player.isPlaying { await progress?.refreshBeforePlayback(bookID: saved.id) }
                                                if library.hasAudio(saved) {
                                                    try player.load(bookID: saved.id, title: saved.title, urls: library.urls(for: saved), trackIndex: saved.trackIndex, positionSeconds: saved.positionSeconds, trackTitles: saved.tracks.map(\.title))
                                                } else {
                                                    let first = try await service.streamSource(bookID: saved.id, trackIndex: max(0, saved.trackIndex))
                                                    guard let mapping = service.mapping(itemID: book.id) else { first.invalidate(); throw AudiobookshelfError.staleAccount }
                                                    guard mapping.tracks.indices.contains(saved.trackIndex) else { first.invalidate(); throw AudiobookshelfError.invalidResponse }
                                                    let index = saved.trackIndex
                                                    try await player.loadRemote(bookID: saved.id, title: saved.title, tracks: mapping.tracks.map { RemoteAudioTrack(title: $0.title, duration: $0.duration) }, trackIndex: index, position: saved.positionSeconds) { track in
                                                        if track == index, first.isValid { return first }
                                                        return try await service.streamSource(bookID: saved.id, trackIndex: track)
                                                    }
                                                }
                                                player.play(); openPlayer()
                                            } catch { localError = error.localizedDescription }
                                        }
                                    }
                                    Button("Add to Library") { do { _ = try service.importItem(book) } catch { localError = error.localizedDescription } }
                                    if connection.canDownload { Button("Download for Offline Listening") { do { _ = try downloads?.start(item: book) } catch { localError = error.localizedDescription } } }
                                }.padding(.vertical, 4)
                            }
                            if service.query.isEmpty && service.books.count < service.total { Button("Load More") { run { await service.browse(query: "", next: true) } } }
                        }
                    }
                } else {
                    Section("Connect Your Server") {
                        TextField("HTTPS Server URL", text: $endpoint).keyboardType(.URL).textInputAutocapitalization(.never).autocorrectionDisabled()
                        TextField("Username", text: $username).textContentType(.username).textInputAutocapitalization(.never).autocorrectionDisabled()
                        SecureField("Password", text: $password).textContentType(.password)
                        SecureField("API Key (Optional)", text: $apiKey).textInputAutocapitalization(.never).autocorrectionDisabled()
                        Text("Use your own HTTPS Audiobookshelf server. Credentials stay on this installation. An API key replaces username/password.").font(.footnote)
                        Button("Connect") {
                            let enteredPassword = password, enteredKey = apiKey; password = ""; apiKey = ""
                            run { await service.connect(endpoint: endpoint, username: username, password: enteredPassword, apiKey: enteredKey) }
                        }.disabled(endpoint.isEmpty || service.busy)
                    }
                }
                if service.busy { Section { ProgressView("Contacting Server…"); Button("Cancel", role: .cancel) { task?.cancel(); service.cancelLookup() } } }
                if let error = service.error ?? localError { Section { Text(error).foregroundStyle(.red) } }
            } else { Text("Audiobookshelf is unavailable until the local library opens.") }
            if let downloads {
                if let error = downloads.recoveryError { Section("Recovery") { Text(error).foregroundStyle(.red) } }
                Section("Server Downloads") {
                    ForEach(downloads.jobs) { job in
                        VStack(alignment: .leading, spacing: 6) {
                            Text(job.title).font(.headline); Text(job.state.rawValue.capitalized)
                            Text("\(job.completedTracks) tracks · \(ByteCountFormatter.string(fromByteCount: job.received, countStyle: .file)) received").font(.subheadline)
                            if let error = job.error { Text(error).foregroundStyle(.red) }
                            if job.state == .ready, let book = library.books.first(where: { $0.id == job.bookID }), library.hasAudio(book) {
                                Button("Play") { do { try player.load(bookID: book.id, title: book.title, urls: library.urls(for: book), trackIndex: book.trackIndex, positionSeconds: book.positionSeconds, trackTitles: book.tracks.map(\.title)); player.play(); openPlayer() } catch { localError = error.localizedDescription } }
                            } else if [.paused, .failed].contains(job.state) { Button("Resume") { downloads.resume(job.id) } }
                            else if job.state != .cancelled { Button("Pause") { downloads.pause(job.id) }; Button("Cancel Transfer", role: .destructive) { downloads.pause(job.id, cancel: true) } }
                        }
                    }
                }
            }
        }.navigationTitle("Audiobookshelf")
            .confirmationDialog("Upload These Local Files?", isPresented: $confirmUpload, titleVisibility: .visible) {
                Button("Upload") {
                    guard let book = library.books.first(where: { $0.id == uploadBookID }) else { return }
                    let files = library.urls(for: book).map { AudiobookshelfUploadInput(url: $0, filename: $0.lastPathComponent, mimeType: $0.pathExtension.lowercased() == "mp3" ? "audio/mpeg" : "audio/mp4") }
                    uploader?.send(book: book, files: files, folderID: uploadFolderID)
                }
                Button("Cancel", role: .cancel) {}
            } message: { Text("Local originals stay on this phone. Existing same-name server files may be replaced. Keep the app open; upload acceptance does not complete server scanning or link this book automatically.") }
            .task { await service?.refreshLibraries() }
            .onDisappear { task?.cancel(); service?.cancelLookup() }
            .confirmationDialog("Disconnect Audiobookshelf?", isPresented: $disconnect, titleVisibility: .visible) {
                Button("Disconnect", role: .destructive) { downloads?.disconnect(); do { try service?.disconnect() } catch { localError = error.localizedDescription } }
                Button("Cancel", role: .cancel) {}
            } message: { Text("Local books, completed audio and listening history are kept. Server operations stop.") }
    }
    private func run(_ operation: @escaping @MainActor () async -> Void) { task?.cancel(); task = Task { await operation() } }
}
private struct AudiobookshelfKey: EnvironmentKey { static let defaultValue: AudiobookshelfService? = nil }
private struct AudiobookshelfDownloadsKey: EnvironmentKey { static let defaultValue: AudiobookshelfDownloads? = nil }
extension EnvironmentValues {
    var audiobookshelf: AudiobookshelfService? { get { self[AudiobookshelfKey.self] } set { self[AudiobookshelfKey.self] = newValue } }
    var audiobookshelfDownloads: AudiobookshelfDownloads? { get { self[AudiobookshelfDownloadsKey.self] } set { self[AudiobookshelfDownloadsKey.self] = newValue } }
}

private struct AudiobookshelfProgressKey: EnvironmentKey { static let defaultValue: AudiobookshelfProgressOutbox? = nil }
private struct AudiobookshelfUploaderKey: EnvironmentKey { static let defaultValue: AudiobookshelfUploader? = nil }
extension EnvironmentValues {
    var audiobookshelfProgress: AudiobookshelfProgressOutbox? { get { self[AudiobookshelfProgressKey.self] } set { self[AudiobookshelfProgressKey.self] = newValue } }
    var audiobookshelfUploader: AudiobookshelfUploader? { get { self[AudiobookshelfUploaderKey.self] } set { self[AudiobookshelfUploaderKey.self] = newValue } }
}

private struct AudiobookshelfCoverView: View {
    let service: AudiobookshelfService
    let itemID: String
    @State private var image: UIImage?
    var body: some View {
        Group {
            if let image { Image(uiImage: image).resizable().scaledToFit() }
            else { Image(systemName: "book.closed").foregroundStyle(.secondary) }
        }.frame(width: 56, height: 72).accessibilityHidden(true)
            .task(id: itemID + service.generation.uuidString) {
                image = nil
                guard let file = try? await service.cacheCover(itemID: itemID), !Task.isCancelled else { return }
                image = UIImage(contentsOfFile: file.path)
            }
    }
}
