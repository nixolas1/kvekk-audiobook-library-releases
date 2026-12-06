import SwiftUI
import UniformTypeIdentifiers

struct ProfileView: View {
    @Bindable var catalog: SourceCatalog
    @Bindable var store: LibraryStore
    @Bindable var player: PlaybackService
    let preferences: UserDefaults
    var replaySetup: () -> Void = {}
    let importAudio: () -> Void
    @Binding var showPlayer: Bool
    @State private var showGame = false
    var body: some View {
        List {
            Section("Sources") {
                NavigationLink { SourcesSettingsView(catalog: catalog, store: store, preferences: preferences) } label: { ProfileLabel("Manage Sources", systemImage: "switch.2") }
                NavigationLink { ProfileSourcesView(catalog: catalog, store: store, player: player, preferences: preferences, showPlayer: $showPlayer) } label: { ProfileLabel("Accounts", systemImage: "books.vertical") }
            }
            Section("Listening") {
                NavigationLink { ListeningActivityView(activity: player.listeningActivity, manuallyFinished: store.books.filter(\.finished).count) } label: { ProfileLabel("Listening Activity", systemImage: "chart.bar") }
            }
            Section("Preferences") {
                NavigationLink { LanguagePreferencesView() } label: { ProfileLabel("Languages", systemImage: "globe") }
                NavigationLink { DownloadPreferencesView() } label: { ProfileLabel("Downloads", systemImage: "arrow.down.circle") }
                NavigationLink { PlaybackPreferencesView(player: player) } label: { ProfileLabel("Playback", systemImage: "headphones") }
                NavigationLink { AppearanceStorageView(store: store, player: player) } label: { ProfileLabel("Storage and Display", systemImage: "internaldrive") }
                NavigationLink { BackupSettingsView(store: store, player: player) } label: { ProfileLabel("Backup and Restore", systemImage: "arrow.triangle.2.circlepath") }
                NavigationLink { AboutHelpView(replaySetup: replaySetup) } label: { ProfileLabel("About and Help", systemImage: "info.circle") }
            }
            Section("Add Audio") {
                Button(action: importAudio) { ProfileLabel("Import Audio Files", systemImage: "square.and.arrow.down") }.disabled(store.isImporting)
                NavigationLink { DownloadLinkView(store: store, player: player) } label: { ProfileLabel("Download from a Link", systemImage: "link") }
            }
            Section {
                Button("Woodland companion", systemImage: "leaf") { showGame = true }
            }
            Section { KvekkCannon().frame(height: 176).listRowInsets(EdgeInsets()).listRowBackground(Color.clear).listRowSeparator(.hidden) }
        }.listStyle(.plain).navigationTitle("Profile")
            .fullScreenCover(isPresented: $showGame) { FrogGameView() }
    }
}

struct ProfileSourcesView: View {
    @Bindable var catalog: SourceCatalog
    @Bindable var store: LibraryStore
    @Bindable var player: PlaybackService
    let preferences: UserDefaults
    @Binding var showPlayer: Bool
    @Environment(AudibleAccountService.self) private var audible
    @Environment(TorBoxAccountService.self) private var torBox
    @Environment(\.dismiss) private var dismiss
    @State private var selected: LibraryBook?
    @State private var showSelected = false
    var body: some View {
        List {
            NavigationLink { AudibleAccountView(service: audible, catalog: catalog, store: store) { item, market in
                var offer = SourceBook(sourceID: "audible.owned", bookID: item.id, title: item.title, author: item.author, summary: item.summary, coverURL: item.coverURL?.absoluteString, series: item.series, narrator: item.narrator, releaseDate: item.releaseDate, durationSeconds: item.durationSeconds ?? 0, sizeBytes: 0, price: nil, availability: nil, tags: [])
                offer.sourceMarketplace = market.id
                selected = try store.acquisitionTarget(for: offer); showSelected = true
            } } label: { ListenerSettingsRow(title: "Audible", detail: audible.isSignedIn ? "Library and account" : "Sign in to your library", icon: "headphones") }
            NavigationLink { TorBoxAccountView(service: torBox) } label: { ListenerSettingsRow(title: "TorBox", detail: torBox.isSignedIn ? "Connected" : "Optional cloud downloads", icon: "cloud") }
            NavigationLink { SourcesSettingsView(catalog: catalog, store: store, preferences: preferences) } label: { ListenerSettingsRow(title: "Manage Sources", detail: "Choose enabled catalogs", icon: "puzzlepiece.extension") }
            NavigationLink { SourceMarketplaceView(catalog: catalog) } label: { ListenerSettingsRow(title: "Add Sources", detail: "Official and community catalogs", icon: "plus") }
        }.navigationTitle("Accounts")
            .navigationBarTitleDisplayMode(.inline)
            .navigationDestination(isPresented: $showSelected) { if let selected { BookDetailView(book: selected, store: store, player: player, showPlayer: $showPlayer, catalog: catalog) } }
    }
}

