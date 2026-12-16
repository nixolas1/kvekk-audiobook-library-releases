import Foundation

/// A runtime-only current-transfer estimate. Never estimates licensing or future pipeline stages.
struct DownloadRemainingTimeEstimator {
    private struct Sample { let time: TimeInterval; let done: Int64 }
    private let clock: () -> TimeInterval
    private var samples: [Sample] = []
    private var lastAdvance: TimeInterval?
    private var estimate: Int?
    private var rate: Int64?
    init(clock: @escaping () -> TimeInterval = { ProcessInfo.processInfo.systemUptime }) { self.clock = clock }
    mutating func reset() { samples = []; lastAdvance = nil; estimate = nil; rate = nil }
    @discardableResult mutating func update(done: Int64, total: Int64) -> Int? {
        let now = clock()
        guard now.isFinite, done >= 0 else { reset(); return nil }
        if let previous = samples.last, done < previous.done || now < previous.time || now - previous.time >= 15 { reset() }
        if let lastAdvance, now - lastAdvance >= 15 { reset() }
        if let previous = samples.last, done > previous.done { lastAdvance = now }
        // Retain a real baseline every quarter second even for very frequent callbacks.
        if samples.count >= 2 && samples[samples.count - 1].time - samples[samples.count - 2].time < 0.25 {
            samples.removeLast()
        }
        samples.append(Sample(time: now, done: done))
        while samples.count > 2 && samples[1].time <= now - 15 { samples.removeFirst() }
        rate = nil; estimate = nil
        guard let first = samples.first else { return nil }
        let elapsed = now - first.time, advanced = Double(done) - Double(first.done)
        guard elapsed.isFinite, elapsed >= 2, advanced > 0 else { return nil }
        let perSecond = (advanced / elapsed).rounded()
        if perSecond >= 1 && perSecond < Double(Int64.max) { rate = Int64(perSecond) }
        guard total > 0, done < total else { return nil }
        let value = ceil((Double(total) - Double(done)) / advanced * elapsed)
        guard value.isFinite, value >= 0, value < Double(Int.max) else { estimate = nil; return nil }
        estimate = max(1, Int(value))
        return remainingSeconds
    }
    private var isCurrent: Bool {
        let now = clock()
        guard let lastAdvance, now.isFinite else { return false }
        return now >= lastAdvance && now - lastAdvance < 15
    }
    var remainingSeconds: Int? { isCurrent ? estimate : nil }
    var bytesPerSecond: Int64? { isCurrent ? rate : nil }
    static func durationLabel(seconds: Int) -> String {
        let value = max(1, seconds)
        if value < 60 { return "\(((value + 4) / 5) * 5) sec" }
        let minutes = value / 60 + (value % 60 == 0 ? 0 : 1)
        if minutes < 60 { return "\(minutes) min" }
        return "\(minutes / 60) hr \(minutes % 60) min"
    }
}
