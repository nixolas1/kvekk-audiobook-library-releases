import Foundation

/// Duration uses the monotonic clock. Chapter ends stay on the book's media
/// clock, so they remain correct through pauses, speed changes and file skips.
enum PlaybackSleepTarget: Equatable {
    case duration(minutes: Int, deadline: TimeInterval)
    case chapter(SleepChapterBoundary)

    func remaining(at uptime: TimeInterval, position: Double?, rate: Double) -> TimeInterval? {
        switch self {
        case .duration(_, let deadline): return max(0, deadline - uptime)
        case .chapter(let boundary):
            guard let position, position.isFinite, rate.isFinite, rate > 0 else { return nil }
            return max(0, boundary.end - position) / rate
        }
    }
}

struct SleepChapterBoundary: Equatable, Sendable {
    let bookID: String
    let chapterIndex: Int
    let end: TimeInterval
}

struct SleepChapterOption: Equatable {
    let boundary: SleepChapterBoundary
    let remaining: TimeInterval
    let chapterTime: TimeInterval
}

struct SleepChapterClock {
    static let limit = 20
    private var boundaries: [SleepChapterBoundary] = []

    init(bookID: String? = nil, chapters: [PlaybackChapter] = [], durations: [Double] = []) {
        guard let bookID else { return }
        var offsets: [Double] = []
        var offset = 0.0
        for length in durations {
            guard length.isFinite, length > 0, (offset + length).isFinite else { break }
            offsets.append(offset)
            offset += length
        }
        for (index, chapter) in chapters.enumerated() {
            let track = chapter.trackIndex
            guard offsets.indices.contains(track), chapter.startSeconds >= 0,
                  chapter.endSeconds > chapter.startSeconds, chapter.endSeconds <= durations[track] else { continue }
            let end = offsets[track] + chapter.endSeconds
            guard end > (boundaries.last?.end ?? 0) else { continue }
            boundaries.append(SleepChapterBoundary(bookID: bookID, chapterIndex: index, end: end))
        }
    }

    private func firstIndex(after position: Double) -> Int {
        var lower = 0, upper = boundaries.count
        while lower < upper {
            let mid = lower + (upper - lower) / 2
            if boundaries[mid].end <= position { lower = mid + 1 }
            else { upper = mid }
        }
        return lower
    }

    func accepts(_ boundary: SleepChapterBoundary, at position: Double) -> Bool {
        guard boundary.end > position, boundary.end.isFinite else { return false }
        let index = firstIndex(after: boundary.end.nextDown)
        return boundaries.indices.contains(index) && boundaries[index] == boundary
    }

    func next(after position: Double) -> SleepChapterBoundary? {
        let index = firstIndex(after: position)
        return boundaries.indices.contains(index) ? boundaries[index] : nil
    }

    func options(at position: Double, rate: Double) -> [SleepChapterOption] {
        guard position.isFinite, rate.isFinite, rate > 0 else { return [] }
        var start = position
        return boundaries.dropFirst(firstIndex(after: position)).prefix(Self.limit).map { boundary in
            defer { start = boundary.end }
            return SleepChapterOption(boundary: boundary, remaining: ceil((boundary.end - position) / rate),
                                      chapterTime: ceil((boundary.end - start) / rate))
        }
    }
}

struct SleepStopMark: Equatable {
    let from: Double
    let to: Double
    let recoverTo: Double
    var visible: Bool { to <= 1 }

    /// Fractions may exceed one, which keeps an off-screen target from drawing a
    /// false dot at the edge of this chapter. Recovery lasts one listening minute.
    init?(stop: Double?, viewStart: Double?, elapsed: Double, duration: Double, rate: Double) {
        guard let stop, let viewStart, stop.isFinite, viewStart.isFinite, elapsed.isFinite,
              duration.isFinite, duration > 0, rate.isFinite, rate > 0 else { return nil }
        from = min(1, max(0, elapsed / duration))
        to = (stop - viewStart) / duration
        recoverTo = to + 60 * rate / duration
        guard to.isFinite, recoverTo.isFinite, to > from, from < 1 else { return nil }
    }

    func opacity(at fraction: Double) -> Double {
        guard fraction > from else { return 1 }
        if fraction <= to { return 1 - 0.85 * (fraction - from) / (to - from) }
        if fraction >= recoverTo { return 1 }
        return 0.15 + 0.85 * (fraction - to) / (recoverTo - to)
    }
}
