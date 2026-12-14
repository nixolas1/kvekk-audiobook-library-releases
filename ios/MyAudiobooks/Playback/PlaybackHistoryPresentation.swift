import Foundation

extension PlaybackLocation {
    var fileLabel: String {
        guard trackIndex >= 0, trackIndex < Int.max else { return "Unknown file" }
        return "File \(trackIndex + 1)"
    }
}

enum PlaybackHistoryPresentation {
    static func returnTarget(_ event: PlaybackHistoryEvent) -> PlaybackLocation { event.before ?? event.location }
    static func delta(from: PlaybackLocation, to: PlaybackLocation, durations: [Double]) -> Double? {
        if from.trackIndex == to.trackIndex { return to.positionSeconds - from.positionSeconds }
        guard let start = PlaybackTimeline.absolute(track: from.trackIndex, seconds: from.positionSeconds, durations: durations),
              let end = PlaybackTimeline.absolute(track: to.trackIndex, seconds: to.positionSeconds, durations: durations) else { return nil }
        return end - start
    }
    static func returnLabel(target: PlaybackLocation, current: PlaybackLocation) -> String {
        if target.trackIndex != current.trackIndex || (!target.chapterTitle.isEmpty && target.chapterTitle != current.chapterTitle) {
            return target.chapterTitle.isEmpty ? target.fileLabel : target.chapterTitle
        }
        let seconds = displaySeconds(abs(target.positionSeconds - current.positionSeconds).rounded())
        return "\(seconds) sec \(target.positionSeconds < current.positionSeconds ? "back" : "forward")"
    }
    static func title(_ kind: String) -> String {
        switch kind {
        case "play": return "Play / resume"
        case "pause": return "Paused"
        case "seek": return "Moved playback"
        case "skip_back": return "Skipped back"
        case "skip_forward": return "Skipped forward"
        case "chapter": return "Selected chapter"
        case "bookmark": return "Opened bookmark"
        case "history_return": return "Returned to earlier position"
        case "resume_rewind": return "Rewind after pause"
        case "restart": return "Restarted file"
        case "complete": return "Finished book"
        case "sleep_start": return "Started sleep timer"
        case "sleep_stop": return "Stopped by sleep timer"
        case "sleep_snooze": return "Snoozed sleep timer"
        case "interruption": return "Interrupted"
        default: return "Playback action"
        }
    }
}

struct ListeningHistoryRow: Identifiable, Sendable {
    var id: String { event.id }
    let event: PlaybackHistoryEvent
    let startsDay: Bool
    let latest: Bool
}
extension PlaybackHistoryPresentation {
    /// Preserve action order even when the wall clock moves backwards; group adjacent days only.
    static func rows(_ events: [PlaybackHistoryEvent], calendar: Calendar = .current) -> [ListeningHistoryRow] {
        events.enumerated().map { index, event in
            ListeningHistoryRow(event: event, startsDay: index == 0 || !calendar.isDate(event.occurredAt, inSameDayAs: events[index - 1].occurredAt), latest: index == 0)
        }
    }
}
