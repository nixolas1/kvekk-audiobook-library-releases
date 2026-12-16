import AVFoundation
import MediaPlayer
import UIKit
import XCTest
@testable import MyAudiobooks

final class PlaybackMaintenanceScheduleTests: XCTestCase {
    private func delay(playing: Bool = false, scene: Bool = false, checkpoint: Double? = 104.9,
                       deadline: Double? = nil, fade: Int = 30, motion: Bool = false,
                       expired: Double? = nil, night: Double? = nil) -> Double? {
        PlaybackMaintenanceSchedule.nextDelay(now: 100, playing: playing, sceneActive: scene,
            checkpointAt: checkpoint, sleepDeadline: deadline, sleepFadeSeconds: fade,
            motionSnooze: motion, expiredAt: expired, nextNightCheck: night)
    }
    func testIdleAndPausedNeedNoTimer() {
        XCTAssertNil(delay())
        XCTAssertNil(delay(scene: true))
    }
    func testForegroundPollingAndBackgroundCheckpointAreIndependent() {
        XCTAssertEqual(delay(playing: true, scene: true), 0.5)
        XCTAssertEqual(delay(playing: true) ?? 0, 4.9, accuracy: 0.0001)
        XCTAssertEqual(delay(playing: true, checkpoint: 102), 2)
        XCTAssertEqual(delay(playing: true, checkpoint: 99), 0.001)
    }
    func testBackgroundTimerWakesForFadeMotionAndDeadline() {
        XCTAssertEqual(delay(playing: true, checkpoint: 200, deadline: 160, fade: 30), 30)
        XCTAssertEqual(delay(playing: true, checkpoint: 200, deadline: 120, fade: 30), 0.5)
        XCTAssertEqual(delay(playing: true, checkpoint: 200, deadline: 120, fade: 0, motion: true), 0.5)
        XCTAssertEqual(delay(playing: true, checkpoint: 200, deadline: 160, fade: 0), 60)
        XCTAssertEqual(delay(deadline: 160), 60) // Paused audio needs no fade polling.
    }
    func testNightAppearanceAndSnoozeExpiryWakeWithoutPlayback() {
        XCTAssertEqual(delay(night: 37), 37)
        XCTAssertEqual(delay(expired: 0) ?? 0, 20.001, accuracy: 0.0001)
        XCTAssertNil(delay(expired: -21))
    }
}

