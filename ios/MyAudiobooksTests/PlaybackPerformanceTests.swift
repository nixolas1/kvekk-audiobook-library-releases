import AVFoundation
import Darwin
import MediaPlayer
import SwiftData
import XCTest
import UIKit
@testable import MyAudiobooks

/// Matched optimized simulator scenarios. CPU is the whole app-host process,
/// never adjusted by subtracting idle. Service background policy is selected
/// explicitly; these tests do not establish phone energy use or audible output.
@MainActor
final class PlaybackPerformanceTests: XCTestCase {
    func testBackgroundNeutralPlaybackMeasurement() async throws { try await measure() }
    func testBackgroundAACPlaybackMeasurement() async throws { try await measure(aac: true) }
    func testNativeAVPlayerAACDiagnosticMeasurement() async throws { try await measure(aac: true, avPlayer: true) }
    func testNativeAVAudioPlayerAACDiagnosticMeasurement() async throws { try await measure(aac: true, native: true) }
    func testIdleHostMeasurement() async throws { try await measure(idle: true) }
    func testMinimalGraphDiagnosticMeasurement() async throws { try await measure(direct: true) }
    func testRequested46msBufferDiagnosticMeasurement() async throws { try await measure(requestedBuffer: 0.0464) }

    func testPrepareOptInStandaloneFixture() async throws {
        let marker = URL.documentsDirectory.appending(path: "cpu-fixture-authorization.json")
        guard let data = try? Data(contentsOf: marker),
              let authorization = try? JSONSerialization.jsonObject(with: data) as? [String: String],
              authorization["simulatorUDID"] == ProcessInfo.processInfo.environment["SIMULATOR_UDID"] else {
            throw XCTSkip("Standalone fixture preparation requires a task-owned simulator authorization marker")
        }
        defer { try? FileManager.default.removeItem(at: marker) }
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let configuration = ModelConfiguration(schema: schema)
        let database = try ModelContainer(for: schema, migrationPlan: LibraryMigrationPlan.self, configurations: [configuration])
        let library = try LibraryStore(container: database)
        guard library.books.isEmpty else { throw XCTSkip("Standalone preparation never changes a pre-existing library") }
        let input = FileManager.default.temporaryDirectory.appending(path: "Original CPU fixture.m4a")
        defer { try? FileManager.default.removeItem(at: input) }
        try writeAudio(to: input, aac: true, seconds: 600)
        let importedID = await library.importAudio([input], titleOverride: "Original CPU fixture")
        let id = try XCTUnwrap(importedID)
        library.markPlayed(bookID: id)
        let book = try XCTUnwrap(library.books.first { $0.id == id })
        XCTAssertTrue(library.hasAudio(book))
        XCTAssertGreaterThan(book.tracks.first?.duration ?? 0, 590)
        let note: [String: Any] = ["bookID": id, "title": book.title, "audioURL": try XCTUnwrap(library.urls(for: book).first).path,
            "durationSeconds": book.tracks.first?.duration ?? 0, "simulatorUDID": authorization["simulatorUDID"] ?? ""]
        try JSONSerialization.data(withJSONObject: note, options: [.sortedKeys]).write(to: URL.documentsDirectory.appending(path: "cpu-fixture-identity.json"), options: .atomic)
        print("KVEKK_STANDALONE_FIXTURE " + id)
    }

