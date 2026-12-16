import SwiftUI

struct AudiobookshelfAccountView: View {
    @Environment(\.listenerPalette) private var palette
    @Environment(\.audiobookshelf) private var service
    @Environment(\.audiobookshelfDownloads) private var downloads
    @Environment(\.audiobookshelfProgress) private var progress
    @Environment(\.audiobookshelfUploader) private var uploader
    @Environment(LibraryStore.self) private var library
    @Environment(PlaybackService.self) private var player
    @Environment(\.listenerOpenPlayer) private var openPlayer
    @State private var uploadBookID = ""
    @State private var endpoint = ""
    @State private var username = ""
    @State private var password = ""
    @State private var apiKey = ""
    @State private var query = ""
    @State private var task: Task<Void, Never>?
    @State private var disconnect = false
    @State private var confirmImport = false
    @State private var localError: String?

    var body: some View {
        ListenerFlow {
            if let service {
                if let connection = service.connection {
                    connectionControls(service, connection)
                    if let progress { progressControls(progress) }
                    if connection.libraryID != nil { browseControls(service, connection) }
                    if connection.canUpload, connection.libraryID != nil, let uploader {
                        uploadControls(service, uploader)
                    }
                } else { signIn(service) }
                if service.busy {
                    Section {
                        ProgressView(service.syncMessage ?? "Contacting server…")
                        Button("Cancel", role: .cancel) { task?.cancel(); service.cancelLookup() }
                    }
                } else if let message = service.syncMessage { Text(message).foregroundStyle(palette.onSurfaceVariant) }
                if let error = service.error ?? localError { Section { Text(error).foregroundStyle(.red) } }
            } else { Text("Audiobookshelf is unavailable until the local library opens.") }
            AudiobookshelfTransfersSection()
        }
        .navigationTitle("Audiobookshelf")
        .task {
            guard let service, service.connection != nil, !service.busy else { return }
            await service.refreshLibraries()
            if !Task.isCancelled, service.scope != nil, service.books.isEmpty, service.error == nil { await service.browse(query: "") }
        }
        .onChange(of: service?.generation) { _, _ in
            query = ""; uploadBookID = ""; confirmImport = false; localError = nil
        }
        .onDisappear { task?.cancel() }
        .confirmationDialog("Disconnect Audiobookshelf?", isPresented: $disconnect, titleVisibility: .visible) {
            Button("Disconnect", role: .destructive) {
                task?.cancel(); uploader?.cancel(); downloads?.disconnect()
                do { try service?.disconnect() } catch { localError = error.localizedDescription }
            }
            Button("Cancel", role: .cancel) {}
        } message: { Text("Local books, completed audio and listening history stay on this phone.") }
        .confirmationDialog("Import all \(service?.total ?? 0) books?", isPresented: $confirmImport, titleVisibility: .visible) {
            Button("Import All Books") {
                guard let service else { return }
                run { await service.syncLibrary(activeBookID: player.currentBookID, currentBookID: { player.currentBookID }) }
            }
            Button("Cancel", role: .cancel) {}
        } message: { Text("Adds books and syncs listening positions. Audio downloads only when you choose it.") }
    }

    @ViewBuilder private func connectionControls(_ service: AudiobookshelfService, _ connection: AudiobookshelfConnection) -> some View {
        Section("Connection") {
            LabeledContent("Server", value: connection.endpoint.host ?? "")
            LabeledContent("Account", value: connection.username)
            Button("Refresh Libraries") { run { await service.refreshLibraries() } }.disabled(service.busy)
            Button("Disconnect", role: .destructive) { disconnect = true }
                .foregroundStyle(.red)
        }
        Section("Book Library") {
            ForEach(service.libraries) { item in
                Button {
                    do { try service.selectLibrary(item.id); query = ""; run { await service.browse(query: "") } }
                    catch { localError = error.localizedDescription }
                } label: {
                    HStack { Text(item.name); Spacer(); if connection.libraryID == item.id { Image(systemName: "checkmark") } }
                        .frame(minHeight: 36).contentShape(Rectangle())
                }
                .accessibilityAddTraits(connection.libraryID == item.id ? .isSelected : [])
            }
            if service.libraries.isEmpty && !service.busy { Text("No book libraries found. Check this account’s access on the server.") }
        }
    }

