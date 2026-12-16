import AVFoundation
import XCTest
@testable import MyAudiobooks

@MainActor private final class RemoteIntentSource: RemoteAudioAssetSource {
    let asset: AVURLAsset
    let durationSeconds: Double
    let identity = UUID().uuidString
    private(set) var isValid = true

    init(file: URL = URL(fileURLWithPath: "/not-a-real-file.m4b"), duration: Double = 30) {
        asset = AVURLAsset(url: file)
        durationSeconds = duration
    }

    func invalidate() {
        isValid = false
        asset.cancelLoading()
    }
}

@MainActor private final class DelayedRemoteOutput: RemoteAudioOutput {
    var onChange: (() -> Void)?
    var onEnd: (() -> Void)?
    var onFailure: (() -> Void)?
    var position: Double = 0
    var playing = false
    var waiting = false
    var volume: Float = 1
    var playRates: [Float] = []
    private(set) var seeks: [(Double, @MainActor (Bool) -> Void)] = []

    func play(rate: Float) {
        playRates.append(rate)
        playing = !waiting
        onChange?()
    }

    func pause() { playing = false }
    func seek(to position: Double, completion: @escaping @MainActor (Bool) -> Void) { seeks.append((position, completion)) }
    func stop() { playing = false }
    func settle(_ index: Int, finished: Bool = true) throws {
        guard seeks.indices.contains(index) else { throw XCTIssueError.missingSeek }
        let (destination, resume) = seeks[index]
        if finished { position = destination }
        resume(finished)
    }

    private enum XCTIssueError: Error { case missingSeek }
}

@MainActor final class RemotePlaybackIntentTests: XCTestCase {
    private final class FixtureReceiver: CastPlaybackRouting {
        var active = true
        var position = 0.0
        var receivedRates: [Float] = []
        func play() {}
        func pause() {}
        func seek(track: Int, position: Double, autoplay: Bool) { self.position = position }
        func setRate(_ rate: Float) { receivedRates.append(rate) }
        func setVolume(_ volume: Float) {}
        func stop() {}
        func revokeSelection() {}
    }

    func testReceiverPlayNeedsConfirmationAndRequestFailureClearsIntent() throws {
        let player = try service(outputs: [])
        let fixture = try XCTUnwrap(Bundle(for: Self.self).url(forResource: "chapters", withExtension: "m4b"))
        try player.load(bookID: "cast", title: "Fixture", urls: [fixture])
        let receiver = FixtureReceiver()
        player.castRouting = receiver
        defer { player.castRouting = nil; player.stop() }
        var events: [String] = []
        player.onHistoryEvent = { events.append($0.kind) }
        player.setRate(1.75)
        XCTAssertEqual(receiver.receivedRates.last, 1.75)
        player.setRate(2.5)
        XCTAssertEqual(receiver.receivedRates.last, 1.75)
        player.play()
        XCTAssertTrue(player.playbackRequested)
        XCTAssertFalse(player.isPlaying)
        player.cancelPendingOutputPlayback()
        XCTAssertFalse(player.playbackRequested)
        XCTAssertTrue(events.isEmpty)
        player.play()
        player.receiveCastState(track: 0, position: 0, playing: false, finished: false)
        XCTAssertTrue(events.isEmpty)
        player.receiveCastState(track: 0, position: 0.1, playing: true, finished: false)
        player.receiveCastState(track: 0, position: 0.2, playing: true, finished: false)
        XCTAssertEqual(events, ["play"])
        XCTAssertTrue(player.isPlaying)
    }

    private func service(outputs: [DelayedRemoteOutput], clock: (() -> TimeInterval)? = nil) throws -> PlaybackService {
        let suite = "RemotePlaybackIntentTests." + UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        addTeardownBlock { defaults.removePersistentDomain(forName: suite) }
        var index = 0
        return PlaybackService(defaults: defaults, monotonicClock: clock, makeRemotePlayback: { source in
            guard outputs.indices.contains(index) else {
                XCTFail("Stale resolutions cannot create a renderer.")
                return RemoteAudioPlayback(source: source, output: DelayedRemoteOutput())
            }
            defer { index += 1 }
            return RemoteAudioPlayback(source: source, output: outputs[index])
        })
    }

    func testLocalImportRejectsDirectLinksAndManualCommandsInvalidatePendingLookups() throws {
        let player = try service(outputs: [])
        defer { player.stop() }
        let first = player.beginManualPlayRequest()
        XCTAssertNotEqual(first, player.beginManualPlayRequest())
        let second = player.manualIntentGeneration
        player.pause()
        XCTAssertNotEqual(second, player.manualIntentGeneration)
        let link = try XCTUnwrap(URL(string: "https://fixture.invalid/sound.m4b"))
        XCTAssertThrowsError(try player.load(bookID: "local", title: "Local", urls: [link])) { error in
            XCTAssertTrue(error.localizedDescription.contains("This import"))
        }
    }

