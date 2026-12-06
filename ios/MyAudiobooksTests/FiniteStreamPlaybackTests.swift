import AVFoundation
import XCTest
@testable import MyAudiobooks

/// Actual native render-clock progress and seek on original finite fMP4 audio.
/// This does not establish physical audible output or external stream compatibility.
@MainActor final class FiniteStreamPlaybackTests: XCTestCase {
    func testOriginalHLSAssemblyAdvancesAndSeeksInNativePlayer() async throws { try await play(.hls, manifest: "playlist.m3u8") }
    func testOriginalDASHAssemblyAdvancesAndSeeksInNativePlayer() async throws { try await play(.dash, manifest: "manifest.mpd") }
    private func play(_ format: ManualStreamFormat, manifest: String) async throws {
        let folder = try XCTUnwrap(Bundle(for: Self.self).url(forResource: "FiniteStreams", withExtension: nil))
        let parsed = try AudioStreamParser.parse(Data(contentsOf: folder.appending(path: manifest)), format: format, baseURL: URL(string: "https://audio.example/\(manifest)")!)
        let root = URL.temporaryDirectory.appending(path: UUID().uuidString)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: root) }
        let output = root.appending(path: format.rawValue + ".m4a")
        _ = try await AudioStreamAssembler.assemble(parsed.resources.map { (folder.appending(path: $0.url.lastPathComponent), $0.role) }, destination: output)
        let suite = "FiniteStreamPlayer." + UUID().uuidString, defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let player = PlaybackService(defaults: defaults)
        defer { player.stop() }
        var preferences = player.preferences; preferences.resumeRewindEnabled = false; player.applyPreferences(preferences)
        try player.load(bookID: format.rawValue, title: "Original \(format.rawValue.uppercased()) audio", urls: [output])
        XCTAssertEqual(player.durationSeconds, 133_056.0 / 44_100, accuracy: 0.05)
        player.play()
        try await wait { player.positionSeconds >= 0.25 }
        XCTAssertTrue(player.isPlaying); XCTAssertNil(player.errorMessage)
        player.seek(to: 1.5)
        XCTAssertEqual(player.positionSeconds, 1.5, accuracy: 0.1)
        try await wait { player.positionSeconds >= 1.8 }
        XCTAssertTrue(player.isPlaying); XCTAssertNil(player.errorMessage)
        player.pause(); let paused = player.positionSeconds
        try await Task.sleep(for: .milliseconds(150))
        XCTAssertFalse(player.isPlaying); XCTAssertEqual(player.positionSeconds, paused, accuracy: 0.05)
    }
    private func wait(_ predicate: () -> Bool) async throws {
        for _ in 0..<150 { if predicate() { return }; try await Task.sleep(for: .milliseconds(20)) }
        XCTFail("Native stream audio did not advance before the bounded deadline")
        throw DownloadFailure.invalid("Native stream playback test timed out")
    }
}
