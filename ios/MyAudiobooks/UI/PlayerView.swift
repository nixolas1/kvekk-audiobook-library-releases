import SwiftUI

private enum PlayerPanelRoute: String, Identifiable {
    case speed, sleep, equalizer, settings, times, chapters
    var id: String { rawValue }
}
struct PlayerView: View {
    @Bindable var player: PlaybackService
    var store: LibraryStore? = nil
    var onClose: (() -> Void)? = nil
    var sheet: PlayerSheetController? = nil
    @Environment(\.listenerPlayerArtwork) private var artwork
    @Environment(\.castController) private var casting
    @Environment(\.dismiss) private var dismiss
    @Environment(\.listenerPalette) private var palette
    @Environment(\.dynamicTypeSize) private var textSize
    @Environment(\.horizontalSizeClass) private var widthClass
    @State private var panel: PlayerPanelRoute?
    @State private var scrubPosition: Double?
    @State private var isScrubbing = false
    @State private var changingCover = false
    @State private var introCount = 0
    @Environment(\.listenerPreferences) private var preferences
    private var numbering: ChapterNumbering { ChapterNumbering(introCount: introCount).bounded(count: player.chapters.count) }
    private var displayedChapterTitle: String? {
        guard let index = player.currentChapterIndex, player.chapters.indices.contains(index) else { return nil }
        return numbering.title(original: player.chapterTitles[index], index: index, count: player.chapters.count)
    }
    @Environment(\.userCovers) private var userCovers
    private var localCoverID: String? {
        guard artwork == nil, let book else { return nil }
        return userCovers?.coverURL(bookID: book.id)?.lastPathComponent
    }
    private var book: LibraryBook? { store?.books.first { $0.id == player.currentBookID } }
    private var hasChapters: Bool { !player.chapters.isEmpty }
    private var usesBookTimeline: Bool {
        player.preferences.timeMode == "book" && player.bookPositionSeconds != nil && (player.bookDurationSeconds ?? 0) > 0
    }
    private var scope: (start: Double, elapsed: Double, duration: Double) {
        if usesBookTimeline, let position = player.bookPositionSeconds, let duration = player.bookDurationSeconds { return (0, position, duration) }
        if player.preferences.timeMode == "chapter", let chapter = player.currentChapter { return (chapter.startSeconds, max(0, player.positionSeconds - chapter.startSeconds), chapter.durationSeconds) }
        return (0, player.positionSeconds, player.durationSeconds)
    }
    private var sleepMark: SleepStopMark? {
        guard let stop = player.sleepStopPosition, let absolute = player.bookPositionSeconds else { return nil }
        let timeline = scope
        return SleepStopMark(stop: stop, viewStart: absolute - timeline.elapsed,
                             elapsed: scrubPosition ?? timeline.elapsed, duration: timeline.duration,
                             rate: Double(player.effectiveRate))
    }
    @State private var navigation = PlayerNavigation()
    @State private var companionBook: LibraryBook?
    @State private var scrollAtTop = true
    @AccessibilityFocusState private var minimizeFocused: Bool
    @Environment(SourceCatalog.self) private var catalog: SourceCatalog?

    private var canDismiss: Bool {
        navigation.path.isEmpty && panel == nil && companionBook == nil && !changingCover && !isScrubbing && scrollAtTop
    }

