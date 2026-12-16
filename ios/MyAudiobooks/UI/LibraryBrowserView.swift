import SwiftUI
import SharedCore
import UniformTypeIdentifiers

/// The fitted jacket and the fixed shelf slot can have different bounds.
/// Read the jacket's anchor outside Open so Play stays a separate button.
private struct LibraryJacketBounds: PreferenceKey {
    static var defaultValue: Anchor<CGRect>? { nil }
    static func reduce(value: inout Anchor<CGRect>?, nextValue: () -> Anchor<CGRect>?) {
        value = value ?? nextValue()
    }
}

private struct LibraryJacketPlayStyle: ButtonStyle {
    @Environment(\.listenerPalette) private var palette

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.system(size: 16, weight: .semibold))
            .foregroundStyle(palette.onPrimary)
            .tint(palette.onPrimary)
            .background {
                Circle().fill(palette.primary)
                    .overlay { Circle().strokeBorder(palette.onPrimary, lineWidth: 1) }
                    .frame(width: 36, height: 36)
                    .scaleEffect(configuration.isPressed ? 0.92 : 1)
            }
            .contentShape(Rectangle())
    }
}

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
    @Environment(\.audiobookshelf) private var audiobookshelf
    @State private var playback = BookPlaybackCommand()
    @AppStorage("library.sort") private var sort = "added"
    @AppStorage("library.direction") private var direction = "default"
    @AppStorage("library.status") private var status = "all"
    @AppStorage("library.source") private var legacySource = "all"
    @AppStorage("library.excludedSources") private var excludedRaw = ""
    @AppStorage("library.display") private var display = "series"
    @State private var deletingAudioIDs: [String]?
    @State private var editingShelves = false
    @State private var showingLists = false
    @State private var showingContinue = false
    @State private var showingSuggestionSettings = false
    @State private var showingServerAccount = false
    @State private var editingBookLists: LibraryBook?
    @State private var changingCover: LibraryBook?
    @State private var seriesDestination: SourceBook?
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
    @State private var pending: BookActionReview?
    private var excluded: Set<String> {
        LibrarySourceFilter.excluded(legacy: legacySource, raw: excludedRaw, available: store.presentedLibraryBooks.map { $0.sourceID ?? "local" })
    }
    private var descending: Bool {
        direction == "default" ? PreparedLibraryProjection.descendingByDefault(sort) : direction == "descending"
    }
    private var recentSort: Bool { sort == "recent" || sort == "played" }
    private var firstListen: Bool {
        store.books.isEmpty && store.libraryLists.isEmpty && store.follows.isEmpty &&
            store.selectedLibraryListID == nil && !editingShelves && !showDownloads &&
            query.isEmpty && status == "all" && !(recentSort && display != "bookshelf") &&
            excludedRaw.isEmpty && (legacySource.isEmpty || legacySource == "all")
    }
    private var request: LibraryProjectionRequest {
        let index = store.listInventory
        let aliases = store.listAliases
        let rows = store.presentedLibraryBooks
        let selected = index.layout.selection.map { selected in
            Set(rows.compactMap { book in
                index.contains(bookID: book.id, in: selected, aliases: aliases) ? book.id : nil
            })
        }
        let items = rows.map { book in
            let tracks = book.tracks
            let size = book.recordingSizeBytes > 0 ? book.recordingSizeBytes : tracks.reduce(Int64(0)) { sum, track in
                let result = sum.addingReportingOverflow(max(0, track.sizeBytes))
                return result.overflow ? Int64.max : result.partialValue
            }
            let series = book.catalogSeries ?? store.libraryCompanions[book.id]?.catalogSeries
            return LibraryProjectionItem(id: book.id, title: book.title, author: book.author, series: series,
                source: book.sourceID ?? "local", added: book.addedAt, played: book.lastPlayedAt, finished: store.libraryFinished(book),
                directory: book.audioDirectory ?? book.id, filenames: tracks.map(\.filename),
                started: book.trackIndex > 0 || book.positionSeconds > 0, release: book.releaseDate,
                duration: book.durationSeconds, size: size, narrator: book.narrator)
        }
        return LibraryProjectionRequest(items: items, root: store.audioRoot, query: query, status: status,
            source: excluded.isEmpty ? "all" : "__exclude:" + excluded.sorted().joined(separator: "|"),
            sort: display == "bookshelf" ? "added" : sort, selectedIDs: selected,
            cloudIDs: LibraryCloudIDs.connected(audiobookshelf), descending: display == "bookshelf" || descending)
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
            if let refreshMessage {
                Text(refreshMessage).font(ListenerTypography.bodySmall).foregroundStyle(palette.onSurfaceVariant)
                    .padding(.horizontal, 24).padding(.vertical, 4)
            }
            if showDownloads { DownloadsView(store: store, player: player) }
            else {
                libraryContent(books, lookup: lookup)
                    .refreshable { await refreshLibrary() }
                    .opacity(preparing ? 0 : 1).allowsHitTesting(!preparing).accessibilityHidden(preparing)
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
            if !editingShelves {
                ToolbarItem(placement: .topBarLeading) { LibrarySuggestionsButton() }
            }
            ToolbarItem(placement: .topBarTrailing) {
                Menu {
                    Button("Import Audio Files", systemImage: "square.and.arrow.down", action: importAudio)
                    Button("Import or rescan folder", systemImage: "folder") { choosingFolder = true }
                    if firstListen { Button("Library lists", systemImage: "list.bullet") { showingLists = true } }
                } label: { Label("Library Options", systemImage: "ellipsis") }
            }
        }
        .sheet(isPresented: $showingLists) { LibraryListSelector(store: store) }
        .sheet(item: $editingBookLists) { LibraryBookListPicker(store: store, bookID: $0.id) }
        .sheet(item: $changingCover) { CoverSelectionView(bookID: $0.id, store: store) }
        .navigationDestination(isPresented: $showingContinue) { continueView }
        .navigationDestination(isPresented: $showingSuggestionSettings) { LibrarySuggestionsSettings() }
        .navigationDestination(isPresented: $showingServerAccount) { AudiobookshelfAccountView() }
        .navigationDestination(item: $seriesDestination) { seed in
            SeriesOverviewView(seed: seed, catalog: catalog, library: store, player: player, showPlayer: $showPlayer)
        }
        .onChange(of: store.selectedLibraryListID) { editingShelves = false }
        .onDisappear { playback.cancel() }
        .onChange(of: query) { editingShelves = false }
        .onChange(of: display) { editingShelves = false }
        .onChange(of: collectionSelection.wrappedValue) { editingShelves = false }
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
            if legacySource != "all", !snapshot.items.isEmpty {
                // Migrate once the library has arrived. Choices are global, while
                // the labels, counts and hidden badge belong to the current list.
                excludedRaw = excluded.sorted().joined(separator: "|")
                legacySource = "all"
            }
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
        } message: { Text(pending?.action == .removeLibrary ? "Saved books, bookmarks, progress and player events are removed. Audio files and listening activity stay on this device." : pending?.action == .deleteAudio ? "Only app copies are deleted. Original files, saved books and listening positions are kept." : "Audio and listening positions are kept.") }
    }
    @ViewBuilder private func libraryContent(_ books: [LibraryBook], lookup: [String: LibraryBook]) -> some View {
        if !books.isEmpty && (display == "list" || (dynamicTypeSize.isAccessibilitySize && display != "bookshelf")) {
            List {
                continueShelf.listRowInsets(EdgeInsets()).listRowSeparator(.hidden).listRowBackground(Color.clear)
                libraryControls.listRowInsets(EdgeInsets()).listRowSeparator(.hidden).listRowBackground(Color.clear)
                ForEach(books.filter { !$0.isReadStatusOnly }) { row($0) }
                let previous = books.filter(\.isReadStatusOnly)
                if !previous.isEmpty {
                    Section("Previously read") { ForEach(previous) { row($0) } }
                }
                if !store.follows.isEmpty {
                    Section("Following") {
                        ForEach(store.follows, id: \.id) { follow in Button(follow.name) { browseSeries(follow.name) } }
                            .listRowBackground(Color.clear)
                    }
                }
            }.listStyle(.plain)
        } else {
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 4) {
                    continueShelf
                    if !firstListen { libraryControls }
                    if display == "bookshelf", editingShelves || !books.isEmpty {
                        LibraryBookshelf(store: store, shown: books, editing: editingShelves,
                                         cloudIDs: projection?.cloudIDs ?? []) { book in
                            actionButtons(books: [book], context: true)
                        }
                    } else if books.isEmpty {
                        emptyLibrary
                    } else {
                        ForEach(projection?.keys ?? [], id: \.self) { key in
                            let members = (projection?.shelves[key] ?? []).compactMap { lookup[$0] }
                            shelf(key: key, books: members)
                        }
                    }
                    if !editingShelves && !store.follows.isEmpty {
                        Text("Following").font(ListenerTypography.serif(24)).padding(.horizontal, 24).padding(.top, 16)
                        ForEach(store.follows, id: \.id) { follow in
                            HStack {
                                Button { browseSeries(follow.name) } label: {
                                    Text(follow.name).font(ListenerTypography.serif(16))
                                        .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading).contentShape(Rectangle())
                                }.buttonStyle(.borderless)
                                Spacer()
                                Button {
                                    do { try store.unfollow(kind: follow.kind, name: follow.name) }
                                    catch { store.errorMessage = error.localizedDescription }
                                } label: { Image(systemName: "xmark").frame(width: 48, height: 48).contentShape(Rectangle()) }
                                    .accessibilityLabel("Unfollow \(follow.name)")
                            }.padding(.leading, 24).padding(.trailing, 12)
                        }
                    }
                }.padding(.bottom, 24)
            }
        }
    }

    @ViewBuilder private var emptyLibrary: some View {
        if status == "cloud" && query.isEmpty && store.selectedLibraryListID == nil && !sourceFilterActive {
            VStack(spacing: 12) {
                Text("No books in the cloud yet").font(ListenerTypography.serif(22))
                Text("Choose a server library to find books. Audio stays on the server until you download it.")
                    .font(.body).foregroundStyle(palette.onSurfaceVariant)
                if let service = audiobookshelf, service.client != nil, service.connection?.libraryID != nil {
                    Button(service.busy ? "Syncing Audiobookshelf…" : "Sync Audiobookshelf", systemImage: "arrow.triangle.2.circlepath") {
                        Task { await refreshLibrary() }
                    }.disabled(service.busy || refreshing).listenerProminent()
                }
                NavigationLink { AudiobookshelfAccountView() } label: {
                    Label(audiobookshelf?.connection == nil ? "Connect Audiobookshelf" : "Open Audiobookshelf", systemImage: "cloud")
                }.frame(minHeight: 44)
            }.multilineTextAlignment(.center).frame(maxWidth: .infinity).padding(24)
        } else if firstListen {
            ListenerEmptyShelf(action: discover, importAudio: importAudio)
        } else {
            VStack(spacing: 12) {
                if !query.isEmpty {
                    Text("No books match “\(query)”").font(ListenerTypography.serif(22))
                    Text("Try your sources, or clear the search.").foregroundStyle(palette.onSurfaceVariant)
                    Button("Search in Explore") { if let searchExplore { searchExplore(query) } else { discover() } }
                        .listenerProminent()
                } else if recentSort && display != "bookshelf" {
                    Text("No recently played books").font(ListenerTypography.serif(22))
                    Text("Only books you’ve played appear here.").foregroundStyle(palette.onSurfaceVariant)
                } else {
                    Text("No books here yet").font(ListenerTypography.serif(22))
                    Text(store.selectedLibraryListID == nil ? "Books matching this filter will appear here." :
                        "Choose Edit lists from a book’s menu to change where it appears.")
                        .foregroundStyle(palette.onSurfaceVariant)
                }
                Button("Show all books") {
                    query = ""; status = "all"; legacySource = "all"; excludedRaw = ""
                    if recentSort { sort = "added"; direction = "default" }
                    do { try store.selectLibraryList(nil) } catch { store.errorMessage = error.localizedDescription }
                }.foregroundStyle(palette.primary)
            }.multilineTextAlignment(.center).frame(maxWidth: .infinity).padding(24)
        }
    }

    private var continuing: [LibraryBook] {
        let lookup = Dictionary(uniqueKeysWithValues: store.books.map { ($0.id, $0) })
        return (projection?.continueIDs ?? []).compactMap { lookup[$0] }
    }
    private var showsContinueShelf: Bool {
        display != "bookshelf" && status == "all" && !recentSort && query.isEmpty &&
            projection?.continueIDs.contains(where: { $0 != player.currentBookID }) == true
    }
    @ViewBuilder private var continueShelf: some View {
        if showsContinueShelf {
            let candidates = continuing.filter { $0.id != player.currentBookID }
            if !candidates.isEmpty {
                VStack(alignment: .leading, spacing: 8) {
                    HStack {
                        Text("Continue listening").font(.headline)
                        Spacer()
                        Button("See all", systemImage: "chevron.right") { showingContinue = true }
                            .labelStyle(.titleAndIcon).frame(minHeight: 44).accessibilityLabel("See all in Continue listening")
                    }.padding(.horizontal, 24)
                    ScrollView(.horizontal) {
                        LazyHStack(spacing: 12) {
                            ForEach(candidates.prefix(5)) { book in
                                Button { if canPlay(book) { play(book) } else { openBook(book) } } label: {
                                    BookArtwork(title: book.title, coverURL: store.libraryCoverURL(book), sourceID: book.sourceID, bookID: book.id)
                                        .frame(width: 80, height: 100)
                                        .overlay(alignment: .bottom) {
                                            if let progress = book.libraryProgress {
                                                ProgressView(value: progress).tint(palette.primary).background(palette.surface)
                                            }
                                        }
                                        .overlay(alignment: .topLeading) { if inCloud(book) { LibraryCloudBadge() } }
                                }.buttonStyle(.plain).accessibilityLabel("Continue \(book.title)")
                                    .overlay { if playback.openingID == book.id { ProgressView().padding(8).background(palette.surface, in: Circle()) } }
                                    .disabled(playback.openingID == book.id)
                                    .contextMenu { actionButtons(books: [book], context: true) }
                            }
                        }.padding(.horizontal, 24)
                    }.scrollIndicators(.hidden)
                }.padding(.bottom, 12)
            }
        }
    }
    private var continueView: some View {
        List {
            if continuing.isEmpty { ContentUnavailableView("Nothing in progress", systemImage: "headphones").listRowBackground(Color.clear) }
            ForEach(continuing) { row($0) }
        }.listStyle(.plain).listenerPage().navigationTitle("Continue listening").navigationBarTitleDisplayMode(.inline)
            .onDisappear { playback.cancel() }
    }

    private var audioFolders: FolderImportService {
        // Settings and onboarding can change the selected folder while this tab
        // remains open. Start each new operation from the persisted registry.
        if let folderService, folderService.isWorking { return folderService }
        let service = FolderImportService(library: store)
        folderService = service
        return service
    }
    private func refreshLibrary(deviceOnly: Bool = false) async {
        guard !Task.isCancelled, !refreshing, !choosingFolder, folderService?.isWorking != true else { return }
        refreshing = true
        defer { refreshing = false }
        refreshMessage = nil
        let generation = store.removalGeneration
        let filter = deviceOnly ? "downloaded" : status
        let folders = filter == "cloud" ? nil : audioFolders
        let server = audiobookshelf, scope = server?.scope
        let plan = LibraryRefreshCoordinator.plan(status: filter, folderIDs: folders?.folders.map(\.id) ?? [],
            audibleConnected: audible.isSignedIn, serverConnected: scope != nil)
        switch plan {
        case .chooseFolder:
            if let error = folders?.errorMessage { refreshMessage = error }
            else { choosingFolder = true }
        case .connectServer:
            showingServerAccount = true
        case .syncServerLibrary:
            guard let server, let scope else { return }
            do {
                try await LibraryRefreshCoordinator.syncServer(server, scope: scope, importLibrary: true, currentBookID: { player.currentBookID })
                refreshMessage = server.syncMessage
            } catch is CancellationError { return }
            catch { refreshMessage = error.localizedDescription }
        case .refresh(let steps):
            var operations: [LibraryRefreshCoordinator.Operation] = []
            if let error = folders?.errorMessage {
                operations.append(.init(name: "Audiobook folder") { throw SourceError.invalid(error) })
            }
            for step in steps {
                switch step {
                case .folder(let id):
                    guard let folders, let folder = folders.folders.first(where: { $0.id == id }) else { continue }
                    operations.append(.init(name: folder.name) {
                        await folders.scan(id: id)
                        try Task.checkCancellation()
                        guard generation == store.removalGeneration else { throw CancellationError() }
                        if let error = folders.errorMessage { throw SourceError.invalid(error) }
                        await folders.importSelected()
                        try Task.checkCancellation()
                        if let error = folders.errorMessage { throw SourceError.invalid(error) }
                    })
                case .audible:
                    operations.append(.init(name: "Audible") {
                        guard !audible.isWorking else { throw SourceError.invalid("A sync is already in progress.") }
                        try await audible.refreshLibrary()
                    })
                case .serverProgress:
                    guard let server, let scope else { continue }
                    operations.append(.init(name: "Audiobookshelf") {
                        try await LibraryRefreshCoordinator.syncServer(server, scope: scope, importLibrary: false, currentBookID: { player.currentBookID })
                    })
                }
            }
            let result = await LibraryRefreshCoordinator.refresh(operations, isCurrent: { generation == store.removalGeneration })
            refreshMessage = result.message
        }
    }
    private var confirmationTitle: String {
        guard let pending else { return "Book Action" }
        let subject: String
        if pending.ids.count == 1 {
            subject = store.books.first(where: { $0.id == pending.ids.first }).map { "“\($0.title)”" } ?? "This Book"
        } else if pending.action == .removeLibrary, pending.ids.count == 2,
                  store.listAliases[pending.ids[0]] == pending.ids[1],
                  let book = store.books.first(where: { $0.id == pending.ids[0] }) {
            return "Remove both library records for “\(book.title)”?"
        } else {
            subject = "\(pending.ids.count) Books"
        }
        switch pending.action {
        case .finished: return "Mark \(subject) Finished?"
        case .unread: return "Mark \(subject) as not finished?"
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
        ["all": "All Books", "downloads": "Downloads", "downloaded": "On Device", "cloud": "In cloud", "missing": "Saved", "notStarted": "Not Started", "finished": "Finished"][collectionSelection.wrappedValue] ?? "All Books"
    }
    private var sortTitle: String {
        ["title": "Title", "author": "Author", "narrator": "Narrator", "recent": "Recently Played", "played": "Recently Played", "release": "Release Date", "duration": "Duration", "size": "Size"][sort] ?? "Newest Added"
    }
    private func bookCount(_ count: Int) -> String {
        let total = projection?.sourceCounts.values.reduce(0, +) ?? count
        if count == total { return "\(count) \(count == 1 ? "book" : "books")" }
        return "\(count) of \(total) \(total == 1 ? "book" : "books")"
    }
    private func filters(count: Int) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack(spacing: 12) {
                Menu {
                    Picker("Library", selection: collectionSelection) {
                        Text("All Books").tag("all"); Text("Downloads").tag("downloads"); Text("On Device").tag("downloaded")
                        Text("In cloud").tag("cloud"); Text("Saved").tag("missing"); Text("Not Started").tag("notStarted"); Text("Finished").tag("finished")
                    }
                } label: {
                    HStack(spacing: 8) {
                        Text(collectionTitle).font(.title2.weight(.semibold)).lineLimit(1)
                        Image(systemName: "chevron.up.chevron.down").font(.system(size: 12, weight: .semibold))
                    }.foregroundStyle(palette.onSurface).frame(minHeight: 44, alignment: .leading).contentShape(Rectangle())
                }.layoutPriority(1).accessibilityLabel("Library collection").accessibilityValue(collectionTitle)
                Spacer(minLength: 8)
                if !showDownloads && !firstListen {
                    Button { showingLists = true } label: {
                        HStack(spacing: 4) {
                            Image(systemName: "list.bullet")
                            Text(selectedListName).lineLimit(1)
                        }.font(.subheadline.weight(.medium)).frame(minWidth: 44, minHeight: 44)
                            .contentShape(Rectangle())
                    }.accessibilityLabel("Library lists").accessibilityValue(selectedListName)
                }
            }
            if !showDownloads && !firstListen { Text(bookCount(count)).font(.footnote).foregroundStyle(palette.onSurfaceVariant) }
        }.padding(.horizontal, 24).padding(.top, 4).padding(.bottom, 8)
    }
    private var selectedListName: String {
        guard let id = store.selectedLibraryListID else { return "All lists" }
        return store.libraryLists.first { $0.id == id }?.name ?? "Default"
    }
    private var libraryControls: some View {
        VStack(alignment: .leading, spacing: 0) {
            if display == "bookshelf" {
                HStack(spacing: 12) {
                    if editingShelves {
                        Text("Drag books or use their menus.").font(.footnote).foregroundStyle(palette.onSurfaceVariant)
                        Spacer()
                        Button("Done") { editingShelves = false }.frame(minHeight: 44)
                    } else {
                        Text("Bookshelf").font(.subheadline.weight(.medium))
                        Spacer()
                        sourceControls
                        if status == "downloaded" { scanFoldersControl }
                        displayControls
                    }
                }
            } else if status == "downloaded" {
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
                Picker("Sort library", selection: Binding(get: { recentSort ? "recent" : sort }, set: { value in
                    sort = value; direction = "default"
                })) {
                    Text("Newest Added").tag("added"); Text("Recently Played").tag("recent"); Text("Title").tag("title")
                    Text("Author").tag("author"); Text("Narrator").tag("narrator"); Text("Release Date").tag("release"); Text("Duration").tag("duration"); Text("Size").tag("size")
                }
                Divider()
                Button(descending ? "Sort ascending" : "Sort descending",
                       systemImage: descending ? "arrow.up" : "arrow.down") {
                    direction = descending ? "ascending" : "descending"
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
            Task { await refreshLibrary(deviceOnly: true) }
        } label: {
            Image(systemName: "arrow.clockwise").frame(width: 44, height: 44).contentShape(Rectangle())
        }.disabled(refreshing).accessibilityLabel("Scan audiobook folder").accessibilityIdentifier("library-scan-folders")
    }
    private var hiddenSourceCount: Int { excluded.intersection((projection?.sourceCounts ?? [:]).keys).count }
    private var sourceFilterActive: Bool { hiddenSourceCount > 0 }
    private var sourceControls: some View {
        let counts = projection?.sourceCounts ?? [:]
        let sourceIDs = counts.keys.sorted { a, b in
            let result = sourceName(a).localizedCaseInsensitiveCompare(sourceName(b))
            return result == .orderedSame ? a < b : result == .orderedAscending
        }
        return Menu {
            Button("All Sources") { excludedRaw = ""; legacySource = "all" }
            ForEach(sourceIDs, id: \.self) { id in
                Toggle("\(sourceName(id)) (\(counts[id] ?? 0))", isOn: Binding(get: { !excluded.contains(id) }, set: { shown in
                    var next = excluded
                    if shown { next.remove(id) } else { next.insert(id) }
                    excludedRaw = next.sorted().joined(separator: "|"); legacySource = "all"
                }))
            }
        } label: {
            Image(systemName: sourceFilterActive ? "line.3.horizontal.decrease.circle.fill" : "line.3.horizontal.decrease")
                .foregroundStyle(sourceFilterActive ? palette.primary : palette.onSurface)
                .frame(width: 44, height: 44).contentShape(Rectangle())
                .overlay(alignment: .topTrailing) {
                    if hiddenSourceCount > 0 {
                        Text("\(hiddenSourceCount)").font(.caption2.bold()).foregroundStyle(palette.onPrimary)
                            .padding(.horizontal, 5).frame(minHeight: 17).background(palette.primary, in: Capsule())
                            .accessibilityHidden(true)
                    }
                }
        }.accessibilityLabel("Sources").accessibilityValue(sourceFilterActive ? "\(hiddenSourceCount) Hidden" : "All Sources")
    }
    private var displayControls: some View {
        Menu {
            Picker("Library Display", selection: $display) {
                Text("Series Shelves").tag("series")
                Text("Book List").tag("list")
                Text("Bookshelf").tag("bookshelf")
            }
            if display == "bookshelf", !store.books.isEmpty {
                Button("Edit shelves", systemImage: "pencil") { editingShelves = true }
            }
            Button("Library suggestions", systemImage: "sparkles") { showingSuggestionSettings = true }
        } label: {
            Image(systemName: display == "series" ? "books.vertical" : display == "bookshelf" ? "books.vertical.fill" : "list.bullet")
                .foregroundStyle(palette.onSurface).frame(width: 44, height: 44).contentShape(Rectangle())
        }.accessibilityLabel("Display").accessibilityValue(display == "series" ? "Series Shelves" : display == "bookshelf" ? "Bookshelf" : "Book List")
    }
    private func shelf(key: String, books: [LibraryBook]) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            if key != "standalone" || projection?.keys.count != 1 || showsContinueShelf || !store.follows.isEmpty {
                HStack {
                    if key == "standalone" { Text("Other books").font(ListenerTypography.serif(22)).accessibilityAddTraits(.isHeader) }
                    else if key == "read-status" { Text("Previously read").font(ListenerTypography.serif(22)).accessibilityAddTraits(.isHeader) }
                    else if let name = projection?.seriesTitles[key] {
                        Button(name) {
                            if let book = books.first, let seed = seriesSeed(book) { seriesDestination = seed }
                            else { browseSeries(name) }
                        }.font(ListenerTypography.serif(22)).buttonStyle(.plain)
                    }
                    if key != "standalone" && key != "read-status" { Image(systemName: "chevron.right").font(.system(size: 16)).foregroundStyle(palette.onSurfaceVariant) }
                    Spacer()
                    if key != "standalone" && key != "read-status" { Menu { actionButtons(books: store.books.filter { projection?.allSeriesMembers[key]?.contains($0.id) == true }) } label: { Image(systemName: "ellipsis").frame(width: 24, height: 24).frame(width: 48, height: 48).contentShape(Rectangle()).foregroundStyle(palette.onSurfaceVariant) }.accessibilityLabel("Options for " + (projection?.seriesTitles[key] ?? "Series")) }
                }.padding(.leading, 24).padding(.trailing, 12)
            }
            ScrollView(.horizontal, showsIndicators: false) {
                LazyHStack(alignment: .top, spacing: 16) {
                    ForEach(books) { book in
                        shelfCard(book, showAuthor: key == "standalone" || key == "read-status")
                    }
                }.padding(.horizontal, 24).padding(.bottom, 4)
            }
        }.padding(.top, 8)
    }
    private func shelfCard(_ book: LibraryBook, showAuthor: Bool) -> some View {
        Button { openBook(book) } label: {
            VStack(alignment: .leading, spacing: 6) {
                BookArtwork(title: book.title, coverURL: store.libraryCoverURL(book), sourceID: book.sourceID, bookID: book.id, preservesAspect: true)
                    .anchorPreference(key: LibraryJacketBounds.self, value: .bounds) { $0 }
                    .overlay(alignment: .topLeading) {
                        if inCloud(book) { LibraryCloudBadge() }
                        else if !hasAudio(book) && !book.isReadStatusOnly { Image(systemName: book.tracks.isEmpty ? "bookmark" : "exclamationmark.triangle").font(.body).padding(6).background(palette.surfaceContainerHigh, in: Circle()).padding(4).accessibilityHidden(true) }
                    }
                    .overlay(alignment: .topTrailing) {
                        if store.libraryFinished(book) { Image(systemName: "checkmark").font(.body).padding(6).background(palette.primaryContainer, in: Circle()).padding(4).accessibilityHidden(true) }
                    }
                    .frame(width: 132, height: 176)
                Text(book.title).font(.headline).lineLimit(2, reservesSpace: true)
                if showAuthor, let author = displayedAuthor(book) {
                    Text(author).font(.subheadline).foregroundStyle(palette.onSurfaceVariant).lineLimit(2)
                }
            }.frame(width: 132, alignment: .leading).contentShape(Rectangle())
        }.buttonStyle(.borderless).accessibilityLabel("Open " + book.title).accessibilityValue(bookStatus(book))
        .overlayPreferenceValue(LibraryJacketBounds.self) { anchor in
            if let anchor, canPlay(book) {
                GeometryReader { viewport in
                    let jacket = viewport[anchor]
                    playButton(book)
                        .buttonStyle(LibraryJacketPlayStyle())
                        .frame(width: max(44, jacket.width), height: max(44, jacket.height),
                               alignment: .bottomTrailing)
                        .position(x: jacket.midX, y: jacket.midY)
                }
            }
        }
        .contextMenu { actionButtons(books: [book], context: true) }
    }
    private func row(_ book: LibraryBook) -> some View {
        HStack(spacing: 4) {
            NavigationLink { BookDetailView(book: book, store: store, player: player, showPlayer: $showPlayer, catalog: catalog) } label: {
                HStack(spacing: 16) {
                    BookArtwork(title: book.title, coverURL: store.libraryCoverURL(book), sourceID: book.sourceID, bookID: book.id).frame(width: 60, height: 80)
                        .overlay(alignment: .topLeading) { if inCloud(book) { LibraryCloudBadge() } }
                    VStack(alignment: .leading, spacing: 2) {
                        Text(book.title).font(ListenerTypography.serif(17)).lineLimit(dynamicTypeSize.isAccessibilitySize ? nil : 2)
                        if let author = displayedAuthor(book) {
                            Text(author).font(.subheadline).foregroundStyle(palette.onSurfaceVariant)
                                .lineLimit(dynamicTypeSize.isAccessibilitySize ? nil : 1)
                        }
                        Text(durationLabel(book.durationSeconds)).font(ListenerTypography.bodySmall).foregroundStyle(palette.onSurfaceVariant)
                        Text(bookStatus(book)).font(ListenerTypography.sans(12, weight: .medium)).foregroundStyle(palette.primary).padding(.top, 4)
                    }.frame(maxWidth: .infinity, alignment: .leading).accessibilityElement(children: .combine)
                }.frame(maxWidth: .infinity, minHeight: 80, alignment: .leading).contentShape(Rectangle())
            }
            Menu { actionButtons(books: [book]) } label: { Image(systemName: "ellipsis").frame(width: 24, height: 24).frame(width: 44, height: 48).contentShape(Rectangle()).foregroundStyle(palette.onSurfaceVariant) }.accessibilityLabel("Options for " + book.title)
            if canPlay(book) { playButton(book).buttonStyle(.borderless).foregroundStyle(palette.primary).tint(palette.primary) }
        }.padding(.horizontal, 24).padding(.vertical, 8).frame(minHeight: 96)
            .contextMenu { actionButtons(books: [book], context: true) }
            .listRowInsets(EdgeInsets()).listRowBackground(Color.clear)
    }
    private func inCloud(_ book: LibraryBook) -> Bool { projection?.cloudIDs.contains(book.id) == true }
    private func displayedAuthor(_ book: LibraryBook) -> String? {
        let author = book.author.trimmingCharacters(in: .whitespacesAndNewlines)
        return author.isEmpty || author.caseInsensitiveCompare("Unknown author") == .orderedSame ? nil : author
    }
    private func bookStatus(_ book: LibraryBook) -> String {
        let local = hasAudio(book)
        if inCloud(book) {
            let place = local ? "On device and in cloud" : "In cloud"
            return store.libraryFinished(book) ? "Finished · \(place)" : place
        }
        return store.libraryFinished(book) ? "Finished" : local ? "On device" : book.tracks.isEmpty ? "Saved for later" : "Audio missing"
    }
    private func seriesSeed(_ book: LibraryBook) -> SourceBook? {
        let seed = book.catalogSeries == nil ? (store.libraryCompanions[book.id]?.sourceSeed ?? book.sourceSeed) : book.sourceSeed
        guard let series = seed.series,
              !LibraryProjection.normalize(SearchRanking.shared.seriesName(series: series)).isEmpty else { return nil }
        return seed
    }
    private func hasAudio(_ book: LibraryBook) -> Bool { projection?.audioIDs.contains(book.id) == true }
    private func canPlay(_ book: LibraryBook) -> Bool {
        hasAudio(book) || (inCloud(book) && audiobookshelf?.mapping(bookID: book.id) != nil)
    }
    private func playButton(_ book: LibraryBook) -> some View {
        Button { play(book) } label: {
            Group {
                if playback.openingID == book.id { ProgressView() }
                else { Image(systemName: "play.fill") }
            }.frame(width: 44, height: 44).contentShape(Rectangle())
        }.accessibilityLabel("Play " + book.title).disabled(playback.openingID == book.id)
    }
    private func sourceName(_ id: String) -> String { LibrarySourceFilter.label(id: id, name: catalog.package(id)?.name) }
    private func play(_ book: LibraryBook) {
        playback.start(book, library: store, player: player, server: audiobookshelf) { openPlayer() }
    }
    private func unavailable(_ action: BookMutation, books: [LibraryBook]) -> Bool {
        switch action {
        case .finished: return books.allSatisfy { store.libraryFinished($0) }
        case .unread: return books.allSatisfy { !store.libraryFinished($0) }
        case .deleteAudio: return !books.contains(where: hasAudio)
        case .removeLibrary: return books.isEmpty
        }
    }
    private func actionTitle(_ action: BookMutation) -> String {
        switch action { case .finished: return "Mark Finished"; case .unread: return "Mark as not finished"; case .deleteAudio: return "Delete Audio Files…"; case .removeLibrary: return "Remove from Library…" }
    }
    @ViewBuilder private func actionButtons(books: [LibraryBook], context: Bool = false) -> some View {
        if books.count == 1, let book = books.first {
            if context {
                Button("Open book details", systemImage: "book") { openBook(book) }
                if canPlay(book) { Button("Play", systemImage: "play.fill") { play(book) }.disabled(playback.openingID == book.id) }
            }
            if let seed = seriesSeed(book) {
                Button("Go to series", systemImage: "books.vertical") { seriesDestination = seed }
            }
            Button("Edit lists", systemImage: "text.badge.checkmark") { editingBookLists = book }
            Button("Change cover art", systemImage: "photo") { changingCover = book }
        }
        ForEach([BookMutation.finished, .unread, .deleteAudio, .removeLibrary]) { action in
            if !unavailable(action, books: books) || (!context && action == .deleteAudio) {
                Button(actionTitle(action), role: action.destructive ? .destructive : nil) {
                    do {
                        let review = try BookActionReview(action, books: books, library: store)
                        if action == .deleteAudio { deletingAudioIDs = review.ids }
                        else { pending = review }
                    } catch { store.errorMessage = error.localizedDescription }
                }.disabled(unavailable(action, books: books))
            }
        }
        if !context && !books.contains(where: hasAudio) { Text("No Downloaded Audio on This Device") }
    }
    private func perform(_ value: BookActionReview) {
        pending = nil
        if value.action == .deleteAudio { deletingAudioIDs = value.ids; return }
        do {
            try value.validate(in: store)
            try BookActionCoordinator.perform(value.action, bookIDs: value.ids, library: store, player: player,
                downloads: downloads, torrents: torrents, cloud: cloud, catalog: catalog, progress: audiobookshelf?.progressOutbox)
        } catch { store.errorMessage = error.localizedDescription }
    }
}
