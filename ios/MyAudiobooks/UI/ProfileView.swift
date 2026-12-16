import SwiftUI
import UniformTypeIdentifiers

struct ProfileView: View {
    @Environment(\.listenerPalette) private var palette
    @Bindable var catalog: SourceCatalog
    @Bindable var store: LibraryStore
    @Bindable var player: PlaybackService
    let preferences: UserDefaults
    var replaySetup: () -> Void = {}
    let importAudio: () -> Void
    @Binding var showPlayer: Bool
    @State private var showGame = false
    @Environment(\.scenePhase) private var scenePhase
    @AppStorage(SideStoreUpdates.preferenceKey) private var showUpdates = false
    @State private var update: SideStoreRelease?
    var body: some View {
        profileList
            .padding(.bottom, 8)
            .listenerPage()
            .navigationTitle("Profile")
            .navigationBarTitleDisplayMode(.inline)
            .task(id: showUpdates && scenePhase == .active) {
                let result = await SideStoreUpdates.check(manual: false, enabled: showUpdates,
                                                          active: scenePhase == .active, defaults: preferences)
                if !Task.isCancelled { update = result.release }
            }
            .fullScreenCover(isPresented: $showGame) { FrogGameView(avatar: player.listeningActivity.frogRewards.avatar) }
    }

    private var profileList: some View {
        List {
            if showUpdates, let update {
                SideStoreUpdateNotice(release: update).id(update.version).listRowBackground(palette.surface)
            }
            ProfileListeningSection(player: player, store: store).listRowBackground(palette.surface)
            FrogProfileRow(activity: player.listeningActivity).listRowBackground(palette.surface)
            Section("Sources") {
                NavigationLink { SourcesSettingsView(catalog: catalog, store: store, preferences: preferences) } label: { ProfileLabel("Manage Sources", systemImage: "switch.2") }
                NavigationLink { ProfileSourcesView(catalog: catalog, store: store, player: player, preferences: preferences, showPlayer: $showPlayer) } label: { ProfileLabel("Accounts", systemImage: "books.vertical") }
            }.listRowBackground(palette.surface)
            Section("Preferences") {
                NavigationLink { LanguagePreferencesView() } label: {
                    ListenerSettingsRow(title: "Languages", detail: "Search and discovery", icon: "globe")
                }
                NavigationLink { DownloadPreferencesView() } label: { ProfileLabel("Downloads", systemImage: "arrow.down.circle") }
                NavigationLink { PlaybackPreferencesView(player: player) } label: { ProfileLabel("Playback", systemImage: "headphones") }
                NavigationLink { AppearanceStorageView(store: store, player: player) } label: { ProfileLabel("Storage and Display", systemImage: "internaldrive") }
                NavigationLink { BackupSettingsView(store: store, player: player) } label: { ProfileLabel("Backup and Restore", systemImage: "arrow.triangle.2.circlepath") }
                NavigationLink { AboutHelpView(replaySetup: replaySetup) } label: { ProfileLabel("About and Help", systemImage: "info.circle") }
            }.listRowBackground(palette.surface)
            Section("Add Audio") {
                Button(action: importAudio) { ProfileLabel("Import Audio Files", systemImage: "square.and.arrow.down") }.disabled(store.isImporting)
                NavigationLink { DownloadLinkView(store: store, player: player) } label: { ProfileLabel("Download from a Link", systemImage: "link") }
            }.listRowBackground(palette.surface)
            Section("Frog pond") {
                Button("Play the frog game", systemImage: "leaf") { showGame = true }
                    .accessibilityIdentifier("profile-frog-game")
                    .listRowBackground(palette.surface)
                KvekkCannon(avatar: player.listeningActivity.frogRewards.avatar)
                    .frame(height: 176).listRowInsets(EdgeInsets())
                    .listRowBackground(Color.clear).listRowSeparator(.hidden)
            }
        }.listStyle(.insetGrouped)
            .contentMargins(.top, 12, for: .scrollContent)
            .scrollEdgeEffectHidden(for: .bottom)
    }
}