    func testStreamingPaceAndHistoryFollowConfirmedOutputWithoutOverwritingLocalSpeed() async throws {
        let output = DelayedRemoteOutput()
        output.waiting = true
        let player = try service(outputs: [output])
        defer { player.stop() }
        player.setRate(2.75)
        var events: [String] = []
        player.onHistoryEvent = { events.append($0.kind) }
        try await player.loadRemote(bookID: "remote", title: "Remote", tracks: [.init(title: "A", duration: 30)],
                                    position: 3) { _ in RemoteIntentSource() }
        try output.settle(0)
        XCTAssertEqual(player.maximumRate, 2)
        XCTAssertEqual(player.effectiveRate, 2)
        // The chapter timer rounds the 13.5 seconds at 2× up to a full displayed second.
        XCTAssertEqual(try XCTUnwrap(player.sleepChapterOptions.first).remaining, 14)
        player.setRate(2.5)
        XCTAssertEqual(player.preferences.rate, 2.75)
        player.play()
        try await eventually { output.playRates.last == 2 }
        XCTAssertTrue(player.playbackRequested)
        XCTAssertFalse(player.isPlaying)
        XCTAssertTrue(events.isEmpty)
        output.waiting = false
        output.playing = true
        output.onChange?()
        XCTAssertTrue(player.isPlaying)
        XCTAssertEqual(events, ["play"])
        output.playing = false
        output.waiting = true
        output.onChange?()
        XCTAssertTrue(player.playbackRequested)
        XCTAssertFalse(player.isPlaying)
        output.waiting = false
        output.playing = true
        output.onChange?()
        XCTAssertEqual(events, ["play"])
        player.stop()
        XCTAssertEqual(player.effectiveRate, 2.75)
    }

    func testSnoozingAStreamWaitsForAudioBeforeDuckingAndPauseRestoresGain() async throws {
        var now = 100.0
        let output = DelayedRemoteOutput()
        let player = try service(outputs: [output], clock: { now })
        defer { player.stop() }
        var preferences = player.preferences
        preferences.sleepSnoozeSound = true
        preferences.shakeSnooze = false
        player.applyPreferences(preferences)
        try await player.loadRemote(bookID: "sleep", title: "Sleep", tracks: [.init(title: "A", duration: 30)]) { _ in
            RemoteIntentSource()
        }
        try output.settle(0)
        player.setSleep(minutes: 1)
        now += 60
        player.processSleep(at: now)
        XCTAssertTrue(player.canSnooze)
        output.waiting = true
        player.snoozeSleep()
        try await eventually { !output.playRates.isEmpty }
        XCTAssertFalse(player.isSnoozeConfirmationPlaying)
        XCTAssertEqual(output.volume, 1)
        output.waiting = false
        output.playing = true
        output.onChange?()
        XCTAssertTrue(player.isSnoozeConfirmationPlaying)
        XCTAssertEqual(output.volume, 0.25)
        player.pause()
        XCTAssertFalse(player.isSnoozeConfirmationPlaying)
        XCTAssertEqual(output.volume, 1)
    }

    private func eventually(_ ready: @escaping @MainActor () -> Bool,
                            file: StaticString = #filePath, line: UInt = #line) async throws {
        let until = ContinuousClock.now + .seconds(5)
        while !ready(), ContinuousClock.now < until { try await Task.sleep(for: .milliseconds(15)) }
        XCTAssertTrue(ready(), file: file, line: line)
    }

    func testDelayedSeekUsesLatestPlayPauseSpeedAndOnlyCurrentCompletion() throws {
        let output = DelayedRemoteOutput()
        let renderer = RemoteAudioPlayback(source: RemoteIntentSource(), output: output)
        defer { renderer.stop() }
        var settlements: [Int] = []
        var ends = 0
        renderer.onEnded = { ends += 1 }
        renderer.seek(11, autoplay: false, rate: 1) { settlements.append(0) }
        renderer.play(rate: 1.25)
        renderer.setRate(1.5)
        XCTAssertEqual(renderer.position, 11)
        XCTAssertTrue(renderer.buffering)
        XCTAssertFalse(renderer.isPlaying)
        XCTAssertTrue(output.playRates.isEmpty)
        try output.settle(0)
        XCTAssertEqual(output.playRates, [1.5])
        XCTAssertTrue(renderer.isPlaying)
        output.position = 11.5
        output.onChange?()

        renderer.seek(15, autoplay: true, rate: 1) { settlements.append(1) }
        renderer.seek(20, autoplay: true, rate: 1) { settlements.append(2) }
        renderer.pause()
        try output.settle(1, finished: false)
        XCTAssertEqual(renderer.position, 20)
        XCTAssertTrue(renderer.buffering)
        try output.settle(2)
        XCTAssertEqual(settlements, [0, 2])
        XCTAssertEqual(output.playRates, [1.5])
        XCTAssertFalse(renderer.isPlaying)
        XCTAssertFalse(renderer.buffering)
        renderer.play(rate: 1)
        output.onEnd?()
        XCTAssertEqual(ends, 0, "A late item-end cannot reuse pre-seek output evidence.")
        output.position = 21
        output.onChange?()
        output.onEnd?()
        output.onEnd?()
        XCTAssertEqual(ends, 1)
    }

