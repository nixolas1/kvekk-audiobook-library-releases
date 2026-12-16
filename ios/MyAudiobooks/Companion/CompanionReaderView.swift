import SwiftUI

struct CompanionReaderView: View {
    let bookID: String
    let volume: CompanionVolume
    let session: CompanionSession
    let choose: () -> Void
    let search: () -> Void
    @Environment(\.verticalSizeClass) private var heightClass
    @Environment(\.listenerPalette) private var palette
    @State private var resources: CompanionResources
    @State private var navigation = CompanionNavigation(chapter: 0)
    @State private var listening: CompanionChapterMatch?
    @State private var located = false
    @State private var pageFailed = false
    @State private var showing: Panel?
    @State private var active: CompanionIndex.Illustration?
    @State private var afterSheet: CompanionIndex.Illustration?
    @State private var upgrade: CompanionCandidate?

    private enum Panel: Identifiable {
        case contents, illustrations(CompanionIndex.Section?)
        var id: String {
            switch self {
            case .contents: "contents"
            case .illustrations(let section): section?.rawValue ?? "all"
            }
        }
    }

    init(bookID: String, volume: CompanionVolume, session: CompanionSession,
         choose: @escaping () -> Void, search: @escaping () -> Void) {
        self.bookID = bookID
        self.volume = volume
        self.session = session
        self.choose = choose
        self.search = search
        _resources = State(initialValue: CompanionResources(volume: volume))
    }

    private var index: CompanionIndex { volume.index }
    private var current: CompanionIndex.Chapter { index.chapters[navigation.chapter] }

