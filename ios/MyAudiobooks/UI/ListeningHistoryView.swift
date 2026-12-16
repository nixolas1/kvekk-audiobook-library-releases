import SwiftUI

/// The Player follows its selection. Profile pins the recording chosen in the insights sheet.
struct ListeningHistoryView: View {
    let player: PlaybackService
    let store: LibraryStore
    var bookID: String? = nil
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.listenerPalette) private var palette
    @State private var visible = false
    @State private var journal: Journal?
    @State private var current: PlaybackLocation?
    @State private var today = ListeningDay(Date())

    private struct JournalKey: Equatable {
        let bookID: String
        let revision: UInt64
        let active: Bool
        let streaming: Bool
    }
    private struct Journal {
        let key: JournalKey
        let title: String
        let sessions: [PlaybackHistorySession]
        let durations: [Double]
        var linked: Set<Int>
    }

    private var key: JournalKey? {
        guard visible, scenePhase == .active, let id = bookID ?? player.currentBookID else { return nil }
        let active = player.currentBookID == id
        return JournalKey(bookID: id, revision: store.stateRevision, active: active,
                          streaming: active && player.isProviderStreaming)
    }

    var body: some View {
        List {
            if let journal, journal.key.bookID == (bookID ?? player.currentBookID) {
                if journal.sessions.isEmpty {
                    Text("Your next play, pause or seek will appear here.").foregroundStyle(palette.onSurfaceVariant).listRowBackground(palette.surface)
                } else {
                    if !journal.key.active {
                        Text("Open this book in the player to return to an event.").font(.subheadline).foregroundStyle(palette.onSurfaceVariant).listRowBackground(palette.surface)
                    }
                    let chapters = journal.key.active && !player.chapterLoading ? player.chapters : []
                    ForEach(journal.sessions) { session in
                        Section {
                            ForEach(session.events) { event in
                                HistoryEntry(event: event, current: journal.key.active ? current : nil, chapters: chapters,
                                             durations: journal.durations, linked: journal.linked) { target in
                                    returnTo(target, in: journal)
                                }
                                .listRowBackground(palette.surface)
                                .listRowSeparator(.hidden)
                            }
                        } header: {
                            HStack {
                                Text(PlaybackHistoryPresentation.heading(start: session.start, today: today))
                                    .font(.subheadline.weight(.semibold)).foregroundStyle(palette.onSurface)
                                Spacer()
                                if session.id == journal.sessions.first?.id {
                                    Text("Latest").font(.caption.weight(.medium)).foregroundStyle(palette.primary)
                                }
                            }
                            .textCase(nil).accessibilityElement(children: .combine).accessibilityAddTraits(.isHeader)
                        }
                    }
                }
            } else if bookID == nil && player.currentBookID == nil {
                Text("No book selected.").foregroundStyle(palette.onSurfaceVariant).listRowBackground(palette.surface)
            } else { ProgressView("Loading player events…").listRowBackground(palette.surface) }
        }
        .listStyle(.insetGrouped)
        .listenerPage()
        .navigationTitle(bookID == nil ? "Listening History" : (journal?.title ?? "Player Events"))
        .navigationBarTitleDisplayMode(.inline)
        .onAppear { visible = true }
        .onDisappear { visible = false }
        .onReceive(NotificationCenter.default.publisher(for: UIApplication.significantTimeChangeNotification)) { _ in
            if visible && scenePhase == .active { today = ListeningDay(Date()) }
        }
        .task(id: key) {
            guard let key else { return }
            today = ListeningDay(Date())
            let book = store.books.first { $0.id == key.bookID }
            let events = store.history(for: key.bookID)
            let durations = key.active ? player.trackDurations : book?.tracks.map(\.duration) ?? []
            let linked: Set<Int>
            if key.streaming { linked = Set(durations.indices) }
            else if let book {
                let urls = store.urls(for: book)
                let targets = Set(events.map { PlaybackHistoryPresentation.returnTarget($0).trackIndex })
                let matches = !key.active || player.matchesLocalAudio(bookID: key.bookID, files: urls)
                linked = matches && urls.count == book.tracks.count
                    ? Set(targets.filter { urls.indices.contains($0) && Self.readable(urls[$0]) }) : []
            } else { linked = [] }
            if journal?.key.bookID != key.bookID || !key.active { current = nil }
            journal = Journal(key: key, title: book?.title ?? "Player Events",
                              sessions: PlaybackHistoryPresentation.sessions(events), durations: durations, linked: linked)
        }
        .background {
            if let key, key.active, let journal, journal.key == key {
                HistoryPositionReader(player: player, actionID: journal.sessions.first?.events.first?.id, current: $current)
                    .id(key.bookID)
            }
        }
    }

    private static func readable(_ url: URL) -> Bool {
        guard let resource = try? url.resourceValues(forKeys: [.isRegularFileKey, .fileSizeKey]) else { return false }
        return resource.isRegularFile == true && (resource.fileSize ?? 0) > 0 && FileManager.default.isReadableFile(atPath: url.path)
    }

    private func returnTo(_ target: PlaybackLocation, in snapshot: Journal) {
        guard key == snapshot.key, snapshot.key.active, player.currentBookID == snapshot.key.bookID,
              PlaybackHistoryPresentation.canReturn(to: target, durations: player.trackDurations, linkedTracks: snapshot.linked),
              let book = store.books.first(where: { $0.id == snapshot.key.bookID }) else { return }
        if !player.isProviderStreaming {
            let urls = store.urls(for: book)
            guard player.matchesLocalAudio(bookID: snapshot.key.bookID, files: urls), urls.count == book.tracks.count,
                  urls.indices.contains(target.trackIndex), Self.readable(urls[target.trackIndex]) else {
                journal?.linked.remove(target.trackIndex)
                return
            }
        }
        player.returnTo(target)
    }
}