    func testSavedPositionSurvivesBufferingAndOnlySettledMovesReachHistoryOrSync() async throws {
        let output = DelayedRemoteOutput()
        let player = try service(outputs: [output])
        defer { player.stop() }
        var checkpoints: [Double] = [], intents: [Double] = []
        var events: [PlaybackHistoryEvent] = []
        var started = 0, heard = 0
        player.onCheckpoint = { _, _, value in checkpoints.append(value) }
        player.onHistoryEvent = { events.append($0) }
        player.onPlaybackPositionIntent = { _, _, value, _ in intents.append(value) }
        player.onPlaybackStarted = { _ in started += 1 }
        player.onConfirmedListening = { _, _, _, _ in heard += 1 }
        try await player.loadRemote(bookID: "saved", title: "One", tracks: [.init(title: "A", duration: 30)],
                                    position: 17) { _ in RemoteIntentSource() }
        XCTAssertTrue(player.streamingBuffering)
        XCTAssertEqual(player.positionSeconds, 17)
        player.togglePlayback()
        XCTAssertTrue(player.playbackRequested)
        XCTAssertFalse(player.isPlaying)
        output.onChange?()
        player.checkpointProgress()
        player.togglePlayback()
        XCTAssertFalse(player.playbackRequested)
        XCTAssertFalse(player.isPlaying)
        XCTAssertTrue(checkpoints.isEmpty)
        XCTAssertEqual(player.currentLocation.positionSeconds, 17)
        try output.settle(0)
        XCTAssertEqual(checkpoints, [17])
        XCTAssertTrue(output.playRates.isEmpty)
        XCTAssertEqual(started, 0)
        XCTAssertEqual(heard, 0)

        player.seek(to: 19)
        player.seek(to: 23)
        try output.settle(1, finished: false)
        player.checkpointProgress()
        XCTAssertEqual(checkpoints, [17])
        XCTAssertTrue(events.isEmpty)
        XCTAssertTrue(intents.isEmpty)
        try output.settle(2)
        XCTAssertEqual(checkpoints, [17, 23])
        XCTAssertEqual(events.map(\.kind), ["seek"])
        XCTAssertEqual(events.first?.before?.positionSeconds, 17)
        XCTAssertEqual(events.first?.location.positionSeconds, 23)
        XCTAssertEqual(intents, [23])

        player.seek(to: 29)
        try output.settle(3, finished: false)
        XCTAssertFalse(player.isProviderStreaming)
        XCTAssertEqual(player.positionSeconds, 23)
        XCTAssertEqual(checkpoints.last, 23)
        XCTAssertEqual(intents, [23])
        XCTAssertEqual(events.count, 1)
        XCTAssertNotNil(player.errorMessage)
    }

