import Foundation

/// One next wakeup for each independent playback obligation. Background progress
/// persistence does not depend on a foreground UI timer or callback counts.
enum PlaybackMaintenanceSchedule {
    // Leave 100 ms of ordinary run-loop headroom inside the five-second target.
    static let checkpointInterval: TimeInterval = 4.9

    static func nextDelay(now: TimeInterval, playing: Bool, sceneActive: Bool,
                          checkpointAt: TimeInterval?, sleepDeadline: TimeInterval?,
                          sleepFadeSeconds: Int, motionSnooze: Bool, expiredAt: TimeInterval?,
                          nextNightCheck: TimeInterval?) -> TimeInterval? {
        var delays: [TimeInterval] = []
        if playing {
            delays.append((checkpointAt ?? now + checkpointInterval) - now)
            if sceneActive { delays.append(0.5) }
        }
        if let deadline = sleepDeadline {
            let remaining = deadline - now
            delays.append(remaining)
            if sceneActive { delays.append(0.5) }
            if playing {
                let activeWindow = max(sleepFadeSeconds, motionSnooze ? 30 : 0)
                if activeWindow > 0 {
                    if remaining <= Double(activeWindow) { delays.append(0.5) }
                    else { delays.append(remaining - Double(activeWindow)) }
                }
            }
        }
        if let expiredAt, now <= expiredAt + 120 { delays.append(expiredAt + 120 - now + 0.001) }
        if let nextNightCheck { delays.append(nextNightCheck) }
        return delays.min().map { max(0.001, $0) }
    }
}
