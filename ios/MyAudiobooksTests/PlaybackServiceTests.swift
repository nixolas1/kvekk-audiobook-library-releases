import AVFoundation
import XCTest
@testable import MyAudiobooks

/// These exercise the real engine on the simulator; they do not prove audible output,
/// physical accessory controls, or locked-device background playback.
@MainActor
final class PlaybackServiceTests: XCTestCase {
    func testSleepMonotonicExpirySnoozeCapturesDurationAndDoesNotRestoreTimer() throws {
        let name = "SleepClockTests." + UUID().uuidString
        let defaults = UserDefaults(suiteName: name)!
        addTeardownBlock { defaults.removePersistentDomain(forName: name) }
        var uptime = 100.0
        var wall = Date(timeIntervalSince1970: 1000)
        let player = PlaybackService(defaults: defaults, monotonicClock: { uptime }, wallClock: { wall })
        defer { player.stop() }
        try player.load(bookID: "sleep", title: "Sleep", urls: [audio(seconds: 10)])
        var settings = player.preferences
        settings.shakeSnooze = false
        settings.resumeRewindEnabled = false
        player.applyPreferences(settings)
        player.setSleep(minutes: 1)
        wall = wall.addingTimeInterval(86400)
        uptime = 110
        player.processSleep(at: uptime)
        XCTAssertEqual(player.sleepRemainingSeconds, 50)
        settings.sleepMinutes = 45
        player.applyPreferences(settings)
        uptime = 160
        player.processSleep(at: uptime)
        XCTAssertTrue(player.sleepExpired)
        XCTAssertTrue(player.canSnooze)
        XCTAssertFalse(player.isPlaying)
        player.snoozeSleep()
        XCTAssertEqual(player.sleepRemainingSeconds, 60) // Active timer duration, not changed preference.
        XCTAssertTrue(player.isPlaying)
        player.pause()
        let restored = PlaybackService(defaults: defaults)
        defer { restored.stop() }
        XCTAssertNil(restored.sleepRemainingSeconds)
        XCTAssertFalse(restored.isPlaying)
        XCTAssertEqual(restored.preferences.sleepMinutes, 45)
        player.setSleep(minutes: nil)
        XCTAssertFalse(player.sleepExpired)
        XCTAssertFalse(player.canSnooze)
    }

    func testNightAppearanceIsIndependentOfPlaybackAndCancellationSuppressesAutoTimer() throws {
        let name = "SleepNightTests." + UUID().uuidString
        let defaults = UserDefaults(suiteName: name)!
        addTeardownBlock { defaults.removePersistentDomain(forName: name) }
        let calendar = Calendar.current
        var wall = calendar.date(from: DateComponents(year: 2026, month: 10, day: 23, hour: 23))!
        let player = PlaybackService(defaults: defaults, wallClock: { wall })
        defer { player.stop() }
        var settings = player.preferences
        settings.nighttimeBlackTheme = true; settings.autoSleep = true; settings.shakeSnooze = false
        player.applyPreferences(settings)
        player.setSceneActive(true)
        XCTAssertTrue(player.nighttimeBlackActive)
        XCTAssertNil(player.sleepRemainingSeconds)
        try player.load(bookID: "night", title: "Night", urls: [audio(seconds: 10)])
        player.play()
        player.processSleep(at: player.monotonicTimestamp)
        XCTAssertNotNil(player.sleepRemainingSeconds)
        player.setSleep(minutes: nil)
        player.processSleep(at: player.monotonicTimestamp)
        XCTAssertNil(player.sleepRemainingSeconds)
        wall = calendar.date(byAdding: .hour, value: 8, to: wall)!
        player.setSceneActive(true)
        XCTAssertFalse(player.nighttimeBlackActive)
    }

