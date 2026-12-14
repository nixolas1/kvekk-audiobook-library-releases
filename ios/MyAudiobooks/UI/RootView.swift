import SwiftUI
import UniformTypeIdentifiers
import UIKit

struct RootView: View {
    @Bindable var store: LibraryStore
    @Bindable var player: PlaybackService
    @Bindable var catalog: SourceCatalog
    let preferences: UserDefaults
    let welcome: WelcomeState
    var setupSuspended = false
    @Binding var showPlayer: Bool
    @Environment(ReleaseAgendaStore.self) private var releaseAgenda
    @State private var showReleaseRoute = false
    @State private var releaseRouteKey: String?
    @State private var outputControls = PlayerOutputControls()
    @Namespace private var playerTransition
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var selectedTab = "library"
    @State private var showImport = false
    @State private var replayWelcome = false
    @State private var savedAccountBooks: [String: LibraryBook] = [:]
    @State private var libraryQuery = ""
    @State private var discoveryQuery = ""
    @State private var discoverySearch = false
    private let palette = ListenerPalette.adaptive
    var body: some View {
        TabView(selection: $selectedTab) {
            Tab("Library", systemImage: "books.vertical.fill", value: "library") {
                NavigationStack {
                    LibraryBrowserView(store: store, player: player, catalog: catalog, showPlayer: $showPlayer, query: $libraryQuery, discover: { selectedTab = "discover"; discoverySearch = false }, browseSeries: { discoveryQuery = $0; selectedTab = "search"; catalog.search($0) }, importAudio: { showImport = true }, searchExplore: { query in discoveryQuery = query; selectedTab = "search"; catalog.search(query) })
                    .navigationDestination(isPresented: bookPresented(in: "library")) { bookDestination(in: "library") }
                }
            }
            Tab("Discover", systemImage: "safari.fill", value: "discover") {
                NavigationStack {
                    DiscoverView(store: store, player: player, catalog: catalog, showPlayer: $showPlayer, preferences: preferences, searchOpen: $discoverySearch, query: $discoveryQuery) { query in discoveryQuery = query; discoverySearch = true }
                    .navigationDestination(isPresented: bookPresented(in: "discover")) { bookDestination(in: "discover") }
                    .navigationDestination(isPresented: $showReleaseRoute) { ReleaseAgendaView(catalog: catalog, library: store, initialKey: releaseRouteKey) }
                }
            }
            Tab("Search", systemImage: "magnifyingglass", value: "search", role: .search) {
                NavigationStack { CatalogSearchView(catalog: catalog, store: store, player: player, showPlayer: $showPlayer, query: $discoveryQuery)
                    .navigationDestination(isPresented: bookPresented(in: "search")) { bookDestination(in: "search") }
                }
            }
            Tab("Profile", image: selectedTab == "profile" ? "ProfileFrogFilled" : "ProfileFrogOutline", value: "profile") {
                NavigationStack { ProfileView(catalog: catalog, store: store, player: player, preferences: preferences, replaySetup: { replayWelcome = true }, importAudio: { showImport = true }, showPlayer: $showPlayer).navigationDestination(isPresented: bookPresented(in: "profile")) { bookDestination(in: "profile") } }
            }
        }
        .onReceive(NotificationCenter.default.publisher(for: UIApplication.significantTimeChangeNotification)) { _ in releaseAgenda.updateReveal(); releaseAgenda.reconcileScheduling() }
        .onReceive(NotificationCenter.default.publisher(for: .NSSystemTimeZoneDidChange)) { _ in releaseAgenda.updateReveal(); releaseAgenda.reconcileScheduling() }
        .onChange(of: releaseAgenda.pendingRoute, initial: true) { _, key in
            guard let key else { return }
            showPlayer = false; selectedTab = "discover"; releaseRouteKey = key; showReleaseRoute = true; releaseAgenda.clearRoute()
        }
        .onChange(of: discoverySearch) { _, searching in if searching { selectedTab = "search"; discoverySearch = false } }
        .modifier(ListenerPlayerAccessory(player: player, store: store, showPlayer: $showPlayer, transition: playerTransition))
        .allowsHitTesting(!automaticWelcome)
        .accessibilityHidden(automaticWelcome)
        .overlay {
            if automaticWelcome {
                WelcomeView(state: welcome, catalog: catalog, store: store, player: player, preferences: preferences) { browse in
                    if browse { selectedTab = "discover"; discoverySearch = false }
                }.zIndex(10)
            }
        }
        .fullScreenCover(isPresented: $replayWelcome) {
            WelcomeView(state: welcome, catalog: catalog, store: store, player: player, preferences: preferences, replay: true) { _ in replayWelcome = false }
        }
        // Keep the tab controller in place while its accessory is the zoom source.
        .sheet(isPresented: $showPlayer) {
            if reduceMotion {
                PlayerView(player: player, store: store, onClose: { showPlayer = false })
                    .environment(\.listenerPalette, palette)
                    .presentationDetents([.large])
                    .navigationTransition(.automatic)
            } else {
                PlayerView(player: player, store: store, onClose: { showPlayer = false })
                    .environment(\.listenerPalette, palette)
                    .presentationDetents([.large])
                    .navigationTransition(.zoom(sourceID: "now-playing", in: playerTransition))
            }
        }
        .environment(\.listenerPalette, palette)
        .environment(\.listenerPreferences, preferences)
        .environment(\.playerOutputControls, outputControls)
        .environment(\.listenerOpenPlayer, { openPlayer() })
        .environment(\.listenerOpenBook, { savedAccountBooks[selectedTab] = $0 })
        .font(.body)
        .fileImporter(isPresented: $showImport, allowedContentTypes: [.audio] + ["opus", "ogg", "oga", "flac"].compactMap { UTType(filenameExtension: $0) }, allowsMultipleSelection: true) { result in
            switch result {
            case .success(let urls): Task { await store.importAudio(urls) }
            case .failure(let error): store.errorMessage = error.localizedDescription
            }
        }
        .overlay { if store.isImporting { ProgressView("Importing audio…").padding(24).background(palette.surface, in: RoundedRectangle(cornerRadius: 12)) } }
        .onChange(of: player.completedBookID) { _, id in if id != nil { showPlayer = false; presentCompletedBook() } }
        .onChange(of: player.presentedPlayerCount) { _, _ in presentCompletedBook() }
        .alert("Library", isPresented: Binding(get: { store.errorMessage != nil }, set: { if !$0 { store.errorMessage = nil } })) { Button("OK") { store.errorMessage = nil } } message: { Text(store.errorMessage ?? "") }
    }
    private var automaticWelcome: Bool { welcome.disposition == .pending && !showPlayer && !setupSuspended }
    private func bookPresented(in tab: String) -> Binding<Bool> {
        Binding(get: { savedAccountBooks[tab] != nil }, set: { if !$0 { savedAccountBooks[tab] = nil } })
    }
    @ViewBuilder private func bookDestination(in tab: String) -> some View {
        if let book = savedAccountBooks[tab] { BookDetailView(book: book, store: store, player: player, showPlayer: $showPlayer, catalog: catalog) }
    }
    private func openPlayer() { showPlayer = true }
    private func presentCompletedBook() {
        guard player.presentedPlayerCount == 0, let id = player.consumeCompletedBook(),
              player.currentBookID == id, let book = store.books.first(where: { $0.id == id }), book.finished else { return }
        savedAccountBooks[selectedTab] = book
    }
}

