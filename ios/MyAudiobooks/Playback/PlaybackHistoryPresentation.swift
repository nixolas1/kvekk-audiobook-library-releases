import Foundation

extension PlaybackLocation {
    var fileLabel: String {
        guard trackIndex >= 0, trackIndex < Int.max else { return "Unknown file" }
        return "File \(trackIndex + 1)"
    }

    var validHistoryPosition: Bool {
        trackIndex >= 0 && trackIndex < Int.max && positionSeconds.isFinite &&
            positionSeconds >= 0 && positionSeconds <= Double(Int32.max)
    }
}

struct PlaybackHistorySession: Identifiable, Sendable {
    let start: PlaybackHistoryEvent
    let events: [PlaybackHistoryEvent]
    var id: String { start.id }
}

enum PlaybackHistoryPresentation {
    static func returnTarget(_ event: PlaybackHistoryEvent) -> PlaybackLocation { event.before ?? event.location }

    static func canReturn(to target: PlaybackLocation, durations: [Double], linkedTracks: Set<Int>) -> Bool {
        guard target.validHistoryPosition, durations.indices.contains(target.trackIndex),
              linkedTracks.contains(target.trackIndex) else { return false }
        let length = durations[target.trackIndex]
        return length.isFinite && length > 0 && target.positionSeconds <= length + 0.001
    }

    /// Only lengths between the positions contribute to a cross-file move.
    static func delta(from: PlaybackLocation, to: PlaybackLocation, durations: [Double]) -> Double? {
        guard from.validHistoryPosition, to.validHistoryPosition, durations.indices.contains(from.trackIndex),
              durations.indices.contains(to.trackIndex) else { return nil }
        let range = min(from.trackIndex, to.trackIndex)..<max(from.trackIndex, to.trackIndex)
        let crossed = durations[range]
        guard crossed.allSatisfy({ $0.isFinite && $0 > 0 }) else { return nil }
        let distance = crossed.reduce(0, +) * (from.trackIndex > to.trackIndex ? -1 : 1)
        let delta = distance + to.positionSeconds - from.positionSeconds
        return delta.isFinite && abs(delta) <= Double(Int32.max) ? delta : nil
    }

    static func exactDuration(_ seconds: Double) -> String {
        guard seconds.isFinite, seconds > 0 else { return "0 seconds" }
        guard seconds >= 1 else { return "<1s" }
        let total = displaySeconds(seconds)
        let pieces = [(total / 3600, "h"), (total / 60 % 60, "m"), (total % 60, "s")]
        return pieces.compactMap { value, unit in value > 0 ? "\(value)\(unit)" : nil }.joined(separator: " ")
    }

    static func chapterTitle(_ location: PlaybackLocation) -> String {
        let title = location.chapterTitle.trimmingCharacters(in: .whitespacesAndNewlines)
        if let match = title.prefixMatch(of: #/(?i)(?:chapter|ch\.?)\s*[#:]?\s*([0-9]+(?:\.[0-9]+)?)(?=\s|[:.\-–—]|$)/#) {
            return "Chapter \(match.1)"
        }
        if let match = title.prefixMatch(of: #/([0-9]+(?:\.[0-9]+)?)(?=\s*[:.\-–—]|$)/#) {
            return "Chapter \(match.1)"
        }
        return title.isEmpty ? location.fileLabel : title
    }

    private static func chapter(_ location: PlaybackLocation, in chapters: [PlaybackChapter]) -> PlaybackChapter? {
        guard let index = PlaybackTimeline.chapterIndex(chapters: chapters, track: location.trackIndex,
                                                       seconds: location.positionSeconds) else { return nil }
        let chapter = chapters[index]
        guard chapter.startSeconds <= location.positionSeconds, location.positionSeconds <= chapter.endSeconds + 0.001 else { return nil }
        return chapter
    }

    static func positionLabel(_ location: PlaybackLocation, chapters: [PlaybackChapter]) -> String {
        guard location.validHistoryPosition else { return "Position unavailable" }
        guard let chapter = chapter(location, in: chapters) else {
            return "\(chapterTitle(location)) · file time \(clockLabel(location.positionSeconds))"
        }
        var display = location
        display.chapterTitle = chapter.title
        return "\(chapterTitle(display)) · \(clockLabel(location.positionSeconds - chapter.startSeconds))"
    }

