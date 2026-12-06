import XCTest
@testable import MyAudiobooks

final class AudioStreamParserTests: XCTestCase {
    private let base = URL(string: "https://audio.example.org/book/manifest.m3u8?private-token=not-for-errors")!
    private var hls: String { "#EXTM3U\n#EXT-X-VERSION:7\n#EXT-X-TARGETDURATION:2\n#EXT-X-PLAYLIST-TYPE:VOD\n#EXT-X-MAP:URI=\"init.mp4\"\n#EXTINF:1.0,\nsegment-000.m4s\n#EXTINF:1.0,\nsegment-001.m4s\n#EXT-X-ENDLIST\n" }
    private var dash: String { #"<MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static"><Period><AdaptationSet contentType="audio" mimeType="audio/mp4"><Representation codecs="mp4a.40.2"><SegmentList timescale="44100"><Initialization sourceURL="init.mp4"/><SegmentTimeline><S d="44100"/><S d="44100"/></SegmentTimeline><SegmentURL media="segment-000.m4s"/><SegmentURL media="segment-001.m4s"/></SegmentList></Representation></AdaptationSet></Period></MPD>"# }
    func testFiniteHLSReturnsInitializationThenOrderedMediaAndValidatesEveryURL() throws {
        let parsed = try AudioStreamParser.parse(Data(hls.utf8), format: .hls, baseURL: base)
        XCTAssertEqual(parsed.resources.map(\.role), [.initialization, .media, .media])
        XCTAssertEqual(parsed.resources.map { $0.url.lastPathComponent }, ["init.mp4", "segment-000.m4s", "segment-001.m4s"])
        XCTAssertEqual(parsed.resources.first?.url.absoluteString, "https://audio.example.org/book/init.mp4")
    }
    func testHLSRejectsLiveMasterEncryptionDiscontinuityRangesAndTS() {
        let unsupported = [hls.replacingOccurrences(of: "#EXT-X-ENDLIST", with: ""),
            hls.replacingOccurrences(of: "#EXT-X-VERSION:7", with: "#EXT-X-STREAM-INF:BANDWIDTH=64000,CODECS=\"mp4a.40.2\""),
            hls.replacingOccurrences(of: "#EXT-X-VERSION:7", with: "#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\""),
            hls.replacingOccurrences(of: "#EXT-X-VERSION:7", with: "#EXT-X-DISCONTINUITY"),
            hls.replacingOccurrences(of: "#EXTINF:1.0,", with: "#EXT-X-BYTERANGE:100@0\n#EXTINF:1.0,"),
            hls.replacingOccurrences(of: "URI=\"init.mp4\"", with: "URI=\"init.mp4\",BYTERANGE=\"100@0\""),
            hls.replacingOccurrences(of: "segment-000.m4s", with: "segment-000.ts")]
        for manifest in unsupported { XCTAssertThrowsError(try AudioStreamParser.parse(Data(manifest.utf8), format: .hls, baseURL: base)) }
    }
    func testHLSRejectsUnsafeURLsBeforeAnyCallerCouldFetchResources() {
        for value in ["http://audio.example.org/one.m4s", "https://127.0.0.1/one.m4s", "https://localhost/one.m4s", "file:///tmp/one.m4s", "https://user:password@audio.example.org/one.m4s", "https://audio.example.org/one.m4s#part"] {
            XCTAssertThrowsError(try AudioStreamParser.parse(Data(hls.replacingOccurrences(of: "segment-000.m4s", with: value).utf8), format: .hls, baseURL: base))
        }
    }
    func testHLSRejectsChangedInitializationDanglingSegmentsAndExcessiveInput() {
        XCTAssertThrowsError(try AudioStreamParser.parse(Data(hls.replacingOccurrences(of: "segment-001.m4s", with: "#EXT-X-MAP:URI=\"other.mp4\"\nsegment-001.m4s").utf8), format: .hls, baseURL: base))
        XCTAssertThrowsError(try AudioStreamParser.parse(Data(hls.replacingOccurrences(of: "#EXT-X-ENDLIST", with: "#EXTINF:1.0,\n#EXT-X-ENDLIST").utf8), format: .hls, baseURL: base))
        XCTAssertThrowsError(try AudioStreamParser.parse(Data(("#EXTM3U\n#" + String(repeating: " ", count: 17_000) + "\n").utf8), format: .hls, baseURL: base))
        XCTAssertThrowsError(try AudioStreamParser.parse(Data(repeating: 32, count: AudioStreamParser.maximumManifestBytes + 1), format: .hls, baseURL: base))
    }
    func testStaticAACDASHSegmentListReturnsOrderedParts() throws {
        let parsed = try AudioStreamParser.parse(Data(dash.utf8), format: .dash, baseURL: URL(string: "https://audio.example.org/book/manifest.mpd")!)
        XCTAssertEqual(parsed.resources.map(\.role), [.initialization, .media, .media])
        XCTAssertEqual(parsed.resources.last?.url.lastPathComponent, "segment-001.m4s")
    }
    func testDASHRejectsDynamicDRMTemplatesBaseURLsAndRanges() {
        let unsupported = [dash.replacingOccurrences(of: "type=\"static\"", with: "type=\"dynamic\""),
            dash.replacingOccurrences(of: "<Representation", with: "<ContentProtection/><Representation"),
            dash.replacingOccurrences(of: "<SegmentList timescale=\"44100\">", with: "<SegmentTemplate media=\"part-$Number$.m4s\"/>"),
            dash.replacingOccurrences(of: "<Period>", with: "<Period><BaseURL>https://other.example.org/</BaseURL>"),
            dash.replacingOccurrences(of: "media=\"segment-000.m4s\"", with: "media=\"segment-000.m4s\" mediaRange=\"0-100\"")]
        for manifest in unsupported { XCTAssertThrowsError(try AudioStreamParser.parse(Data(manifest.utf8), format: .dash, baseURL: base)) }
    }
    func testDASHRejectsVideoOtherCodecsMultipleRepresentationsAndUnsafePartHost() {
        let unsupported = [dash.replacingOccurrences(of: "contentType=\"audio\"", with: "contentType=\"video\""),
            dash.replacingOccurrences(of: "mp4a.40.2", with: "opus"), dash.replacingOccurrences(of: "mp4a.40.2", with: "mp4a.40.2,avc1.64001f"),
            dash.replacingOccurrences(of: "</AdaptationSet>", with: "<Representation codecs=\"mp4a.40.2\"/></AdaptationSet>"),
            dash.replacingOccurrences(of: "segment-000.m4s", with: "https://192.168.1.2/part.m4s")]
        for manifest in unsupported { XCTAssertThrowsError(try AudioStreamParser.parse(Data(manifest.utf8), format: .dash, baseURL: base)) }
    }
    func testDASHRejectsDTDAndEntityDeclarationsWithoutResolving() {
        for prefix in ["<!DOCTYPE MPD SYSTEM \"https://private.example.org/config\">", "<!DOCTYPE MPD [<!ENTITY secret SYSTEM \"file:///etc/passwd\">]>", "<!ENTITY secret \"value\">"] {
            XCTAssertThrowsError(try AudioStreamParser.parse(Data((prefix + dash).utf8), format: .dash, baseURL: base))
        }
    }
    func testStreamPartLimitAndRedactedErrors() {
        let extra = String(repeating: "#EXTINF:1,\nx.m4s\n", count: AudioStreamParser.maximumMediaParts + 1)
        let excessive = "#EXTM3U\n#EXT-X-MAP:URI=\"init.mp4\"\n" + extra + "#EXT-X-ENDLIST\n"
        XCTAssertThrowsError(try AudioStreamParser.parse(Data(excessive.utf8), format: .hls, baseURL: base)) { error in
            XCTAssertFalse(error.localizedDescription.contains("private-token")); XCTAssertFalse(error.localizedDescription.contains("audio.example.org"))
        }
    }
}
