import SwiftUI

private enum PlayerPanelRoute: String, Identifiable {
    case speed, sleep, sleepMode, equalizer, settings, times, chapters
    var id: String { rawValue }
}
private enum PlayerDestination: Hashable { case chapters, bookmarks, history }
struct PlayerView: View {
    @Bindable var player: PlaybackService
    var store: LibraryStore? = nil
    var onClose: (() -> Void)? = nil
    @Environment(\.castController) private var casting
    @Environment(\.dismiss) private var dismiss
    @Environment(\.listenerPalette) private var palette
    @Environment(\.dynamicTypeSize) private var textSize
    @State private var panel: PlayerPanelRoute?
    @State private var scrubPosition: Double?
    @State private var isScrubbing = false
    @State private var changingCover = false
    @State private var introCount = 0
    @Environment(\.listenerPreferences) private var preferences
    private var numbering: ChapterNumbering { ChapterNumbering(introCount: introCount).bounded(count: player.chapters.count) }
    private var displayedChapterTitle: String? {
        guard let index = player.currentChapterIndex, player.chapters.indices.contains(index) else { return nil }
        return numbering.title(original: player.chapters[index].title, index: index, count: player.chapters.count)
    }
    @Environment(\.userCovers) private var userCovers
    private var localCoverID: String? { book.flatMap { userCovers?.coverURL(bookID: $0.id)?.lastPathComponent } }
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
    private var wholeProgress: Double? {
        guard let position = player.bookPositionSeconds, let duration = player.bookDurationSeconds, duration > 0 else { return nil }
        return min(1, max(0, position / duration))
    }
    var body: some View {
        NavigationStack {
            GeometryReader { viewport in
                let stacked = textSize.isAccessibilitySize || viewport.size.width < 360
                ScrollView {
                    VStack(spacing: 24) {
                        PlayerCoverArtwork(title: player.title, url: book?.coverURL, bookID: book?.id,
                            maximumHeight: textSize.isAccessibilitySize ? 180 : min(300, max(100, viewport.size.height * 0.35)),
                            maximumWidth: min(320, max(0, viewport.size.width - 40)), progress: wholeProgress) {}
                            .accessibilityLabel("Current Book, \(player.title)")
                            .gesture(LongPressGesture(minimumDuration: 0.5).exclusively(before: TapGesture()).onEnded { result in
                                switch result {
                                case .first: if book != nil { changingCover = true }
                                case .second: player.isPlaying ? player.pause() : player.play()
                                }
                            })
                            .accessibilityAddTraits(.isButton)
                            .accessibilityAction { player.isPlaying ? player.pause() : player.play() }
                            .accessibilityAction(named: "Change cover art") { if book != nil { changingCover = true } }
                        if player.isProviderStreaming {
                            Text("Streaming from your server · EQ, pitch and channel balance are unavailable for this stream.").font(.footnote).foregroundStyle(.secondary)
                            if player.streamingBuffering { ProgressView("Buffering…") }
                        }
                        if player.isCasting {
                            Text("Casting · Keep Kvekk open for local audio. EQ, pitch and channel balance apply on this phone only.").font(.footnote).foregroundStyle(.secondary)
                        }
                        if !player.preferences.hideNowPlayingMetadata {
                            VStack(spacing: 8) {
                                Text(player.title).font(.title2.weight(.semibold)).multilineTextAlignment(.center).fixedSize(horizontal: false, vertical: true).accessibilityAddTraits(.isHeader)
                                Text(book?.author ?? "Unknown author").font(.body).foregroundStyle(.secondary).multilineTextAlignment(.center).fixedSize(horizontal: false, vertical: true)
                            }
                        }
                        if hasChapters || player.trackDurations.count > 1 {
                            Button { panel = .chapters } label: {
                                HStack {
                                    Label(hasChapters ? (displayedChapterTitle ?? "Chapters") : "File \(player.currentTrackIndex + 1) of \(player.trackDurations.count)", systemImage: "list.bullet")
                                    Spacer(minLength: 8)
                                    Image(systemName: "chevron.right").font(.caption.weight(.semibold)).foregroundStyle(.secondary).accessibilityHidden(true)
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
                            }).disabled(scope.duration <= 0).accessibilityLabel(usesBookTimeline ? "Book Progress" : player.preferences.timeMode == "chapter" && hasChapters ? "Chapter Progress" : "File Progress")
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
                        if let error = player.errorMessage { Text(error).font(.body).foregroundStyle(.secondary).accessibilityLabel("Playback error. \(error)") }
                    }.frame(maxWidth: 640).padding(.horizontal, viewport.size.width < 360 ? 16 : 24).padding(.vertical, 20).frame(maxWidth: .infinity)
                }.listeningTerminalAnnouncement(ListeningTerminalEvent(operation: player.currentBookID ?? "player", message: player.errorMessage.map { _ in "Playback couldn’t continue. Review the error in Now Playing." }), enabled: panel == nil)
            }.background(Color(uiColor: .systemBackground)).navigationTitle("Now Playing").navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) { Button("Minimize", systemImage: "chevron.down") { if let onClose { onClose() } else { dismiss() } }.labelStyle(.iconOnly) }
                    ToolbarItemGroup(placement: .primaryAction) {
                        if casting != nil { CastButton().frame(width: 44, height: 44) }
                        PlayerOutputRoutePicker().frame(width: 44, height: 44)
                        if store != nil {
                            NavigationLink(value: PlayerDestination.history) { Label("Listening History", systemImage: "clock.arrow.circlepath") }
                            NavigationLink(value: PlayerDestination.bookmarks) { Label("Bookmarks", systemImage: "bookmark") }
                        }
                        Button("Player Settings", systemImage: "gearshape") { panel = .settings }
                    }
                }
                .alert("Cast Couldn’t Continue", isPresented: Binding(get: { casting?.errorMessage != nil && panel == nil && !changingCover }, set: { if !$0 { casting?.clearError() } })) {
                    Button("OK") { casting?.clearError() }
                } message: { Text(casting?.errorMessage ?? "") }
                .navigationDestination(for: PlayerDestination.self) { destination in
                    switch destination {
                    case .chapters: chaptersList
                    case .bookmarks: if let store { BookmarksView(player: player, store: store) }
                    case .history: if let store { ListeningHistoryView(player: player, store: store) }
                    }
                }
        }.accessibilityIdentifier("full-player")
            .sheet(item: $panel) { route in panelContent(route) }
            .sheet(isPresented: $changingCover) { if let book, let store { CoverSelectionView(bookID: book.id, store: store) } }
            .task(id: player.currentBookID) { introCount = player.currentBookID.map { preferences.integer(forKey: "chapters.intros." + $0) } ?? 0 }
            .task(id: [player.currentBookID ?? "", book?.author ?? "", book?.coverURL ?? "", localCoverID ?? ""].joined(separator: "|")) { if let book { let covers = userCovers, bookID = book.id
                player.updateNowPlayingMetadata(bookID: bookID, author: book.author, coverURL: book.coverURL,
                    localCoverID: localCoverID, loadLocalCover: { await covers?.image(bookID: bookID) }) } }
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
        if kind != .hidden { VStack(alignment: .leading, spacing: 2) { Text(kind.label).font(.caption).foregroundStyle(.secondary); Text(text(kind)).font(.body).monospacedDigit() }.accessibilityElement(children: .combine) }
    }
    @ViewBuilder private var tools: some View {
        tool("Speed", accessibilityTitle: "Playback Speed", value: PlayerTimePresentation.speedLabel(Double(player.effectiveRate)), symbol: "speedometer", route: .speed)
        tool("Sleep", accessibilityTitle: "Sleep Timer", value: player.sleepRemainingSeconds.map { clockLabel(Double($0)) } ?? "Off", symbol: "moon", route: .sleep)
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
                Button(player.isPlaying ? "Pause" : "Play", systemImage: player.isPlaying ? "pause.fill" : "play.fill") { player.isPlaying ? player.pause() : player.play() }
                    .labelStyle(.iconOnly).font(.largeTitle).padding(8).buttonStyle(.borderedProminent).buttonBorderShape(.circle).controlSize(.large).tint(palette.primary).foregroundStyle(palette.onPrimary)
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
            }.disabled(hasChapters && (player.currentChapterIndex ?? 0) == 0 && scope.elapsed < 3)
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
                            Text("Number Chapter 1 after these entries. Zero keeps the original titles.").font(.caption).foregroundStyle(.secondary)
                            Stepper("Intro chapters: \(numbering.introCount)", value: Binding(get: { numbering.introCount }, set: { value in
                                introCount = value
                                if let id = player.currentBookID { preferences.set(value, forKey: "chapters.intros." + id) }
                            }), in: 0...max(0, player.chapters.count - 1))
                        }
                    }
                    ForEach(Array(player.chapters.enumerated()), id: \.element.id) { index, chapter in
                        Button { player.selectChapter(index); panel = nil } label: {
                            HStack(spacing: 12) {
                                Text(numbering.gutter(index: index, count: player.chapters.count)).monospacedDigit().foregroundStyle(.secondary).frame(minWidth: 24)
                                VStack(alignment: .leading, spacing: 4) {
                                    Text(numbering.title(original: chapter.title, index: index, count: player.chapters.count)).font(.body)
                                    Text(clockLabel(chapter.durationSeconds)).font(.caption).foregroundStyle(.secondary)
                                }
                                Spacer()
                                if index == player.currentChapterIndex { Image(systemName: "speaker.wave.2.fill") }
                            }.frame(minHeight: 44)
                        }.id(index).accessibilityValue(index == player.currentChapterIndex ? "Current Chapter" : "")
                    }
                } else {
                    ForEach(player.trackDurations.indices, id: \.self) { index in
                        let title = book.flatMap { $0.tracks.indices.contains(index) ? $0.tracks[index].title : nil } ?? "File \(index + 1)"
                        Button { player.seek(trackIndex: index, positionSeconds: 0, action: "chapter"); panel = nil } label: {
                            VStack(alignment: .leading, spacing: 4) {
                                Text(title).font(.body)
                                Text(clockLabel(player.trackDurations[index])).font(.caption).foregroundStyle(.secondary)
                            }.frame(minHeight: 44)
                        }.id(index).accessibilityValue(index == player.currentTrackIndex ? "Current File" : "")
                    }
                }
            }.onAppear { proxy.scrollTo(hasChapters ? player.currentChapterIndex ?? 0 : player.currentTrackIndex, anchor: .center) }
        }.navigationTitle(hasChapters ? "Chapters" : "Files")
    }
    @ViewBuilder private func panelContent(_ route: PlayerPanelRoute) -> some View {
        switch route {
        case .speed: PlaybackSpeedPanel(player: player, onClose: { panel = nil }, onSleep: { panel = .sleep })
        case .sleep: SleepTimerPanel(player: player, onClose: { panel = nil }, onMode: { panel = .sleepMode })
        case .sleepMode: SleepModePanel(player: player, onClose: { panel = nil })
        case .equalizer: EqualizerPanel(player: player, onClose: { panel = nil })
        case .settings: PlayerPreferencesPanel(player: player, onClose: { panel = nil }, onTimeDisplay: { panel = .times })
        case .chapters:
            NavigationStack {
                chaptersList.navigationBarTitleDisplayMode(.inline)
                    .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { panel = nil } } }
            }.presentationDetents([.fraction(0.8)]).presentationDragIndicator(.visible).presentationContentInteraction(.scrolls)
        case .times: PlayerTimesPanel(player: player, onClose: { panel = nil })
        }
    }
}
