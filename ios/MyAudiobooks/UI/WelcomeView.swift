import SwiftUI

enum WelcomeSourceSelection {
    private static let freeAudio: Set<String> = ["org.archive.librivox", "org.librivox.official"]
    private static let bookDetails: Set<String> = ["goodreads", "org.openlibrary.metadata", "audiobookdb"]

    static func freeIDs(in sources: [SourcePackage]) -> Set<String> {
        Set(sources.filter { ($0.metadataOnly ? bookDetails : freeAudio).contains($0.id) }.map(\.id))
    }

    static func summary(sources: [SourcePackage], draft: Set<String>) -> String {
        let selected = sources.filter { draft.contains($0.id) }
        let audio = selected.filter { !$0.metadataOnly }
        let details = selected.count - audio.count
        var parts: [String] = []
        if audio.count == 1, let first = audio.first { parts.append(first.name) }
        else if !audio.isEmpty {
            parts.append(audio.allSatisfy { freeAudio.contains($0.id) }
                         ? "\(audio.count) LibriVox catalogs" : "\(audio.count) audiobook sources")
        }
        if details > 0 { parts.append(details == 1 ? "1 source for book details" : "\(details) sources for book details") }
        return parts.joined(separator: " and ")
    }
}

struct WelcomeView: View {
    let state: WelcomeState
    @Bindable var catalog: SourceCatalog
    let store: LibraryStore
    let player: PlaybackService
    let preferences: UserDefaults
    var replay = false
    let close: (Bool) -> Void
    @State private var page: Int
    @State private var draft: Set<String>
    @State private var folderOpen = false
    @State private var folders: FolderImportService
    @Environment(\.listenerPalette) private var palette
    @Environment(AudibleAccountService.self) private var audible
    @Environment(\.audiobookshelf) private var audiobookshelf
    init(state: WelcomeState, catalog: SourceCatalog, store: LibraryStore, player: PlaybackService, preferences: UserDefaults, replay: Bool = false, close: @escaping (Bool) -> Void) {
        self.state = state; self.catalog = catalog; self.store = store; self.player = player; self.preferences = preferences; self.replay = replay; self.close = close
        _page = State(initialValue: replay ? 0 : state.step)
        let choices = replay ? catalog.enabledIDs : state.draft ?? catalog.enabledIDs
        _draft = State(initialValue: choices.filter { !NativeSourceProviders.isHidden($0) && !catalog.needsTerms($0) })
        _folders = State(initialValue: FolderImportService(library: store))
    }
    private var sources: [SourcePackage] { catalog.packages.filter { !$0.id.localizedCaseInsensitiveContains("audiobookshelf") } }
    private var audioIDs: [String] {
        let packages = sources.filter { !$0.metadataOnly }.map(\.id)
        return catalog.sourceOrder.sorted(packages + ["audiobookshelf"], id: { $0 }, metadata: { _ in false })
    }
    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                HStack {
                    if page > 0 { Button("Back", systemImage: "chevron.left") { move(page - 1) } }
                    Spacer()
                    Button(replay ? "Close setup" : "Skip setup") { finish(skipped: true) }
                }.padding(.horizontal, 24).frame(minHeight: 48)
                GeometryReader { geometry in
                    ScrollView {
                        VStack(alignment: page == 0 || page == 3 ? .center : .leading, spacing: 16) {
                            if page == 0 { welcome }
                            if page == 1 { sourceChoices }
                            if page == 2 { folder }
                            if page == 3 {
                                WoodlandArtwork(variant: .ready).frame(height: 240)
                                title("All set.", large: true).foregroundStyle(palette.primary)
                                Text("Go find your next listen!").font(.title3).multilineTextAlignment(.center)
                                Spacer(minLength: 28)
                                HStack(alignment: .center, spacing: 16) {
                                    Image(systemName: "flask").font(.system(size: 34)).foregroundStyle(palette.primary).accessibilityHidden(true)
                                    VStack(alignment: .leading, spacing: 6) { Text("Early access").font(.headline); Text("Kvekk is still growing. If something gets in your way, About and Help has a link to report it.").font(.subheadline).foregroundStyle(palette.onSurfaceVariant) }
                                }.padding(.bottom, 16)
                                SideStoreUpdatePreference()
                            }
                        }.frame(maxWidth: .infinity, minHeight: max(0, geometry.size.height - 32), alignment: .top).padding(.horizontal, 24).padding(.vertical, 16)
                    }
                    .simultaneousGesture(DragGesture(minimumDistance: 35).onEnded { value in
                        guard abs(value.translation.width) > abs(value.translation.height) * 1.5, abs(value.translation.width) > 60 else { return }
                        move(page + (value.translation.width < 0 ? 1 : -1))
                    })
                }
                VStack(spacing: 16) {
                    HStack(spacing: 6) { ForEach(0..<4) { index in Capsule().fill(index == page ? palette.primary : palette.outlineVariant).frame(width: index == page ? 24 : 6, height: 6) } }.accessibilityElement(children: .ignore).accessibilityLabel("Setup page \(page + 1) of 4")
                    Button(page == 3 ? (replay ? "Back to Help" : "Browse books") : "Continue") {
                        if page == 3 { finish(skipped: false) } else { move(page + 1) }
                    }.listenerProminent().controlSize(.large).frame(maxWidth: .infinity)
                }.padding(.horizontal, 24).padding(.top, 16).padding(.bottom, 20).background(palette.background)
            }.background(palette.background).toolbar(.hidden, for: .navigationBar)
                .navigationDestination(isPresented: $folderOpen) { FolderLibraryView(library: store).onDisappear { folders = FolderImportService(library: store) } }
        }
    }
    private var welcome: some View {
        VStack(spacing: 24) {
            VStack(spacing: 4) {
                Image("KvekkMark").resizable().scaledToFit().frame(width: 132, height: 132).foregroundStyle(palette.primary).padding(.bottom, 12).accessibilityHidden(true)
                title("Welcome to Kvekk")
                Text("Audiobook Library").font(.title3).foregroundStyle(palette.onSurfaceVariant)
            }
            benefit("Find your next listen", detail: "Browse sources and compare recordings in one place.", icon: "safari")
            benefit("A library of your own", detail: "Keep books and progress on this iPhone. Accounts are optional.", icon: "books.vertical")
            benefit("Settle in and listen", detail: "Adjust playback speed, set a sleep timer and make yourself comfortable.", icon: "headphones")
        }
    }
    @ViewBuilder private var sourceChoices: some View {
        title("Choose your sources")
        Text("Choose where to search. You can change these later in Profile.").foregroundStyle(palette.onSurfaceVariant)
        let summary = WelcomeSourceSelection.summary(sources: sources, draft: draft)
        VStack(alignment: .leading, spacing: 4) {
            HStack {
                Text("\(sources.filter { draft.contains($0.id) }.count) selected").foregroundStyle(palette.onSurfaceVariant)
                Spacer()
                Button("Start with free sources") { updateDraft(WelcomeSourceSelection.freeIDs(in: sources)) }
                    .frame(minHeight: 44)
            }
            if !summary.isEmpty {
                Text(summary).foregroundStyle(palette.onSurfaceVariant)
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityIdentifier("setup-source-summary")
            }
        }.font(.subheadline)
        Text("Audiobooks").font(.headline)
        ForEach(audioIDs, id: \.self) { id in
            if id == "audiobookshelf" {
                NavigationLink { AudiobookshelfAccountView() } label: {
                    HStack(spacing: 12) {
                        SourceMark(id: id, size: 36)
                        VStack(alignment: .leading, spacing: 4) {
                            Text("Audiobookshelf").foregroundStyle(.primary)
                            Text(audiobookshelf?.connection == nil ? "Connect server" : "Manage server").font(.subheadline)
                        }
                        Spacer()
                        Image(systemName: "chevron.right").accessibilityHidden(true)
                    }.frame(minHeight: 48).contentShape(Rectangle())
                }
            } else if let source = catalog.package(id) {
                audioChoice(source)
            }
            Divider()
        }
        if sources.contains(where: \.metadataOnly) {
            Text("Book information").font(.headline).padding(.top, 8)
            Text("Ratings and book details. These sources don’t supply audio.").font(.subheadline).foregroundStyle(palette.onSurfaceVariant)
            ForEach(sources.filter(\.metadataOnly)) { source in Toggle(source.name, isOn: Binding(get: { draft.contains(source.id) }, set: { value in var next = draft; if value { next.insert(source.id) } else { next.remove(source.id) }; updateDraft(next) })) }
        }
    }
    private func audioChoice(_ source: SourcePackage) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 12) {
                SourceMark(id: source.id, size: 36)
                SourceSelectionToggle(source: source, catalog: catalog,
                    title: LibbyCatalogAdapter.applies(source) ? "Libby" : source.name,
                    enabled: Binding(get: { draft.contains(source.id) }, set: { value in
                        var next = draft
                        if value { next.insert(source.id) } else { next.remove(source.id) }
                        updateDraft(next)
                    }))
            }
            Text(sourceRole(source)).font(.subheadline).foregroundStyle(palette.onSurfaceVariant)
            if LibbyCatalogAdapter.applies(source) {
                let libraries = catalog.selectedLibby
                if libraries.count == 1, let library = libraries.first { Text(library.name).font(.subheadline) }
                else if libraries.count > 1 { Text("\(libraries.count) libraries").font(.subheadline) }
                NavigationLink { LibbyLibraryView(preferences: preferences) } label: {
                    Label("Manage Libby libraries", systemImage: "building.columns")
                }.font(.subheadline)
            }
            if source.id == AudibleCatalog.sourceID {
                NavigationLink(audible.isSignedIn ? "Audible connected" : "Connect Audible") {
                    AudibleAccountView(service: audible, catalog: catalog, store: store)
                }
            }
            if draft.contains(source.id), source.raw["capabilities"].strings.contains("account.sign-in"), source.isHTML {
                NavigationLink("Source account") { HTMLSourceAccountView(package: source) }
            }
        }.padding(.vertical, 8)
    }
    @ViewBuilder private var folder: some View {
        title("Bring your own books")
        WoodlandArtwork(variant: .folder).frame(height: 200)
        Text("Have audiobook files already?").font(.headline)
        Text("Choose a folder, review the books found inside and import the ones you want. Audio is copied into this app; your original files stay in place.").foregroundStyle(palette.onSurfaceVariant)
        if let saved = folders.folders.first { Label(saved.name, systemImage: "folder").font(.headline) }
        Button(folders.folders.isEmpty ? "Choose audiobook folder" : "Review folder library", systemImage: "folder.badge.plus") { folderOpen = true }.buttonStyle(.bordered).controlSize(.large)
        Text("This is optional. You can import books later from Profile.").font(.subheadline).foregroundStyle(palette.onSurfaceVariant)
    }
    private func title(_ text: String, large: Bool = false) -> some View { Text(text).font(.custom("Fraunces-9ptBlack", size: large ? 36 : 30, relativeTo: .largeTitle).weight(.semibold)).multilineTextAlignment(page == 0 || page == 3 ? .center : .leading).fixedSize(horizontal: false, vertical: true) }
    private func benefit(_ text: String, detail: String, icon: String) -> some View { HStack(alignment: .top, spacing: 16) { Image(systemName: icon).font(.title2).foregroundStyle(palette.primary).frame(width: 32).accessibilityHidden(true); VStack(alignment: .leading, spacing: 4) { Text(text).font(.headline); Text(detail).font(.subheadline).foregroundStyle(palette.onSurfaceVariant) }.frame(maxWidth: .infinity, alignment: .leading) } }
    private func sourceRole(_ source: SourcePackage) -> String {
        if LibbyCatalogAdapter.applies(source) { return "Find books to borrow or place on hold in Libby." }
        if source.id == AudibleCatalog.sourceID { return "Browse the catalog and connect your owned library." }
        if source.id == "soulseek" { return "Search peers only when you ask. Sign in later in Sources." }
        if catalog.provider(source.id) != nil { return "Search the catalog and check your purchases." }
        if source.isHTML { return "Search releases and choose torrent audio files." }
        if source.canDownload { return "Find audiobook recordings to download." }
        return "Browse books and open the source’s website."
    }
    private func updateDraft(_ ids: Set<String>) { draft = ids; if !replay { state.saveDraft(ids) } }
    private func move(_ destination: Int) {
        let next = min(3, max(0, destination))
        if page == 1 && next > page {
            let visibleIDs = Set(sources.map(\.id))
            let allowed = draft.intersection(visibleIDs).filter { !catalog.needsTerms($0) }
            catalog.enabledIDs = catalog.enabledIDs.subtracting(visibleIDs).union(allowed)
        }
        page = next
        if !replay { state.move(to: next) }
    }
    private func finish(skipped: Bool) { if !replay { state.finish(skipped: skipped) }; close(!skipped && !replay) }
}