    var body: some View {
        NavigationStack(path: $navigation.path) {
            GeometryReader { viewport in
                let stacked = textSize.isAccessibilitySize || viewport.size.width < 360
                ScrollView {
                    VStack(spacing: 0) {
                        Spacer(minLength: 20)
                        artworkAndMetadata(in: viewport.size)
                        Spacer(minLength: 20)
                        playbackControls(stacked: stacked)
                    }
                    .frame(maxWidth: 640, minHeight: max(0, viewport.size.height - 16))
                    .padding(.horizontal, viewport.size.width < 360 ? 16 : 24)
                    .padding(.bottom, 16)
                    .frame(maxWidth: .infinity)
                }
                .foregroundStyle(palette.onSurface, palette.onSurfaceVariant)
                .scrollBounceBehavior(.basedOnSize)
                .scrollDisabled(sheet?.phase.dragging == true)
                .onScrollGeometryChange(for: Bool.self) { geometry in
                    geometry.contentOffset.y + geometry.contentInsets.top <= 0.5
                } action: { _, top in scrollAtTop = top }
                .listeningTerminalAnnouncement(ListeningTerminalEvent(operation: player.currentBookID ?? "player", message: player.errorMessage.map { _ in "Playback couldn’t continue. Review the error in Now Playing." }), enabled: panel == nil && (sheet?.phase.acceptsControls ?? true))
            }
            .background { PlayerSheetBackground(expansion: 1, tint: artwork?.tint).ignoresSafeArea() }
            .navigationTitle("Now Playing")
            .navigationBarTitleDisplayMode(.inline)
            .toolbarBackground(.hidden, for: .navigationBar)
            .toolbar { playerToolbar }
            .accessibilityAction(.escape) { minimize() }
            .alert("Cast Couldn’t Continue", isPresented: Binding(get: { casting?.errorMessage != nil && panel == nil && !changingCover && companionBook == nil }, set: { if !$0 { casting?.clearError() } })) {
                Button("OK") { casting?.clearError() }
            } message: { Text(casting?.errorMessage ?? "") }
            .navigationDestination(for: PlayerNavigation.Destination.self) { destination in
                playerDestination(destination)
            }
        }
        .accessibilityIdentifier("full-player")
        .onAppear { if sheet == nil { player.playerPresentationChanged(true) } }
        .onDisappear { if sheet == nil { player.playerPresentationChanged(false) } }
        .onChange(of: player.completedBookID) { _, id in
            if sheet == nil, id != nil { dismiss() }
        }
        .onChange(of: canDismiss, initial: true) { _, permitted in sheet?.atTop = permitted }
        .onChange(of: sheet?.phase.acceptsControls ?? true, initial: true) { _, enabled in
            if enabled && navigation.path.isEmpty { minimizeFocused = true }
        }
        .sheet(item: $panel) { route in panelContent(route) }
        .sheet(isPresented: $changingCover) { if let book, let store { CoverSelectionView(bookID: book.id, store: store) } }
        .fullScreenCover(item: $companionBook) { book in CompanionBookView(book: book) }
        .task(id: player.currentBookID) { introCount = player.currentBookID.map { preferences.integer(forKey: "chapters.intros." + $0) } ?? 0 }
        .task(id: [player.currentBookID ?? "", book?.author ?? "", book?.coverURL ?? "", localCoverID ?? ""].joined(separator: "|")) {
            // Standalone previews may have no root presenter.
            guard artwork == nil, let book else { return }
            let covers = userCovers, bookID = book.id
            player.updateNowPlayingMetadata(bookID: bookID, author: book.author, coverURL: book.coverURL,
                localCoverID: localCoverID, loadLocalCover: { await covers?.image(bookID: bookID) })
        }
    }

    private func minimize() {
        if let onClose { onClose() } else { dismiss() }
    }

    @ToolbarContentBuilder private var playerToolbar: some ToolbarContent {
        if widthClass == .compact {
            // Leave space for every output action while retaining the navigation title for VoiceOver.
            ToolbarItem(placement: .principal) {
                Color.clear.frame(width: 1, height: 1)
                    .accessibilityElement()
                    .accessibilityLabel("Now Playing")
                    .accessibilityAddTraits(.isHeader)
            }
        }
        ToolbarItem(placement: .cancellationAction) {
            Button("Minimize", systemImage: "chevron.down", action: minimize)
                .labelStyle(.iconOnly)
                .accessibilityIdentifier("player-collapse")
                .accessibilityFocused($minimizeFocused)
        }
        ToolbarItemGroup(placement: .primaryAction) {
            if casting != nil { CastButton().frame(width: 44, height: 44) }
            PlayerOutputRoutePicker().frame(width: 44, height: 44)
            if store != nil {
                Button("Bookmarks", systemImage: "bookmark") { navigation.path.append(.bookmarks) }
                    .labelStyle(.iconOnly)
            }
            Menu {
                Button("Title Details", systemImage: "info.circle") {
                    if let book { navigation.details(for: book.id) }
                }.disabled(book == nil)
                Button("Companion book", systemImage: "book") { companionBook = book }
                    .disabled(book == nil)
                    .accessibilityIdentifier("player-companion")
                Button("Listening history", systemImage: "clock.arrow.circlepath") {
                    navigation.path.append(.history)
                }.disabled(store == nil)
                Button("Player settings", systemImage: "gearshape") { panel = .settings }
            } label: {
                Label("More player options", systemImage: "ellipsis").labelStyle(.iconOnly)
            }
            .accessibilityIdentifier("player-overflow")
        }
    }

