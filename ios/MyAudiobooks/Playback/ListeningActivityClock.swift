import Foundation

/// Requires two consecutive advancing renderer samples. Never credits seeks or wall-clock fallback.
struct ListeningActivityClock {
    struct Point { let book: String; let track: Int; let position: Double; let uptime: Double; let rate: Double }
    private(set) var previous: Point?
    mutating func reset() { previous = nil }
    mutating func sample(book: String, track: Int, position: Double, uptime: Double, rate: Double) -> TimeInterval? {
        guard !book.isEmpty, track >= 0, position.isFinite, position >= 0, uptime.isFinite, uptime >= 0,
              rate.isFinite, rate > 0 else { reset(); return nil }
        let point = Point(book: book, track: track, position: position, uptime: uptime, rate: rate)
        defer { previous = point }
        guard let old = previous, old.book == book, old.track == track, old.rate == rate else { return nil }
        let elapsed = uptime - old.uptime, advance = position - old.position
        guard elapsed > 0, elapsed <= 15, advance > 0,
              advance <= elapsed * rate + 0.75 else { return nil }
        // Small under-runs cannot credit a whole stalled interval.
        return min(elapsed, advance / rate)
    }
}
