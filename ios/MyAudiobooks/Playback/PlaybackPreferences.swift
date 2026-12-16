import Foundation

struct PlaybackPreferences: Codable, Equatable, Sendable {
    var rate: Float = 1
    var pitchSemitones: Float = 0
    var eqGains: [Float] = [0, 0, 0, 0, 0]
    var eqEnabled = false
    var balance: Float = 0
    var loudnessLevel = 0
    var rememberOutputEQ = false
    var backwardSeconds = 20
    var forwardSeconds = 30
    var timeMode = "chapter"
    var leftTime: PlayerTimeChoice = .chapterElapsed
    var middleTime: PlayerTimeChoice = .bookRemaining
    var rightTime: PlayerTimeChoice = .chapterDuration
    var adjustTimeForRate = false
    var resumeRewindEnabled = true
    var resumeRewindMaxSeconds = 30
    var resumeRewindMaxPauseMinutes = 60
    var sleepFadeSeconds = 30
    var sleepModeEnabled = false
    var sleepRate: Float = 0.85
    var sleepPitchFactor: Float = 0.95

    var sleepMinutes = 30
    var autoSleep = false
    var autoSleepOnlyWhileCharging = false
    var sleepHour = 22
    var shakeSnooze = true
    var sleepSnoozeSound = true
    var nighttimeBlackTheme = false
    var hideNowPlayingMetadata = false

    init() {}
    private enum CodingKeys: String, CodingKey {
        case rate, pitchSemitones, eqGains, eqEnabled, balance, loudnessLevel, rememberOutputEQ, backwardSeconds, forwardSeconds
        case timeMode, leftTime, middleTime, rightTime, adjustTimeForRate, resumeRewindEnabled, resumeRewindMaxSeconds, sleepFadeSeconds
        case sleepModeEnabled, sleepRate, sleepPitchFactor
        case resumeRewindMaxPauseMinutes, autoSleepOnlyWhileCharging
        case sleepMinutes, autoSleep, sleepHour, shakeSnooze, sleepSnoozeSound, nighttimeBlackTheme, hideNowPlayingMetadata
    }
    init(from decoder: Decoder) throws {
        self.init()
        let values = try decoder.container(keyedBy: CodingKeys.self)
        rate = try values.decodeIfPresent(Float.self, forKey: .rate) ?? rate
        pitchSemitones = try values.decodeIfPresent(Float.self, forKey: .pitchSemitones) ?? pitchSemitones
        eqGains = try values.decodeIfPresent([Float].self, forKey: .eqGains) ?? eqGains
        eqEnabled = try values.decodeIfPresent(Bool.self, forKey: .eqEnabled) ?? eqEnabled
        balance = try values.decodeIfPresent(Float.self, forKey: .balance) ?? balance
        loudnessLevel = try values.decodeIfPresent(Int.self, forKey: .loudnessLevel) ?? loudnessLevel
        rememberOutputEQ = try values.decodeIfPresent(Bool.self, forKey: .rememberOutputEQ) ?? rememberOutputEQ
        backwardSeconds = try values.decodeIfPresent(Int.self, forKey: .backwardSeconds) ?? backwardSeconds
        forwardSeconds = try values.decodeIfPresent(Int.self, forKey: .forwardSeconds) ?? forwardSeconds
        timeMode = try values.decodeIfPresent(String.self, forKey: .timeMode) ?? timeMode
        leftTime = (try? values.decode(PlayerTimeChoice.self, forKey: .leftTime)) ?? leftTime
        middleTime = (try? values.decode(PlayerTimeChoice.self, forKey: .middleTime)) ?? middleTime
        rightTime = (try? values.decode(PlayerTimeChoice.self, forKey: .rightTime)) ?? rightTime
        adjustTimeForRate = try values.decodeIfPresent(Bool.self, forKey: .adjustTimeForRate) ?? adjustTimeForRate
        resumeRewindEnabled = try values.decodeIfPresent(Bool.self, forKey: .resumeRewindEnabled) ?? resumeRewindEnabled
        resumeRewindMaxSeconds = try values.decodeIfPresent(Int.self, forKey: .resumeRewindMaxSeconds) ?? resumeRewindMaxSeconds
        resumeRewindMaxPauseMinutes = try values.decodeIfPresent(Int.self, forKey: .resumeRewindMaxPauseMinutes) ?? resumeRewindMaxPauseMinutes
        sleepFadeSeconds = try values.decodeIfPresent(Int.self, forKey: .sleepFadeSeconds) ?? sleepFadeSeconds
        sleepModeEnabled = try values.decodeIfPresent(Bool.self, forKey: .sleepModeEnabled) ?? sleepModeEnabled
        sleepRate = try values.decodeIfPresent(Float.self, forKey: .sleepRate) ?? sleepRate
        sleepPitchFactor = try values.decodeIfPresent(Float.self, forKey: .sleepPitchFactor) ?? sleepPitchFactor
        sleepMinutes = try values.decodeIfPresent(Int.self, forKey: .sleepMinutes) ?? sleepMinutes
        autoSleep = try values.decodeIfPresent(Bool.self, forKey: .autoSleep) ?? autoSleep
        autoSleepOnlyWhileCharging = try values.decodeIfPresent(Bool.self, forKey: .autoSleepOnlyWhileCharging) ?? autoSleepOnlyWhileCharging
        sleepHour = try values.decodeIfPresent(Int.self, forKey: .sleepHour) ?? sleepHour
        shakeSnooze = try values.decodeIfPresent(Bool.self, forKey: .shakeSnooze) ?? shakeSnooze
        sleepSnoozeSound = try values.decodeIfPresent(Bool.self, forKey: .sleepSnoozeSound) ?? sleepSnoozeSound
        nighttimeBlackTheme = try values.decodeIfPresent(Bool.self, forKey: .nighttimeBlackTheme) ?? nighttimeBlackTheme
        hideNowPlayingMetadata = try values.decodeIfPresent(Bool.self, forKey: .hideNowPlayingMetadata) ?? hideNowPlayingMetadata
    }