    @ViewBuilder private func playerDestination(_ destination: PlayerNavigation.Destination) -> some View {
        if let store {
            switch destination {
            case .details(let bookID):
                if let selected = store.books.first(where: { $0.id == bookID }) {
                    BookDetailView(book: selected, store: store, player: player,
                                   showPlayer: Binding(get: { false }, set: { if $0 { navigation.returnToPlayer() } }),
                                   catalog: catalog)
                        .environment(\.listenerOpenPlayer, { navigation.returnToPlayer() })
                        .environment(\.listenerOpenBook, { navigation.details(for: $0.id) })
                } else {
                    ContentUnavailableView("Book no longer in Library", systemImage: "books.vertical")
                }
            case .bookmarks: BookmarksView(player: player, store: store)
            case .history: ListeningHistoryView(player: player, store: store)
            }
        }
    }

    @ViewBuilder private func artworkAndMetadata(in viewport: CGSize) -> some View {
        VStack(spacing: 16) {
            cover(in: viewport)
                .contentShape(Rectangle())
                .accessibilityElement(children: .ignore)
                .accessibilityLabel("Current Book, \(player.title)")
                .accessibilityValue(player.coverProgress.map { "\(Int($0 * 100)) percent" } ?? "")
                .accessibilityHint(player.playbackRequested ? "Pauses playback." : "Starts playback.")
                .gesture(LongPressGesture(minimumDuration: 0.5).exclusively(before: TapGesture()).onEnded { result in
                    switch result {
                    case .first: if book != nil { changingCover = true }
                    case .second: player.togglePlayback()
                    }
                })
                .accessibilityAddTraits(.isButton)
                .accessibilityAction { player.togglePlayback() }
                .accessibilityAction(named: "Change cover art") { if book != nil { changingCover = true } }
            if player.isProviderStreaming {
                Text("Streaming from your server · EQ, pitch and channel balance are unavailable for this stream.").font(.footnote).foregroundStyle(palette.onSurfaceVariant)
                if player.streamingBuffering { ProgressView("Buffering…") }
            }
            if player.isCasting {
                Text("Casting · Keep Kvekk open for local audio. EQ, pitch and channel balance apply on this phone only.").font(.footnote).foregroundStyle(palette.onSurfaceVariant)
            }
            if !player.preferences.hideNowPlayingMetadata {
                VStack(spacing: 8) {
                    Text(player.title).font(.system(.title2, design: .serif, weight: .semibold)).multilineTextAlignment(.center).fixedSize(horizontal: false, vertical: true).accessibilityAddTraits(.isHeader)
                        .accessibilityIdentifier("player-display-title")
                    let author = book?.author.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
                    let hasAuthor = !author.isEmpty && author.localizedCaseInsensitiveCompare("Unknown author") != .orderedSame
                    Text(hasAuthor ? author : " ").font(.body).foregroundStyle(palette.onSurface)
                        .multilineTextAlignment(.center).fixedSize(horizontal: false, vertical: true)
                        .accessibilityHidden(!hasAuthor)
                }
            }
        }
    }

    @ViewBuilder private func cover(in viewport: CGSize) -> some View {
        if let artwork {
            let size = artwork.expandedSize(viewport: viewport, large: player.preferences.hideNowPlayingMetadata,
                                            accessibility: textSize.isAccessibilitySize)
            Color.clear.frame(width: size.width, height: size.height)
                .overlay {
                    if sheet?.phase.showFullCover ?? true {
                        PlayerCoverFace(artwork: artwork, title: player.title, size: size,
                                        expansion: 1, progress: player.coverProgress)
                    }
                }
                .onGeometryChange(for: CGRect.self) { geometry in
                    geometry.frame(in: .named(PlayerSheetController.coverSpace))
                } action: { frame in
                    if !frame.isEmpty { sheet?.fullCover = frame }
                }
        } else {
            PlayerCoverArtwork(title: player.title, url: book?.coverURL, bookID: book?.id,
                maximumHeight: textSize.isAccessibilitySize ? 180 : min(300, max(100, viewport.height * 0.35)),
                maximumWidth: min(320, max(0, viewport.width - 40)), progress: player.coverProgress) {}
        }
    }

