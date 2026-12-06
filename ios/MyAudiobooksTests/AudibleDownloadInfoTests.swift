import Foundation
import XCTest
@testable import MyAudiobooks

final class AudibleDownloadInfoTests: XCTestCase {
    func testPortableMetadataFixtureAndSupportedCodecFamilies() throws {
        let url = try XCTUnwrap(Bundle(for: Self.self).url(forResource: "audible-download-metadata", withExtension: "json"))
        let payload = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(contentsOf: url)) as? [String: Any])
        XCTAssertEqual(AudibleDownloadInfo.parse(payload, asin: "B012345678"), AudibleDownloadInfo(estimatedSourceBytes: 123456789, codec: "aaxc"))
        for codec in ["aax", "AAXC", "mp4a.40.2", "aax_44_128", "aax_22_32", "LC_128_44100_STEREO"] {
            XCTAssertEqual(AudibleDownloadInfo.parse(root(codec: codec, bytes: 77), asin: "B012345678").estimatedSourceBytes, 77)
        }
    }
    func testIdentityAndUnsupportedProtectedCodecNeverSupplyAnotherRecordingSize() {
        XCTAssertEqual(AudibleDownloadInfo.parse(root(asin: "B999999999"), asin: "B012345678"), .unknown)
        var missing = root(); var metadata = missing["content_metadata"] as! [String: Any]
        var reference = metadata["content_reference"] as! [String: Any]; reference.removeValue(forKey: "asin")
        metadata["content_reference"] = reference; missing["content_metadata"] = metadata
        XCTAssertEqual(AudibleDownloadInfo.parse(missing, asin: "B012345678"), .unknown)
        for codec in ["mp4a.40.42", "DASH", "unknown", ""] { XCTAssertEqual(AudibleDownloadInfo.parse(root(codec: codec), asin: "B012345678"), .unknown) }
        XCTAssertEqual(AudibleDownloadInfo.parse([:], asin: "B012345678"), .unknown)
    }
    func testOnlyPositiveIntegralByteCountsAreAccepted() {
        let invalid: [Any] = [0, -1, 1.25, true, NSNull(), "-2", "1.5", "9223372036854775808", "not bytes"]
        for value in invalid {
            XCTAssertNil(AudibleDownloadInfo.parse(root(bytes: value), asin: "B012345678").estimatedSourceBytes)
        }
        XCTAssertEqual(AudibleDownloadInfo.parse(root(bytes: "12345"), asin: "B012345678").estimatedSourceBytes, 12345)
    }
    private func root(asin: String = "B012345678", codec: String = "aaxc", bytes: Any = 123) -> [String: Any] {
        ["content_metadata": ["content_reference": ["asin": asin, "codec": codec, "content_size_in_bytes": bytes]]]
    }
}
