import Foundation

enum ManualStreamFormat: String, Codable, Sendable { case audio, hls, dash }
enum StreamPartRole: String, Codable, Sendable { case initialization, media }
struct StreamResource: Sendable, Equatable { let url: URL; let role: StreamPartRole }
struct ParsedAudioStream: Sendable { let resources: [StreamResource] }

/// Finite, unencrypted fMP4 manifests only. Actual AAC/container validity is checked after assembly.
enum AudioStreamParser {
    static let maximumManifestBytes = 512 * 1024
    static let maximumMediaParts = 10_000
    static func parse(_ data: Data, format: ManualStreamFormat, baseURL: URL) throws -> ParsedAudioStream {
        guard data.count <= maximumManifestBytes, let text = String(data: data, encoding: .utf8), !text.contains("\0") else {
            throw invalid("The audio manifest is too large or is not UTF-8 text.")
        }
        try validate(baseURL)
        switch format {
        case .audio: throw invalid("An ordinary audio file is not a stream manifest.")
        case .hls: return try hls(text, baseURL: baseURL)
        case .dash: return try dash(data, text: text, baseURL: baseURL)
        }
    }
    fileprivate static func invalid(_ message: String) -> DownloadFailure { .invalid(message) }
    fileprivate static func validate(_ url: URL) throws {
        try DownloadURLPolicy.initial(url, allowedHosts: Set(url.host.map { [$0.lowercased()] } ?? []))
    }
    fileprivate static func resource(_ value: String, baseURL: URL, role: StreamPartRole) throws -> StreamResource {
        guard !value.isEmpty, value.utf8.count <= 16_384,
              value.unicodeScalars.allSatisfy({ !CharacterSet.controlCharacters.contains($0) }),
              let url = URL(string: value, relativeTo: baseURL)?.absoluteURL else { throw invalid("The manifest contains an invalid audio-part URL.") }
        try validate(url)
        let extensions = role == .initialization ? Set(["mp4", "m4a"]) : Set(["m4s", "mp4", "m4a", "cmfa"])
        guard extensions.contains(url.pathExtension.lowercased()) else { throw invalid("Only AAC fragmented MP4 stream parts are supported; MPEG-TS and other containers are unavailable.") }
        return StreamResource(url: url, role: role)
    }
    private static func hls(_ text: String, baseURL: URL) throws -> ParsedAudioStream {
        let rawLines = text.split(separator: "\n", omittingEmptySubsequences: false)
        guard rawLines.count <= 30_000, rawLines.allSatisfy({ $0.utf8.count <= 16_384 }) else { throw invalid("The HLS playlist exceeds supported line limits.") }
        let lines = rawLines.map { String($0).trimmingCharacters(in: .whitespacesAndNewlines) }
        guard lines.first?.replacingOccurrences(of: "\u{FEFF}", with: "") == "#EXTM3U" else { throw invalid("The HLS audio playlist has an invalid header or exceeds supported limits.") }
        var initialization: StreamResource?, media: [StreamResource] = []
        var expectingPart = false, ended = false
        for line in lines.dropFirst() where !line.isEmpty {
            if !line.hasPrefix("#") {
                guard !ended, expectingPart, initialization != nil, media.count < maximumMediaParts else { throw invalid("The HLS playlist is incomplete or has too many audio parts.") }
                media.append(try resource(line, baseURL: baseURL, role: .media)); expectingPart = false; continue
            }
            guard line.hasPrefix("#EXT") else { continue }
            guard !ended else { throw invalid("HLS content after ENDLIST is not supported.") }
            if line.hasPrefix("#EXT-X-MAP:") {
                guard initialization == nil, media.isEmpty, !expectingPart else { throw invalid("HLS must contain one initialization file before its audio parts.") }
                let value = String(line.dropFirst("#EXT-X-MAP:".count))
                guard value.hasPrefix("URI=\""), value.hasSuffix("\""), value.count > 6,
                      !value.dropFirst(5).dropLast().contains("\"") else { throw invalid("HLS byte ranges or extra initialization attributes are not supported.") }
                initialization = try resource(String(value.dropFirst(5).dropLast()), baseURL: baseURL, role: .initialization)
            } else if line.hasPrefix("#EXTINF:") {
                let duration = line.dropFirst("#EXTINF:".count).split(separator: ",", omittingEmptySubsequences: false).first ?? ""
                guard !expectingPart, let seconds = Double(duration), seconds.isFinite, seconds > 0 else { throw invalid("The HLS playlist contains an invalid audio-part duration.") }
                guard line.contains(",") else { throw invalid("The HLS playlist contains an invalid audio-part duration.") }
                expectingPart = true
            } else if line == "#EXT-X-ENDLIST" {
                guard !expectingPart, !media.isEmpty else { throw invalid("The HLS playlist has no complete audio parts.") }; ended = true
            } else if line.hasPrefix("#EXT-X-PLAYLIST-TYPE:") {
                guard line == "#EXT-X-PLAYLIST-TYPE:VOD" else { throw invalid("Only finite HLS VOD playlists are supported.") }
            } else if line.hasPrefix("#EXT-X-VERSION:") || line.hasPrefix("#EXT-X-TARGETDURATION:") || line.hasPrefix("#EXT-X-MEDIA-SEQUENCE:") {
                guard let raw = line.split(separator: ":", maxSplits: 1).last, let number = Int(raw), number >= 0, line.hasPrefix("#EXT-X-MEDIA-SEQUENCE:") || number > 0 else { throw invalid("The HLS playlist has an invalid numeric header.") }
            } else if line == "#EXT-X-INDEPENDENT-SEGMENTS" { continue }
            else { throw invalid("This HLS feature is unsupported. Live/master playlists, encryption, discontinuities, byte ranges and MPEG-TS cannot be downloaded here.") }
        }
        guard ended, !expectingPart, let initialization, !media.isEmpty else { throw invalid("Only complete HLS playlists with MAP and ENDLIST are supported.") }
        return ParsedAudioStream(resources: [initialization] + media)
    }
    private static func dash(_ data: Data, text: String, baseURL: URL) throws -> ParsedAudioStream {
        guard text.range(of: "<!\\s*(?:DOCTYPE|ENTITY)\\b", options: [.regularExpression, .caseInsensitive]) == nil else { throw invalid("DASH external declarations and entities are not supported.") }
        let reader = DASHReader(baseURL: baseURL), parser = XMLParser(data: data)
        parser.shouldResolveExternalEntities = false; parser.shouldProcessNamespaces = true; parser.delegate = reader
        guard parser.parse(), reader.failure == nil else { throw reader.failure ?? invalid("The DASH manifest is not valid XML.") }
        return try reader.result()
    }
}