    private func playbackControls(stacked: Bool) -> some View {
        VStack(spacing: 16) {
            if hasChapters || player.trackDurations.count > 1 {
                Button { panel = .chapters } label: {
                    HStack {
                        Label(hasChapters ? (displayedChapterTitle ?? "Chapters") : "File \(player.currentTrackIndex + 1) of \(player.trackDurations.count)", systemImage: "list.bullet")
                        Spacer(minLength: 8)
                        Image(systemName: "chevron.right").font(.caption.weight(.semibold)).foregroundStyle(palette.onSurfaceVariant).accessibilityHidden(true)
                    }.frame(maxWidth: .infinity, minHeight: 44, alignment: .leading).contentShape(Rectangle())
                }.buttonStyle(.borderless).accessibilityLabel(hasChapters ? "Chapters, \(displayedChapterTitle ?? "Choose chapter")" : "Choose File, File \(player.currentTrackIndex + 1) of \(player.trackDurations.count)")
            } else if player.chapterLoading {
                ProgressView("Looking for Chapters")
            }
            VStack(spacing: 8) {
                timeDisplays(stacked: stacked)
                PlayerSlider(value: Binding(get: { min(max(0, scrubPosition ?? scope.elapsed), max(0.001, scope.duration)) }, set: { scrubPosition = $0 }), in: 0...max(0.001, scope.duration), onEditingChanged: { editing in
                    isScrubbing = editing
                    if !editing, let value = scrubPosition { seekTimeline(to: value); scrubPosition = nil }
                }).modifier(SleepTimelineStyle(mark: sleepMark))
                    .disabled(scope.duration <= 0).accessibilityLabel(usesBookTimeline ? "Book Progress" : player.preferences.timeMode == "chapter" && hasChapters ? "Chapter Progress" : "File Progress")
                    .accessibilityValue("\(clockLabel(scrubPosition ?? scope.elapsed)) of \(clockLabel(scope.duration))")
                    .accessibilityIdentifier("playback-position")
                    .onChange(of: scrubPosition) { _, value in
                        if !isScrubbing, let value { seekTimeline(to: value); scrubPosition = nil }
                    }
            }
            transport(stacked: stacked)
            if stacked {
                VStack(spacing: 12) { tools }
            } else { HStack(spacing: 12) { tools } }
            if let error = player.errorMessage { Text(error).font(.body).foregroundStyle(palette.onSurfaceVariant).accessibilityLabel("Playback error. \(error)") }
        }
    }