    static func returnLabel(target: PlaybackLocation, current: PlaybackLocation, chapters: [PlaybackChapter]? = nil) -> String {
        let from = chapter(current, in: chapters ?? [])
        let to = chapter(target, in: chapters ?? [])
        let sameChapter = from != nil && to != nil ? from?.id == to?.id : target.chapterTitle == current.chapterTitle
        if target.trackIndex != current.trackIndex || !sameChapter {
            if let chapters { return positionLabel(target, chapters: chapters) }
            return target.chapterTitle.isEmpty ? target.fileLabel : target.chapterTitle
        }
        let delta = target.positionSeconds - current.positionSeconds
        if abs(delta) < 0.001 { return "Here" }
        let amount = abs(delta) < 1 ? "<1 sec" : abs(delta) < 60 ? "\(displaySeconds(abs(delta))) sec" : exactDuration(abs(delta))
        return "\(amount) \(delta < 0 ? "back" : "forward")"
    }

    static func title(_ kind: String) -> String {
        switch kind {
        case "play": return "Played"
        case "started": return "Started listening"
        case "resume": return "Resumed listening"
        case "pause": return "Paused"
        case "seek": return "Moved playback"
        case "skip_back": return "Skipped back"
        case "skip_forward": return "Skipped forward"
        case "chapter": return "Selected chapter"
        case "track": return "Selected file"
        case "bookmark": return "Opened bookmark"
        case "history_return": return "Returned to saved position"
        case "resume_rewind": return "Rewound after pause"
        case "restart": return "Restarted file"
        case "complete": return "Finished book"
        case "sleep_start": return "Started sleep timer"
        case "sleep_stop": return "Sleep timer ended"
        case "sleep_snooze": return "Snoozed sleep timer"
        case "interruption": return "Interrupted"
        case "cast_disconnect": return "Cast disconnected"
        default: return "Playback action"
        }
    }

    /// These cards group journal actions, independently of measured listening sessions.
    /// Never infer a stop from a long play, a date boundary, or a clock adjustment.
    static func sessions(_ events: [PlaybackHistoryEvent]) -> [PlaybackHistorySession] {
        var groups: [PlaybackHistorySession] = []
        var group: [PlaybackHistoryEvent] = []
        func finishGroup() {
            guard let start = group.first else { return }
            groups.append(.init(start: start, events: Array(group.reversed())))
            group.removeAll(keepingCapacity: true)
        }
        for event in events.reversed() where event.kind != "chapter_changed" {
            if let previous = group.last {
                let stopped = ["pause", "sleep_stop", "complete", "interruption", "cast_disconnect"].contains(previous.kind)
                let longBreak = stopped && event.occurredAt.timeIntervalSince(previous.occurredAt) > 30 * 60
                if longBreak || event.kind == "started" || (previous.kind == "complete" && event.kind == "play") {
                    finishGroup()
                }
            }
            group.append(event)
        }
        finishGroup()
        return Array(groups.reversed())
    }

    static func heading(start event: PlaybackHistoryEvent, today: ListeningDay, zone: TimeZone = .current) -> String {
        let instant = event.occurredAt
        guard instant >= .distantPast, instant <= .distantFuture else { return "Listening session" }
        let offset = event.recordingZone(fallback: zone).secondsFromGMT(for: instant)
        let local = ListeningLocalTime(instant, offset: offset)
        let part: String
        switch local.hour {
        case 5..<12: part = "morning"
        case 12..<17: part = "afternoon"
        case 17..<21: part = "evening"
        default: part = "night"
        }
        if local.day == today {
            if local.hour < 5 { return "Early this morning" }
            return part == "night" ? "Tonight" : "This \(part)"
        }
        if local.day == today.adding(days: -1) {
            if local.hour < 5 { return "Yesterday before dawn" }
            return part == "night" ? "Last night" : "Yesterday \(part)"
        }
        return "\(local.day.label) · \(part)"
    }
}

extension ListeningDay {
    var label: String {
        date.formatted(Date.FormatStyle(date: .abbreviated, time: .omitted, calendar: Self.calendar, timeZone: .gmt))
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