struct BookCover: View {
    var title: String
    var elevated = false
    @Environment(\.listenerPalette) private var palette
    var body: some View {
        let colors: [UInt32] = [0x8B4F2C, 0x6B6147, 0x795342, 0x8A692F]
        RoundedRectangle(cornerRadius: elevated ? 10 : 5).fill(Color(hex: colors[Int(title.utf16.reduce(UInt32(0)) { ($0 &* 31) &+ UInt32($1) } & 0x7fffffff) % colors.count]))
            .overlay(alignment: .leading) { Color.black.opacity(0.18).frame(width: 4) }
            .overlay { Text(title).font(.system(elevated ? .title3 : .footnote, design: .serif)).foregroundStyle(.white).lineLimit(4).multilineTextAlignment(.center).padding(10) }.clipShape(RoundedRectangle(cornerRadius: elevated ? 10 : 5)).shadow(color: .black.opacity(elevated ? 0.25 : 0), radius: elevated ? 12 : 0)
    }
}
// Also used for legacy saved positions that predate input validation.
func displaySeconds(_ seconds: Double) -> Int {
    guard seconds.isFinite, seconds >= 0, seconds <= Double(Int32.max) else { return 0 }
    return Int(seconds)
}

func durationLabel(_ seconds: Double) -> String {
    guard seconds.isFinite, seconds > 0, seconds <= Double(Int32.max) else { return "Duration unknown" }
    let minutes = Int(seconds / 60)
    return minutes >= 60 ? "\(minutes / 60) hr \(minutes % 60) min" : "\(minutes) min"
}
func clockLabel(_ seconds: Double) -> String {
    let total = displaySeconds(seconds)
    return total >= 3600 ? String(format: "%d:%02d:%02d", total / 3600, total / 60 % 60, total % 60) : String(format: "%d:%02d", total / 60, total % 60)
}

private struct ListenerPlayerAccessory: ViewModifier {
    let player: PlaybackService
    let store: LibraryStore
    @Binding var showPlayer: Bool
    let transition: Namespace.ID
    @ViewBuilder func body(content: Content) -> some View {
        if #available(iOS 26.1, *) {
            content.tabViewBottomAccessory(isEnabled: player.currentBookID != nil) {
                CompactPlayerView(player: player, store: store, showPlayer: $showPlayer)
                    .matchedTransitionSource(id: "now-playing", in: transition)
            }
        } else if player.currentBookID != nil {
            content.tabViewBottomAccessory {
                CompactPlayerView(player: player, store: store, showPlayer: $showPlayer)
                    .matchedTransitionSource(id: "now-playing", in: transition)
            }
        } else { content }
    }
}