    private func measure(aac: Bool = false, idle: Bool = false, direct: Bool = false,
                         requestedBuffer: Double? = nil, native: Bool = false, avPlayer: Bool = false) async throws {
        let root = FileManager.default.temporaryDirectory.appending(path: "PlaybackBenchmark-" + UUID().uuidString)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: root) }
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let configuration = ModelConfiguration(schema: schema, url: root.appending(path: "library.store"))
        let database = try ModelContainer(for: schema, migrationPlan: LibraryMigrationPlan.self, configurations: [configuration])
        let store = try LibraryStore(container: database, audioRoot: root.appending(path: "audio"))
        let audio = root.appending(path: aac ? "neutral.m4a" : "neutral.wav")
        try writeAudio(to: audio, aac: aac)
        let book = LibraryBook(title: "Original benchmark signal", author: "QA fixture", tracks: [AudioTrack(filename: audio.lastPathComponent, title: "Signal", duration: 90)])
        store.context.insert(book)
        try store.context.save()
        try store.reload()
        let suite = "PlaybackBenchmark-" + UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let session = AVAudioSession.sharedInstance()
        let originalPreferredBuffer = session.preferredIOBufferDuration
        if let requestedBuffer { try session.setPreferredIOBufferDuration(requestedBuffer) }
        defer { try? session.setPreferredIOBufferDuration(originalPreferredBuffer) }
        var wallReads = 0
        let player = PlaybackService(defaults: defaults, wallClock: { wallReads += 1; return Date() })
        defer { player.stop() }
        var settings = player.preferences
        settings.resumeRewindEnabled = false
        settings.shakeSnooze = false
        settings.autoSleep = false
        settings.nighttimeBlackTheme = false
        player.applyPreferences(settings)
        var checkpoints: [TimeInterval] = []
        func save(_ position: Double) {
            checkpoints.append(ProcessInfo.processInfo.systemUptime)
            store.checkpoint(bookID: book.id, trackIndex: 0, position: position)
        }
        player.onCheckpoint = { _, _, position in save(position) }
        var diagnostic: (any DiagnosticPlaybackProbe)?
        var diagnosticTimer: Timer?
        defer { diagnosticTimer?.invalidate(); diagnostic?.stop() }
        if direct || native || avPlayer {
            let probe: any DiagnosticPlaybackProbe
            if avPlayer { probe = NativeAVPlayerProbe(url: audio) }
            else if native { probe = try NativeAudioPlayerProbe(url: audio) }
            else { probe = try DirectGraphProbe(url: audio) }
            diagnostic = probe
            try probe.play()
            diagnosticTimer = Timer(timeInterval: PlaybackMaintenanceSchedule.checkpointInterval, repeats: true) { _ in
                Task { @MainActor in
                    let position = probe.position
                    save(position)
                    MPNowPlayingInfoCenter.default().nowPlayingInfo = [MPMediaItemPropertyTitle: book.title,
                        MPMediaItemPropertyPlaybackDuration: 90, MPNowPlayingInfoPropertyElapsedPlaybackTime: position,
                        MPNowPlayingInfoPropertyPlaybackRate: 1.0, MPNowPlayingInfoPropertyDefaultPlaybackRate: 1.0]
                }
            }
            if let diagnosticTimer { RunLoop.main.add(diagnosticTimer, forMode: .common) }
        } else {
            try player.load(bookID: book.id, title: book.title, urls: [audio])
            player.setSceneActive(false)
            if !idle { player.play() }
        }
        if !idle {
            let readyDeadline = ContinuousClock.now.advanced(by: .seconds(10))
            while (!(diagnostic?.isPlaying ?? player.isPlaying) || (diagnostic?.position ?? player.currentLocation.positionSeconds) < 0.05), ContinuousClock.now < readyDeadline {
                try await Task.sleep(for: .milliseconds(50))
            }
            XCTAssertTrue(diagnostic?.isPlaying ?? player.isPlaying)
            XCTAssertGreaterThan(diagnostic?.position ?? player.currentLocation.positionSeconds, 0.05)
        }
        // Equal fixed steady-state warmup follows actual source-clock progression.
        try await Task.sleep(for: .seconds(10))
        let scenario = avPlayer ? "diagnostic-native-avplayer-aac64k-44k-mono" : native ? "diagnostic-native-avaudioplayer-aac64k-44k-mono" : idle ? "idle-host" : direct ? "diagnostic-direct-player-mixer-44k-mono" :
            requestedBuffer != nil ? "service-background-requested-46ms-44k-mono" :
            aac ? "service-background-neutral-aac64k-44k-mono" : "service-background-neutral-44k-mono"
        print("KVEKK_PROFILE_READY " + scenario)
        for run in 1...2 {
            checkpoints.removeAll()
            wallReads = 0
            let position = diagnostic?.position ?? player.currentLocation.positionSeconds
            let start = ProcessInfo.processInfo.systemUptime
            let cpu = cpuSeconds()
            try await Task.sleep(for: .seconds(22))
            let elapsed = ProcessInfo.processInfo.systemUptime - start
            let usedCPU = cpuSeconds() - cpu
            let advanced = (diagnostic?.position ?? player.currentLocation.positionSeconds) - position
            let gaps = zip(checkpoints, checkpoints.dropFirst()).map { $1 - $0 }
            if idle { XCTAssertFalse(player.isPlaying); XCTAssertEqual(advanced, 0); XCTAssertTrue(checkpoints.isEmpty) }
            else {
                XCTAssertTrue(diagnostic?.isPlaying ?? player.isPlaying)
                XCTAssertGreaterThan(advanced, 18)
                XCTAssertGreaterThanOrEqual(checkpoints.count, 4)
                XCTAssertLessThanOrEqual(gaps.max() ?? 0, 5.6)
            }
            XCTAssertNil(store.errorMessage)
            let metrics: [String: Any] = ["scenario": scenario, "run": run,
                "elapsedSeconds": elapsed, "processCPUSeconds": usedCPU, "processCPUPercent": usedCPU / elapsed * 100,
                "sourceSecondsAdvanced": advanced, "checkpoints": checkpoints.count, "wallClockReads": wallReads,
                "maxCheckpointGap": gaps.max() ?? 0, "actualIOBufferDuration": session.ioBufferDuration,
                "preferredIOBufferDuration": session.preferredIOBufferDuration, "sessionSampleRate": session.sampleRate,
                "sourceChannels": 1, "sourceSampleRate": 44100, "applicationState": UIApplication.shared.applicationState.rawValue, "actualBackground": UIApplication.shared.applicationState == .background]
            print("KVEKK_PLAYBACK_BENCHMARK " + String(decoding: try JSONSerialization.data(withJSONObject: metrics, options: [.sortedKeys]), as: UTF8.self))
        }
        if let diagnostic { save(diagnostic.position) } else { player.pause() }
        if !idle { XCTAssertGreaterThan(book.positionSeconds, 40) }
    }

    private func cpuSeconds() -> Double {
        var usage = rusage()
        getrusage(RUSAGE_SELF, &usage)
        return Double(usage.ru_utime.tv_sec + usage.ru_stime.tv_sec) +
            Double(usage.ru_utime.tv_usec + usage.ru_stime.tv_usec) / 1_000_000
    }

    private func writeAudio(to url: URL, aac: Bool, seconds: Int = 90) throws {
        let format = try XCTUnwrap(AVAudioFormat(standardFormatWithSampleRate: 44_100, channels: 1))
        let buffer = try XCTUnwrap(AVAudioPCMBuffer(pcmFormat: format, frameCapacity: 44_100))
        buffer.frameLength = 44_100
        let samples = try XCTUnwrap(buffer.floatChannelData)[0]
        for frame in 0..<44_100 { samples[frame] = Float(sin(Double(frame) * 2 * .pi * 440 / 44_100)) * 0.01 }
        let settings: [String: Any] = aac ? [AVFormatIDKey: kAudioFormatMPEG4AAC, AVSampleRateKey: 44100,
            AVNumberOfChannelsKey: 1, AVEncoderBitRateKey: 64000] : format.settings
        let writer = try AVAudioFile(forWriting: url, settings: settings)
        for _ in 0..<seconds { try writer.write(from: buffer) }
    }
}

