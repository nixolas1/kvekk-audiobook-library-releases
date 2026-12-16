#if DEBUG
import Foundation

/// Explicit QA launch fixture only. Cloud readiness never implies a downloaded/decoded local file.
struct FixtureTorBoxAPI: TorBoxServing {
    static let files = [TorBoxFileReference(id: 2, sourcePath: "Disc1/Chapter2.mp3", expectedBytes: 100),
                        TorBoxFileReference(id: 10, sourcePath: "Disc1/Chapter10.mp3", expectedBytes: 200),
                        TorBoxFileReference(id: 99, sourcePath: "cover.jpg", expectedBytes: 20)]
    func verify(secret: TorBoxSecret) async throws {}
    func create(magnet: String, secret: TorBoxSecret) async throws -> Int64 { _ = try TorBoxAccountService.infoHash(magnet); return 4242 }
    func status(remoteID: Int64, secret: TorBoxSecret) async throws -> TorBoxStatus {
        guard remoteID == 4242 else { throw TorBoxError.malformedResponse }
        return TorBoxStatus(remoteID: remoteID, name: "Synthetic audiobook", files: Self.files, ready: true, downloadedBytes: 320, totalBytes: 320)
    }
    func download(remoteID: Int64, fileID: Int64, secret: TorBoxSecret) async throws -> TorBoxDownloadLink {
        guard remoteID == 4242, Self.files.contains(where: { $0.id == fileID }) else { throw TorBoxError.malformedResponse }
        // Exercise queue admission without handing a synthetic credential or
        // a fabricated download host to the real background URLSession.
        throw TorBoxError.queued
    }
}
#endif
