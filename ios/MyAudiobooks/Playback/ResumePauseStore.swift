import Foundation

struct SavedPlaybackPause: Codable, Equatable {
    var bookID: String
    var track: Int
    var positionSeconds: Double
    var at: Date

    func rewindAmount(bookID: String, track: Int, position: Double, now: Date, preferences: PlaybackPreferences) -> Double {
        guard self.bookID == bookID, self.track == track, position.isFinite,
              abs(position - positionSeconds) <= 0.25, at.timeIntervalSince1970.isFinite else { return 0 }
        return PlaybackTimeline.rewindSeconds(pauseSeconds: max(0, now.timeIntervalSince(at)),
            enabled: preferences.resumeRewindEnabled, maximum: preferences.resumeRewindMaxSeconds,
            maxPauseMinutes: preferences.resumeRewindMaxPauseMinutes)
    }
}

struct ResumePauseStore {
    let defaults: UserDefaults
    static let key = "playback.saved-pause.v1"
    func load() -> SavedPlaybackPause? {
        guard let data = defaults.data(forKey: Self.key) else { return nil }
        return try? JSONDecoder().decode(SavedPlaybackPause.self, from: data)
    }
    func save(_ pause: SavedPlaybackPause) {
        if let previous = load(), previous.bookID == pause.bookID, previous.track == pause.track,
           previous.positionSeconds == pause.positionSeconds { return }
        if let data = try? JSONEncoder().encode(pause) { defaults.set(data, forKey: Self.key) }
    }
    func clear() { defaults.removeObject(forKey: Self.key) }
}