struct ListenerSettingsRow: View {
    let title: String
    var detail: String = ""
    var icon: String? = nil
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    var body: some View {
        HStack(alignment: .firstTextBaseline, spacing: 12) {
            if let icon, !dynamicTypeSize.isAccessibilitySize { Image(systemName: icon).foregroundStyle(.secondary).accessibilityHidden(true) }
            VStack(alignment: .leading, spacing: 4) {
                Text(title).foregroundStyle(.primary)
                if !detail.isEmpty { Text(detail).font(.subheadline).foregroundStyle(.secondary) }
            }
        }.frame(maxWidth: .infinity, minHeight: 44, alignment: .leading).contentShape(Rectangle())
    }
}

struct AppearanceStorageView: View {
    @Bindable var store: LibraryStore
    @Bindable var player: PlaybackService
    @State private var service: FolderImportService
    @State private var choosing = false
    @State private var showFolder = false
    @Environment(\.dismiss) private var dismiss
    @Environment(\.listenerPalette) private var palette
    init(store: LibraryStore, player: PlaybackService) { self.store = store; self.player = player; _service = State(initialValue: FolderImportService(library: store)) }
    var body: some View {
        Form {
            Section("Now playing") {
                Toggle(isOn: Binding(get: { player.preferences.hideNowPlayingMetadata }, set: { player.setHideNowPlayingMetadata($0) })) {
                    Text("Larger cover")
                }
                Text("Hide the book title and author to give the cover more space.").font(.footnote).foregroundStyle(.secondary)
            }
            Section {
                Button { choosing = true } label: { ProfileLabel(service.folders.first?.name ?? "Choose Audio Folder", systemImage: "folder") }
                Button("Import Books from This Folder") { showFolder = true }.disabled(service.folders.isEmpty)
            } header: { Text("Audio folder") } footer: {
                Text("Audio is copied into this app. Original files stay in the selected folder.")
            }
            Section {
                Text("Appearance follows your iPhone’s system setting.")
                LabeledContent("Version", value: Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "Development")
            }
            if service.isWorking { ProgressView("Reading folder…") }
            if let error = service.errorMessage { Text(error).foregroundStyle(.red) }
        }.navigationTitle("Storage and Display").navigationBarTitleDisplayMode(.inline)
            .fileImporter(isPresented: $choosing, allowedContentTypes: [.folder]) { result in
                if case .success(let url) = result { Task { await service.choose(url); if service.errorMessage == nil { showFolder = true } } }
            }
            .navigationDestination(isPresented: $showFolder) { FolderLibraryView(library: store) }
    }
}

struct DownloadPreferencesView: View {
    @Environment(DownloadStore.self) private var downloads
    @Environment(NativeTorrentStore.self) private var torrents
    @Environment(\.dismiss) private var dismiss
    @State private var error: String?
    var body: some View {
        Form {
            Section {
                Picker("Download network", selection: Binding(get: { downloads.networkPolicy.mode }, set: { mode in
                    do { try downloads.networkPolicy.setMode(mode) } catch { self.error = error.localizedDescription }
                })) {
                    ForEach(DownloadNetworkMode.allCases, id: \.rawValue) { mode in
                        Text(mode == .any ? "Any network" : "Unmetered only").tag(mode)
                    }
                }
            } footer: { Text("Applies to file, Audible, TorBox and torrent downloads.") }
            Section {
                Stepper(value: Binding(get: { torrents.maximumConcurrentDownloads }, set: { torrents.setMaximumConcurrentDownloads($0) }), in: 1...3) {
                    Text("Torrent Downloads: \(torrents.maximumConcurrentDownloads)")
                }
                .accessibilityLabel("Simultaneous Torrent Downloads")
                .accessibilityValue("\(torrents.maximumConcurrentDownloads)")
            } header: { Text("Simultaneous Downloads") } footer: {
                Text("Applies to direct torrent downloads. File downloads use a separate queue. Lowering this limit lets current transfers finish.")
            }
            NavigationLink { NativeTorrentJobsView() } label: { Label("Torrent downloads", systemImage: "network") }
            if let error { Text(error).foregroundStyle(.red) }
        }.navigationTitle("Downloads").navigationBarTitleDisplayMode(.inline)
    }
}

/// Decorative destination icons can yield space to the full title at accessibility sizes.
private struct ProfileLabel: View {
    let title: String
    let systemImage: String
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    init(_ title: String, systemImage: String) { self.title = title; self.systemImage = systemImage }
    var body: some View {
        if dynamicTypeSize.isAccessibilitySize { Text(title) }
        else { Label(title, systemImage: systemImage) }
    }
}
