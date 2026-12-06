import SwiftUI

struct ListeningHistoryView: View {
    @Bindable var player: PlaybackService
    @Bindable var store: LibraryStore
    @Environment(\.dismiss) private var dismiss
    @Environment(\.listenerPalette) private var palette
    @Environment(\.dynamicTypeSize) private var textSize
    @State private var rows: [ListeningHistoryRow] = []
    private var snapshotKey: String { "\(player.currentBookID ?? ""):\(store.stateRevision)" }
    var body: some View {
        ScrollView {
          LazyVStack(alignment: .leading, spacing: 16) {
            if rows.isEmpty { Text("No listening history yet").font(ListenerTypography.sans(14)).foregroundStyle(palette.onSurfaceVariant).padding(.vertical, 20) }
            ForEach(rows) { row in
                let event = row.event
                if row.startsDay {
                    Text(event.occurredAt.formatted(date: .abbreviated, time: .omitted)).font(.headline).accessibilityAddTraits(.isHeader).padding(.leading, 40).padding(.top, 8)
                }
                HStack(alignment: .top, spacing: 12) {
                    if !textSize.isAccessibilitySize { VStack(spacing: 0) {
                        Image(systemName: symbol(event.kind)).font(.body).frame(width: 28, height: 28).accessibilityHidden(true)
                        Rectangle().fill(palette.outlineVariant).frame(width: 1).frame(maxHeight: .infinity)
                    }.frame(width: 28) }
                    VStack(alignment: .leading, spacing: 8) {
                        VStack(alignment: .leading, spacing: 8) {
                            Text(PlaybackHistoryPresentation.title(event.kind)).font(ListenerTypography.sans(14, weight: .medium))
                            if row.latest { Text("Latest").font(ListenerTypography.sans(11)).padding(.horizontal, 8).padding(.vertical, 3).background(palette.primaryContainer, in: Capsule()) }
                                Text(event.occurredAt, style: .time).font(ListenerTypography.sans(12)).foregroundStyle(palette.onSurfaceVariant)
                        }
                        if let before = event.before, before.chapterTitle != event.location.chapterTitle, !event.location.chapterTitle.isEmpty {
                            Text("\(before.chapterTitle) → \(event.location.chapterTitle)").font(ListenerTypography.sans(12)).foregroundStyle(palette.onSurfaceVariant)
                        }
                        VStack(alignment: .leading, spacing: 8) {
                            Text(event.before.map { "\(clockLabel($0.positionSeconds)) → \(clockLabel(event.location.positionSeconds))" } ?? clockLabel(event.location.positionSeconds)).font(ListenerTypography.sans(14))
                            if let before = event.before, let delta = PlaybackHistoryPresentation.delta(from: before, to: event.location, durations: player.trackDurations) {
                                Text("\(delta >= 0 ? "+" : "−")\(clockLabel(abs(delta)))").font(ListenerTypography.sans(12)).padding(.horizontal, 8).padding(.vertical, 3).background(palette.surfaceContainerHigh, in: Capsule())
                            }
                        }
                        let target = PlaybackHistoryPresentation.returnTarget(event)
                        let here = target.trackIndex == player.currentTrackIndex && abs(target.positionSeconds - player.positionSeconds) < 0.1
                        Button(here ? "Here" : PlaybackHistoryPresentation.returnLabel(target: target, current: PlaybackLocation(trackIndex: player.currentTrackIndex, positionSeconds: player.positionSeconds, chapterTitle: player.currentChapter?.title ?? ""))) { player.returnTo(target) }
                            .buttonStyle(.bordered).disabled(here)
                            .accessibilityLabel(here ? "Current Listening Position" : "Return to \(target.chapterTitle.isEmpty ? "File \(target.trackIndex + 1)" : target.chapterTitle), \(clockLabel(target.positionSeconds))")
                    }.frame(maxWidth: .infinity, alignment: .leading).padding(.bottom, 12)
                }.fixedSize(horizontal: false, vertical: true)
            }
          }.padding(20).frame(maxWidth: 680, alignment: .leading).frame(maxWidth: .infinity)
        }.navigationTitle("Listening History")
          .task(id: snapshotKey) { rows = PlaybackHistoryPresentation.rows(player.currentBookID.map { store.history(for: $0) } ?? []) }
    }
    private func symbol(_ kind: String) -> String {
        switch kind { case "play": "play.fill"; case "pause", "sleep_stop": "pause.fill"; case "bookmark": "bookmark"; case "complete": "checkmark"; default: "arrow.left.arrow.right" }
    }
}
