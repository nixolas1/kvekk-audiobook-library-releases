import Foundation

enum HLSManifest {
    static func attributes(_ raw: String) -> [String: String] {
        var result: [String: String] = [:]
        let pattern = #"([A-Z0-9-]+)=(\"[^\"]*\"|[^,]*)"#
        guard let regex = try? NSRegularExpression(pattern: pattern) else { return [:] }
        let source = raw as NSString
        for match in regex.matches(in: raw, range: NSRange(location: 0, length: source.length)) {
            result[source.substring(with: match.range(at: 1))] = source.substring(with: match.range(at: 2)).trimmingCharacters(in: CharacterSet(charactersIn: "\""))
        }
        return result
    }
    static func url(_ raw: String, base: URL) throws -> URL {
        guard !raw.isEmpty, let url = URL(string: raw, relativeTo: base)?.absoluteURL else { throw StreamFailure.unsupported }
        return url
    }
    static func parse(_ data: Data, base: URL) throws -> StreamManifest {
        guard data.count <= 2 * 1024 * 1024, let text = String(data: data, encoding: .utf8), text.hasPrefix("#EXTM3U") else { throw StreamFailure.unsupported }
        let lines = text.components(separatedBy: .newlines).map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }.filter { !$0.isEmpty }
        // Prefer an explicit audio rendition. Video variants with muxed audio are stripped by the local remuxer.
        for line in lines where line.hasPrefix("#EXT-X-MEDIA:") {
            let fields = attributes(String(line.dropFirst(13)))
            if fields["TYPE"] == "AUDIO", let uri = fields["URI"] {
                return StreamManifest(segments: [], childPlaylist: try url(uri, base: base))
            }
        }
        if let index = lines.firstIndex(where: { $0.hasPrefix("#EXT-X-STREAM-INF:") }) {
            guard lines.indices.contains(index + 1), !lines[index + 1].hasPrefix("#") else { throw StreamFailure.unsupported }
            return StreamManifest(segments: [], childPlaylist: try url(lines[index + 1], base: base))
        }
        guard lines.contains("#EXT-X-ENDLIST") else { throw StreamFailure.invalid("Live streams cannot be downloaded. Choose a finished recording.") }
        var segments: [StreamSegment] = []
        var parts: [StreamPart] = []
        var initialization: StreamSegment?
        var hasMedia = false
        var totalSegments = 0
        var sequence: UInt64 = 0
        var keyURL: URL?
        var explicitIV: Data?
        var range: StreamByteRange?
        var nextOffset: Int64 = 0
        var previousURL: URL?
        var pendingLength: Int64?
        var rangeOffset: Int64?
        var hasDuration = false
        for line in lines {
            if line.hasPrefix("#EXT-X-MEDIA-SEQUENCE:") {
                guard let value = UInt64(line.dropFirst(22)) else { throw StreamFailure.unsupported }; sequence = value
            } else if line.hasPrefix("#EXT-X-KEY:") {
                let fields = attributes(String(line.dropFirst(11)))
                guard fields["KEYFORMAT"] == nil || fields["KEYFORMAT"] == "identity" else { throw StreamFailure.unsupported }
                if fields["METHOD"] == "NONE" { keyURL = nil; explicitIV = nil }
                else {
                    guard fields["METHOD"] == "AES-128", let uri = fields["URI"] else { throw StreamFailure.unsupported }
                    keyURL = try url(uri, base: base)
                    explicitIV = nil
                    if let iv = fields["IV"] {
                        guard iv.hasPrefix("0x"), iv.count == 34 else { throw StreamFailure.unsupported }
                        var bytes = Data()
                        let hex = String(iv.dropFirst(2))
                        for offset in stride(from: 0, to: 32, by: 2) {
                            let start = hex.index(hex.startIndex, offsetBy: offset)
                            guard let byte = UInt8(hex[start..<hex.index(start, offsetBy: 2)], radix: 16) else { throw StreamFailure.unsupported }
                            bytes.append(byte)
                        }
                        explicitIV = bytes
                    }
                }
            } else if line.hasPrefix("#EXT-X-MAP:") {
                let fields = attributes(String(line.dropFirst(11)))
                guard let uri = fields["URI"], !hasMedia else { throw StreamFailure.unsupported }
                let mapRange = try fields["BYTERANGE"].map { try byteRange($0, defaultOffset: 0) }
                var encryption: StreamEncryption?
                if let keyURL {
                    guard let iv = explicitIV else { throw StreamFailure.unsupported }
                    encryption = StreamEncryption(keyURL: keyURL, iv: iv)
                }
                let map = StreamSegment(url: try url(uri, base: base), range: mapRange, encryption: encryption)
                initialization = map
                segments = [map]
            } else if line.hasPrefix("#EXT-X-BYTERANGE:") {
                let value = String(line.dropFirst(17)).split(separator: "@", omittingEmptySubsequences: false)
                guard !value.isEmpty, let length = Int64(value[0]), length > 0, length <= 64 * 1024 * 1024, value.count <= 2 else { throw StreamFailure.unsupported }
                pendingLength = length
                rangeOffset = value.count == 2 ? Int64(value[1]) : nil
                if value.count == 2 && rangeOffset == nil { throw StreamFailure.unsupported }
            } else if line.hasPrefix("#EXTINF:") {
                guard let value = line.dropFirst(8).split(separator: ",").first, let duration = Double(value), duration.isFinite, duration > 0 else { throw StreamFailure.unsupported }
                hasDuration = true
            } else if line == "#EXT-X-DISCONTINUITY" {
                guard !hasDuration, parts.count < 999 else { throw StreamFailure.unsupported }
                if hasMedia { parts.append(StreamPart(segments: segments)); segments = initialization.map { [$0] } ?? []; hasMedia = false }
            } else if line.hasPrefix("#EXT-X-DISCONTINUITY-SEQUENCE:") {
                guard UInt64(line.dropFirst(30)) != nil else { throw StreamFailure.unsupported }
            } else if line.hasPrefix("#EXT-X-PART:") {
                throw StreamFailure.unsupported
            } else if !line.hasPrefix("#") {
                guard hasDuration, totalSegments < StreamManifest.maximumSegments else { throw StreamFailure.unsupported }
                let locator = try url(line, base: base)
                range = nil
                if let length = pendingLength {
                    guard rangeOffset != nil || previousURL == locator else { throw StreamFailure.unsupported }
                    let offset = rangeOffset ?? nextOffset
                    guard offset >= 0, offset <= Int64.max - length else { throw StreamFailure.unsupported }
                    range = StreamByteRange(offset: offset, length: length); nextOffset = offset + length
                }
                var encryption: StreamEncryption?
                if let keyURL {
                    var iv = explicitIV ?? Data(repeating: 0, count: 16)
                    if explicitIV == nil { for byte in 0..<8 { iv[15 - byte] = UInt8(truncatingIfNeeded: sequence >> (byte * 8)) } }
                    encryption = StreamEncryption(keyURL: keyURL, iv: iv)
                }
                segments.append(StreamSegment(url: locator, range: range, encryption: encryption))
                totalSegments += 1; hasMedia = true
                guard sequence < UInt64.max else { throw StreamFailure.unsupported }
                sequence += 1; previousURL = locator; pendingLength = nil; rangeOffset = nil; hasDuration = false
            }
        }
        guard hasMedia, !hasDuration else { throw StreamFailure.unsupported }
        parts.append(StreamPart(segments: segments))
        return StreamManifest(parts: parts)
    }
    static func byteRange(_ raw: String, defaultOffset: Int64) throws -> StreamByteRange {
        let values = raw.split(separator: "@", omittingEmptySubsequences: false)
        guard !values.isEmpty, values.count <= 2, let length = Int64(values[0]), length > 0, length <= 64 * 1024 * 1024,
              let offset = values.count == 2 ? Int64(values[1]) : defaultOffset, offset >= 0, offset <= Int64.max - length else { throw StreamFailure.unsupported }
        return StreamByteRange(offset: offset, length: length)
    }
}
