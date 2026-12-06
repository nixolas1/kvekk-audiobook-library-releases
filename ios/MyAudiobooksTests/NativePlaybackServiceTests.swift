import AVFoundation
import XCTest
@testable import MyAudiobooks

@MainActor
final class NativePlaybackServiceTests: XCTestCase {
    private func fixture() throws -> URL {
        let url = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString + ".wav")
        let format = try XCTUnwrap(AVAudioFormat(standardFormatWithSampleRate: 44100, channels: 1))
        let buffer = try XCTUnwrap(AVAudioPCMBuffer(pcmFormat: format, frameCapacity: 441000))
        buffer.frameLength = buffer.frameCapacity
        buffer.floatChannelData![0].initialize(repeating: 0.001, count: Int(buffer.frameLength))
        let file = try AVAudioFile(forWriting: url, settings: format.settings)
        try file.write(from: buffer)
        addTeardownBlock { try? FileManager.default.removeItem(at: url) }
        return url
    }
    private func defaults() -> UserDefaults {
        let name = "NativePlaybackServiceTests." + UUID().uuidString
        let defaults = UserDefaults(suiteName: name)!
        addTeardownBlock { defaults.removePersistentDomain(forName: name) }
        return defaults
    }
    func testNeutralPlaybackCreatesNoDSPAndLiveEffectsKeepSourceAndHistory() async throws {
        let player = PlaybackService(defaults: defaults())
        defer { player.stop() }
        var settings = player.preferences
        settings.resumeRewindEnabled = false; settings.shakeSnooze = false
        player.applyPreferences(settings)
        try player.load(bookID: "native", title: "Native", urls: [fixture()], positionSeconds: 2)
        XCTAssertTrue(player.usesNativePlayback)
        XCTAssertFalse(player.hasDSPGraph)
        var events = [String]()
        player.onHistoryEvent = { events.append($0.kind) }
        var starts = 0
        player.onPlaybackStarted = { _ in starts += 1 }
        player.play()
        try await Task.sleep(for: .milliseconds(150))
        let before = player.currentLocation.positionSeconds
        player.setRate(1.25)
        XCTAssertFalse(player.usesNativePlayback)
        XCTAssertTrue(player.hasDSPGraph)
        XCTAssertTrue(player.isPlaying)
        XCTAssertEqual(player.currentLocation.positionSeconds, before, accuracy: 0.12)
        XCTAssertEqual(starts, 1)
        XCTAssertEqual(events, ["play"])
        player.setRate(1)
        XCTAssertFalse(player.usesNativePlayback) // Return at a safe pause boundary.
        player.pause()
        let paused = player.currentLocation.positionSeconds
        XCTAssertTrue(player.usesNativePlayback)
        XCTAssertFalse(player.hasDSPGraph)
        XCTAssertFalse(player.isPlaying)
        XCTAssertEqual(player.currentLocation.positionSeconds, paused, accuracy: 0.001)
        XCTAssertEqual(events, ["play", "pause"])
        player.seek(to: 4)
        XCTAssertEqual(player.currentLocation.positionSeconds, 4, accuracy: 0.001)
        XCTAssertFalse(player.isPlaying)
    }
    func testRememberedEffectiveOutputProfileSelectsDSPAndFlatProfilePermitsNative() throws {
        let defaults = defaults()
        let profiles = OutputEqualizerStore(defaults: defaults)
        profiles.save(OutputEqualizerPreset(enabled: true, gains: [3, 0, 0, 0, 0]), for: "fixture-route")
        let player = PlaybackService(defaults: defaults, outputRoute: { ("fixture-route", "Fixture output") })
        defer { player.stop() }
        var settings = player.preferences
        settings.rememberOutputEQ = true; settings.eqEnabled = false
        player.applyPreferences(settings)
        try player.load(bookID: "profile", title: "Profile", urls: [fixture()])
        XCTAssertTrue(player.eqEnabled)
        XCTAssertFalse(player.nativePlaybackEligible)
        XCTAssertTrue(player.hasDSPGraph)
        player.setEQ(gains: [0, 0, 0, 0, 0])
        XCTAssertTrue(player.nativePlaybackEligible)
        player.pause()
        XCTAssertTrue(player.usesNativePlayback)
        player.setBalance(0.5)
        XCTAssertFalse(player.usesNativePlayback)
        XCTAssertTrue(player.hasDSPGraph)
    }
    func testSleepPaceUsesDSPWhileVolumeFadeAloneRemainsNative() throws {
        var now = 100.0
        let player = PlaybackService(defaults: defaults(), monotonicClock: { now })
        defer { player.stop() }
        try player.load(bookID: "sleep-native", title: "Sleep", urls: [fixture()])
        var settings = player.preferences
        settings.shakeSnooze = false; settings.sleepModeEnabled = false; settings.sleepFadeSeconds = 30
        player.applyPreferences(settings)
        player.setSleep(minutes: 1)
        now = 145
        player.processSleep(at: now)
        XCTAssertTrue(player.usesNativePlayback)
        XCTAssertEqual(player.outputGain, PlaybackTimeline.fadeGain(remaining: 15, fadeSeconds: 30), accuracy: 0.001)
        settings.sleepModeEnabled = true; settings.sleepRate = 0.8
        player.applyPreferences(settings)
        XCTAssertTrue(player.hasDSPGraph)
        XCTAssertEqual(player.effectiveRate, 0.8)
        player.setSleep(minutes: nil)
        player.pause()
        XCTAssertTrue(player.usesNativePlayback)
        XCTAssertEqual(player.outputGain, 1, accuracy: 0.001)
    }

}
