import CryptoKit
import Foundation
import XCTest
@testable import MyAudiobooks

final class DownloadAudioValidatorTests: XCTestCase {
    private func fixture(_ name: String, extension ext: String) throws -> URL {
        let bundle = Bundle(for: Self.self)
        return try XCTUnwrap(bundle.url(forResource: name, withExtension: ext, subdirectory: "NativeOpus") ?? bundle.url(forResource: name, withExtension: ext))
    }
    func testOriginalOpusPassesProductionFullReadWithoutChangingCompressedFile() async throws {
        let url = try fixture("opus", extension: "opus")
        let original = try Data(contentsOf: url)
        let bytes = try await DownloadAudioValidator.shared.validate(url, expectedBytes: Int64(original.count))
        XCTAssertEqual(bytes, Int64(original.count))
        XCTAssertEqual(SHA256.hash(data: original), SHA256.hash(data: try Data(contentsOf: url)))
    }
    func testOriginalVorbisValidatesThroughCompressedCompanionWithoutChangingOriginal() async throws {
        let fixture = try fixture("vorbis", extension: "ogg")
        let root = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString).resolvingSymlinksInPath()
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: root) }
        let url = root.appending(path: "original.ogg")
        try FileManager.default.copyItem(at: fixture, to: url)
        let original = try Data(contentsOf: url)
        let bytes = try await DownloadAudioValidator.shared.validate(url, expectedBytes: Int64(original.count))
        XCTAssertEqual(bytes, Int64(original.count))
        XCTAssertEqual(SHA256.hash(data: original), SHA256.hash(data: try Data(contentsOf: url)))
        XCTAssertEqual(try FileManager.default.contentsOfDirectory(atPath: root.path), ["original.ogg"])
    }
    func testOpusByteMismatchRemainsSizeFailure() async throws {
        let url = try fixture("opus", extension: "opus")
        do {
            _ = try await DownloadAudioValidator.shared.validate(url, expectedBytes: 1)
            XCTFail("Wrong expected bytes must fail before decode")
        } catch is DownloadFailure { }
    }
    private func sparseWave(seconds: UInt32) throws -> URL {
        let url = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString + ".wav")
        let frames = UInt64(seconds) * 48_000
        let payload = UInt32(frames * 2)
        var header = Data()
        func text(_ value: String) { header.append(contentsOf: value.utf8) }
        func little<T: FixedWidthInteger>(_ value: T) { var v = value.littleEndian; withUnsafeBytes(of: &v) { header.append(contentsOf: $0) } }
        text("RIFF"); little(payload + 36); text("WAVEfmt "); little(UInt32(16)); little(UInt16(1)); little(UInt16(1))
        little(UInt32(48_000)); little(UInt32(96_000)); little(UInt16(2)); little(UInt16(16)); text("data"); little(payload)
        try header.write(to: url)
        let handle = try FileHandle(forWritingTo: url)
        defer { try? handle.close() }
        // Sparse silence represents hours of valid PCM without allocating a GB fixture.
        try handle.truncate(atOffset: UInt64(payload) + 44)
        return url
    }
    func testHashVerifiedLongAudiobookProbesFinishWithoutDecodingHoursOfAudio() async throws {
        let url = try sparseWave(seconds: 10_800)
        defer { try? FileManager.default.removeItem(at: url) }
        let size = Int64(try url.resourceValues(forKeys: [.fileSizeKey]).fileSize!)
        let start = ContinuousClock.now
        let validated = try await DownloadAudioValidator.shared.validate(url, expectedBytes: size, mode: .hashVerifiedTorrent)
        XCTAssertEqual(validated, size)
        XCTAssertLessThan(start.duration(to: .now), .seconds(10), "Verified-piece media checks must not scale with three hours of audio")
        XCTAssertEqual(Int64(try url.resourceValues(forKeys: [.fileSizeKey]).fileSize!), size)
    }
    func testHashVerifiedShortAudioAndInvalidMediaRemainDistinct() async throws {
        let valid = try sparseWave(seconds: 1)
        let invalid = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString + ".m4b")
        defer { try? FileManager.default.removeItem(at: valid); try? FileManager.default.removeItem(at: invalid) }
        _ = try await DownloadAudioValidator.shared.validate(valid, expectedBytes: nil, mode: .hashVerifiedTorrent)
        try Data(repeating: 0, count: 65_536).write(to: invalid)
        do {
            _ = try await DownloadAudioValidator.shared.validate(invalid, expectedBytes: 65_536, mode: .hashVerifiedTorrent)
            XCTFail("A verified payload still needs real playable media")
        } catch is DownloadAudioValidationError { }
    }

    func testHashVerifiedCompressedOpusDecodesBeginningMiddleAndTailWithoutMutation() async throws {
        let url = try fixture("opus", extension: "opus")
        let original = try Data(contentsOf: url)
        let bytes = try await DownloadAudioValidator.shared.validate(url, expectedBytes: Int64(original.count), mode: .hashVerifiedTorrent)
        XCTAssertEqual(bytes, Int64(original.count))
        XCTAssertEqual(try Data(contentsOf: url), original)
    }

}