/// Exists only for the visible foreground journal of the active book. Only this small
/// observer sees a renderer tick while waiting for the first fresh position after resume.
private struct HistoryPositionReader: View {
    let player: PlaybackService
    let actionID: String?
    @Binding var current: PlaybackLocation?
    @State private var awaitingFreshPosition = false

    private struct Key: Equatable {
        let playing: Bool
        let track: Int
        let actionID: String?
        let pausedPosition: Double?
    }

    private var position: PlaybackLocation {
        PlaybackLocation(trackIndex: player.currentTrackIndex, positionSeconds: player.positionSeconds,
                         chapterTitle: player.currentChapter?.title ?? "")
    }

    var body: some View {
        let playing = player.isPlaying
        let key = Key(playing: playing, track: player.currentTrackIndex, actionID: actionID,
                      pausedPosition: playing ? nil : player.positionSeconds)
        Color.clear
            .accessibilityHidden(true)
            .allowsHitTesting(false)
            .onChange(of: awaitingFreshPosition && playing ? player.positionSeconds : nil) { _, next in
                guard let next, next != current?.positionSeconds else { return }
                current = position
                awaitingFreshPosition = false
            }
            .task(id: key) {
                current = position
                awaitingFreshPosition = playing
                guard playing else { return }
                while !Task.isCancelled {
                    do { try await Task.sleep(for: .seconds(10)) } catch { return }
                    guard !Task.isCancelled else { return }
                    current = position
                }
            }
    }
}

private struct HistoryEntry: View {
    let event: PlaybackHistoryEvent
    let current: PlaybackLocation?
    let chapters: [PlaybackChapter]
    let durations: [Double]
    let linked: Set<Int>
    let onReturn: (PlaybackLocation) -> Void
    @Environment(\.listenerPalette) private var palette
    @Environment(\.dynamicTypeSize) private var textSize

    private var clock: String {
        let zone = event.recordingZone(fallback: .current)
        return event.occurredAt.formatted(Date.FormatStyle(date: .omitted, time: .shortened, timeZone: zone))
    }