    func sanitized() -> Self {
        var value = self
        value.rate = rate.isFinite ? min(3, max(0.5, rate)) : 1
        value.pitchSemitones = pitchSemitones.isFinite ? min(6, max(-6, pitchSemitones)) : 0
        value.balance = balance.isFinite ? min(1, max(-1, balance)) : 0
        value.loudnessLevel = min(5, max(0, loudnessLevel))
        value.eqGains = (0..<5).map { index in
            let gain = eqGains.indices.contains(index) ? eqGains[index] : 0
            return gain.isFinite ? min(12, max(-12, gain)) : 0
        }
        value.backwardSeconds = min(300, max(1, backwardSeconds))
        value.forwardSeconds = min(300, max(1, forwardSeconds))
        value.timeMode = ["file", "chapter", "book"].contains(timeMode) ? timeMode : "chapter"
        value.resumeRewindMaxSeconds = min(60, max(0, resumeRewindMaxSeconds))
        value.resumeRewindMaxPauseMinutes = Self.snappedPauseMinutes(resumeRewindMaxPauseMinutes)
        value.sleepMinutes = min(180, max(5, sleepMinutes))
        value.sleepHour = min(23, max(0, sleepHour))
        value.sleepFadeSeconds = min(300, max(0, sleepFadeSeconds))
        value.sleepRate = sleepRate.isFinite ? min(1, max(0.65, sleepRate)) : 0.85
        value.sleepPitchFactor = sleepPitchFactor.isFinite ? min(1, max(0.85, sleepPitchFactor)) : 0.95
        return value
    }

    static func snappedPauseMinutes(_ minutes: Int) -> Int {
        ((min(720, max(15, minutes)) + 7) / 15) * 15
    }
}

struct PlaybackPreferenceStore {
    let defaults: UserDefaults
    static let key = "playback.preferences.v1"
    func load() -> PlaybackPreferences {
        guard let data = defaults.data(forKey: Self.key),
              let value = try? JSONDecoder().decode(PlaybackPreferences.self, from: data) else { return PlaybackPreferences() }
        return value.sanitized()
    }
    func save(_ preferences: PlaybackPreferences) {
        if let data = try? JSONEncoder().encode(preferences.sanitized()) { defaults.set(data, forKey: Self.key) }
    }
}
