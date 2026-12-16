import XCTest
@testable import MyAudiobooks

/// Explicit legal public-swarm probe, metadata only. Ordinary test runs never contact peers.
final class NativeTorrentPublicDiscoveryTests: XCTestCase {
    func testOfficialUbuntuProductionDiscoveryFetchesMetadataWithoutPayload() async throws {
        guard ProcessInfo.processInfo.environment["MYAUDIOBOOKS_PUBLIC_TORRENT_PROBE"] == "1" else {
            throw XCTSkip("Explicit public metadata-only discovery probe not requested")
        }
        // Verified from Canonical's public HTTPS .torrent on2026-10-24:
        // https://releases.ubuntu.com/24.04/ubuntu-24.04.5-live-server-amd64.iso.torrent
        // Torrent SHA25681d2234a304fbed595c78df9ec243ae7695263f591f3dabedcb808e5cd7615c8.
        let hash = "a3b4136a174e30b121a6bb6ab75b577ea7eda5f3"
        let dhtOnly = ProcessInfo.processInfo.environment["MYAUDIOBOOKS_PUBLIC_TORRENT_DHT_ONLY"] == "1"
        let trackers = dhtOnly ? "" : "&tr=https%3A%2F%2Ftorrent.ubuntu.com%2Fannounce&tr=https%3A%2F%2Fipv6.torrent.ubuntu.com%2Fannounce"
        let magnet = "magnet:?xt=urn:btih:" + hash + trackers
        let root = URL.temporaryDirectory.appending(path: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let engine = NativeTorrentEngine(allowLocalFixture: false)
        do {
            let metadata = try await engine.fetchMetadata(magnet: magnet, directory: root, timeoutSeconds: 60)
            let status = await engine.discoveryStatus()
            await engine.cancel()
            record(status)
            XCTAssertEqual(metadata.infoHash, hash)
            XCTAssertEqual(metadata.name, "ubuntu-24.04.5-live-server-amd64.iso")
            XCTAssertFalse(metadata.files.isEmpty)
            // Never select files or call download. Metadata checkpoints may be written;
            // no nonmetadata file may contain payload bytes.
            try assertNoPayload(in: root)
        } catch {
            let status = await engine.discoveryStatus()
            await engine.cancel()
            record(status)
            throw error
        }
    }
    private func assertNoPayload(in root: URL) throws {
        if let files = FileManager.default.enumerator(at: root, includingPropertiesForKeys: [.isRegularFileKey, .fileSizeKey]) {
            for case let url as URL in files {
                let values = try url.resourceValues(forKeys: [.isRegularFileKey, .fileSizeKey])
                if values.isRegularFile == true, !["metadata.resume", "metadata.resume.tmp"].contains(url.lastPathComponent) {
                    XCTAssertEqual(values.fileSize ?? 0, 0, "Metadata lookup must not write ISO payload")
                }
            }
        }
    }
    private func record(_ status: NativeTorrentDiscoveryStatus?) {
        guard let status else { return }
        let text = "Public Ubuntu metadata-only, production mode. " + status.userFacingSummary
        print("TORRENT_DISCOVERY_COUNTS " + text)
        let attachment = XCTAttachment(string: text); attachment.name = "public-discovery-counts"; attachment.lifetime = .keepAlways; add(attachment)
    }
}