    private func makePlayer() -> PlaybackService {
        let name = "PlaybackServiceTests." + UUID().uuidString
        let defaults = UserDefaults(suiteName: name)!
        addTeardownBlock { defaults.removePersistentDomain(forName: name) }
        return PlaybackService(defaults: defaults)
    }
    private func audio(seconds: Double) throws -> URL {
        let url = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString + ".wav")
        addTeardownBlock { try? FileManager.default.removeItem(at: url) }
        let format = try XCTUnwrap(AVAudioFormat(standardFormatWithSampleRate: 44_100, channels: 1))
        let frames = AVAudioFrameCount(seconds * format.sampleRate)
        let buffer = try XCTUnwrap(AVAudioPCMBuffer(pcmFormat: format, frameCapacity: max(1, frames)))
        buffer.frameLength = frames
        if let data = buffer.floatChannelData {
            for index in 0..<Int(frames) {
                data[0][index] = Float(sin(Double(index) * 2 * .pi * 440 / format.sampleRate)) * 0.01
            }
        }
        let writer = try AVAudioFile(forWriting: url, settings: format.settings)
        try writer.write(from: buffer)
        return url
    }

    private func waitFor(_ predicate: () -> Bool, timeout: TimeInterval = 4,
                         file: StaticString = #filePath, line: UInt = #line) async throws {
        let end = ProcessInfo.processInfo.systemUptime + timeout
        while !predicate(), ProcessInfo.processInfo.systemUptime < end {
            try await Task.sleep(for: .milliseconds(20))
        }
        XCTAssertTrue(predicate(), file: file, line: line)
    }

    func testRestoreLoadsSelectedTrackAndPositionPaused() throws {
        let player = makePlayer()
        defer { player.stop() }
        let tracks = try [audio(seconds: 1), audio(seconds: 2)]
        var checkpoints: [(String, Int, Double)] = []
        player.onCheckpoint = { checkpoints.append(($0, $1, $2)) }
        try player.load(bookID: "restored", title: "Saved book", urls: tracks,
                        trackIndex: 1, positionSeconds: 0.75)

        XCTAssertFalse(player.isPlaying)
        XCTAssertEqual(player.currentTrackIndex, 1)
        XCTAssertEqual(player.durationSeconds, 2, accuracy: 0.001)
        XCTAssertEqual(player.positionSeconds, 0.75, accuracy: 0.001)
        XCTAssertEqual(checkpoints.last?.0, "restored")
        XCTAssertEqual(checkpoints.last?.1, 1)
    }

    func testFailedLoadPreservesPreviousBookAndDoesNotAutoplay() throws {
        let player = makePlayer()
        defer { player.stop() }
        try player.load(bookID: "original", title: "Original", urls: [audio(seconds: 1)], positionSeconds: 0.4)
        XCTAssertThrowsError(try player.load(bookID: "stream", title: "Stream",
                                             urls: [URL(string: "https://example.com/book.mp3")!]))
        XCTAssertEqual(player.currentBookID, "original")
        XCTAssertEqual(player.positionSeconds, 0.4, accuracy: 0.001)
        XCTAssertFalse(player.isPlaying)
    }

    func testSeekClampAndDSPInputValidationWhilePaused() throws {
        let player = makePlayer()
        defer { player.stop() }
        var completions: [String] = []
        player.onCompleted = { completions.append($0) }
        try player.load(bookID: "book", title: "Book", urls: [audio(seconds: 2)])
        player.seek(to: 99)
        XCTAssertEqual(player.positionSeconds, 2, accuracy: 0.001)
        player.seek(to: -.infinity)
        XCTAssertEqual(player.positionSeconds, 0)
        player.setRate(99)
        player.setPitch(-99)
        player.setEQ(gains: [99, -.infinity, -99])
        XCTAssertEqual(player.rate, 3)
        XCTAssertEqual(player.pitchSemitones, -6)
        XCTAssertEqual(player.eqGains, [12, 0, -12, 0, 0])
        XCTAssertFalse(player.isPlaying)
        XCTAssertTrue(completions.isEmpty, "Seeking to the end or pausing must not finish a book")
    }

    func testSeekingInvalidatesOldCompletionAndStaysOnCurrentTrack() async throws {
        let player = makePlayer()
        defer { player.stop() }
        try player.load(bookID: "book", title: "Book", urls: [audio(seconds: 1), audio(seconds: 1)])
        player.seek(to: 0.9)
        player.play()
        XCTAssertNil(player.errorMessage)
        // stop()/reschedule may dispatch the old completion asynchronously. It must
        // not advance after the new segment has replaced that schedule.
        player.seek(to: 0)
        try await Task.sleep(for: .milliseconds(250))
        XCTAssertEqual(player.currentTrackIndex, 0)
        XCTAssertTrue(player.isPlaying)
        XCTAssertLessThan(player.positionSeconds, 0.8)
    }

    func testSeekToEndWhilePlayingPausesWithoutFinishingOrRewinding() async throws {
        let player = makePlayer()
        defer { player.stop() }
        var completions: [String] = []
        player.onCompleted = { completions.append($0) }
        try player.load(bookID: "book", title: "Book", urls: [audio(seconds: 2)])
        player.play()
        XCTAssertTrue(player.isPlaying)
        player.seek(to: player.durationSeconds)
        try await Task.sleep(for: .milliseconds(100))
        XCTAssertFalse(player.isPlaying)
        XCTAssertEqual(player.positionSeconds, 2, accuracy: 0.001)
        XCTAssertTrue(completions.isEmpty)
        player.play() // A separate, explicit Play may restart the finished track.
        XCTAssertTrue(player.isPlaying)
        XCTAssertEqual(player.positionSeconds, 0, accuracy: 0.001)
    }

    func testPausedRestoreAndCheckpointsNeverEmitPlaybackStarted() throws {
        let player = makePlayer()
        defer { player.stop() }
        var started: [String] = []
        player.onPlaybackStarted = { started.append($0) }
        try player.load(bookID: "saved", title: "Saved book", urls: [audio(seconds: 2)], positionSeconds: 0.5)
        player.checkpointProgress()
        player.pause()
        player.seek(to: 1)
        XCTAssertTrue(started.isEmpty)
        player.play()
        XCTAssertEqual(started, ["saved"])
        player.pause()
        player.checkpointProgress()
        XCTAssertEqual(started, ["saved"])
    }

    func testTwoFilesAdvanceOnceThenStopAtFinalDuration() async throws {
        let player = makePlayer()
        defer { player.stop() }
        var visited: [Int] = []
        var completions: [String] = []
        player.onCompleted = { completions.append($0) }
        player.onCheckpoint = { _, index, _ in visited.append(index) }
        try player.load(bookID: "book", title: "Book", urls: [audio(seconds: 0.2), audio(seconds: 0.3)])
        player.play()
        XCTAssertNil(player.errorMessage)
        try await waitFor({ player.currentTrackIndex == 1 && !player.isPlaying })
        XCTAssertEqual(player.positionSeconds, 0.3, accuracy: 0.03)
        XCTAssertTrue(visited.contains(0))
        XCTAssertTrue(visited.contains(1))
        try await Task.sleep(for: .milliseconds(150))
        XCTAssertFalse(player.isPlaying)
        XCTAssertEqual(player.currentTrackIndex, 1)
        XCTAssertEqual(completions, ["book"])
        XCTAssertEqual(player.completedBookID, "book")
        XCTAssertEqual(player.consumeCompletedBook(), "book")
        XCTAssertNil(player.consumeCompletedBook(), "Natural final completion is consumed exactly once")
    }

    func testSourceClockAdvancesAtRateAndPauseFreezesPosition() async throws {
        let player = makePlayer()
        defer { player.stop() }
        try player.load(bookID: "book", title: "Book", urls: [audio(seconds: 5)])
        player.play()
        XCTAssertNil(player.errorMessage)
        try await Task.sleep(for: .milliseconds(200))
        player.checkpointProgress()
        let start = player.positionSeconds
        let wallStart = ProcessInfo.processInfo.systemUptime
        player.setRate(2)
        try await Task.sleep(for: .milliseconds(500))
        player.pause()
        let wallElapsed = ProcessInfo.processInfo.systemUptime - wallStart
        XCTAssertEqual(player.positionSeconds - start, wallElapsed * 2, accuracy: 0.25)
        let paused = player.positionSeconds
        try await Task.sleep(for: .milliseconds(150))
        player.checkpointProgress()
        XCTAssertEqual(player.positionSeconds, paused, accuracy: 0.001)
    }

    func testInterruptionPausesAndExplicitPausePreventsAutomaticResume() async throws {
        let player = makePlayer()
        defer { player.stop() }
        try player.load(bookID: "book", title: "Book", urls: [audio(seconds: 5)])
        player.play()
        NotificationCenter.default.post(name: AVAudioSession.interruptionNotification, object: nil,
                                        userInfo: [AVAudioSessionInterruptionTypeKey: AVAudioSession.InterruptionType.began.rawValue])
        try await waitFor({ !player.isPlaying })
        player.pause() // The listener explicitly stays paused during the interruption.
        NotificationCenter.default.post(name: AVAudioSession.interruptionNotification, object: nil,
                                        userInfo: [AVAudioSessionInterruptionTypeKey: AVAudioSession.InterruptionType.ended.rawValue,
                                                   AVAudioSessionInterruptionOptionKey: AVAudioSession.InterruptionOptions.shouldResume.rawValue])
        try await Task.sleep(for: .milliseconds(100))
        XCTAssertFalse(player.isPlaying)
    }

    func testCompressedMP3DurationSeekAndRate() async throws {
        try await exerciseCompressedFixture(extension: "mp3")
    }

    func testCrossFileSkipHistoryAndReturnPreservePausedState() throws {
        let player = makePlayer()
        defer { player.stop() }
        var events: [PlaybackHistoryEvent] = []
        player.onHistoryEvent = { events.append($0) }
        try player.load(bookID: "book", title: "Book", urls: [audio(seconds: 2), audio(seconds: 3)], positionSeconds: 1.5)
        player.skip(seconds: 1)
        XCTAssertEqual(player.currentTrackIndex, 1)
        XCTAssertEqual(player.positionSeconds, 0.5, accuracy: 0.001)
        XCTAssertFalse(player.isPlaying)
        let skip = try XCTUnwrap(events.last)
        XCTAssertEqual(skip.kind, "skip_forward")
        XCTAssertEqual(skip.before?.trackIndex, 0)
        XCTAssertEqual(skip.before?.positionSeconds, 1.5)
        player.returnTo(PlaybackHistoryPresentation.returnTarget(skip))
        XCTAssertEqual(player.currentTrackIndex, 0)
        XCTAssertEqual(player.positionSeconds, 1.5, accuracy: 0.001)
        XCTAssertFalse(player.isPlaying)
        let undo = try XCTUnwrap(events.last)
        XCTAssertEqual(undo.kind, "history_return")
        XCTAssertEqual(undo.before?.trackIndex, 1)
        XCTAssertEqual(undo.before?.positionSeconds, 0.5)
        player.returnTo(PlaybackHistoryPresentation.returnTarget(undo))
        XCTAssertEqual(player.currentTrackIndex, 1)
        XCTAssertEqual(player.positionSeconds, 0.5, accuracy: 0.001)
    }

    func testBookSeekAndChapterNavigationCrossFilesWithoutAutoplay() throws {
        let player = makePlayer()
        defer { player.stop() }
        try player.load(bookID: "book", title: "Book", urls: [audio(seconds: 2), audio(seconds: 3)])
        player.seekBook(to: 2.5)
        XCTAssertEqual(player.currentTrackIndex, 1)
        XCTAssertEqual(player.positionSeconds, 0.5, accuracy: 0.001)
        XCTAssertEqual(player.bookPositionSeconds, 2.5)
        player.previousChapter()
        XCTAssertEqual(player.currentTrackIndex, 0)
        player.nextChapter()
        XCTAssertEqual(player.currentTrackIndex, 1)
        XCTAssertEqual(player.positionSeconds, 0)
        XCTAssertFalse(player.isPlaying)
    }

    func testSleepExpiryJournalsReasonAndPauses() throws {
        let player = makePlayer()
        defer { player.stop() }
        var events: [PlaybackHistoryEvent] = []
        player.onHistoryEvent = { events.append($0) }
        try player.load(bookID: "book", title: "Book", urls: [audio(seconds: 5)])
        player.play()
        player.setSleep(minutes: 1)
        player.processSleep(at: player.monotonicTimestamp + 61)
        XCTAssertFalse(player.isPlaying)
        XCTAssertNil(player.sleepRemainingSeconds)
        XCTAssertEqual(events.map(\.kind), ["play", "sleep_start", "sleep_stop"])
    }

    func testOriginalTrackTitleSurvivesManagedFilenameFallback() async throws {
        let player = makePlayer()
        defer { player.stop() }
        try player.load(bookID: "book", title: "Book", urls: [audio(seconds: 2)], trackTitles: ["Original chapter title"])
        try await waitFor({ !player.chapterLoading })
        XCTAssertEqual(player.chapters.map(\.title), ["Original chapter title"])
    }

    func testPersistedPauseRewindsOnExplicitColdResumeAndSeekCancelsIt() throws {
        let name = "PlaybackPauseTests." + UUID().uuidString
        let defaults = UserDefaults(suiteName: name)!
        addTeardownBlock { defaults.removePersistentDomain(forName: name) }
        let wall = Date(timeIntervalSince1970: 100000)
        let pauseStore = ResumePauseStore(defaults: defaults)
        pauseStore.save(SavedPlaybackPause(bookID: "book", track: 0, positionSeconds: 8, at: wall.addingTimeInterval(-3600)))
        let player = PlaybackService(defaults: defaults, wallClock: { wall })
        defer { player.stop() }
        var events: [PlaybackHistoryEvent] = []
        player.onHistoryEvent = { events.append($0) }
        try player.load(bookID: "book", title: "Book", urls: [audio(seconds: 10)], positionSeconds: 8)
        XCTAssertFalse(player.isPlaying)
        XCTAssertEqual(player.positionSeconds, 8)
        player.play()
        XCTAssertEqual(player.positionSeconds, 2, accuracy: 0.001)
        XCTAssertEqual(events.map(\.kind), ["play"])
        XCTAssertEqual(events.first?.before?.positionSeconds, 8)
        player.pause()
        pauseStore.clear()
        pauseStore.save(SavedPlaybackPause(bookID: "book", track: 0, positionSeconds: 8, at: wall.addingTimeInterval(-3600)))
        try player.load(bookID: "book", title: "Book", urls: [audio(seconds: 10)], positionSeconds: 8)
        player.seek(to: 7.75)
        player.play()
        XCTAssertEqual(player.positionSeconds, 7.75, accuracy: 0.001)
    }

    func testMonotonicPauseRewindsOnceAndManualSeekSuppressesNextResume() throws {
        let name = "PlaybackClockTests." + UUID().uuidString
        let defaults = UserDefaults(suiteName: name)!
        addTeardownBlock { defaults.removePersistentDomain(forName: name) }
        var time: TimeInterval = 0
        let player = PlaybackService(defaults: defaults, monotonicClock: { time })
        defer { player.stop() }
        try player.load(bookID: "book", title: "Book", urls: [audio(seconds: 10)], positionSeconds: 8)
        player.play()
        player.pause()
        time += 3600
        player.pause() // Repeated callbacks retain the first pause timestamp.
        player.play()
        XCTAssertEqual(player.positionSeconds, 2, accuracy: 0.05)
        player.pause()
        player.seek(to: 7)
        time += 86400
        player.play()
        XCTAssertEqual(player.positionSeconds, 7, accuracy: 0.001)
    }

    func testSelectingAnotherBookOrTrackClearsOldPauseSnapshot() throws {
        let name = "PlaybackSelectionTests." + UUID().uuidString
        let defaults = UserDefaults(suiteName: name)!
        addTeardownBlock { defaults.removePersistentDomain(forName: name) }
        let pauses = ResumePauseStore(defaults: defaults)
        let player = PlaybackService(defaults: defaults)
        defer { player.stop() }
        let tracks = try [audio(seconds: 10), audio(seconds: 10)]
        for (bookID, track, position) in [("other", 0, 8.0), ("book", 1, 8.0), ("book", 0, 7.0)] {
            pauses.save(SavedPlaybackPause(bookID: "book", track: 0, positionSeconds: 8, at: Date().addingTimeInterval(-3600)))
            try player.load(bookID: bookID, title: "Book", urls: tracks, trackIndex: track, positionSeconds: position)
            XCTAssertNil(pauses.load())
            XCTAssertFalse(player.isPlaying)
        }
    }

    func testSleepModePaceIsTemporaryAndRestoresOnCancelAndExpiry() throws {
        let player = makePlayer()
        defer { player.stop() }
        player.setRate(1.5)
        player.setPitch(2)
        var prefs = player.preferences
        prefs.sleepModeEnabled = true
        player.applyPreferences(prefs)
        XCTAssertEqual(player.effectiveRate, 1.5)
        player.setSleep(minutes: 1)
        XCTAssertTrue(player.sleepModeActive)
        XCTAssertEqual(player.effectiveRate, 0.85)
        XCTAssertEqual(player.effectivePitchSemitones, 2 + 12 * log2(0.95), accuracy: 0.0001)
        XCTAssertEqual(player.preferences.rate, 1.5)
        XCTAssertEqual(player.preferences.pitchSemitones, 2)
        player.setSleep(minutes: nil)
        XCTAssertEqual(player.effectiveRate, 1.5)
        XCTAssertEqual(player.effectivePitchSemitones, 2)
        player.setSleep(minutes: 1)
        player.processSleep(at: player.monotonicTimestamp + 61)
        XCTAssertFalse(player.sleepModeActive)
        XCTAssertEqual(player.effectiveRate, 1.5)
        XCTAssertEqual(player.effectivePitchSemitones, 2)
    }

    func testCompressedAACM4BDurationSeekAndRate() async throws {
        try await exerciseCompressedFixture(extension: "m4b")
    }

    private func exerciseCompressedFixture(extension suffix: String) async throws {
        let url = try XCTUnwrap(Bundle(for: PlaybackServiceTests.self)
            .url(forResource: "tone", withExtension: suffix))
        let player = makePlayer()
        defer { player.stop() }
        try player.load(bookID: suffix, title: "Synthetic tone", urls: [url])
        XCTAssertFalse(player.isPlaying)
        XCTAssertEqual(player.durationSeconds, 3, accuracy: 0.1)
        player.seek(to: 0.75)
        XCTAssertEqual(player.positionSeconds, 0.75, accuracy: 0.001)
        player.play()
        XCTAssertNil(player.errorMessage)
        try await Task.sleep(for: .milliseconds(200))
        player.checkpointProgress()
        let start = player.positionSeconds
        let wallStart = ProcessInfo.processInfo.systemUptime
        player.setRate(1.5)
        try await Task.sleep(for: .milliseconds(500))
        player.pause()
        let elapsed = ProcessInfo.processInfo.systemUptime - wallStart
        XCTAssertEqual(player.positionSeconds - start, elapsed * 1.5, accuracy: 0.25)
        XCTAssertGreaterThan(player.positionSeconds, 1)
        let paused = player.positionSeconds
        try await Task.sleep(for: .milliseconds(100))
        player.checkpointProgress()
        XCTAssertEqual(player.positionSeconds, paused, accuracy: 0.001)
    }
}
