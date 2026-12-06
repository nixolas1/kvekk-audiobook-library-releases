import AVFoundation
import Observation
import SwiftData
import XCTest
@testable import MyAudiobooks

/// Observation callbacks are Sendable; the counter protects its value across callback executors.
private final class PresentationInvalidations: @unchecked Sendable {
    private let lock = NSLock()
    private var value = 0
    func record() { lock.lock(); defer { lock.unlock() }; value += 1 }
    var count: Int { lock.lock(); defer { lock.unlock() }; return value }
}

@MainActor @Observable private final class PresentationLibraryProgress { var started = false }

@MainActor final class PlaybackPresentationObservationTests: XCTestCase {
    private func fixture() throws -> (PlaybackService, LibraryStore, LibraryBook) {
        let root = URL.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        addTeardownBlock { try? FileManager.default.removeItem(at: root) }
        let url = root.appendingPathComponent("signal.wav")
        let format = try XCTUnwrap(AVAudioFormat(standardFormatWithSampleRate: 16_000, channels: 1))
        let buffer = try XCTUnwrap(AVAudioPCMBuffer(pcmFormat: format, frameCapacity: 160_000))
        buffer.frameLength = buffer.frameCapacity
        try XCTUnwrap(buffer.floatChannelData)[0].update(repeating: 0.001, count: Int(buffer.frameLength))
        try AVAudioFile(forWriting: url, settings: format.settings).write(from: buffer)
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let container = try ModelContainer(for: schema, migrationPlan: LibraryMigrationPlan.self,
            configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        let store = try LibraryStore(container: container, audioRoot: root)
        let book = LibraryBook(title: "Observation fixture", author: "QA", tracks: [AudioTrack(filename: "signal.wav", title: "Signal", duration: 10)])
        store.context.insert(book); try store.context.save(); try store.reload()
        let suite = "PresentationObservation-" + UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        addTeardownBlock { defaults.removePersistentDomain(forName: suite) }
        let player = PlaybackService(defaults: defaults)
        var settings = player.preferences
        settings.resumeRewindEnabled = false; settings.shakeSnooze = false; settings.autoSleep = false
        player.applyPreferences(settings)
        try player.load(bookID: book.id, title: book.title, urls: [url])
        return (player, store, book)
    }

    func testBackgroundSourceAndSavedCheckpointAdvanceWithoutPositionInvalidation() async throws {
        let (player, store, book) = try fixture()
        defer { player.stop() }
        player.onCheckpoint = { id, track, position in store.checkpoint(bookID: id, trackIndex: track, position: position) }
        player.setSceneActive(false)
        player.play()
        let changes = PresentationInvalidations()
        withObservationTracking { _ = player.positionSeconds } onChange: { changes.record() }
        try await Task.sleep(for: .milliseconds(220))
        player.checkpointProgress()
        XCTAssertGreaterThan(player.currentLocation.positionSeconds, 0.08)
        XCTAssertGreaterThan(book.positionSeconds, 0.08)
        XCTAssertNil(store.errorMessage)
        XCTAssertEqual(changes.count, 0)
        player.setSceneActive(true)
        XCTAssertEqual(changes.count, 1)
        XCTAssertGreaterThan(player.positionSeconds, 0.08)
    }

    func testForegroundPublishesPausedBackgroundSeekOnceAndForegroundSeeksStillNotify() throws {
        let (player, _, _) = try fixture()
        defer { player.stop() }
        player.setSceneActive(false)
        let changes = PresentationInvalidations()
        withObservationTracking { _ = player.positionSeconds } onChange: { changes.record() }
        player.seek(to: 2)
        player.checkpointProgress()
        XCTAssertEqual(player.positionSeconds, 2, accuracy: 0.001)
        XCTAssertEqual(changes.count, 0)
        player.setSceneActive(true)
        XCTAssertFalse(player.isPlaying)
        XCTAssertEqual(changes.count, 1)
        let foreground = PresentationInvalidations()
        withObservationTracking { _ = player.positionSeconds } onChange: { foreground.record() }
        player.setSceneActive(true)
        XCTAssertEqual(foreground.count, 0, "An unchanged paused active state must not republish")
        player.seek(to: 3)
        XCTAssertEqual(foreground.count, 1)
        XCTAssertEqual(player.positionSeconds, 3, accuracy: 0.001)
    }

    func testInactiveLibraryUsesCachedOrEmptyInputWithoutObservingCurrentModel() {
        let progress = PresentationLibraryProgress()
        let empty = LibraryProjectionRequest(items: [], root: .temporaryDirectory, query: "", status: "all", source: "all", sort: "added")
        let cached = LibraryProjectionRequest(items: [], root: .temporaryDirectory, query: "retained search", status: "all", source: "all", sort: "added")
        var reads = 0
        let changes = PresentationInvalidations()
        withObservationTracking {
            let retained = LibraryProjectionInput.select(isActive: false, cached: cached, empty: empty) {
                reads += 1; _ = progress.started; return empty
            }
            XCTAssertEqual(retained, cached)
            XCTAssertEqual(LibraryProjectionInput.select(isActive: false, cached: nil, empty: empty) {
                reads += 1; _ = progress.started; return cached
            }, empty)
        } onChange: { changes.record() }
        progress.started = true
        XCTAssertEqual(reads, 0)
        XCTAssertEqual(changes.count, 0)
        let active = LibraryProjectionInput.select(isActive: true, cached: cached, empty: empty) {
            reads += 1; return empty
        }
        XCTAssertEqual(active, empty)
        XCTAssertEqual(reads, 1)
    }
}
