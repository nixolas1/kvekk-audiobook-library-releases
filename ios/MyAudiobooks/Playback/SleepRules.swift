import Foundation
import UIKit

/// Only opt-in automatic timers need the system battery observer. Share a lease
/// across services and leave any pre-existing app-wide monitoring alone.
@MainActor final class SleepPowerMonitor {
    private static var users = 0
    private static var enabledByUs = false
    init() {
        if Self.users == 0 {
            Self.enabledByUs = !UIDevice.current.isBatteryMonitoringEnabled
            if Self.enabledByUs { UIDevice.current.isBatteryMonitoringEnabled = true }
        }
        Self.users += 1
    }
    deinit {
        Task { @MainActor in
            SleepPowerMonitor.users -= 1
            if SleepPowerMonitor.users == 0, SleepPowerMonitor.enabledByUs {
                UIDevice.current.isBatteryMonitoringEnabled = false
            }
        }
    }
    var connected: Bool {
        switch UIDevice.current.batteryState {
        case .charging, .full: return true
        default: return false
        }
    }
}

enum SleepNightWindow {
    static func contains(hour: Int, startsAt: Int) -> Bool {
        let start = min(23, max(0, startsAt))
        return start < 6 ? hour >= start && hour < 6 : hour >= start || hour < 6
    }
    static func contains(_ date: Date, startsAt: Int, calendar: Calendar = .current) -> Bool {
        contains(hour: calendar.component(.hour, from: date), startsAt: startsAt)
    }
    static func key(for date: Date, calendar: Calendar = .current) -> String {
        let nightDate = calendar.component(.hour, from: date) < 6 ? calendar.date(byAdding: .day, value: -1, to: date) ?? date : date
        let parts = calendar.dateComponents([.year, .month, .day], from: nightDate)
        return "\(parts.year ?? 0)-\(parts.month ?? 0)-\(parts.day ?? 0)"
    }
    static func motionWindow(remaining: Double?, expiredAgo: Double?, fadeSeconds: Int) -> Bool {
        if let remaining, remaining >= 0, remaining <= Double(max(30, fadeSeconds)) { return true }
        if let expiredAgo, expiredAgo >= 0, expiredAgo <= 120 { return true }
        return false
    }
}

/// Android's bounded two-pulse / filtered gravity-turn gesture rules. Inputs use
/// acceleration in g and monotonic seconds; no wall clock or device APIs here.
struct SleepSnoozeDetector {
    private var lastPulse: Double?
    private var lastSnooze = -Double.infinity
    private var smooth: (Double, Double, Double)?
    private var reference: (Double, Double, Double)?
    private var farSince: Double?

    mutating func sample(x: Double, y: Double, z: Double, at time: Double) -> Bool {
        guard x.isFinite, y.isFinite, z.isFinite, time.isFinite else { return false }
        guard time - lastSnooze >= 2 else { resetTurn(); return false }
        if x * x + y * y + z * z > 5.5 {
            if let previous = lastPulse {
                if time - previous > 0.15 {
                    if time - previous < 0.8 { return snoozed(at: time) }
                    lastPulse = time
                }
            } else { lastPulse = time }
        }
        guard let smooth, let reference else {
            self.smooth = (x, y, z); self.reference = (x, y, z)
            return false
        }
        let next = (smooth.0 * 0.8 + x * 0.2, smooth.1 * 0.8 + y * 0.2, smooth.2 * 0.8 + z * 0.2)
        self.smooth = next
        let a = sqrt(next.0 * next.0 + next.1 * next.1 + next.2 * next.2)
        let b = sqrt(reference.0 * reference.0 + reference.1 * reference.1 + reference.2 * reference.2)
        guard a > 1e-6, b > 1e-6 else { farSince = nil; return false }
        let dot = (next.0 * reference.0 + next.1 * reference.1 + next.2 * reference.2) / (a * b)
        let angle = acos(min(1, max(-1, dot))) * 180 / .pi
        if angle > 60 {
            if let farSince, time - farSince >= 0.3 { return snoozed(at: time) }
            if farSince == nil { farSince = time }
        } else { farSince = nil }
        return false
    }
    private mutating func snoozed(at time: Double) -> Bool {
        lastSnooze = time
        lastPulse = nil
        resetTurn()
        return true
    }
    private mutating func resetTurn() { smooth = nil; reference = nil; farSince = nil }
}
