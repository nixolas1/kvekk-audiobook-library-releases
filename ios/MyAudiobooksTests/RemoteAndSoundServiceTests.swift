import AVFoundation
import XCTest
@testable import MyAudiobooks

@MainActor final class RemoteAndSoundServiceTests: XCTestCase {
    private func player(ports: @escaping () -> [AVAudioSession.Port] = { [.builtInSpeaker] }) throws -> PlaybackService {
        let suite = "RemoteSoundTests." + UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        addTeardownBlock { defaults.removePersistentDomain(forName: suite) }
        let player = PlaybackService(defaults: defaults, outputPorts: ports)
        var settings = player.preferences
        settings.resumeRewindEnabled = false; settings.shakeSnooze = false
        settings.backwardSeconds = 3; settings.forwardSeconds = 5
        player.applyPreferences(settings)
        let url = URL.temporaryDirectory.appending(path: UUID().uuidString + ".wav")
        addTeardownBlock { try? FileManager.default.removeItem(at: url) }
        let format = try XCTUnwrap(AVAudioFormat(standardFormatWithSampleRate: 16000, channels: 1))
        let buffer = try XCTUnwrap(AVAudioPCMBuffer(pcmFormat: format, frameCapacity: 160000))
        buffer.frameLength = 160000
        buffer.floatChannelData![0].update(repeating: 0.01, count: 160000)
        try AVAudioFile(forWriting: url, settings: format.settings).write(from: buffer)
        try player.load(bookID: "remote", title: "Remote", urls: [url, url], positionSeconds: 4)
        return player
    }
    func testRemoteButtonsUseAsymmetricIntervalsAcrossFilesWithoutStartingPausedAudio() throws {
        let player = try player(); defer { player.stop() }
        var actions: [String] = []; player.onHistoryEvent = { actions.append($0.kind) }
        player.handleRemoteSkip(forward: true)
        XCTAssertEqual(player.bookPositionSeconds!, 9, accuracy: 0.001)
        player.handleRemoteSkip(forward: true)
        XCTAssertEqual(player.currentTrackIndex, 1)
        XCTAssertEqual(player.positionSeconds, 4, accuracy: 0.001)
        player.handleRemoteSkip(forward: false)
        XCTAssertEqual(player.bookPositionSeconds!, 11, accuracy: 0.001)
        XCTAssertFalse(player.isPlaying)
        XCTAssertEqual(actions, ["skip_forward", "skip_forward", "skip_back"])
        for _ in 0..<10 { player.handleRemoteSkip(forward: false) }
        XCTAssertEqual(player.bookPositionSeconds!, 0, accuracy: 0.001)
        for _ in 0..<10 { player.handleRemoteSkip(forward: true) }
        XCTAssertEqual(player.bookPositionSeconds!, 20, accuracy: 0.001)
        XCTAssertNil(player.consumeCompletedBook(), "Remote seek-to-end is not natural completion")
    }
    func testSeekBeginJumpsOnceEndOnlyRearmsAndLivePlaybackContinues() async throws {
        let player = try player(); defer { player.stop() }
        var actions: [String] = []; player.onHistoryEvent = { actions.append($0.kind) }
        player.handleRemoteSeek(forward: true, began: true)
        player.handleRemoteSeek(forward: true, began: true)
        XCTAssertEqual(player.bookPositionSeconds!, 9, accuracy: 0.001)
        player.handleRemoteSeek(forward: true, began: false)
        XCTAssertEqual(actions, ["skip_forward"])
        player.handleRemoteSeek(forward: false, began: true)
        XCTAssertEqual(player.bookPositionSeconds!, 6, accuracy: 0.001)
        player.handleRemoteSeek(forward: false, began: false)
        player.play()
        let deadline = ContinuousClock.now + .seconds(5)
        while (!player.isPlaying || player.currentLocation.positionSeconds <= 6), ContinuousClock.now < deadline {
            try await Task.sleep(for: .milliseconds(20))
        }
        XCTAssertTrue(player.isPlaying, player.errorMessage ?? "The audio session never activated.")
        let before = player.currentLocation.positionSeconds
        XCTAssertGreaterThan(before, 6)
        player.handleRemoteSkip(forward: false)
        XCTAssertTrue(player.isPlaying)
        XCTAssertEqual(player.currentLocation.positionSeconds, before - 3, accuracy: 0.08)
    }
    func testSavedLoudnessSelectsLocalDSPAcrossOutputsAndRoutesNeverEraseChoice() throws {
        var ports: [AVAudioSession.Port] = [.headphones]
        let player = try player(ports: { ports }); defer { player.stop() }
        player.setLoudness(5)
        XCTAssertEqual(player.preferences.loudnessLevel, 5)
        XCTAssertEqual(player.effectiveLoudnessLevel, 5)
        XCTAssertFalse(player.usesNativePlayback)
        XCTAssertTrue(player.hasDSPGraph)
        ports = [.builtInSpeaker]
        player.applyPreferences(player.preferences)
        XCTAssertEqual(player.effectiveLoudnessLevel, 5)
        XCTAssertFalse(player.nativePlaybackEligible)
        XCTAssertTrue(player.hasDSPGraph)
        ports = [.airPlay]
        player.applyPreferences(player.preferences)
        XCTAssertEqual(player.effectiveLoudnessLevel, 0)
        XCTAssertEqual(player.preferences.loudnessLevel, 5)
        XCTAssertTrue(player.usesNativePlayback)
        XCTAssertFalse(player.hasDSPGraph)
    }

