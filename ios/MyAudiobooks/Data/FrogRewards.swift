import Foundation
import Observation

enum FrogGoal: Equatable {
    case streak(Int), minutes(Int), books(Int), list, bookmark, source

    var target: Int {
        switch self {
        case .streak(let days), .minutes(let days), .books(let days): return days
        case .list, .bookmark, .source: return 1
        }
    }
}

/// Only the permanent award IDs go into defaults. There is no second listening history.
enum FrogReward: String, CaseIterable {
    case streak2, streak3, streak7, streak14, streak30, streak60
    case minutes5, minutes30, hours2, hours10, hours50, hours100
    case book1, books3, books10, firstList, firstBookmark, enableSource

    var goal: FrogGoal {
        switch self {
        case .streak2: return .streak(2)
        case .streak3: return .streak(3)
        case .streak7: return .streak(7)
        case .streak14: return .streak(14)
        case .streak30: return .streak(30)
        case .streak60: return .streak(60)
        case .minutes5: return .minutes(5)
        case .minutes30: return .minutes(30)
        case .hours2: return .minutes(120)
        case .hours10: return .minutes(600)
        case .hours50: return .minutes(3_000)
        case .hours100: return .minutes(6_000)
        case .book1: return .books(1)
        case .books3: return .books(3)
        case .books10: return .books(10)
        case .firstList: return .list
        case .firstBookmark: return .bookmark
        case .enableSource: return .source
        }
    }

    // Only a user switch changing from off to on can earn this. Never reward peer/terms opt-ins.
    static func earnsSource(id: String, wasEnabled: Bool, isEnabled: Bool) -> Bool {
        !wasEnabled && isEnabled && ["audible", "kobo", "librofm", "downpour",
            "no.deichman.libby", "org.archive.librivox", "org.librivox.official",
            "org.openlibrary.metadata", "audiobookdb", "goodreads"].contains(id)
    }
}

struct FrogStreak: Equatable {
    let days: Int
    let todayMet: Bool
}

struct FrogProgress: Equatable {
    var bestRun = 0
    var minutes = 0
    var books = 0
    fileprivate var qualified: Set<ListeningDay> = []

    func streak(today: ListeningDay) -> FrogStreak {
        let todayMet = qualified.contains(today)
        var cursor = todayMet ? today : today.adding(days: -1)
        var days = 0
        while qualified.contains(cursor) {
            days += 1
            cursor = cursor.adding(days: -1)
        }
        return FrogStreak(days: days, todayMet: todayMet)
    }

    func nextStreak(earned: Set<FrogReward>) -> FrogReward? {
        FrogReward.allCases.first {
            if case .streak(let target) = $0.goal { return target > bestRun && !earned.contains($0) }
            return false
        }
    }

    func amount(_ reward: FrogReward) -> Int {
        switch reward.goal {
        case .streak: return bestRun
        case .minutes: return minutes
        case .books: return books
        default: return 0
        }
    }

    var unlocked: Set<FrogReward> {
        Set(FrogReward.allCases.filter { amount($0) >= $0.goal.target })
    }
}

struct FrogListeningTally {
    private var partialDays: [ListeningDay: Double] = [:]
    private var runs: [ListeningDay: Int] = [:]
    private var qualified: Set<ListeningDay> = []
    private var works: Set<String> = []
    private var total = 0.0
    private var longest = 0
    var progress: FrogProgress {
        FrogProgress(bestRun: longest, minutes: Int(min(total / 60, Double(Int32.max))), books: works.count, qualified: qualified)
    }

    init(sessions: [ListeningActivitySession] = [], completions: [ListeningCompletion] = [], timeZone: TimeZone = .current) {
        for row in sessions { add(day: row.localTime(in: timeZone).day, seconds: row.seconds) }
        for row in completions { finish(work: row.workKey, kind: row.kind) }
    }

    mutating func add(day: ListeningDay, seconds: Double) {
        guard seconds.isFinite, seconds > 0 else { return }
        total += seconds
        guard !qualified.contains(day) else { return }
        let accumulated = partialDays[day, default: 0] + seconds
        guard accumulated >= 60 else {
            partialDays[day] = accumulated
            return
        }
        partialDays.removeValue(forKey: day)
        qualified.insert(day)
        // Only run endpoints border a missing day. This also handles out-of-order slices.
        let left = runs[day.adding(days: -1), default: 0]
        let right = runs[day.adding(days: 1), default: 0]
        let length = left + 1 + right
        runs[day] = length
        runs[day.adding(days: -left)] = length
        runs[day.adding(days: right)] = length
        longest = max(longest, length)
    }

    mutating func finish(work: String, kind: String) {
        if kind == "playback", !work.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { works.insert(work) }
    }
}

@MainActor @Observable final class FrogRewards {
    private static let awardKey = "frog.rewards.v1"
    private static let lookKey = "frog.appearance.v1"
    private let defaults: UserDefaults
    @ObservationIgnored private var tally = FrogListeningTally()
    private(set) var progress = FrogProgress()
    private(set) var earned: Set<FrogReward>
    private(set) var avatar: FrogAvatar

    init(defaults: UserDefaults) {
        self.defaults = defaults
        let saved = Set((defaults.stringArray(forKey: Self.awardKey) ?? []).compactMap(FrogReward.init(rawValue:)))
        earned = saved
        avatar = FrogAvatar.restore(defaults.string(forKey: Self.lookKey), earned: saved)
    }

    @discardableResult
    func save(_ look: FrogAvatar) -> Bool {
        guard look.isAvailable(earned) else { return false }
        if look == .original { defaults.removeObject(forKey: Self.lookKey) }
        else { defaults.set(look.stored, forKey: Self.lookKey) }
        avatar = look
        return true
    }

    func earn(_ reward: FrogReward) {
        guard !earned.contains(reward) else { return }
        earned.insert(reward)
        defaults.set(earned.map(\.rawValue).sorted(), forKey: Self.awardKey)
    }

    func reload(sessions: [ListeningActivitySession], completions: [ListeningCompletion], timeZone: TimeZone) {
        tally = FrogListeningTally(sessions: sessions, completions: completions, timeZone: timeZone)
        updateProgress()
    }

    func listen(on day: ListeningDay, seconds: Double) {
        tally.add(day: day, seconds: seconds)
        updateProgress()
    }

    func finish(work: String) {
        tally.finish(work: work, kind: "playback")
        updateProgress()
    }

    private func updateProgress() {
        let next = tally.progress
        guard progress != next else { return }
        progress = next
        for award in next.unlocked.subtracting(earned) { earn(award) }
    }
}