private final class DASHReader: NSObject, XMLParserDelegate {
    let baseURL: URL
    var failure: Error?
    private var stack: [String] = []
    private var nodes = 0, textBytes = 0, periods = 0, adaptations = 0, representations = 0, lists = 0
    private var sawMPD = false, adaptationAudio = false
    private var inheritedMIME: String?, inheritedCodec: String?, selectedMIME: String?, selectedCodec: String?
    private var initialization: StreamResource?, media: [StreamResource] = []
    init(baseURL: URL) { self.baseURL = baseURL }
    func fail(_ parser: XMLParser, _ message: String) { failure = AudioStreamParser.invalid(message); parser.abortParsing() }
    func parser(_ parser: XMLParser, didStartElement name: String, namespaceURI: String?, qualifiedName: String?, attributes: [String: String]) {
        nodes += 1
        guard nodes <= 50_000, stack.count < 64, attributes.count <= 64, attributes.allSatisfy({ $0.key.utf8.count <= 200 && $0.value.utf8.count <= 16_384 }) else { fail(parser, "The DASH manifest exceeds supported XML limits."); return }
        guard !attributes.keys.contains(where: { $0.lowercased().contains("range") || $0.lowercased().contains("xlink") }) else { fail(parser, "DASH byte ranges and external links are unsupported."); return }
        guard namespaceURI == nil || namespaceURI == "" || namespaceURI == "urn:mpeg:dash:schema:mpd:2011" else { fail(parser, "Foreign DASH XML extensions are unsupported."); return }
        let parent = stack.last
        stack.append(name)
        switch name {
        case "MPD":
            guard parent == nil, !sawMPD, attributes["type"] == "static", namespaceURI == nil || namespaceURI == "" || namespaceURI == "urn:mpeg:dash:schema:mpd:2011" else { fail(parser, "Only a static DASH audio manifest is supported."); return }
            sawMPD = true
        case "Period":
            periods += 1; guard parent == "MPD", periods == 1 else { fail(parser, "DASH must contain exactly one audio period."); return }
        case "AdaptationSet":
            adaptations += 1
            guard parent == "Period", adaptations == 1 else { fail(parser, "Choose a single audio-only DASH adaptation."); return }
            guard attributes["contentType"] == nil || attributes["contentType"] == "audio" else { fail(parser, "Only audio DASH adaptations are supported."); return }
            inheritedMIME = attributes["mimeType"]; inheritedCodec = attributes["codecs"]
            adaptationAudio = attributes["contentType"] == "audio" || inheritedMIME == "audio/mp4"
        case "Representation":
            representations += 1
            guard parent == "AdaptationSet", representations == 1 else { fail(parser, "Choose one DASH audio representation."); return }
            selectedMIME = attributes["mimeType"] ?? inheritedMIME; selectedCodec = attributes["codecs"] ?? inheritedCodec
        case "SegmentList":
            lists += 1
            guard ["AdaptationSet", "Representation"].contains(parent ?? ""), lists == 1 else { fail(parser, "Only one explicit DASH SegmentList is supported."); return }
            if let timescale = attributes["timescale"], Int64(timescale).map({ $0 > 0 }) != true { fail(parser, "DASH timescale must be positive.") }
        case "Initialization":
            guard parent == "SegmentList", initialization == nil, media.isEmpty, let value = attributes["sourceURL"], attributes.count == 1 else { fail(parser, "DASH requires one initialization URL without ranges."); return }
            do { initialization = try AudioStreamParser.resource(value, baseURL: baseURL, role: .initialization) } catch { failure = error; parser.abortParsing() }
        case "SegmentURL":
            guard parent == "SegmentList", initialization != nil, media.count < AudioStreamParser.maximumMediaParts,
                  let value = attributes["media"], attributes.count == 1 else { fail(parser, "DASH contains an unsupported or excessive segment list."); return }
            do { media.append(try AudioStreamParser.resource(value, baseURL: baseURL, role: .media)) } catch { failure = error; parser.abortParsing() }
        case "SegmentTimeline": guard parent == "SegmentList" else { fail(parser, "Invalid DASH segment timeline."); return }
        case "S":
            guard parent == "SegmentTimeline", Int64(attributes["d"] ?? "").map({ $0 > 0 }) == true,
                  attributes["r"].map({ Int64($0).map { $0 >= 0 } ?? false }) ?? true,
                  attributes["t"].map({ Int64($0).map { $0 >= 0 } ?? false }) ?? true else { fail(parser, "Unbounded or invalid DASH timeline entries are unsupported."); return }
        case "AudioChannelConfiguration", "Role":
            guard ["AdaptationSet", "Representation"].contains(parent ?? "") else { fail(parser, "Invalid DASH audio metadata."); return }
        default: fail(parser, "Unsupported DASH feature. Live streams, DRM, templates, BaseURL and byte ranges are unavailable.")
        }
    }
    func parser(_ parser: XMLParser, didEndElement name: String, namespaceURI: String?, qualifiedName: String?) {
        guard stack.last == name else { fail(parser, "The DASH structure is invalid."); return }; stack.removeLast()
    }
    func parser(_ parser: XMLParser, foundCharacters string: String) {
        textBytes += string.utf8.count
        if textBytes > AudioStreamParser.maximumManifestBytes || !string.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { fail(parser, "DASH text content or XML limits are unsupported.") }
    }
    func parser(_ parser: XMLParser, foundCDATA CDATABlock: Data) { fail(parser, "DASH CDATA is unsupported.") }
    func parser(_ parser: XMLParser, resolveExternalEntityName name: String, systemID: String?) -> Data? { fail(parser, "DASH external entities are unsupported."); return nil }
    func parser(_ parser: XMLParser, foundInternalEntityDeclarationWithName name: String, value: String?) { fail(parser, "DASH entities are unsupported.") }
    func parser(_ parser: XMLParser, foundExternalEntityDeclarationWithName name: String, publicID: String?, systemID: String?) { fail(parser, "DASH external entities are unsupported.") }
    func result() throws -> ParsedAudioStream {
        guard failure == nil, sawMPD, stack.isEmpty, periods == 1, adaptations == 1, representations == 1, lists == 1,
              (adaptationAudio || selectedMIME == "audio/mp4"), selectedMIME == "audio/mp4", selectedCodec?.lowercased().range(of: #"^mp4a\.[0-9a-f]+(?:\.[0-9a-f]+){0,2}$"#, options: .regularExpression) != nil,
              let initialization, !media.isEmpty else { throw AudioStreamParser.invalid("Only finite, unencrypted AAC audio/mp4 DASH SegmentList manifests are supported.") }
        return ParsedAudioStream(resources: [initialization] + media)
    }
}