    private func seekTimeline(to seconds: Double) {
        if usesBookTimeline { player.seekBook(to: seconds) }
        else { player.seek(to: scope.start + seconds) }
    }
    private func text(_ kind: PlayerTimeDisplay) -> String {
        let delta = scrubPosition.map { $0 - scope.elapsed } ?? 0
        let chapterElapsed = max(0, player.positionSeconds - (player.currentChapter?.startSeconds ?? 0) + delta)
        let chapterDuration = player.currentChapter?.durationSeconds ?? (player.durationSeconds > 0 ? player.durationSeconds : nil)
        return PlayerTimePresentation.text(kind, elapsed: chapterElapsed, duration: chapterDuration,
            bookElapsed: player.bookPositionSeconds.map { max(0, $0 + delta) }, bookDuration: player.bookDurationSeconds,
            rate: Double(player.effectiveRate), listeningTime: player.preferences.adjustTimeForRate)
    }
    @ViewBuilder private func timeDisplays(stacked: Bool) -> some View {
        if stacked {
            VStack(alignment: .leading, spacing: 8) {
                timeRow(player.preferences.leftTime)
                timeRow(player.preferences.middleTime)
                timeRow(player.preferences.rightTime)
                Button("Time Display", systemImage: "clock") { panel = .times }.frame(minHeight: 44)
            }.frame(maxWidth: .infinity, alignment: .leading)
        } else {
            HStack {
                Text(text(player.preferences.leftTime)).frame(maxWidth: .infinity, alignment: .leading)
                Text(text(player.preferences.middleTime)).frame(maxWidth: .infinity)
                Text(text(player.preferences.rightTime)).frame(maxWidth: .infinity, alignment: .trailing)
            }.font(.caption).accessibilityElement(children: .ignore)
                .accessibilityLabel("Playback times").accessibilityValue([player.preferences.leftTime, player.preferences.middleTime, player.preferences.rightTime].filter { $0 != .hidden }.map { "\($0.label), \(text($0))" }.joined(separator: ". "))
                .accessibilityAction(named: "Configure Time Display") { panel = .times }
        }
    }
    @ViewBuilder private func timeRow(_ kind: PlayerTimeDisplay) -> some View {
        if kind != .hidden { VStack(alignment: .leading, spacing: 2) { Text(kind.label).font(.caption).foregroundStyle(palette.onSurfaceVariant); Text(text(kind)).font(.body).monospacedDigit() }.accessibilityElement(children: .combine) }
    }
    @ViewBuilder private var tools: some View {
        tool("Speed", accessibilityTitle: "Playback Speed", value: PlayerTimePresentation.speedLabel(Double(player.effectiveRate)), symbol: "speedometer", route: .speed)
        let timer = player.sleepRemainingSeconds.map { clockLabel(Double($0)) }
        tool(timer ?? "Sleep", accessibilityTitle: "Sleep Timer", value: timer ?? "Off", symbol: timer == nil ? "moon" : "moon.fill", route: .sleep)
        tool("Equalizer", value: player.eqEnabled ? "On" : "Off", symbol: "slider.horizontal.3", route: .equalizer)
    }
    private func tool(_ title: String, accessibilityTitle: String? = nil, value: String, symbol: String, route: PlayerPanelRoute) -> some View {
        Button { panel = route } label: {
            VStack(spacing: 6) {
                Image(systemName: symbol).font(.body).accessibilityHidden(true)
                Text(title).font(.subheadline).fixedSize(horizontal: false, vertical: true)
            }.frame(maxWidth: .infinity, minHeight: 44).contentShape(Rectangle())
        }.buttonStyle(.borderless).accessibilityLabel(accessibilityTitle ?? title).accessibilityValue(value)
    }
    @ViewBuilder private func transport(stacked: Bool) -> some View {
        VStack(spacing: 12) {
            HStack(spacing: stacked ? 12 : 0) {
                if !stacked { previous }
                Spacer(minLength: 0)
                PlayerIntervalButton(seconds: player.preferences.backwardSeconds, back: true) { player.skip(seconds: -Double(player.preferences.backwardSeconds)) }
                Spacer(minLength: 0)
                Button(player.playbackRequested ? "Pause" : "Play", systemImage: player.playbackRequested ? "pause.fill" : "play.fill") { player.togglePlayback() }
                    .labelStyle(.iconOnly).font(.largeTitle).padding(8).listenerProminent().buttonBorderShape(.circle).controlSize(.large)
                    .accessibilityIdentifier("player-toggle")
                Spacer(minLength: 0)
                PlayerIntervalButton(seconds: player.preferences.forwardSeconds, back: false) { player.skip(seconds: Double(player.preferences.forwardSeconds)) }
                Spacer(minLength: 0)
                if !stacked { next }
            }
            if stacked { HStack { previous; Spacer(); next } }
        }
    }
    @ViewBuilder private var previous: some View {
        if hasChapters || player.trackDurations.count > 1 {
            PlayerIconButton(symbol: "backward.end.fill", label: hasChapters ? "Previous Chapter" : "Previous File", size: 44) {
                if hasChapters { player.previousChapter() } else { player.seek(trackIndex: max(0, player.currentTrackIndex - 1), positionSeconds: 0, action: "chapter") }
            }.disabled(hasChapters
                ? (player.currentChapterIndex ?? 0) == 0 && player.positionSeconds - (player.currentChapter?.startSeconds ?? 0) < 3
                : player.currentTrackIndex == 0 && player.positionSeconds < 3)
        }
    }
    @ViewBuilder private var next: some View {
        if hasChapters || player.trackDurations.count > 1 {
            PlayerIconButton(symbol: "forward.end.fill", label: hasChapters ? "Next Chapter" : "Next File", size: 44) {
                if hasChapters { player.nextChapter() } else { player.seek(trackIndex: min(player.trackDurations.count - 1, player.currentTrackIndex + 1), positionSeconds: 0, action: "chapter") }
            }.disabled(hasChapters ? (player.currentChapterIndex ?? 0) + 1 >= player.chapters.count : player.currentTrackIndex + 1 >= player.trackDurations.count)
        }
    }
    private var chaptersList: some View {
        ScrollViewReader { proxy in
            List {
                if hasChapters {
                    Section {
                        DisclosureGroup("Chapter numbering") {
                            Text("Number Chapter 1 after these entries. Zero keeps the book’s own numbering.").font(.caption).foregroundStyle(palette.onSurfaceVariant)
                            Stepper(value: Binding(get: { numbering.introCount }, set: { value in
                                introCount = value
                                if let id = player.currentBookID { preferences.set(value, forKey: "chapters.intros." + id) }
                            }), in: 0...max(0, player.chapters.count - 1)) {
                                Text("Intro chapters: \(numbering.introCount)").foregroundStyle(palette.onSurface)
                            }
                            .tint(nil as Color?)
                            .foregroundStyle(.primary, .secondary)
                        }
                    }.listRowBackground(palette.surface)
                    ForEach(Array(player.chapters.enumerated()), id: \.element.id) { index, chapter in
                        Button { player.selectChapter(index); panel = nil } label: {
                            HStack(spacing: 12) {
                                Text(numbering.gutter(index: index, count: player.chapters.count)).monospacedDigit().foregroundStyle(palette.onSurfaceVariant).frame(minWidth: 24)
                                VStack(alignment: .leading, spacing: 4) {
                                    Text(numbering.title(original: player.chapterTitles[index], index: index, count: player.chapters.count)).font(.body).foregroundStyle(palette.onSurface)
                                    Text(clockLabel(chapter.durationSeconds)).font(.caption).foregroundStyle(palette.onSurfaceVariant)
                                }
                                Spacer()
                                if index == player.currentChapterIndex { Image(systemName: "speaker.wave.2.fill").foregroundStyle(palette.primary) }
                            }.frame(minHeight: 44)
                        }.listRowBackground(palette.surface).id(index).accessibilityValue(index == player.currentChapterIndex ? "Current Chapter" : "")
                    }
                } else {
                    ForEach(player.trackDurations.indices, id: \.self) { index in
                        let title = book.flatMap { $0.tracks.indices.contains(index) ? $0.tracks[index].title : nil } ?? "File \(index + 1)"
                        Button { player.seek(trackIndex: index, positionSeconds: 0, action: "chapter"); panel = nil } label: {
                            VStack(alignment: .leading, spacing: 4) {
                                Text(title).font(.body).foregroundStyle(palette.onSurface)
                                Text(clockLabel(player.trackDurations[index])).font(.caption).foregroundStyle(palette.onSurfaceVariant)
                            }.frame(minHeight: 44)
                        }.listRowBackground(palette.surface).id(index).accessibilityValue(index == player.currentTrackIndex ? "Current File" : "")
                    }
                }
            }.listenerPage().onAppear { proxy.scrollTo(hasChapters ? player.currentChapterIndex ?? 0 : player.currentTrackIndex, anchor: .center) }
        }.navigationTitle(hasChapters ? "Chapters" : "Files")
    }
    @ViewBuilder private func panelContent(_ route: PlayerPanelRoute) -> some View {
        switch route {
        case .speed: PlaybackSpeedPanel(player: player, onClose: { panel = nil }, onSleep: { panel = .sleep })
        case .sleep: SleepTimerPanel(player: player, onClose: { panel = nil })
        case .equalizer: EqualizerPanel(player: player, onClose: { panel = nil })
        case .settings: PlayerPreferencesPanel(player: player, onClose: { panel = nil }, onTimeDisplay: { panel = .times })
        case .chapters:
            NavigationStack {
                chaptersList.navigationBarTitleDisplayMode(.inline)
                    .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { panel = nil } } }
            }
            .tint(palette.primary)
            .presentationBackground(palette.background)
            .presentationDetents([.fraction(0.8)]).presentationDragIndicator(.visible).presentationContentInteraction(.scrolls)
        case .times: PlayerTimesPanel(player: player, onClose: { panel = nil })
        }
    }
}