/// Diagnostic only. It keeps the same source audio, system session, whole-process
/// CPU denominator, disk save cadence and metadata publication, but removes all
/// effect nodes to quantify AVAudioEngine/RemoteIO's floor. It is not production.
@MainActor
private protocol DiagnosticPlaybackProbe: AnyObject {
    var isPlaying: Bool { get }
    var position: Double { get }
    func play() throws
    func stop()
}

@MainActor
private final class NativeAVPlayerProbe: DiagnosticPlaybackProbe {
    private let player: AVPlayer
    var isPlaying: Bool { player.currentItem?.status == .readyToPlay && player.timeControlStatus == .playing }
    var position: Double { let value = player.currentTime().seconds; return value.isFinite ? value : 0 }
    init(url: URL) {
        player = AVPlayer(url: url)
        player.automaticallyWaitsToMinimizeStalling = false
    }
    func play() throws {
        let session = AVAudioSession.sharedInstance()
        try session.setCategory(.playback, mode: .spokenAudio)
        try session.setActive(true)
        player.playImmediately(atRate: 1)
    }
    func stop() {
        player.pause()
        player.replaceCurrentItem(with: nil)
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
    }
}

@MainActor
private final class NativeAudioPlayerProbe: DiagnosticPlaybackProbe {
    private let player: AVAudioPlayer
    var isPlaying: Bool { player.isPlaying }
    var position: Double { player.currentTime }
    init(url: URL) throws {
        player = try AVAudioPlayer(contentsOf: url)
        player.enableRate = false
        guard player.prepareToPlay() else { throw NSError(domain: "NativePlayerPreparation", code: 1) }
    }
    func play() throws {
        let session = AVAudioSession.sharedInstance()
        try session.setCategory(.playback, mode: .spokenAudio)
        try session.setActive(true)
        guard player.play() else { throw NSError(domain: "NativePlayerStart", code: 1) }
    }
    func stop() {
        player.stop()
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
    }
}

@MainActor
private final class DirectGraphProbe: DiagnosticPlaybackProbe {
    private let engine = AVAudioEngine()
    private let player = AVAudioPlayerNode()
    private let file: AVAudioFile
    var isPlaying: Bool { player.isPlaying }
    var position: Double {
        guard let render = player.lastRenderTime, let time = player.playerTime(forNodeTime: render),
              time.isSampleTimeValid, time.sampleRate > 0 else { return 0 }
        return Double(time.sampleTime) / time.sampleRate
    }
    init(url: URL) throws {
        file = try AVAudioFile(forReading: url)
        engine.attach(player)
        engine.connect(player, to: engine.mainMixerNode, format: file.processingFormat)
        player.scheduleFile(file, at: nil)
    }
    func play() throws {
        let session = AVAudioSession.sharedInstance()
        try session.setCategory(.playback, mode: .spokenAudio)
        try session.setActive(true)
        try engine.start()
        player.play()
    }
    func stop() {
        player.stop(); engine.stop()
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
    }
}
