import Foundation
import CryptoKit
import XCTest
import NativeTorrent

final class NativeTorrentMetadataTests: XCTestCase {
    private func start(_ name: String, hash: String, selection: Int32 = 0) throws -> Int32 {
        let bundle = Bundle(for: Self.self)
        let url = try XCTUnwrap(bundle.url(forResource: name, withExtension: "torrent", subdirectory: "NativeTorrentMetadata") ?? bundle.url(forResource: name, withExtension: "torrent"))
        let data = try Data(contentsOf: url)
        let directory = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: directory) }
        var error = [CChar](repeating: 0, count: 256)
        let engine = try XCTUnwrap(mb_torrent_create(1, &error, 256))
        defer { mb_torrent_destroy(engine) }
        var selected = selection
        return data.withUnsafeBytes { bytes in hash.withCString { hashPointer in
            directory.path.withCString { path in directory.appending(path: "resume.bin").path.withCString { resume in
                "magnet:?xt=urn:btih:\(hash)".withCString { magnet in
                    mb_torrent_download_start(engine, bytes.bindMemory(to: UInt8.self).baseAddress, bytes.count,
                        hashPointer, path, resume, magnet, nil, 0, &selected, 1, &error, 256)
                }
            } }
        } }
    }
    func testOriginalSymlinkAndAncestorMetadataAreRejectedBeforePayload() throws {
        XCTAssertEqual(try start("symlink", hash: "3a085716f67f9bd5fdc42ced33286fb2929f72c4"), -4)
        XCTAssertEqual(try start("ancestor", hash: "1314a393acc3c58042d0c5871447e7eb22201646"), -4)
    }
    func testActualFileIndexAbove499IsAccepted() throws {
        XCTAssertEqual(try start("high-index", hash: "35a6a131e7bbe04a7e215e44b9d1429cef65b7a6", selection: 500), 0)
    }
}