    var body: some View {
        VStack(spacing: 0) {
            // Keep the native chapter controls above the document. WebKit
            // exposes offscreen paragraphs past the bottom of its viewport.
            chapterBar
                .background(palette.surface)
            if session.busy {
                CompanionProgressView(session: session)
            } else {
                if let error = session.error {
                    HStack(spacing: 8) {
                        Text(error.localizedDescription).font(.footnote)
                        Spacer()
                        Button("Dismiss", systemImage: "xmark") { session.error = nil }
                            .labelStyle(.iconOnly).frame(width: 44, height: 44)
                    }.padding(.horizontal, 16)
                }
                if heightClass != .compact {
                    if !index.hasInteriorArt { textEdition }
                    if !index.gallery.isEmpty {
                        CompanionStrip(index: index, resources: resources, chapter: navigation.chapter,
                                       open: { active = $0 }, overview: { showing = .illustrations($0) })
                    }
                }
            }
            Divider()
            page
                .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
        .background {
            CompanionAudioFollower(bookID: bookID, index: index) { match in
                let moved = !located || listening != match
                listening = match
                if moved, active == nil, showing == nil { navigation.audioChanged(match?.chapter, in: index) }
                located = true
            }
        }
        .toolbar {
            ToolbarItem(placement: .topBarLeading) {
                Button("Contents", systemImage: "list.bullet") { showing = .contents }
                    .labelStyle(.iconOnly)
                    .accessibilityIdentifier("companion-contents")
                    .accessibilityValue(current.title)
            }
            if !index.gallery.isEmpty {
                ToolbarItem(placement: .topBarTrailing) {
                    Button("All illustrations", systemImage: "square.grid.2x2") { showing = .illustrations(nil) }
                        .labelStyle(.iconOnly).accessibilityIdentifier("companion-illustrations")
                }
            }
            ToolbarItem(placement: .topBarTrailing) { readerMenu }
        }
        .sheet(item: $showing, onDismiss: {
            if let picture = afterSheet { afterSheet = nil; active = picture }
        }) { panel in
            switch panel {
            case .contents: contents
            case .illustrations(let section):
                CompanionOverview(index: index, resources: resources, startAt: section, chapter: navigation.chapter) { picture in
                    afterSheet = picture
                    showing = nil
                }
            }
        }
        .fullScreenCover(item: $active) { picture in
            CompanionGallery(index: index, resources: resources, selected: picture) { displayed in
                navigation.show(displayed, in: index)
                active = nil
            }
        }
        .confirmationDialog("Try another edition?", isPresented: Binding(get: { upgrade != nil },
            set: { if !$0 { upgrade = nil } }), titleVisibility: .visible, presenting: upgrade) { edition in
            Button("Download EPUB") { session.search(edition: edition) }
            Button("Cancel", role: .cancel) {}
        } message: { edition in
            Text("\(edition.title)\n\(edition.detail)\nThe current copy stays available until the new one opens.")
        }
        .onChange(of: navigation.sequence) { pageFailed = false }
    }

    @ViewBuilder private var page: some View {
        if pageFailed {
            ContentUnavailableView {
                Label("Can’t open this chapter", systemImage: "book.closed")
            } actions: {
                Button("Try again") { pageFailed = false }
            }
        } else if located {
            CompanionPageView(index: index, resources: resources, navigation: navigation,
                              open: { active = $0 },
                              navigate: { chapter, fragment in navigation.go(chapter, in: index, fragment: fragment) },
                              failed: { pageFailed = true })
        } else {
            ProgressView("Finding your chapter…")
        }
    }

    private var readerMenu: some View {
        Menu {
            Toggle("Follow listening", systemImage: "headphones", isOn: Binding(
                get: { navigation.following },
                set: { navigation.setFollowing($0, listening: listening?.chapter, in: index) }
            ))
            .accessibilityIdentifier("companion-follow")
            Button("Jump to my chapter", systemImage: "location") { jump() }.disabled(listening == nil)
            Divider()
            if let (pending, _) = session.pending, let item = pending.choices.first, !session.busy {
                Button("Resume \(item.title)", systemImage: "arrow.down.circle") { session.search(resume: true) }
            }
            if !CompanionAccess.localOnly, !session.busy {
                if !volume.edition.alternatives.isEmpty {
                    Menu("Other editions", systemImage: "books.vertical") {
                        ForEach(volume.edition.alternatives) { candidate in
                            Button { upgrade = candidate } label: {
                                Text(candidate.title)
                                if !candidate.detail.isEmpty { Text(candidate.detail) }
                            }
                        }
                    }
                }
                Button("Search Library Genesis", systemImage: "magnifyingglass", action: search)
            }
            Button("Import EPUB", systemImage: "folder", action: choose).disabled(session.busy)
                .accessibilityIdentifier("companion-import")
        } label: {
            Label("Reader options", systemImage: "ellipsis").labelStyle(.iconOnly)
                .foregroundStyle(palette.primary)
        }
        .tint(palette.primary)
        .accessibilityIdentifier("companion-options")
    }

    private var textEdition: some View {
        HStack(spacing: 8) {
            Text("No interior illustrations in this edition.").font(.footnote).foregroundStyle(palette.onSurfaceVariant)
            if let alternative = volume.edition.upgrade, !CompanionAccess.localOnly {
                Spacer()
                Button("Try another edition") { upgrade = alternative }
                    .font(.footnote.weight(.medium)).frame(minHeight: 44)
            }
        }
        .padding(.horizontal, 20).padding(.vertical, 6)
    }

    private func jump() {
        if let listening { navigation.go(listening.chapter, in: index) }
    }

    private var chapterBar: some View {
        let approximate = listening?.approximate == true && current.id == listening?.chapter
        return HStack(spacing: 4) {
            ListenerIconButton(symbol: "chevron.left", label: "Previous chapter") { navigation.go(current.id - 1, in: index) }
                .disabled(current.id == 0).accessibilityIdentifier("companion-previous")
            VStack(spacing: 2) {
                Text(current.title).lineLimit(1).font(.subheadline.weight(.medium))
                if approximate {
                    Text("Approximate match").font(.caption).foregroundStyle(palette.onSurfaceVariant)
                }
            }
            .frame(maxWidth: .infinity, minHeight: 44)
            .accessibilityElement(children: .combine)
            .accessibilityAddTraits(.isHeader)
            if listening != nil {
                ListenerIconButton(symbol: navigation.following ? "location.fill" : "location", label: "Jump to my chapter", action: jump)
                    .accessibilityIdentifier("companion-jump")
            }
            ListenerIconButton(symbol: "chevron.right", label: "Next chapter") { navigation.go(current.id + 1, in: index) }
                .disabled(current.id + 1 >= index.chapters.count).accessibilityIdentifier("companion-next")
        }
        .padding(.horizontal, 8).padding(.vertical, 4)
    }

    private var contents: some View {
        NavigationStack {
            ScrollViewReader { proxy in
                List(index.chapters) { chapter in
                    Button {
                        navigation.go(chapter.id, in: index)
                        showing = nil
                    } label: {
                        HStack {
                            Text(chapter.title).padding(.leading, CGFloat(min(3, chapter.level)) * 12)
                            Spacer()
                            if chapter.id == current.id { Image(systemName: "checkmark") }
                            if chapter.id == listening?.chapter { Image(systemName: "headphones").accessibilityLabel("Listening here") }
                        }
                        .frame(minHeight: 44).contentShape(Rectangle())
                    }
                    .accessibilityAddTraits(chapter.id == current.id ? [.isSelected] : [])
                    .listRowBackground(palette.surface)
                    .id(chapter.id)
                }
                .listenerPage()
                .onAppear { proxy.scrollTo(current.id, anchor: .center) }
            }
            .navigationTitle("Contents").navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Close") { showing = nil } } }
        }
    }
}

/// Only this small observer tracks playback ticks. The reader matches again at chapter
/// boundaries, or when an unchaptered recording crosses a new part of the book.
private struct CompanionAudioFollower: View {
    let bookID: String
    let index: CompanionIndex
    let changed: (CompanionChapterMatch?) -> Void
    @Environment(PlaybackService.self) private var player

    private var location: CompanionAudioLocation? {
        guard player.currentBookID == bookID else { return nil }
        if player.chapters.count > 1, let i = player.currentChapterIndex, player.chapters.indices.contains(i) {
            return CompanionAudioLocation(title: player.chapters[i].title, index: i, count: player.chapters.count)
        }
        let length = player.bookDurationSeconds ?? player.durationSeconds
        let position = player.bookPositionSeconds ?? player.positionSeconds
        let parts = max(1, index.chapters.count)
        let fraction = length > 0 && length.isFinite && position.isFinite ? min(1, max(0, position / length)) : 0
        let step = min(parts - 1, Int(fraction * Double(parts)))
        return CompanionAudioLocation(title: "", index: step, count: parts, approximateFraction: Double(step) / Double(parts))
    }

    var body: some View {
        let snapshot = location
        Color.clear.allowsHitTesting(false).accessibilityHidden(true)
            .task(id: snapshot) {
                guard let snapshot else { changed(nil); return }
                let result = await Self.match(snapshot, index: index)
                if !Task.isCancelled { changed(result) }
            }
    }

    nonisolated private static func match(_ location: CompanionAudioLocation, index: CompanionIndex) async -> CompanionChapterMatch {
        CompanionMatcher.match(location, in: index)
    }
}
