import SwiftUI
import SharedCore
import UniformTypeIdentifiers

/// Keep hidden Library inputs stable without reading observed model progress.
enum LibraryProjectionInput {
    static func select(isActive: Bool, cached: LibraryProjectionRequest?,
                       empty: @autoclosure () -> LibraryProjectionRequest,
                       current: () -> LibraryProjectionRequest) -> LibraryProjectionRequest {
        isActive ? current() : cached ?? empty()
    }
}

struct LibraryBrowserView: View {
    @Bindable var store: LibraryStore
    @Bindable var player: PlaybackService
    @Bindable var catalog: SourceCatalog
    @Binding var showPlayer: Bool
    @Binding var query: String
    let discover: () -> Void
    let browseSeries: (String) -> Void
    let importAudio: () -> Void
    var searchExplore: ((String) -> Void)? = nil
    @Environment(\.listenerPalette) private var palette
    @Environment(\.listenerOpenPlayer) private var openPlayer
    @Environment(\.listenerOpenBook) private var openBook
    @Environment(DownloadStore.self) private var downloads
    @Environment(NativeTorrentStore.self) private var torrents
    @Environment(TorBoxTransferStore.self) private var cloud
    @AppStorage("library.sort") private var sort = "added"
    @AppStorage("library.status") private var status = "all"
    @AppStorage("library.source") private var legacySource = "all"
    @AppStorage("library.excludedSources") private var excludedRaw = ""
    @AppStorage("library.display") private var display = "series"
    @State private var deletingAudioIDs: [String]?
    @State private var searchOpen = false
    @State private var choosingFolder = false
    @State private var folderService: FolderImportService?
    @State private var refreshing = false
    @State private var refreshMessage: String?
    @Environment(AudibleAccountService.self) private var audible
    @State private var showDownloads = false
    @State private var projection: LibraryProjectionResult?
    @State private var completedRequest: LibraryProjectionRequest?
    @State private var lastActiveRequest: LibraryProjectionRequest?
    @Environment(\.scenePhase) private var scenePhase
    private struct ProjectionTask: Hashable { let request: LibraryProjectionRequest; let active: Bool }
    @State private var pending: PendingAction?
    private struct PendingAction { let action: BookMutation; let ids: [String] }
    private var excluded: Set<String> { Set(excludedRaw.split(separator: "|").map(String.init)) }
    private var sourceIDs: [String] { Array(Set(store.books.map { $0.sourceID ?? "local" })).sorted() }
    private var request: LibraryProjectionRequest {
        LibraryProjectionRequest(items: store.books.map { book in LibraryProjectionItem(id: book.id, title: book.title, author: book.author, series: book.series, source: book.sourceID ?? "local", added: book.addedAt, played: book.lastPlayedAt, finished: book.finished, directory: book.audioDirectory ?? book.id, filenames: book.tracks.map(\.filename), started: book.trackIndex > 0 || book.positionSeconds > 0, release: book.releaseDate, duration: book.durationSeconds, size: book.recordingSizeBytes > 0 ? book.recordingSizeBytes : book.tracks.reduce(Int64(0)) { sum, track in let result = sum.addingReportingOverflow(max(0, track.sizeBytes)); return result.overflow ? Int64.max : result.partialValue }) }, root: store.audioRoot, query: query, status: status, source: excluded.isEmpty ? legacySource : "__exclude:" + excluded.sorted().joined(separator: "|"), sort: sort)
    }
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    var body: some View {
        let snapshot = LibraryProjectionInput.select(isActive: scenePhase == .active, cached: lastActiveRequest,
            empty: LibraryProjectionRequest(items: [], root: store.audioRoot, query: "", status: "all", source: "all", sort: "added"),
            current: { request })
        let lookup = Dictionary(uniqueKeysWithValues: store.books.map { ($0.id, $0) })
        let books = (projection?.ids ?? []).compactMap { lookup[$0] }
        let preparing = completedRequest != snapshot && !store.books.isEmpty
        VStack(spacing: 0) {
            filters(count: books.count)
            if let refreshMessage { Text(refreshMessage).font(ListenerTypography.bodySmall).foregroundStyle(palette.onSurfaceVariant).padding(.horizontal, 24).padding(.vertical, 4) }
            if showDownloads { DownloadsView(store: store, player: player) }
            else if !books.isEmpty && (display == "list" || dynamicTypeSize.isAccessibilitySize) {
                List {
                    libraryControls.listRowInsets(EdgeInsets()).listRowSeparator(.hidden)
                    ForEach(books) { row($0) }
                    if !store.follows.isEmpty {
                        Section("Following") {
                            ForEach(store.follows, id: \.id) { follow in Button(follow.name) { browseSeries(follow.name) } }
                        }
                    }
                }.listStyle(.plain).refreshable { await refreshLibrary() }
                    .opacity(preparing ? 0 : 1).allowsHitTesting(!preparing).accessibilityHidden(preparing)
                    .overlay { if preparing { ProgressView("Loading library…").frame(maxWidth: .infinity, maxHeight: .infinity) } }
            }
            else {
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: 4) {
                        libraryControls
                        if books.isEmpty {
                            if store.books.isEmpty { ListenerEmptyShelf(action: discover) }
                            else {
                                VStack(spacing: 12) {
                                    Text(query.isEmpty ? "No books here yet" : "No books match “\(query)”").font(ListenerTypography.serif(22))
                                    Text(query.isEmpty ? "Books matching this filter will appear here." : "Try your sources, or clear the search.").font(ListenerTypography.bodyMedium).foregroundStyle(palette.onSurfaceVariant)
                                    if !query.isEmpty { Button("Search in Explore") { if let searchExplore { searchExplore(query) } else { discover() } }.buttonStyle(.borderedProminent) }
                                    Button("Show all books") { query = ""; status = "all"; legacySource = "all"; excludedRaw = "" }.foregroundStyle(palette.primary)
                                }.frame(maxWidth: .infinity).padding(24)
                            }
                        } else if display == "series" && !dynamicTypeSize.isAccessibilitySize {
                            ForEach(projection?.keys ?? [], id: \.self) { key in
                                let members = (projection?.shelves[key] ?? []).compactMap { lookup[$0] }
                                shelf(key: key, books: members)
                            }
                        } else { ForEach(books) { row($0) } }
                        if !store.follows.isEmpty {
                            Text("Following").font(ListenerTypography.serif(24)).padding(.horizontal, 24).padding(.top, 18)
                            ForEach(store.follows, id: \.id) { follow in
                                HStack { Button { browseSeries(follow.name) } label: { Text(follow.name).font(ListenerTypography.serif(16)).frame(maxWidth: .infinity, minHeight: 44, alignment: .leading).contentShape(Rectangle()) }.buttonStyle(.borderless); Spacer(); Button { do { try store.unfollow(kind: follow.kind, name: follow.name) } catch { store.errorMessage = error.localizedDescription } } label: { Image(systemName: "xmark").frame(width: 48, height: 48).contentShape(Rectangle()) }.accessibilityLabel("Unfollow \(follow.name)") }.padding(.leading, 24).padding(.trailing, 12)
                            }
                        }
                    }.padding(.bottom, 24)
                }.refreshable { await refreshLibrary() }.opacity(preparing ? 0 : 1).allowsHitTesting(!preparing).accessibilityHidden(preparing)
                    .overlay { if preparing { ProgressView("Loading library…").frame(maxWidth: .infinity, maxHeight: .infinity) } }
            }
        }.listenerPage().navigationTitle("Library").navigationBarTitleDisplayMode(.inline)
        .searchable(text: $query, prompt: "Search Your Library")
        .toolbar {
            ToolbarItem(placement: .principal) {
                HStack(spacing: 8) {
                    Image("KvekkMark").resizable().scaledToFit().frame(width: 22, height: 22).foregroundStyle(palette.primary).accessibilityHidden(true)
                    Text("Library").font(.headline)
                }.accessibilityElement(children: .combine).accessibilityAddTraits(.isHeader)
            }
            ToolbarItem(placement: .topBarTrailing) {
                Menu { Button("Import Audio Files", systemImage: "square.and.arrow.down", action: importAudio); Button("Import or rescan folder", systemImage: "folder") { choosingFolder = true } } label: { Label("Library Options", systemImage: "ellipsis") }
            }
        }
        .fileImporter(isPresented: $choosingFolder, allowedContentTypes: [.folder]) { result in
            guard case .success(let url) = result else { return }
            Task {
                let service = audioFolders
                await service.choose(url)
                if service.errorMessage == nil { await service.importSelected() }
                refreshMessage = service.errorMessage ?? service.message
            }
        }
        .task(id: ProjectionTask(request: snapshot, active: scenePhase == .active)) {
            guard scenePhase == .active else { return }
            lastActiveRequest = snapshot
            let result = await Task.detached(priority: .userInitiated) { LibraryProjection.prepare(snapshot) }.value
            guard !Task.isCancelled, scenePhase == .active, snapshot == request else { return }
            projection = result; completedRequest = snapshot
        }
        .sheet(isPresented: Binding(get: { deletingAudioIDs != nil }, set: { if !$0 { deletingAudioIDs = nil } })) {
            if let ids = deletingAudioIDs { NavigationStack { LibraryFileDeletionView(bookIDs: Set(ids), library: store).toolbar { ToolbarItem(placement: .cancellationAction) { Button("Close") { deletingAudioIDs = nil } } } } }
        }
        .confirmationDialog(confirmationTitle, isPresented: Binding(get: { pending != nil }, set: { if !$0 { pending = nil } }), titleVisibility: .visible) {
            if let pending { Button(pending.action.label, role: pending.action.destructive ? .destructive : nil) { perform(pending) } }
        } message: { Text(pending?.action == .removeLibrary ? "Audio files are kept. Saved books and listening history are removed." : pending?.action == .deleteAudio ? "Only app copies are deleted. Original files, saved books and listening positions are kept." : "Audio and listening positions are kept.") }
    }
    private var audioFolders: FolderImportService {
        if let folderService { return folderService }
        let service = FolderImportService(library: store)
        folderService = service
        return service
    }
    private func refreshLibrary(includeProviders: Bool = true) async {
        guard !refreshing else { return }
        refreshing = true
        defer { refreshing = false }
        refreshMessage = nil
        let service = audioFolders
        var operations = service.folders.map { folder in
            LibraryRefreshCoordinator.Operation(name: folder.name) {
                await service.scan(id: folder.id)
                try Task.checkCancellation()
                if let error = service.errorMessage { throw SourceError.invalid(error) }
                await service.importSelected()
                try Task.checkCancellation()
                if let error = service.errorMessage { throw SourceError.invalid(error) }
            }
        }
        if includeProviders && audible.isSignedIn && !audible.isWorking {
            operations.append(LibraryRefreshCoordinator.Operation(name: "Audible") { try await audible.refreshLibrary() })
        }
        let result = await LibraryRefreshCoordinator.refresh(operations)
        guard !result.cancelled else { return }
        refreshMessage = result.failures.isEmpty ? "Library refreshed." : result.failures.joined(separator: "\n")

    }
    private var confirmationTitle: String {
        guard let pending else { return "Book Action" }
        let subject: String
        if pending.ids.count == 1 {
            subject = store.books.first(where: { $0.id == pending.ids.first }).map { "“\($0.title)”" } ?? "This Book"
        } else {
            subject = "\(pending.ids.count) Books"
        }
        switch pending.action {
        case .finished: return "Mark \(subject) Finished?"
        case .unread: return "Mark \(subject) Unread?"
        case .deleteAudio: return "Delete Downloaded Audio for \(subject)?"
        case .removeLibrary: return "Remove \(subject) from Library?"
        }
    }
    private var collectionSelection: Binding<String> {
        Binding(get: { showDownloads ? "downloads" : status }, set: { value in
            showDownloads = value == "downloads"
            if value != "downloads" { status = value }
        })
    }
    private var collectionTitle: String {
        ["all": "All Books", "downloads": "Downloads", "downloaded": "On Device", "missing": "Saved", "notStarted": "Not Started", "finished": "Finished"][collectionSelection.wrappedValue] ?? "All Books"
    }
    private var sortTitle: String {
        ["title": "Title", "author": "Author", "recent": "Recently Played", "played": "Recently Played", "release": "Release Date", "duration": "Duration", "size": "Size"][sort] ?? "Newest Added"
    }
    private func bookCount(_ count: Int) -> String {
        let total = store.books.count
        if count == total { return "\(count) \(count == 1 ? "book" : "books")" }
        return "\(count) of \(total) \(total == 1 ? "book" : "books")"
    }
    private func filters(count: Int) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack(spacing: 12) {
                Menu {
                    Picker("Library", selection: collectionSelection) {
                        Text("All Books").tag("all"); Text("Downloads").tag("downloads"); Text("On Device").tag("downloaded")
                        Text("Saved").tag("missing"); Text("Not Started").tag("notStarted"); Text("Finished").tag("finished")
                    }
                } label: {
                    HStack(spacing: 8) {
                        Text(collectionTitle).font(.title2.weight(.semibold))
                        Image(systemName: "chevron.up.chevron.down").font(.system(size: 12, weight: .semibold))
                    }.foregroundStyle(palette.onSurface).frame(minHeight: 44, alignment: .leading).contentShape(Rectangle())
                }.accessibilityLabel("Library collection").accessibilityValue(collectionTitle)
                Spacer(minLength: 8)
            }
            if !showDownloads { Text(bookCount(count)).font(.footnote).foregroundStyle(palette.onSurfaceVariant) }
        }.padding(.horizontal, 24).padding(.top, 4).padding(.bottom, 8)
    }
    private var libraryControls: some View {
        VStack(alignment: .leading, spacing: 0) {
            if status == "downloaded" {
                HStack { sortControls; Spacer() }
                HStack(spacing: 12) { sourceControls; Spacer(); scanFoldersControl; displayControls }
            } else {
                ViewThatFits(in: .horizontal) {
                    HStack(spacing: 12) { sortControls; Spacer(minLength: 8); sourceControls; displayControls }
                    VStack(alignment: .leading, spacing: 0) {
                        HStack { sortControls; Spacer() }
                        HStack(spacing: 12) { sourceControls; Spacer(); displayControls }
                    }
                }
            }
        }.padding(.horizontal, 24).padding(.vertical, 4)
    }
    private var sortControls: some View {
            Menu {
                Picker("Sort library", selection: $sort) {
                    Text("Newest Added").tag("added"); Text("Recently Played").tag("recent"); Text("Title").tag("title")
                    Text("Author").tag("author"); Text("Release Date").tag("release"); Text("Duration").tag("duration"); Text("Size").tag("size")
                }
            } label: {
                HStack(spacing: 6) {
                    Image(systemName: "arrow.up.arrow.down").font(.body)
                    Text(sortTitle).font(.subheadline.weight(.medium))
                    Image(systemName: "chevron.down").font(.system(size: 11, weight: .semibold))
                }.foregroundStyle(palette.onSurface).frame(minWidth: 44, minHeight: 44).fixedSize(horizontal: true, vertical: false).contentShape(Rectangle())
            }.accessibilityLabel("Sort library").accessibilityValue(sortTitle)
    }
    private var scanFoldersControl: some View {
        Button {
            if audioFolders.folders.isEmpty { choosingFolder = true } else { Task { await refreshLibrary(includeProviders: false) } }
        } label: {
            Image(systemName: "arrow.clockwise").frame(width: 44, height: 44).contentShape(Rectangle())
        }.disabled(refreshing).accessibilityLabel("Scan audiobook folders").accessibilityIdentifier("library-scan-folders")
    }
    private var sourceFilterActive: Bool { !excluded.isEmpty || legacySource != "all" }
    private var sourceControls: some View {
        Menu {
            Button("All Sources") { excludedRaw = ""; legacySource = "all" }
            ForEach(sourceIDs, id: \.self) { id in
                Toggle(sourceName(id), isOn: Binding(get: { !excluded.contains(id) }, set: { shown in
                    var next = excluded
                    if shown { next.remove(id) } else { next.insert(id) }
                    excludedRaw = next.sorted().joined(separator: "|"); legacySource = "all"
                }))
            }
        } label: {
            Image(systemName: sourceFilterActive ? "line.3.horizontal.decrease.circle.fill" : "line.3.horizontal.decrease")
                .foregroundStyle(sourceFilterActive ? palette.primary : palette.onSurface)
                .frame(width: 44, height: 44).contentShape(Rectangle())
        }.accessibilityLabel("Sources").accessibilityValue(!excluded.isEmpty ? "\(excluded.count) Hidden" : legacySource == "all" ? "All Sources" : sourceName(legacySource))
    }
    private var displayControls: some View {
        Menu {
            Picker("Library Display", selection: $display) { Text("Series Shelves").tag("series"); Text("Book List").tag("list") }
        } label: {
            Image(systemName: display == "series" ? "books.vertical" : "list.bullet")
                .foregroundStyle(palette.onSurface).frame(width: 44, height: 44).contentShape(Rectangle())
        }.accessibilityLabel("Display").accessibilityValue(display == "series" ? "Series Shelves" : "Book List")
    }
    private func shelf(key: String, books: [LibraryBook]) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack {
                if key == "standalone" { Text("Other books").font(ListenerTypography.serif(22)) }
                else if let name = projection?.seriesTitles[key] { Button(name) { browseSeries(name) }.font(ListenerTypography.serif(22)).buttonStyle(.plain) }
                if key != "standalone" { Image(systemName: "chevron.right").font(.system(size: 16)).foregroundStyle(palette.onSurfaceVariant) }
                Spacer()
                if key != "standalone" { Menu { actionButtons(books: store.books.filter { projection?.allSeriesMembers[key]?.contains($0.id) == true }) } label: { Image(systemName: "ellipsis").frame(width: 24, height: 24).frame(width: 48, height: 48).contentShape(Rectangle()).foregroundStyle(palette.onSurfaceVariant) }.accessibilityLabel("Options for " + (projection?.seriesTitles[key] ?? "Series")) }
            }.padding(.leading, 24).padding(.trailing, 12).padding(.top, 8)
            ScrollView(.horizontal, showsIndicators: false) {
                LazyHStack(alignment: .top, spacing: 16) {
                    ForEach(books) { book in
                        ZStack(alignment: .topTrailing) {
                            Button { openBook(book) } label: {
                                VStack(alignment: .leading, spacing: 6) {
                                    BookArtwork(title: book.title, coverURL: book.coverURL, sourceID: book.sourceID, bookID: book.id, preservesAspect: true).frame(width: 132, height: 176)
                                        .overlay(alignment: .topLeading) {
                                            if !hasAudio(book) { Image(systemName: book.tracks.isEmpty ? "bookmark" : "exclamationmark.triangle").font(.body).padding(6).background(palette.surfaceContainerHigh, in: Circle()).padding(4).accessibilityHidden(true) }
                                        }
                                        .overlay(alignment: .topTrailing) {
                                            if book.finished { Image(systemName: "checkmark").font(.body).padding(6).background(palette.primaryContainer, in: Circle()).padding(4).accessibilityHidden(true) }
                                        }
                                    Text(book.title).font(.headline).lineLimit(2, reservesSpace: true)
                                    if key == "standalone" { Text(book.author).font(.subheadline).foregroundStyle(.secondary).lineLimit(2) }
                                }.frame(width: 132, alignment: .leading).contentShape(Rectangle())
                            }.buttonStyle(.borderless).accessibilityLabel("Open " + book.title).accessibilityValue(book.finished ? "Finished" : hasAudio(book) ? "On This Device" : "Saved for Later")
                            if hasAudio(book) {
                                Button { play(book) } label: { Label("Play " + book.title, systemImage: "play.fill").labelStyle(.iconOnly).frame(minWidth: 44, minHeight: 44).contentShape(Rectangle()) }
                                    .buttonStyle(.borderedProminent).foregroundStyle(palette.onPrimary).buttonBorderShape(.circle).padding(.trailing, 4).padding(.top, 124)
                            }
                        }.contextMenu { actionButtons(books: [book], context: true) }
                    }
                }.padding(.horizontal, 24).padding(.bottom, 4)
            }
        }
    }
    private func row(_ book: LibraryBook) -> some View {
        HStack(spacing: 16) {
            NavigationLink { BookDetailView(book: book, store: store, player: player, showPlayer: $showPlayer, catalog: catalog) } label: {
                HStack(spacing: 16) {
                    BookArtwork(title: book.title, coverURL: book.coverURL, sourceID: book.sourceID, bookID: book.id).frame(width: 60, height: 80)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(book.title).font(ListenerTypography.serif(17)).lineLimit(dynamicTypeSize.isAccessibilitySize ? nil : 2)
                        Text(book.author).font(.subheadline).foregroundStyle(.secondary).lineLimit(dynamicTypeSize.isAccessibilitySize ? nil : 1)
                        Text(durationLabel(book.durationSeconds)).font(ListenerTypography.bodySmall).foregroundStyle(palette.onSurfaceVariant)
                        Text(book.finished ? "Finished" : hasAudio(book) ? "On device" : book.tracks.isEmpty ? "Saved for later" : "Audio missing").font(ListenerTypography.sans(12, weight: .medium)).foregroundStyle(palette.primary).padding(.top, 4)
                    }.frame(maxWidth: .infinity, alignment: .leading).accessibilityElement(children: .combine)
                }.frame(maxWidth: .infinity, minHeight: 80, alignment: .leading).contentShape(Rectangle())
            }
            Menu { actionButtons(books: [book]) } label: { Image(systemName: "ellipsis").frame(width: 24, height: 24).frame(width: 44, height: 48).contentShape(Rectangle()).foregroundStyle(palette.onSurfaceVariant) }.accessibilityLabel("Options for " + book.title)
            if hasAudio(book) { Button { play(book) } label: { Label("Play " + book.title, systemImage: "play.fill").labelStyle(.iconOnly).frame(width: 44, height: 48).contentShape(Rectangle()) }.buttonStyle(.borderless) }
        }.padding(.horizontal, 24).padding(.vertical, 8).frame(minHeight: 96).contextMenu { actionButtons(books: [book], context: true) }
    }
    private func hasAudio(_ book: LibraryBook) -> Bool { projection?.audioIDs.contains(book.id) == true }
    private func sourceName(_ id: String) -> String { catalog.package(id)?.name ?? (id == "local" ? "Imported audio" : id) }
    private func play(_ book: LibraryBook) {
        do { if player.currentBookID != book.id { try player.load(bookID: book.id, title: book.title, urls: store.urls(for: book), trackIndex: book.trackIndex, positionSeconds: book.positionSeconds, trackTitles: book.tracks.map(\.title)) }; player.play(); openPlayer() } catch { store.errorMessage = error.localizedDescription }
    }
    private func unavailable(_ action: BookMutation, books: [LibraryBook]) -> Bool {
        switch action {
        case .finished: return books.allSatisfy(\.finished)
        case .unread: return books.allSatisfy { !$0.finished }
        case .deleteAudio: return !books.contains(where: hasAudio)
        case .removeLibrary: return books.isEmpty
        }
    }
    private func actionTitle(_ action: BookMutation) -> String {
        switch action { case .finished: return "Mark Finished"; case .unread: return "Mark Unread"; case .deleteAudio: return "Delete Audio Files…"; case .removeLibrary: return "Remove from Library…" }
    }
    @ViewBuilder private func actionButtons(books: [LibraryBook], context: Bool = false) -> some View {
        ForEach([BookMutation.finished, .unread, .deleteAudio, .removeLibrary]) { action in
            if !context || !unavailable(action, books: books) {
                Button(actionTitle(action), role: action.destructive ? .destructive : nil) { if action == .deleteAudio { deletingAudioIDs = books.map(\.id) } else { pending = PendingAction(action: action, ids: books.map(\.id)) } }.disabled(unavailable(action, books: books))
            }
        }
        if !context && !books.contains(where: hasAudio) { Text("No Downloaded Audio on This Device") }
    }
    private func perform(_ value: PendingAction) {
        pending = nil
        if value.action == .deleteAudio { deletingAudioIDs = value.ids; return }
        do { try BookActionCoordinator.perform(value.action, bookIDs: value.ids, library: store, player: player, downloads: downloads, torrents: torrents, cloud: cloud) } catch { store.errorMessage = error.localizedDescription }
    }
}
