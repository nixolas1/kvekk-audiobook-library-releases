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
        try await Task.sleep(for: .milliseconds(100))
        let before = player.currentLocation.positionSeconds
        player.handleRemoteSkip(forward: false)
        XCTAssertTrue(player.isPlaying)
        XCTAssertEqual(player.currentLocation.positionSeconds, before - 3, accuracy: 0.08)
    }
    func testSavedLoudnessOnlySelectsDSPOnSpeakerAndRoutesNeverEraseChoice() throws {
        var ports: [AVAudioSession.Port] = [.headphones]
        let player = try player(ports: { ports }); defer { player.stop() }
        player.setLoudness(5)
        XCTAssertEqual(player.preferences.loudnessLevel, 5)
        XCTAssertEqual(player.effectiveLoudnessLevel, 0)
        XCTAssertTrue(player.usesNativePlayback)
        XCTAssertFalse(player.hasDSPGraph)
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
}