    private func signIn(_ service: AudiobookshelfService) -> some View {
        Section("Connect Your Server") {
            TextField("HTTPS Server URL", text: $endpoint).keyboardType(.URL).textInputAutocapitalization(.never).autocorrectionDisabled()
            TextField("Username", text: $username).textContentType(.username).textInputAutocapitalization(.never).autocorrectionDisabled()
            SecureField("Password", text: $password).textContentType(.password)
            SecureField("API Key (Optional)", text: $apiKey).textInputAutocapitalization(.never).autocorrectionDisabled()
            Text("Use your HTTPS server and either a password or an API key. Credentials stay on this phone.").font(.footnote)
            Button("Connect") {
                let enteredPassword = password, enteredKey = apiKey
                password = ""; apiKey = ""
                run {
                    await service.connect(endpoint: endpoint, username: username, password: enteredPassword, apiKey: enteredKey)
                    if service.scope != nil, service.error == nil, !Task.isCancelled { await service.browse(query: "") }
                }
            }.disabled(endpoint.isEmpty || service.busy)
        }
    }

    private func progressControls(_ progress: AudiobookshelfProgressOutbox) -> some View {
        Section("Listening Progress") {
            Button(progress.syncing ? "Syncing Progress…" : "Sync Progress") {
                run {
                    await progress.sync(activeBookID: player.currentBookID)
                    if !Task.isCancelled { await progress.refreshIdle(activeBookID: player.currentBookID, currentBookID: { player.currentBookID }) }
                }
            }.disabled(progress.syncing)
            if let error = progress.error { Text(error).foregroundStyle(.red) }
            ForEach(progress.activePending.filter { $0.conflict != nil }) { entry in
                VStack(alignment: .leading, spacing: 8) {
                    Text(library.books.first(where: { $0.id == entry.bookID })?.title ?? "Saved book").font(.headline)
                    Text("Keep the position from this phone or the server.")
                    HStack(spacing: 16) {
                        Button("Phone · \(clockLabel(entry.position))") {
                            do { try progress.resolve(id: entry.id, usePhone: true) } catch { localError = error.localizedDescription }
                        }
                        Button("Server · \(clockLabel(entry.conflict?.position ?? 0))") {
                            if player.currentBookID == entry.bookID && player.isPlaying {
                                localError = "Pause this book before applying server progress."
                            } else {
                                if player.currentBookID == entry.bookID { player.stop() }
                                do { try progress.resolve(id: entry.id, usePhone: false) } catch { localError = error.localizedDescription }
                            }
                        }
                    }.buttonStyle(.bordered)
                }
            }
        }
    }

    @ViewBuilder private func uploadControls(_ service: AudiobookshelfService, _ uploader: AudiobookshelfUploader) -> some View {
        let candidates = library.books.filter { service.mapping(bookID: $0.id) == nil && AudiobookshelfArchivePlan.isPortable($0, library: library) }
        if !candidates.isEmpty {
            Section("Send Local Audio to Server") {
                Picker("Book", selection: $uploadBookID) {
                    Text("Choose a Book").tag("")
                    ForEach(candidates) { Text($0.title).tag($0.id) }
                }
                if let book = candidates.first(where: { $0.id == uploadBookID }), uploader.visibleBookID != book.id {
                    AudiobookshelfUploadAction(book: book, service: service, uploader: uploader)
                }
            }
        }
    }

