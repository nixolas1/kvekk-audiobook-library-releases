import SwiftUI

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
    init(state: WelcomeState, catalog: SourceCatalog, store: LibraryStore, player: PlaybackService, preferences: UserDefaults, replay: Bool = false, close: @escaping (Bool) -> Void) {
        self.state = state; self.catalog = catalog; self.store = store; self.player = player; self.preferences = preferences; self.replay = replay; self.close = close
        _page = State(initialValue: replay ? 0 : state.step)
        _draft = State(initialValue: replay ? catalog.enabledIDs : state.draft ?? catalog.enabledIDs)
        _folders = State(initialValue: FolderImportService(library: store))
    }
    private var sources: [SourcePackage] { catalog.packages.filter { !$0.id.localizedCaseInsensitiveContains("audiobookshelf") } }
    private var audioSources: [SourcePackage] {
        func rank(_ source: SourcePackage) -> Int {
            if source.id == AudibleCatalog.sourceID { return 0 }
            if source.id.localizedCaseInsensitiveContains("audiobookbay") { return 1 }
            if LibbyCatalogAdapter.applies(source) { return 3 }
            return 2
        }
        return sources.filter { !$0.metadataOnly }.enumerated().sorted {
            let left = rank($0.element), right = rank($1.element)
            return left == right ? $0.offset < $1.offset : left < right
        }.map(\.element)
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
                                    VStack(alignment: .leading, spacing: 6) { Text("Early access").font(.headline); Text("Kvekk is still growing. If something gets in your way, About and Help has a link to report it.").font(.subheadline).foregroundStyle(.secondary) }
                                }.padding(.bottom, 16)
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
                    }.buttonStyle(.borderedProminent).controlSize(.large).frame(maxWidth: .infinity)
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
                Text("Audiobook Library").font(.title3).foregroundStyle(.secondary)
            }
            benefit("Find your next listen", detail: "Browse sources and compare recordings in one place.", icon: "safari")
            benefit("A library of your own", detail: "Keep books and progress on this iPhone. Accounts are optional.", icon: "books.vertical")
            benefit("Settle in and listen", detail: "Adjust playback speed, set a sleep timer and make yourself comfortable.", icon: "headphones")
        }
    }
    @ViewBuilder private var sourceChoices: some View {
        title("Choose your sources")
        Text("Choose where to search. You can change these later in Profile.").foregroundStyle(.secondary)
        HStack { Text("\(sources.filter { draft.contains($0.id) }.count) selected").font(.subheadline).foregroundStyle(.secondary); Spacer(); Button("Start with free sources") { updateDraft(Set(sources.filter { $0.id.localizedCaseInsensitiveContains("librivox") || $0.metadataOnly }.map(\.id))) }.font(.subheadline) }
        Text("Audiobooks").font(.headline)
        ForEach(audioSources) { source in
            VStack(alignment: .leading, spacing: 8) {
                HStack(spacing: 12) {
                    if let asset = sourceLogo(source.id) { Image(asset).resizable().scaledToFit().frame(width: 36, height: 36).accessibilityHidden(true) }
                    Toggle(LibbyCatalogAdapter.applies(source) ? "Libby" : source.name, isOn: Binding(get: { draft.contains(source.id) }, set: { value in var next = draft; if value { next.insert(source.id) } else { next.remove(source.id) }; updateDraft(next) }))
                }
                Text(sourceRole(source)).font(.subheadline).foregroundStyle(.secondary)
                if LibbyCatalogAdapter.applies(source) {
                    NavigationLink { LibbyLibraryView(preferences: preferences) } label: { Label(LibbyLibrary.selected(in: preferences).name + " · Change library", systemImage: "building.columns") }.font(.subheadline)
                }
                if source.id == AudibleCatalog.sourceID {
                    NavigationLink("Connect Audible") { ProfileSourcesView(catalog: catalog, store: store, player: player, preferences: preferences, showPlayer: .constant(false)) }
                }
                if source.raw["capabilities"].strings.contains("account.sign-in"), source.raw["execution"].text == "declarative-html" {
                    NavigationLink("Source account") { HTMLSourceAccountView(package: source) }
                }
            }.padding(.vertical, 8)
            Divider()
        }
        if sources.contains(where: \.metadataOnly) {
            Text("Book information").font(.headline).padding(.top, 8)
            Text("Ratings and book details. These sources don’t supply audio.").font(.subheadline).foregroundStyle(.secondary)
            ForEach(sources.filter(\.metadataOnly)) { source in Toggle(source.name, isOn: Binding(get: { draft.contains(source.id) }, set: { value in var next = draft; if value { next.insert(source.id) } else { next.remove(source.id) }; updateDraft(next) })) }
        }
    }
    @ViewBuilder private var folder: some View {
        title("Bring your own books")
        WoodlandArtwork(variant: .folder).frame(height: 200)
        Text("Have audiobook files already?").font(.headline)
        Text("Choose a folder, review the books found inside and import the ones you want. Audio is copied into this app; your original files stay in place.").foregroundStyle(.secondary)
        if let saved = folders.folders.first { Label(saved.name, systemImage: "folder").font(.headline) }
        Button(folders.folders.isEmpty ? "Choose audiobook folder" : "Review folder library", systemImage: "folder.badge.plus") { folderOpen = true }.buttonStyle(.bordered).controlSize(.large)
        Text("This is optional. You can import books later from Profile.").font(.subheadline).foregroundStyle(.secondary)
    }
    private func title(_ text: String, large: Bool = false) -> some View { Text(text).font(.custom("Fraunces-9ptBlack", size: large ? 36 : 30, relativeTo: .largeTitle).weight(.semibold)).multilineTextAlignment(page == 0 || page == 3 ? .center : .leading).fixedSize(horizontal: false, vertical: true) }
    private func benefit(_ text: String, detail: String, icon: String) -> some View { HStack(alignment: .top, spacing: 16) { Image(systemName: icon).font(.title2).foregroundStyle(palette.primary).frame(width: 32).accessibilityHidden(true); VStack(alignment: .leading, spacing: 4) { Text(text).font(.headline); Text(detail).font(.subheadline).foregroundStyle(.secondary) }.frame(maxWidth: .infinity, alignment: .leading) } }
    private func sourceLogo(_ id: String) -> String? {
        if id == AudibleCatalog.sourceID { return "SourceLogoAudible" }
        if id.localizedCaseInsensitiveContains("libby") { return "SourceLogoLibby" }
        if id.localizedCaseInsensitiveContains("librivox") { return "SourceLogoLibrivox" }
        if id.localizedCaseInsensitiveContains("audiobookbay") { return "SourceLogoAudiobookbay" }
        return nil
    }
    private func sourceRole(_ source: SourcePackage) -> String { if LibbyCatalogAdapter.applies(source) { return "Find books to borrow or place on hold in Libby." }; if source.id == AudibleCatalog.sourceID { return "Browse the catalog and connect your owned library." }; if source.canDownload { return "Find audiobook recordings to download." }; if source.raw["execution"].text == "declarative-html" { return "Search releases and choose torrent audio files." }; return "Browse books and open the source’s website." }
    private func updateDraft(_ ids: Set<String>) { draft = ids; if !replay { state.saveDraft(ids) } }
    private func move(_ destination: Int) { let next = min(3, max(0, destination)); if page == 1 && next > page { let visibleIDs = Set(sources.map(\.id)); catalog.enabledIDs = catalog.enabledIDs.subtracting(visibleIDs).union(draft.intersection(visibleIDs)) }; page = next; if !replay { state.move(to: next) } }
    private func finish(skipped: Bool) { if !replay { state.finish(skipped: skipped) }; close(!skipped && !replay) }
}
