import CoreFoundation
import Foundation

/// Audible's encoded High/Adrm recording size, never the final prepared M4B size.
struct AudibleDownloadInfo: Equatable, Sendable {
    let estimatedSourceBytes: Int64?
    let codec: String?
    static let unknown = Self(estimatedSourceBytes: nil, codec: nil)
    static func parse(_ root: [String: Any], asin: String) -> Self {
        guard let metadata = root["content_metadata"] as? [String: Any],
              let reference = metadata["content_reference"] as? [String: Any],
              let echoedASIN = reference["asin"] as? String, echoedASIN == asin,
              let codec = reference["codec"] as? String,
              portableCodecs.contains(codec.lowercased()) else { return .unknown }
        // Missing ASIN is valid metadata but not a trusted recording-size estimate.
        // This follows Android AudibleDownloadInfo's explicit recording-identity boundary.
        let raw: String?
        if let number = reference["content_size_in_bytes"] as? NSNumber,
           CFGetTypeID(number) != CFBooleanGetTypeID() { raw = number.stringValue }
        else { raw = reference["content_size_in_bytes"] as? String }
        guard let raw, raw.range(of: "^[0-9]+$", options: .regularExpression) != nil,
              let bytes = Int64(raw), bytes > 0 else { return Self(estimatedSourceBytes: nil, codec: codec) }
        return Self(estimatedSourceBytes: bytes, codec: codec)
    }
    private static let portableCodecs: Set<String> = [
        "aax", "aaxc", "mp4a.40.2", "aax_44_128", "aax_44_64", "aax_22_64", "aax_22_32",
        "lc_128_44100_stereo", "lc_64_44100_stereo", "lc_64_22050_stereo", "lc_32_22050_stereo"
    ]
}
