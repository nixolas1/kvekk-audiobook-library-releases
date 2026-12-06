import CryptoKit
import Foundation
import XCTest
@testable import MyAudiobooks

/// Read-only evidence for the original synthetic ABB-source→native-peer UI journey.
/// Replay in namespace5CBA1335-E220-489A-944E-523DF146EAD3: search fixture source,
/// resolve recording, select only the first WAV, download to Ready and exercise Play.
/// Run this selector in the same app sandbox. The evidence acceptance command MUST
/// require an executed pass with ZERO skips; an ordinary missing fixture may skip.
@MainActor final class ABBPeerEvidenceTests: XCTestCase {
    func testSourceSelectedPeerWAVMatchesOriginalAndNoUnselectedAudioAttached() throws {
        let namespace = "5CBA1335-E220-489A-944E-523DF146EAD3"
        let audio = URL.applicationSupportDirectory.appending(path: "QA", directoryHint: .isDirectory)
            .appending(path: namespace, directoryHint: .isDirectory).appending(path: "Audio", directoryHint: .isDirectory)
        guard FileManager.default.fileExists(atPath: audio.path),
              let defaults = UserDefaults(suiteName: "app.mybooks.qa." + namespace),
              let scope = defaults.string(forKey: "native.torrents.scope.v1"), UUID(uuidString: scope) != nil else {
            throw XCTSkip("The original ABB peer fixture is absent; replay the documented isolated QA journey for evidence.")
        }
        let ledger = URL.applicationSupportDirectory.appending(path: "NativeTorrents", directoryHint: .isDirectory)
            .appending(path: scope, directoryHint: .isDirectory).appending(path: "jobs.json")
        guard FileManager.default.fileExists(atPath: ledger.path) else {
            throw XCTSkip("The original ABB peer fixture has no retained transfer ledger; replay the QA journey.")
        }
        let jobs = try JSONDecoder().decode([NativeTorrentJob].self, from: Data(contentsOf: ledger))
        guard jobs.contains(where: { $0.state == .ready }) else {
            throw XCTSkip("No retained Ready ABB peer fixture exists; acceptance must replay the journey and require zero skips.")
        }
        let fixtureHash = "c62fc84615f7c734058bc0b5adf1409ee4c70fa1"
        let matching = try XCTUnwrap(jobs.first(where: { $0.state == .ready && $0.infoHash == fixtureHash }),
            "The retained Ready job must be the original source-selected fixture torrent")
        XCTAssertEqual(matching.title, "Original tones")
        XCTAssertEqual(matching.selectedIndices, [0])
        XCTAssertEqual(matching.selectedBytes, 264_644)
        XCTAssertEqual(matching.selectedCompletedBytes, 264_644)
        XCTAssertEqual(matching.metadata?.infoHash, fixtureHash)
        let iterator = try XCTUnwrap(FileManager.default.enumerator(at: audio,
            includingPropertiesForKeys: [.isRegularFileKey, .isSymbolicLinkKey], options: []))
        var files: [URL] = []
        for case let url as URL in iterator {
            let properties = try url.resourceValues(forKeys: [.isRegularFileKey, .isSymbolicLinkKey])
            XCTAssertNotEqual(properties.isSymbolicLink, true, "Attached fixture audio must not be a symbolic link")
            if properties.isRegularFile == true { files.append(url) }
        }
        XCTAssertEqual(files.count, 1, "Only the explicitly selected WAV may be attached; no second file or sidecar")
        let selected = try XCTUnwrap(files.first)
        XCTAssertEqual(selected.pathExtension.lowercased(), "wav")
        let bytes = try Data(contentsOf: selected)
        XCTAssertEqual(bytes.count, 264_644)
        let digest = SHA256.hash(data: bytes).map { String(format: "%02x", $0) }.joined()
        XCTAssertEqual(digest, "87ec1ea0350bac41efb5ef0a3f289e3fedad9627d23a32a4b87e8374b22aac3a")
    }
}