    private var symbol: String {
        switch event.kind {
        case "play", "started", "resume": "play.fill"
        case "pause": "pause.fill"
        case "sleep_start", "sleep_stop", "sleep_snooze": "moon.zzz"
        case "bookmark": "bookmark.fill"
        case "complete": "checkmark.circle.fill"
        case "chapter": "book"
        case "resume_rewind", "skip_back": "gobackward"
        case "skip_forward": "goforward"
        case "history_return": "clock.arrow.circlepath"
        default: "arrow.left.arrow.right"
        }
    }

    var body: some View {
        HStack(alignment: .firstTextBaseline, spacing: 8) {
            if !textSize.isAccessibilitySize {
                Text(clock).font(.caption).monospacedDigit().foregroundStyle(palette.onSurfaceVariant)
                    .frame(width: 70, alignment: .leading)
                Image(systemName: symbol).font(.subheadline).frame(width: 20)
                    .foregroundStyle(palette.primary).accessibilityHidden(true)
            }
            VStack(alignment: .leading, spacing: 6) {
                if textSize.isAccessibilitySize { Text(clock).font(.caption).foregroundStyle(palette.onSurfaceVariant) }
                Text(PlaybackHistoryPresentation.title(event.kind)).font(.subheadline.weight(.semibold))
                positions.font(.footnote).foregroundStyle(palette.onSurfaceVariant)
                if let current { returnButton(current) }
            }.frame(maxWidth: .infinity, alignment: .leading)
        }
        .padding(.vertical, 4)
        .accessibilityElement(children: .contain)
    }

    @ViewBuilder private var positions: some View {
        let after = PlaybackHistoryPresentation.positionLabel(event.location, chapters: chapters)
        if let before = event.before, event.kind != "sleep_stop",
           before.trackIndex != event.location.trackIndex || abs(before.positionSeconds - event.location.positionSeconds) >= 0.001 {
            Text(PlaybackHistoryPresentation.positionLabel(before, chapters: chapters))
            Label(after, systemImage: "arrow.right").accessibilityLabel("To \(after)")
            if let delta = PlaybackHistoryPresentation.delta(from: before, to: event.location, durations: durations), delta != 0 {
                Text("\(delta < 0 ? "−" : "+")\(PlaybackHistoryPresentation.exactDuration(abs(delta)))")
                    .foregroundStyle(palette.primary)
            }
        } else {
            Text(after)
            if event.kind == "sleep_stop", let start = event.before {
                Text("Timer started at \(PlaybackHistoryPresentation.positionLabel(start, chapters: chapters))")
            }
        }
    }

    @ViewBuilder private func returnButton(_ current: PlaybackLocation) -> some View {
        let target = PlaybackHistoryPresentation.returnTarget(event)
        let valid = PlaybackHistoryPresentation.canReturn(to: target, durations: durations, linkedTracks: linked)
        let here = target.trackIndex == current.trackIndex && abs(target.positionSeconds - current.positionSeconds) < 0.001
        let timerStart = event.kind == "sleep_stop" && event.before != nil
        let label = timerStart ? "Back to timer start" : PlaybackHistoryPresentation.returnLabel(target: target, current: current, chapters: chapters)
        if valid {
            Button { onReturn(target) } label: {
                Label(here ? "Here" : label, systemImage: here ? "checkmark" : "arrow.uturn.backward")
                    .font(.subheadline.weight(.medium)).frame(minHeight: 32)
            }
            .buttonStyle(.bordered).disabled(here)
            .accessibilityLabel(here ? "Current listening position" : "\(timerStart ? "Return to timer start" : "Return to") \(PlaybackHistoryPresentation.positionLabel(target, chapters: chapters))")
        } else {
            Text(linked.contains(target.trackIndex) ? "This position is no longer available." : "This audio file is no longer linked.")
                .font(.footnote).foregroundStyle(.secondary)
        }
    }
}
