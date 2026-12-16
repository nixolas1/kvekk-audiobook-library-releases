import CryptoKit
import Foundation
import XCTest
@testable import MyAudiobooks

/// Read-only evidence from the build owner's original loopback peer journey.
/// Replay: launch QA namespace below, fetch fixture metadata, select only file 0,
/// pause, cold relaunch, resume to Ready. Run this selector in that same app
/// sandbox. Pass the ABB journey's selected-peer-library-uuid attachment in
/// KVEKK_PEER_EVIDENCE_LIBRARY for a strict check of that particular run.
@MainActor final class NativeTorrentPeerEvidenceTests: XCTestCase {
    private func regularFiles(in root: URL) throws -> [URL] {
        let iterator = try XCTUnwrap(FileManager.default.enumerator(at: root,
            includingPropertiesForKeys: [.isRegularFileKey, .isSymbolicLinkKey], options: []))
        var files: [URL] = []
        for case let url as URL in iterator {
            let values = try url.resourceValues(forKeys: [.isRegularFileKey, .isSymbolicLinkKey])
            XCTAssertNotEqual(values.isSymbolicLink, true, "Managed attachment must not be a symbolic link")
            if values.isRegularFile == true { files.append(url) }
        }
        return files
    }

    func testOriginalSelectedPeerAudioHashAndNoUnselectedAttachment() async throws {
        let requested = ProcessInfo.processInfo.environment["KVEKK_PEER_EVIDENCE_LIBRARY"]
        let library = try XCTUnwrap(UUID(uuidString: requested ?? "3AB277D2-6945-44B8-9C7F-498E511C2538"),
                                    "Evidence must identify an isolated QA library by UUID.").uuidString
        let root = URL.applicationSupportDirectory.appending(path: "QA", directoryHint: .isDirectory)
            .appending(path: library, directoryHint: .isDirectory)
            .appending(path: "Audio", directoryHint: .isDirectory)
        guard FileManager.default.fileExists(atPath: root.path) else {
            if requested != nil { return XCTFail("Requested isolated peer audio folder does not exist.") }
            throw XCTSkip("Retained original peer fixture namespace is not present; replay the documented QA journey for evidence.")
        }
        let defaults = try XCTUnwrap(UserDefaults(suiteName: "app.mybooks.qa." + library))
        let scope = try XCTUnwrap(defaults.string(forKey: "native.torrents.scope.v1").flatMap(UUID.init(uuidString:))).uuidString
        let torrents = URL.applicationSupportDirectory.appending(path: "NativeTorrents").appending(path: scope)
        let jobs = try JSONDecoder().decode([NativeTorrentJob].self, from: Data(contentsOf: torrents.appending(path: "jobs.json")))
        guard let ready = jobs.first(where: { $0.state == .ready }) else {
            if requested != nil { return XCTFail("Requested peer transfer did not reach Ready.") }
            throw XCTSkip("No retained Ready peer fixture job; replay the original QA journey for staging evidence.")
        }
        if requested != nil {
            XCTAssertEqual(jobs.count, 1)
            XCTAssertEqual(ready.selectedIndices, [0])
            XCTAssertEqual(ready.selectedBytes, 1_058_444)
        }
        let files = try regularFiles(in: root)
        XCTAssertEqual(files.count, 1, "Exactly the selected WAV must be attached; no second chapter or provenance sidecar")
        let selected = try XCTUnwrap(files.first)
        XCTAssertEqual(selected.pathExtension.lowercased(), "wav")
        let bytes = try Data(contentsOf: selected)
        XCTAssertEqual(bytes.count, 1_058_444)
        let digest = SHA256.hash(data: bytes).map { String(format: "%02x", $0) }.joined()
        XCTAssertEqual(digest, "cff2e59fa8c865688e41a77f23df4bc5b489ff189441f851e2859af120adae55")
        let jobRoot = torrents.appending(path: ready.id)
        for name in ["Payload", "resume.bin", "resume.bin.tmp", "metadata.resume", "metadata.resume.tmp"] {
            let owned = jobRoot.appending(path: name)
            for _ in 0..<500 {
                if !FileManager.default.fileExists(atPath: owned.path) { break }
                try await Task.sleep(for: .milliseconds(10))
            }
            XCTAssertFalse(FileManager.default.fileExists(atPath: owned.path), "Ready staging must be reclaimed: \(name)")
        }

    }
}