struct ProfileSourcesView: View {
    @Environment(\.listenerPalette) private var palette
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
                .listRowBackground(palette.surface)
            NavigationLink { TorBoxAccountView(service: torBox) } label: { ListenerSettingsRow(title: "TorBox", detail: torBox.isSignedIn ? "Connected" : "Optional cloud downloads", icon: "cloud") }
                .listRowBackground(palette.surface)
            NavigationLink { SourcesSettingsView(catalog: catalog, store: store, preferences: preferences) } label: { ListenerSettingsRow(title: "Manage Sources", detail: "Choose enabled catalogs", icon: "puzzlepiece.extension") }
                .listRowBackground(palette.surface)
            NavigationLink { SourceMarketplaceView(catalog: catalog) } label: { ListenerSettingsRow(title: "Add Sources", detail: "Official and community catalogs", icon: "plus") }
                .listRowBackground(palette.surface)
        }.listenerPage().navigationTitle("Accounts")
            .navigationBarTitleDisplayMode(.inline)
            .navigationDestination(isPresented: $showSelected) { if let selected { BookDetailView(book: selected, store: store, player: player, showPlayer: $showPlayer, catalog: catalog) } }
    }
}

struct ListenerSettingsRow: View {
    let title: String
    var detail: String = ""
    var icon: String? = nil
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(\.listenerPalette) private var palette
    var body: some View {
        HStack(alignment: .firstTextBaseline, spacing: 12) {
            if let icon, !dynamicTypeSize.isAccessibilitySize { Image(systemName: icon).foregroundStyle(palette.onSurfaceVariant).accessibilityHidden(true) }
            VStack(alignment: .leading, spacing: 4) {
                Text(title).foregroundStyle(.primary)
                if !detail.isEmpty { Text(detail).font(.subheadline).foregroundStyle(palette.onSurfaceVariant) }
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
    @AppStorage(ListenerAppearance.key) private var appearance = ListenerAppearance.system
    @Environment(\.dismiss) private var dismiss
    @Environment(\.listenerPalette) private var palette
    @Environment(\.colorScheme) private var colorScheme
    private var barScheme: ColorScheme {
        appearance.resolved(nighttimeBlackActive: player.nighttimeBlackActive).scheme ?? colorScheme
    }
    init(store: LibraryStore, player: PlaybackService) { self.store = store; self.player = player; _service = State(initialValue: FolderImportService(library: store)) }
    var body: some View {
        ListenerFlow {
            Section {
                PlayerTitleAndAuthorToggle(player: player)
                PlayerAppearanceControls()
            } header: {
                Text("Now playing").font(.subheadline.weight(.medium)).foregroundStyle(palette.onSurface)
            }
            Section {
                Button { choosing = true } label: { ProfileLabel(service.folders.first?.name ?? "Choose Audio Folder", systemImage: "folder") }
                Button("Import Books from This Folder") { showFolder = true }
                    .buttonStyle(FolderImportButtonStyle())
                    .disabled(service.folders.isEmpty)
                    .accessibilityHint(service.folders.isEmpty ? "Choose an audio folder first." : "Review books to import.")
                Text("Kvekk copies audio and leaves your original files in place.")
                    .font(.subheadline).foregroundStyle(palette.onSurfaceVariant)
                    .fixedSize(horizontal: false, vertical: true)
            } header: {
                Text("Audio folder").font(.subheadline.weight(.medium)).foregroundStyle(palette.onSurface)
            }
            Section {
                ListenerAppearancePicker()
                NavigationLink { LibrarySuggestionsSettings() } label: {
                    ProfileLabel("Library suggestions", systemImage: "sparkles")
                }
                LabeledContent("Version", value: Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "Development")
            }
            SideStoreUpdateSettings()
            if service.isWorking { ProgressView("Reading folder…") }
            if let error = service.errorMessage { Text(error).foregroundStyle(.red) }
        }.navigationTitle("Storage and Display").navigationBarTitleDisplayMode(.inline)
            .toolbarBackground(.visible, for: .navigationBar)
            .toolbarColorScheme(barScheme, for: .navigationBar)
            .tint(palette.primary)
            .scrollEdgeEffectStyle(.hard, for: .vertical)
            .fileImporter(isPresented: $choosing, allowedContentTypes: [.folder]) { result in
                if case .success(let url) = result { Task { await service.choose(url); if service.errorMessage == nil { showFolder = true } } }
            }
            .navigationDestination(isPresented: $showFolder) { FolderLibraryView(library: store) }
    }
}

private struct FolderImportButtonStyle: ButtonStyle {
    @Environment(\.listenerPalette) private var palette
    @Environment(\.isEnabled) private var enabled

    func makeBody(configuration: Configuration) -> some View {
        HStack {
            configuration.label
            if !enabled { Image(systemName: "lock").accessibilityHidden(true) }
        }
        .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
        .contentShape(Rectangle())
        .foregroundStyle(enabled ? palette.primary : palette.onSurfaceVariant)
        .opacity(configuration.isPressed ? 0.8 : 1)
    }
}

struct DownloadPreferencesView: View {
    @Environment(\.listenerPalette) private var palette
    @Environment(DownloadStore.self) private var downloads
    @Environment(NativeTorrentStore.self) private var torrents
    @Environment(TorBoxAccountService.self) private var torBox
    @Environment(\.dismiss) private var dismiss
    @State private var error: String?
    var body: some View {
        ListenerFlow(nativeControlColors: true) {
            Section {
                Picker("Download network", selection: Binding(get: { downloads.networkPolicy.mode }, set: { mode in
                    do { try downloads.networkPolicy.setMode(mode) } catch { self.error = error.localizedDescription }
                })) {
                    ForEach(DownloadNetworkMode.allCases, id: \.rawValue) { mode in
                        Text(mode == .any ? "Any network" : "Unmetered only").tag(mode)
                    }
                }
            } footer: {
                Text("Applies to file, Audible, TorBox and torrent downloads.").foregroundStyle(palette.onSurfaceVariant)
            }
            Section {
                if torBox.isSignedIn {
                    Toggle("Use TorBox", isOn: Binding(get: { torBox.torrentProvider == .torBox },
                        set: { torBox.chooseProvider($0 ? .torBox : .native) }))
                        .accessibilityIdentifier("torrent-provider-torbox")
                }
                NavigationLink { TorBoxAccountView(service: torBox) } label: {
                    Label(torBox.isSignedIn ? "Manage TorBox" : "Connect TorBox", systemImage: "cloud")
                }
            } header: { Text("Torrent downloads").foregroundStyle(palette.onSurfaceVariant) } footer: {
                Text("New source downloads can use torrent peers on this phone or your TorBox account. Existing transfers keep their downloader.")
                    .foregroundStyle(palette.onSurfaceVariant)
            }
            Section {
                Stepper(value: Binding(get: { torrents.maximumConcurrentDownloads }, set: { torrents.setMaximumConcurrentDownloads($0) }), in: 1...3) {
                    Text("Torrent Downloads: \(torrents.maximumConcurrentDownloads)")
                        .foregroundStyle(palette.onSurface)
                }
                .accessibilityLabel("Simultaneous Torrent Downloads")
                .accessibilityValue("\(torrents.maximumConcurrentDownloads)")
                .accessibilityIdentifier("downloads-concurrency")
            } header: { Text("Simultaneous Downloads").foregroundStyle(palette.onSurfaceVariant) } footer: {
                Text("Applies to direct torrent downloads. File downloads use a separate queue. Lowering this limit lets current transfers finish.")
                    .foregroundStyle(palette.onSurfaceVariant)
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
    @Environment(\.listenerPalette) private var palette
    init(_ title: String, systemImage: String) { self.title = title; self.systemImage = systemImage }
    var body: some View {
        Group {
            if dynamicTypeSize.isAccessibilitySize { Text(title) }
            else { Label(title, systemImage: systemImage) }
        }.foregroundStyle(palette.onSurface)
    }
}