@MainActor
final class PlaybackMaintenanceTests: XCTestCase {
    private func player(wallClock: @escaping () -> Date = Date.init,
                        monotonicClock: (() -> Double)? = nil) throws -> PlaybackService {
        let suite = "MaintenanceTests-" + UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        addTeardownBlock { defaults.removePersistentDomain(forName: suite) }
        return PlaybackService(defaults: defaults, monotonicClock: monotonicClock, wallClock: wallClock)
    }
    private func awaitPlayback(_ player: PlaybackService) async throws {
        let deadline = ContinuousClock.now.advanced(by: .seconds(4))
        while !player.isPlaying && ContinuousClock.now < deadline { try await Task.sleep(for: .milliseconds(10)) }
        XCTAssertTrue(player.isPlaying, player.errorMessage ?? "Playback did not start")
    }
    private func audio() throws -> URL {
        let url = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString + ".wav")
        addTeardownBlock { try? FileManager.default.removeItem(at: url) }
        let format = try XCTUnwrap(AVAudioFormat(standardFormatWithSampleRate: 44100, channels: 1))
        let buffer = try XCTUnwrap(AVAudioPCMBuffer(pcmFormat: format, frameCapacity: 441000))
        buffer.frameLength = 441000
        try XCTUnwrap(buffer.floatChannelData)[0].update(repeating: 0.01, count: 441000)
        try AVAudioFile(forWriting: url, settings: format.settings).write(from: buffer)
        return url
    }
    func testDisabledFeaturesDoNotReadWallClockOrScheduleIdleWork() throws {
        var reads = 0
        let player = try player(wallClock: { reads += 1; return Date() })
        defer { player.stop() }
        player.setSceneActive(false)
        reads = 0
        for tick in 0..<100 { player.processSleep(at: Double(tick)) }
        XCTAssertEqual(reads, 0)
        XCTAssertNil(player.maintenanceDelay)
        player.setSceneActive(true)
        XCTAssertNil(player.maintenanceDelay)
    }
    func testBackgroundPlaybackUsesElapsedCheckpointDeadlineAndRefreshesForeground() async throws {
        let player = try player()
        defer { player.stop() }
        try player.load(bookID: "maintenance", title: "Maintenance", urls: [audio()])
        player.setSceneActive(false)
        player.play()
        try await awaitPlayback(player)
        XCTAssertGreaterThan(player.maintenanceDelay ?? 0, 4.8)
        try await Task.sleep(for: .milliseconds(250))
        XCTAssertEqual(player.positionSeconds, 0, accuracy: 0.05)
        player.setSceneActive(true)
        XCTAssertGreaterThan(player.positionSeconds, 0.1)
        XCTAssertEqual(try XCTUnwrap(player.maintenanceDelay), 0.5, accuracy: 0.001)
        player.setSceneActive(false) // The app maps both inactive and background here.
        XCTAssertTrue(player.isPlaying)
        XCTAssertGreaterThan(player.maintenanceDelay ?? 0, 4)
        player.pause()
        XCTAssertNil(player.maintenanceDelay)
        player.seek(to: 3)
        XCTAssertEqual(player.positionSeconds, 3, accuracy: 0.001)
        XCTAssertNil(player.maintenanceDelay)
    }
    func testManualSnoozeDucksAndRestoresAndPauseCancelsConfirmation() async throws {
        let player = try player()
        defer { player.stop() }
        try player.load(bookID: "snooze", title: "Snooze", urls: [audio()])
        player.setSleep(minutes: 1)
        player.snoozeSleep()
        try await awaitPlayback(player)
        XCTAssertTrue(player.isPlaying)
        XCTAssertTrue(player.isSnoozeConfirmationPlaying)
        XCTAssertEqual(player.outputGain, 0.25, accuracy: 0.001)
        try await Task.sleep(for: .milliseconds(350))
        XCTAssertFalse(player.isSnoozeConfirmationPlaying)
        XCTAssertEqual(player.outputGain, 1, accuracy: 0.001)
        player.snoozeSleep()
        try await awaitPlayback(player)
        player.pause()
        XCTAssertFalse(player.isSnoozeConfirmationPlaying)
        XCTAssertEqual(player.outputGain, 1, accuracy: 0.001)
        var settings = player.preferences
        settings.sleepSnoozeSound = false
        player.applyPreferences(settings)
        player.snoozeSleep()
        try await awaitPlayback(player)
        XCTAssertFalse(player.isSnoozeConfirmationPlaying)
        XCTAssertEqual(player.outputGain, 1, accuracy: 0.001)
    }
    func testSleepDeadlineAndFadeRemainMonotonicWhileBackgrounded() async throws {
        var now = 100.0
        let player = try player(monotonicClock: { now })
        defer { player.stop() }
        try player.load(bookID: "deadline", title: "Deadline", urls: [audio()])
        player.setSceneActive(false)
        player.setSleep(minutes: 1)
        player.play()
        try await awaitPlayback(player)
        now = 145
        player.processSleep(at: now)
        XCTAssertEqual(player.sleepRemainingSeconds, 15)
        XCTAssertEqual(player.outputGain, PlaybackTimeline.fadeGain(remaining: 15, fadeSeconds: 30), accuracy: 0.001)
        now = 160
        player.processSleep(at: now)
        XCTAssertFalse(player.isPlaying)
        XCTAssertTrue(player.sleepExpired)
        XCTAssertTrue(player.canSnooze)
        player.setSceneActive(false)
        XCTAssertGreaterThan(player.maintenanceDelay ?? 0, 119)
    }

    func testOwnedCoverFeedsSystemArtworkAndRemovalClearsItWithoutPlayback() async throws {
        let player = try player()
        defer { player.stop() }
        try player.load(bookID: "artwork", title: "Artwork", urls: [audio()])
        let image = UIGraphicsImageRenderer(size: CGSize(width: 12, height: 18)).image { context in
            UIColor.orange.setFill()
            context.fill(CGRect(x: 0, y: 0, width: 12, height: 18))
        }
        var reads = 0
        player.updateNowPlayingMetadata(bookID: "artwork", author: "Fixture author", coverURL: nil,
            localCoverID: "owned-cover-1", loadLocalCover: { reads += 1; return image })
        try await Task.sleep(for: .milliseconds(50))
        let artwork = try XCTUnwrap(MPNowPlayingInfoCenter.default().nowPlayingInfo?[MPMediaItemPropertyArtwork] as? MPMediaItemArtwork)
        XCTAssertEqual(artwork.bounds.size, image.size)
        player.updateNowPlayingMetadata(bookID: "artwork", author: "Fixture author", coverURL: nil,
            localCoverID: "owned-cover-1", loadLocalCover: { reads += 1; return image })
        XCTAssertEqual(reads, 1)
        player.updateNowPlayingMetadata(bookID: "artwork", author: "Fixture author", coverURL: nil)
        XCTAssertNil(MPNowPlayingInfoCenter.default().nowPlayingInfo?[MPMediaItemPropertyArtwork])
        XCTAssertFalse(player.isPlaying)
    }

    func testSignificantWallClockChangeStartsEligibleAutoSleepWithoutChangingMonotonicDeadline() async throws {
        let calendar = Calendar.current
        var wall = try XCTUnwrap(calendar.date(from: DateComponents(year: 2026, month: 11, day: 6, hour: 21)))
        let player = try player(wallClock: { wall }, monotonicClock: { 100 })
        defer { player.stop() }
        var settings = player.preferences
        settings.autoSleep = true
        settings.sleepHour = 22
        settings.shakeSnooze = false
        player.applyPreferences(settings)
        try player.load(bookID: "clock", title: "Clock", urls: [audio()])
        player.setSceneActive(false)
        player.play()
        try await awaitPlayback(player)
        XCTAssertNil(player.sleepRemainingSeconds)
        wall = try XCTUnwrap(calendar.date(byAdding: .hour, value: 2, to: wall))
        NotificationCenter.default.post(name: UIApplication.significantTimeChangeNotification, object: nil)
        try await Task.sleep(for: .milliseconds(30))
        XCTAssertEqual(player.sleepRemainingSeconds, settings.sleepMinutes * 60)
        XCTAssertTrue(player.isPlaying)
    }

}