    private func browseControls(_ service: AudiobookshelfService, _ connection: AudiobookshelfConnection) -> some View {
        Section("Browse Books") {
            if service.query.isEmpty, service.total > 0 {
                Button("Import All Books (\(service.total))", systemImage: "books.vertical") { confirmImport = true }
                    .disabled(service.busy)
            }
            TextField("Search This Library", text: $query).onSubmit { run { await service.browse(query: query) } }
            Button("Search") { run { await service.browse(query: query) } }
            if !service.query.isEmpty {
                Button("Show All Books") { query = ""; run { await service.browse(query: "") } }
            }
            if service.books.isEmpty && !service.busy && service.error == nil {
                Text(service.query.isEmpty ? "This library has no books to show." : "No books match this search.")
            }
            ForEach(service.books) { item in
                VStack(alignment: .leading, spacing: 8) {
                    HStack(alignment: .top) {
                        AudiobookshelfCoverView(service: service, itemID: item.id)
                        VStack(alignment: .leading) { Text(item.title).font(.headline); Text(item.author).foregroundStyle(palette.onSurfaceVariant) }
                    }
                    let existing = service.mapping(itemID: item.id).flatMap { service.liveBook(for: $0) }
                    let local = existing.map { library.hasAudio($0) } == true
                    Button(local ? "Play" : "Stream", systemImage: "play.fill") {
                        let request = player.beginManualPlayRequest()
                        perform(item, service: service, playRequest: request) { saved in
                            try await service.play(book: saved, player: player, request: request)
                            openPlayer()
                        }
                    }
                    if existing == nil {
                        Button("Add to Library", systemImage: "plus") { perform(item, service: service) { _ in } }
                    } else { Label("In Library", systemImage: "checkmark").font(.footnote).foregroundStyle(palette.onSurfaceVariant) }
                    if !local && connection.canDownload, let downloads {
                        Button("Download for Offline Listening", systemImage: "arrow.down.circle") {
                            perform(item, service: service) { saved in _ = try downloads.start(bookID: saved.id) }
                        }
                    }
                }.buttonStyle(.borderless).padding(.vertical, 4)
            }
            if service.query.isEmpty && service.books.count < service.total {
                Button("Load More") { run { await service.browse(query: "", next: true) } }.disabled(service.busy)
            }
        }
    }

    private func perform(_ item: AudiobookshelfItem, service: AudiobookshelfService, playRequest: UUID? = nil,
                         action: @escaping @MainActor (LibraryBook) async throws -> Void) {
        guard let scope = service.scope, let client = service.client else { return }
        run {
            do {
                try service.requireCurrent(scope)
                if let playRequest {
                    guard player.manualIntentGeneration == playRequest else { return }
                    if let mapping = service.mapping(itemID: item.id), mapping.unavailable != true,
                       let saved = service.liveBook(for: mapping) {
                        // A mapped download remains playable if the server is offline.
                        try await action(saved)
                        return
                    }
                }
                let expanded = item.tracks.isEmpty ? try await client.item(item.id) : item
                try service.requireCurrent(scope)
                if let playRequest, player.manualIntentGeneration != playRequest { return }
                guard !expanded.tracks.isEmpty else { throw AudiobookshelfError.missingItem }
                let saved = try service.importItem(expanded)
                try await action(saved)
            } catch is CancellationError { }
            catch { if service.scope == scope { localError = service.safe(error) } }
        }
    }

    private func run(_ operation: @escaping @MainActor () async -> Void) {
        task?.cancel(); localError = nil
        task = Task { guard !Task.isCancelled else { return }; await operation() }
    }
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
    @Environment(\.listenerPalette) private var palette
    let service: AudiobookshelfService
    let itemID: String
    @State private var image: UIImage?
    var body: some View {
        Group {
            if let image { Image(uiImage: image).resizable().scaledToFit() }
            else { Image(systemName: "book.closed").foregroundStyle(palette.onSurfaceVariant) }
        }.frame(width: 56, height: 72).accessibilityHidden(true)
            .task(id: itemID + service.generation.uuidString) {
                image = nil
                guard let file = try? await service.cacheCover(itemID: itemID), !Task.isCancelled else { return }
                image = UIImage(contentsOfFile: file.path)
            }
    }
}