    func testPausedCrossTrackLoadCannotAutoplayOrAcceptOlderResolverResults() async throws {
        let first = DelayedRemoteOutput(), next = DelayedRemoteOutput()
        let player = try service(outputs: [first, next])
        defer { player.stop() }
        let tracks = ["One", "Two", "Three"].map { RemoteAudioTrack(title: $0, duration: 30) }
        var delayed: [Int: CheckedContinuation<RemoteIntentSource, Error>] = [:]
        var history: [PlaybackHistoryEvent] = []
        var completed = 0
        player.onHistoryEvent = { history.append($0) }
        player.onCompleted = { _ in completed += 1 }
        try await player.loadRemote(bookID: "remote", title: "Saved", tracks: tracks, position: 8) { index in
            if index == 0 { return RemoteIntentSource() }
            let source: RemoteIntentSource = try await withCheckedThrowingContinuation { delayed[index] = $0 }
            return source
        }
        try first.settle(0)
        player.play()
        try await eventually { player.isPlaying }
        XCTAssertEqual(history.map(\.kind), ["play"])
        history.removeAll()
        first.position = 9
        first.onChange?()
        player.seek(trackIndex: 1, positionSeconds: 6)
        try await eventually { delayed[1] != nil }
        XCTAssertTrue(player.playbackRequested)
        XCTAssertFalse(player.isPlaying)
        XCTAssertTrue(player.streamingBuffering)
        player.seek(trackIndex: 2, positionSeconds: 12)
        try await eventually { delayed[2] != nil }
        player.togglePlayback()
        XCTAssertFalse(player.playbackRequested)
        let obsolete = RemoteIntentSource()
        delayed.removeValue(forKey: 1)?.resume(returning: obsolete)
        try await eventually { !obsolete.isValid }
        XCTAssertTrue(history.isEmpty)
        XCTAssertTrue(player.streamingBuffering)
        delayed.removeValue(forKey: 2)?.resume(returning: RemoteIntentSource())
        try await eventually { next.seeks.count == 1 }
        first.onEnd?()
        first.onFailure?()
        XCTAssertEqual(completed, 0)
        XCTAssertTrue(player.isProviderStreaming)
        XCTAssertEqual(player.positionSeconds, 12)
        XCTAssertTrue(history.isEmpty)
        try next.settle(0)
        XCTAssertTrue(next.playRates.isEmpty)
        XCTAssertFalse(player.isPlaying)
        XCTAssertEqual(history.map(\.kind), ["seek"])
        XCTAssertEqual(history.first?.before?.trackIndex, 0)
        XCTAssertEqual(history.first?.before?.positionSeconds, 9)
        XCTAssertEqual(history.first?.location.trackIndex, 2)
        XCTAssertEqual(history.first?.location.positionSeconds, 12)

        player.seek(trackIndex: 1, positionSeconds: 4)
        try await eventually { delayed[1] != nil }
        player.seek(to: 14)
        delayed.removeValue(forKey: 1)?.resume(throwing: URLError(.cancelled))
        try next.settle(1)
        await Task.yield()
        XCTAssertNil(player.errorMessage)
        XCTAssertTrue(player.isProviderStreaming)
        XCTAssertEqual(player.currentTrackIndex, 2)
        XCTAssertEqual(player.positionSeconds, 14)
    }

    func testEarlierInitialResolutionCannotTakeOverWhenANewerBookIsPending() async throws {
        let output = DelayedRemoteOutput()
        let player = try service(outputs: [output])
        defer { player.stop() }
        let tracks = [RemoteAudioTrack(title: "Track", duration: 30)]
        var requests: [String: CheckedContinuation<RemoteIntentSource, Never>] = [:]
        func select(_ id: String) async throws {
            try await player.loadRemote(bookID: id, title: id, tracks: tracks, position: 11) { _ in
                let source: RemoteIntentSource = await withCheckedContinuation { requests[id] = $0 }
                return source
            }
        }
        let older = Task { try await select("older") }
        try await eventually { requests["older"] != nil }
        let latest = Task { try await select("latest") }
        try await eventually { requests["latest"] != nil }
        let stale = RemoteIntentSource()
        requests.removeValue(forKey: "older")?.resume(returning: stale)
        do { try await older.value; XCTFail("A prior request replaced the user's newer selection.") }
        catch { XCTAssertFalse(stale.isValid) }
        XCTAssertNil(player.currentBookID)
        XCTAssertTrue(output.seeks.isEmpty)
        requests.removeValue(forKey: "latest")?.resume(returning: RemoteIntentSource())
        try await latest.value
        try output.settle(0)
        XCTAssertEqual(player.currentBookID, "latest")
        XCTAssertEqual(player.positionSeconds, 11)
    }

    func testNativeAVPlayerImmediatelyPlaysFromSavedOffsetUsingOnlyBundledAudio() async throws {
        let fixture = try XCTUnwrap(Bundle(for: Self.self).url(forResource: "tone", withExtension: "m4b"))
        let name = "RemotePlaybackIntentTests." + UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: name))
        defer { defaults.removePersistentDomain(forName: name) }
        let player = PlaybackService(defaults: defaults)
        defer { player.stop() }
        var checkpoints: [Double] = []
        player.onCheckpoint = { _, _, position in checkpoints.append(position) }
        try await player.loadRemote(bookID: "local-proof", title: "Local", tracks: [.init(title: "One", duration: 3)],
                                    position: 0.8) { _ in RemoteIntentSource(file: fixture, duration: 3) }
        player.play()
        try await eventually { player.isPlaying && player.currentLocation.positionSeconds > 1.05 }
        player.pause()
        XCTAssertFalse(player.playbackRequested)
        XCTAssertFalse(player.isPlaying)
        XCTAssertEqual(try XCTUnwrap(checkpoints.first), 0.8, accuracy: 0.05)
        XCTAssertTrue(checkpoints.allSatisfy { $0 >= 0.74 })
    }
}
