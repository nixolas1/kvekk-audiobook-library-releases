import AVFoundation
import XCTest
@testable import MyAudiobooks

/// Actual simulator rendering and source clocks; no physical-output or power claims.
@MainActor final class NativeLocalPlaybackTests: XCTestCase {
    private func audio(seconds: Double = 1) throws -> URL {
        let url = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString + ".wav")
        addTeardownBlock { try? FileManager.default.removeItem(at: url) }
        let format = try XCTUnwrap(AVAudioFormat(standardFormatWithSampleRate: 16_000, channels: 1))
        let frames = AVAudioFrameCount(seconds * 16_000)
        let buffer = try XCTUnwrap(AVAudioPCMBuffer(pcmFormat: format, frameCapacity: frames))
        buffer.frameLength = frames
        let samples = try XCTUnwrap(buffer.floatChannelData)[0]
        for frame in 0..<Int(frames) { samples[frame] = Float(sin(Double(frame) * 0.1)) * 0.01 }
        try AVAudioFile(forWriting: url, settings: format.settings).write(from: buffer)
        return url
    }

    func testPreparationIsPausedAndInvalidURLsFailSynchronously() throws {
        let player = try NativeLocalPlayback(url: audio(), generation: 7)
        defer { player.stop() }
        XCTAssertFalse(player.isPlaying)
        XCTAssertEqual(player.durationSeconds, 1, accuracy: 0.001)
        XCTAssertEqual(player.positionSeconds, 0, accuracy: 0.001)
        XCTAssertThrowsError(try NativeLocalPlayback(url: URL(string: "https://example.com/book.m4b")!, generation: 8))
        XCTAssertThrowsError(try NativeLocalPlayback(url: URL.temporaryDirectory.appendingPathComponent(UUID().uuidString), generation: 9))
        XCTAssertFalse(player.isPlaying)
    }

    func testSourceClockPauseResumeAndPlayingSeekPreserveGain() async throws {
        let player = try NativeLocalPlayback(url: audio(seconds: 2), generation: 1)
        defer { player.stop() }
        player.gain = 0.25
        try player.play()
        try await Task.sleep(for: .milliseconds(180))
        XCTAssertTrue(player.isPlaying)
        XCTAssertGreaterThan(player.positionSeconds, 0.08)
        player.seek(to: 0.8)
        XCTAssertTrue(player.isPlaying)
        XCTAssertEqual(player.gain, 0.25, accuracy: 0.001)
        player.pause()
        let paused = player.positionSeconds
        // Native live-seek acceptance is 50 ms, not sample-exact synchronous positioning.
        // This rejects the old ~0.18 s cursor and overshoot; pause/resume remain checked below.
        XCTAssertEqual(paused, 0.8, accuracy: 0.05,
                       "Immediate native source cursor; IO buffer: \(AVAudioSession.sharedInstance().ioBufferDuration) s")
        try await Task.sleep(for: .milliseconds(120))
        XCTAssertEqual(player.positionSeconds, paused, accuracy: 0.02)
        try player.play()
        try await Task.sleep(for: .milliseconds(120))
        XCTAssertGreaterThan(player.positionSeconds, paused + 0.04)
    }

    func testSeekToEndPausesWithoutNaturalCompletionAndCanSeekBack() async throws {
        let player = try NativeLocalPlayback(url: audio(), generation: 2)
        defer { player.stop() }
        var completed: [Int] = []
        player.onEnded = { completed.append($0) }
        try player.play()
        player.seek(to: 99)
        XCTAssertFalse(player.isPlaying)
        XCTAssertEqual(player.positionSeconds, player.durationSeconds, accuracy: 0.001)
        XCTAssertThrowsError(try player.play())
        try await Task.sleep(for: .milliseconds(150))
        XCTAssertTrue(completed.isEmpty)
        player.seek(to: -.infinity)
        XCTAssertEqual(player.positionSeconds, 0, accuracy: 0.001)
        XCTAssertFalse(player.isPlaying)
        try player.play()
        XCTAssertTrue(player.isPlaying)
    }

    func testNaturalCompletionCarriesGenerationExactlyOnceAndRetainsEndPosition() async throws {
        let player = try NativeLocalPlayback(url: audio(seconds: 0.2), generation: 42)
        defer { player.stop() }
        var completed: [Int] = []
        var failed = false
        player.onEnded = { completed.append($0) }
        player.onFailure = { _, _ in failed = true }
        try player.play()
        let deadline = ContinuousClock.now + .seconds(3)
        while completed.isEmpty, ContinuousClock.now < deadline { try await Task.sleep(for: .milliseconds(20)) }
        XCTAssertEqual(completed, [42])
        XCTAssertFalse(failed)
        XCTAssertFalse(player.isPlaying)
        XCTAssertEqual(player.positionSeconds, player.durationSeconds, accuracy: 0.001)
        try await Task.sleep(for: .milliseconds(80))
        XCTAssertEqual(completed, [42])
    }

    func testStoppedSelectionCannotFinishNewSelectionOrRestart() async throws {
        let old = try NativeLocalPlayback(url: audio(seconds: 0.12), generation: 1)
        let current = try NativeLocalPlayback(url: audio(seconds: 0.25), generation: 2)
        defer { old.stop(); current.stop() }
        var completed: [Int] = []
        old.onEnded = { completed.append($0) }
        current.onEnded = { completed.append($0) }
        try old.play()
        old.stop()
        old.stop()
        XCTAssertThrowsError(try old.play())
        old.seek(to: 0)
        try current.play()
        let deadline = ContinuousClock.now + .seconds(3)
        while completed.isEmpty, ContinuousClock.now < deadline { try await Task.sleep(for: .milliseconds(20)) }
        XCTAssertEqual(completed, [2])
        XCTAssertFalse(old.isPlaying)
    }
}