    func testLegacyEQInheritsPortableSoundUntilEditedThenRestoresTheWholeRoute() throws {
        let suite = "OutputSoundFixture." + UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        defaults.set(Data(#"{"speaker":{"enabled":true,"gains":[2,0,0,0,0]}}"#.utf8), forKey: OutputEqualizerStore.key)
        var route: (String, String)? = ("speaker", "Phone")
        let player = PlaybackService(defaults: defaults, outputRoute: { route })
        defer { player.stop() }
        var portable = player.preferences
        portable.rememberOutputEQ = true
        portable.pitchSemitones = 1
        portable.balance = -0.25
        player.applyPreferences(portable)
        XCTAssertEqual(player.eqGains.first, 2)
        XCTAssertEqual(player.pitchSemitones, 1)
        XCTAssertEqual(player.balance, -0.25)
        player.setPitch(3)
        player.setBalance(0.5)
        player.setEQ(gains: [4, 0, 0, 0, 0])
        player.setLoudness(4)
        route = ("cable", "Headphones")
        player.applyPreferences(player.preferences)
        XCTAssertEqual(player.pitchSemitones, 1)
        XCTAssertEqual(player.balance, -0.25)
        XCTAssertEqual(player.preferences.loudnessLevel, 4)
        player.setPitch(-2)
        player.setBalance(-0.75)
        route = nil
        player.applyPreferences(player.preferences)
        player.setBalance(1)
        player.setPitch(6)
        XCTAssertEqual(player.preferences.balance, -0.25)
        XCTAssertEqual(player.preferences.pitchSemitones, 1)
        XCTAssertEqual(player.balance, -0.25)
        XCTAssertEqual(player.pitchSemitones, 1)
        route = ("speaker", "Phone")
        let restored = PlaybackService(defaults: defaults, outputRoute: { route })
        defer { restored.stop() }
        XCTAssertEqual(restored.eqGains.first, 4)
        XCTAssertEqual(restored.pitchSemitones, 3)
        XCTAssertEqual(restored.balance, 0.5)
        route = ("cable", "Headphones")
        restored.applyPreferences(restored.preferences)
        XCTAssertEqual(restored.pitchSemitones, -2)
        XCTAssertEqual(restored.balance, -0.75)
        XCTAssertEqual(restored.preferences.loudnessLevel, 4)
    }
}
