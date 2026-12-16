import Foundation
import SwiftData
import XCTest
@testable import MyAudiobooks

final class ListenerControlsParityTests: XCTestCase {
    func testFinishedRequiresKnownPositiveDurationAndClearsOnRestartOrScrubbing() {
        func remaining(_ position: Double?, duration: Double? = 90, rate: Double = 1) -> String {
            PlayerTimePresentation.text(.bookRemaining, elapsed: 0, duration: nil,
                                        bookElapsed: position, bookDuration: duration, rate: rate, listeningTime: true)
        }
        XCTAssertEqual(remaining(0, duration: 0), "--:--")
        XCTAssertEqual(remaining(90, duration: nil), "--:--")
        XCTAssertEqual(remaining(nil), "--:--")
        XCTAssertEqual(remaining(90), "Finished")
        XCTAssertEqual(remaining(90.01), "Finished")
        XCTAssertEqual(remaining(89.999, rate: 2), "Under 1 min left")
        XCTAssertEqual(remaining(31), "Under 1 min left")
        XCTAssertEqual(remaining(30), "1 min left")
        XCTAssertEqual(remaining(0), "2 min left")
    }

    func testLegacyPlaybackSettingsUpgradeAndSnappedRewindProfile() throws {
        let name = "LegacyPlayerSettings." + UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: name))
        defer { defaults.removePersistentDomain(forName: name) }
        defaults.set(Data(#"{"resumeRewindEnabled":false,"resumeRewindMaxSeconds":45,"autoSleep":true,"sleepMinutes":25}"#.utf8),
                     forKey: PlaybackPreferenceStore.key)
        let store = PlaybackPreferenceStore(defaults: defaults)
        var p = store.load()
        XCTAssertFalse(p.resumeRewindEnabled)
        XCTAssertEqual(p.resumeRewindMaxSeconds, 45)
        XCTAssertEqual(p.resumeRewindMaxPauseMinutes, 60)
        XCTAssertFalse(p.autoSleepOnlyWhileCharging)
        XCTAssertTrue(p.autoSleep)
        XCTAssertEqual(p.sleepMinutes, 25)
        p.resumeRewindEnabled = true
        p.resumeRewindMaxSeconds = 90
        p.autoSleepOnlyWhileCharging = true
        for (value, snapped) in [(Int.min, 15), (22, 15), (23, 30), (712, 705), (713, 720), (Int.max, 720)] {
            p.resumeRewindMaxPauseMinutes = value
            store.save(p)
            XCTAssertEqual(store.load().resumeRewindMaxPauseMinutes, snapped)
            XCTAssertEqual(store.load().resumeRewindMaxSeconds, 60)
            XCTAssertTrue(store.load().autoSleepOnlyWhileCharging)
        }
        XCTAssertEqual(PlaybackTimeline.rewindSeconds(pauseSeconds: 900, enabled: true, maximum: 60, maxPauseMinutes: 15), 60)
        XCTAssertEqual(PlaybackTimeline.rewindSeconds(pauseSeconds: 1800, enabled: true, maximum: 30, maxPauseMinutes: 720), 6)
        XCTAssertEqual(PlaybackTimeline.rewindSeconds(pauseSeconds: 600, enabled: true, maximum: 0), 0)
        XCTAssertEqual(PlaybackTimeline.rewindSeconds(pauseSeconds: .infinity, enabled: true, maximum: 60), 0)
    }

    func testReadableNamesKeepSubtitlesStructuralLabelsAndSourceNumbering() {
        let titles = ["Opening credits", "000", "The Long Story 001", "The Long Story -02", "Part 1",
                      "Part 2", "The Long Book-Part03", "The Long Book-Part03~2", "Chapter 7: 1984",
                      "The Long Book-Part04: Home", "One-off title 17", "Epilogue"]
        XCTAssertEqual(ChapterNumbering.readableTitles(titles), [
            "Opening credits", "Chapter 0", "Chapter 1", "Chapter 2", "Part 1", "Part 2",
            "Part 3", "Part 3 (2)", "Chapter 7: 1984", "The Long Book-Part04: Home", "One-off title 17", "Epilogue"
        ])
        XCTAssertEqual(ChapterNumbering.readableTitles(["A meaningful book-Part01"]), ["A meaningful book-Part01"])
        XCTAssertEqual(ChapterNumbering(introCount: 2).title(original: titles[3], index: 3, count: titles.count), "Chapter 2")
        XCTAssertEqual(titles[7], "The Long Book-Part03~2")
    }

    func testChapterChoicesUseMediaOffsetsSpeedAndPerChapterEstimates() throws {
        let chapters = PlaybackTimeline.chapters(track: 0, filename: "", duration: 60,
                                                 raw: [("Opening", 0), ("First", 10)])
            + PlaybackTimeline.chapters(track: 1, filename: "Second", duration: 100, raw: [])
        let clock = SleepChapterClock(bookID: "book", chapters: chapters, durations: [60, 100])
        let options = clock.options(at: 3, rate: 2)
        XCTAssertEqual(options.map(\.remaining), [4, 29, 79])
        XCTAssertEqual(options.map(\.chapterTime), [4, 25, 50])
        XCTAssertEqual(options.map(\.boundary.end), [10, 60, 160])
        XCTAssertFalse(clock.accepts(options[1].boundary, at: 60))
        XCTAssertTrue(clock.accepts(options[1].boundary, at: 59))
        XCTAssertFalse(clock.accepts(.init(bookID: "other", chapterIndex: 1, end: 60), at: 3))
        XCTAssertFalse(clock.accepts(.init(bookID: "book", chapterIndex: 1, end: 60.1), at: 3))
        XCTAssertEqual(clock.next(after: 10), options[1].boundary)
        XCTAssertNil(clock.next(after: 160))
        XCTAssertTrue(clock.options(at: 0, rate: .nan).isEmpty)
        let many = PlaybackTimeline.chapters(track: 0, filename: "book", duration: 25,
            raw: (0..<25).map { ("Chapter \($0)", Double($0)) })
        let capped = SleepChapterClock(bookID: "book", chapters: many, durations: [25])
        XCTAssertEqual(capped.options(at: 0, rate: 1).count, 20)
        XCTAssertEqual(capped.next(after: 20)?.end, 21)
    }

    func testStopMarkOnlyShowsVisibleTargetsAndRecoversOverOneListeningMinute() throws {
        let mark = try XCTUnwrap(SleepStopMark(stop: 200, viewStart: 100, elapsed: 25, duration: 250, rate: 2))
        XCTAssertTrue(mark.visible)
        XCTAssertEqual(mark.from, 0.1, accuracy: 0.00001)
        XCTAssertEqual(mark.to, 0.4, accuracy: 0.00001)
        XCTAssertEqual(mark.recoverTo, 0.88, accuracy: 0.00001)
        XCTAssertEqual(mark.opacity(at: 0.1), 1)
        XCTAssertEqual(mark.opacity(at: 0.4), 0.15, accuracy: 0.00001)
        XCTAssertEqual(mark.opacity(at: 0.64), 0.575, accuracy: 0.00001)
        XCTAssertEqual(mark.opacity(at: 0.9), 1)
        let beyond = try XCTUnwrap(SleepStopMark(stop: 400, viewStart: 100, elapsed: 0, duration: 100, rate: 1))
        XCTAssertFalse(beyond.visible)
        XCTAssertGreaterThan(beyond.opacity(at: 1), 0.15)
        XCTAssertLessThan(beyond.opacity(at: 1), 1)
        XCTAssertNil(SleepStopMark(stop: 110, viewStart: 100, elapsed: 10, duration: 100, rate: 1))
        XCTAssertNil(SleepStopMark(stop: 150, viewStart: nil, elapsed: 10, duration: 100, rate: 1))
    }

    @MainActor func testPortableProfileAndSkipIntervalsRoundTripAndLegacyRestore() throws {
        let suite = "PortablePlayerSettings." + UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        let folder = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        defer {
            defaults.removePersistentDomain(forName: suite)
            try? FileManager.default.removeItem(at: folder)
        }
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let container = try ModelContainer(for: schema, migrationPlan: LibraryMigrationPlan.self,
            configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        let store = try LibraryStore(container: container, audioRoot: folder)
        let player = PlaybackService(defaults: defaults)
        defer { player.stop() }
        var settings = player.preferences
        settings.resumeRewindMaxSeconds = 53
        settings.resumeRewindMaxPauseMinutes = 495
        settings.backwardSeconds = 10
        settings.forwardSeconds = 45
        settings.autoSleepOnlyWhileCharging = true
        player.applyPreferences(settings)
        try BackupPreferencesAdapter.capture(store: store, player: player, appearance: "system", defaults: defaults)
        var backup = try PortableBackup.decode(store.exportBackup())
        XCTAssertEqual(backup.root["rewindSeconds"], .integer(30))
        XCTAssertEqual(backup.root["rewindProfile"]?.object?["maxSeconds"], .integer(53))
        XCTAssertEqual(backup.root["rewindProfile"]?.object?["maxPauseMinutes"], .integer(495))
        XCTAssertEqual(backup.root["seekIntervals"]?.object?["backSeconds"], .integer(10))
        XCTAssertEqual(backup.root["seekIntervals"]?.object?["forwardSeconds"], .integer(45))
        player.applyPreferences(PlaybackPreferences())
        var unrelatedLegacySettings = backup.root["settings"]?.object ?? [:]
        unrelatedLegacySettings["iosResumeRewindEnabled"] = .bool(false)
        unrelatedLegacySettings["iosForwardSeconds"] = .integer(10)
        backup.root["settings"] = .object(unrelatedLegacySettings)
        _ = try store.restoreBackup(backup.encoded(), restoreSettings: true)
        _ = BackupPreferencesAdapter.apply(store: store, player: player, currentAppearance: "dark", defaults: defaults)
        XCTAssertTrue(player.preferences.resumeRewindEnabled)
        XCTAssertEqual(player.preferences.resumeRewindMaxSeconds, 53)
        XCTAssertEqual(player.preferences.resumeRewindMaxPauseMinutes, 495)
        XCTAssertEqual(player.preferences.backwardSeconds, 10)
        XCTAssertEqual(player.preferences.forwardSeconds, 45)
        XCTAssertTrue(player.preferences.autoSleepOnlyWhileCharging)

        backup.root["rewindProfile"] = .object(["enabled": .string("false")])
        XCTAssertThrowsError(try store.restoreBackup(backup.encoded(), restoreSettings: true))
        backup.root["rewindProfile"] = nil
        backup.root["seekIntervals"] = .null
        backup.root["rewindSeconds"] = .integer(15)
        backup.root["settings"] = .object([:])
        _ = try store.restoreBackup(backup.encoded(), restoreSettings: false)
        XCTAssertNotNil(try store.readState().portable["rewindProfile"])
        XCTAssertNotNil(try store.readState().portable["seekIntervals"])
        _ = try store.restoreBackup(backup.encoded(), restoreSettings: true)
        XCTAssertNil(try store.readState().portable["rewindProfile"])
        XCTAssertNil(try store.readState().portable["seekIntervals"])
        _ = BackupPreferencesAdapter.apply(store: store, player: player, currentAppearance: "dark", defaults: defaults)
        XCTAssertTrue(player.preferences.resumeRewindEnabled)
        XCTAssertEqual(player.preferences.resumeRewindMaxSeconds, 15)
        XCTAssertEqual(player.preferences.resumeRewindMaxPauseMinutes, 60)
        XCTAssertFalse(player.preferences.autoSleepOnlyWhileCharging)
        XCTAssertEqual(player.preferences.forwardSeconds, 45)
    }
}
