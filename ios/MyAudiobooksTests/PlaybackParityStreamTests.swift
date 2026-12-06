import AVFoundation
import CryptoKit
import SwiftData
import XCTest
@testable import MyAudiobooks

private actor OfflineFixtureFetcher {
    var counts: [String: Int] = [:]
    var failOnce: String?
    init(failOnce: String? = nil) { self.failOnce = failOnce }
    func fetch(_ url: URL, range: StreamByteRange?, maximum: Int) throws -> (Data, URL) {
        counts[url.lastPathComponent, default: 0] += 1
        if failOnce == url.lastPathComponent { failOnce = nil; throw CancellationError() }
        let file = try XCTUnwrap(Bundle(for: PlaybackParityStreamTests.self).url(forResource: url.deletingPathExtension().lastPathComponent, withExtension: url.pathExtension))
        var bytes = try Data(contentsOf: file)
        if let range {
            let start = Int(range.offset), end = Int(range.offset + range.length)
            guard start >= 0, end <= bytes.count else { throw StreamFailure.unsupported }
            bytes = bytes.subdata(in: start..<end)
        }
        guard bytes.count <= maximum else { throw StreamFailure.unsupported }
        return (bytes, url)
    }
    func count(_ name: String) -> Int { counts[name] ?? 0 }
}

final class PlaybackParityStreamTests: XCTestCase {
    private let base = URL(string: "https://audio.example.org/tone.m3u8")!
    func testHLSRejectsLiveProtectedDiscontinuousAndMalformedInput() {
        let invalid = [
            "#EXTM3U\n#EXTINF:1,\na.ts\n", // Live.
            "#EXTM3U\n#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"key\"\n#EXTINF:1,\na.ts\n#EXT-X-ENDLIST",
            "#EXTM3U\n#EXTINF:\na.ts\n#EXT-X-ENDLIST",
            "#EXTM3U\n#EXTINF:nan,\na.ts\n#EXT-X-ENDLIST",
            "#EXTM3U\n#EXT-X-BYTERANGE:\n#EXTINF:1,\na.ts\n#EXT-X-ENDLIST",
            "#EXTM3U\n#EXT-X-BYTERANGE:9223372036854775807@9223372036854775807\n#EXTINF:1,\na.ts\n#EXT-X-ENDLIST"
        ]
        for manifest in invalid { XCTAssertThrowsError(try HLSManifest.parse(Data(manifest.utf8), base: base), manifest) }
    }
    func testHLSEncryptionSequenceAndExplicitRange() throws {
        let text = "#EXTM3U\n#EXT-X-MEDIA-SEQUENCE:257\n#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\"\n#EXT-X-BYTERANGE:16@32\n#EXTINF:1,\na.ts\n#EXT-X-ENDLIST"
        let result = try HLSManifest.parse(Data(text.utf8), base: base)
        XCTAssertEqual(result.segments.first?.range, StreamByteRange(offset: 32, length: 16))
        XCTAssertEqual(result.segments.first?.encryption?.iv.suffix(2), Data([1, 1]))
        XCTAssertEqual(result.segments.first?.encryption?.keyURL.absoluteString, "https://audio.example.org/key.bin")
    }
    func testDASHRejectsDynamicDRMVideoAndAdversarialTimeline() {
        let template = "<MPD type=\"static\" mediaPresentationDuration=\"PT3S\"><Period><AdaptationSet contentType=\"audio\"><Representation id=\"0\" codecs=\"mp4a.40.2\"><SegmentTemplate timescale=\"1\" media=\"$Number$.m4s\"><SegmentTimeline>%@</SegmentTimeline></SegmentTemplate></Representation></AdaptationSet></Period></MPD>"
        for entry in ["<S d=\"1\" r=\"9223372036854775807\"/>", "<S d=\"9223372036854775807\" r=\"1\"/>", "<S d=\"0\"/>", "<S t=\"9223372036854775807\" d=\"1\"/>"] {
            XCTAssertThrowsError(try DASHManifest.parse(Data(String(format: template, entry).utf8), base: base))
        }
        for text in ["<MPD type=\"dynamic\"><Period/></MPD>", "<MPD><Period><ContentProtection/></Period></MPD>", "<MPD><Period><AdaptationSet contentType=\"video\"><Representation/></AdaptationSet></Period></MPD>", "<!DOCTYPE MPD [<!ENTITY x SYSTEM 'file:///private/test'>]><MPD/>", "<MPD><Period/><Period/></MPD>"] {
            XCTAssertThrowsError(try DASHManifest.parse(Data(text.utf8), base: base))
        }
    }
    func testRangesHandleIntegerBoundaryWithoutOverflow() throws {
        XCTAssertEqual(StreamByteRange(offset: Int64.max, length: 1).validatedEnd, Int64.max)
        XCTAssertNil(StreamByteRange(offset: Int64.max, length: 2).validatedEnd)
        XCTAssertNil(StreamByteRange(offset: 0, length: 0).validatedEnd)
        XCTAssertNil(StreamByteRange(offset: -1, length: 1).validatedEnd)
        let list = "<MPD><Period><AdaptationSet mimeType=\"audio/mp4\"><Representation><SegmentList><SegmentURL media=\"one.m4s\" mediaRange=\"9223372036854775807-9223372036854775807\"/></SegmentList></Representation></AdaptationSet></Period></MPD>"
        let parsed = try DASHManifest.parse(Data(list.utf8), base: base)
        XCTAssertEqual(parsed.segments.first?.range?.validatedEnd, Int64.max)
    }
    func testStaticDASHSegmentListAndTemplate() throws {
        let list = "<MPD><Period><AdaptationSet mimeType=\"audio/mp4\"><Representation><BaseURL>audio/</BaseURL><SegmentList><Initialization sourceURL=\"init.mp4\"/><SegmentURL media=\"one.m4s\"/><SegmentURL media=\"two.m4s\"/></SegmentList></Representation></AdaptationSet></Period></MPD>"
        XCTAssertEqual(try DASHManifest.parse(Data(list.utf8), base: base).segments.map(\.url.lastPathComponent), ["init.mp4", "one.m4s", "two.m4s"])
        let fixture = try XCTUnwrap(Bundle(for: Self.self).url(forResource: "tone", withExtension: "mpd"))
        XCTAssertEqual(try DASHManifest.parse(Data(contentsOf: fixture), base: base).segments.map(\.url.lastPathComponent), ["init-stream0.m4s", "chunk-stream0-00001.m4s", "chunk-stream0-00002.m4s", "chunk-stream0-00003.m4s"])
    }
    @MainActor func testHLSDASHFullDecodeAndReceiptReuse() async throws {
        for kind in [StreamAcquisition.Kind.hls, .dash] {
            let root = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString).resolvingSymlinksInPath()
            defer { try? FileManager.default.removeItem(at: root) }
            let fetcher = OfflineFixtureFetcher(failOnce: kind == .hls ? "tone-01.ts" : "chunk-stream0-00002.m4s")
            let preparer = OfflineStreamPreparing(fetch: { try await fetcher.fetch($0, range: $1, maximum: $2) })
            let acquisition = StreamAcquisition(kind: kind, manifestURL: URL(string: "https://audio.example.org/tone." + (kind == .hls ? "m3u8" : "mpd"))!)
            do { _ = try await preparer.prepare(acquisition: acquisition, allowedHosts: ["audio.example.org"], workspace: root); XCTFail("Injected interruption must pause preparation") }
            catch is CancellationError { }
            let output = try await preparer.prepare(acquisition: acquisition, allowedHosts: ["audio.example.org"], workspace: root)
            let first = kind == .hls ? "tone-00.ts" : "init-stream0.m4s"
            let count = await fetcher.count(first)
            XCTAssertEqual(count, 1, "A completed segment must be hash-verified and reused")
            let audio = try AVAudioFile(forReading: output)
            XCTAssertGreaterThan(Double(audio.length) / audio.processingFormat.sampleRate, 2.8)
            _ = try await DownloadAudioValidator.shared.validate(output, expectedBytes: nil)
            for receipt in try FileManager.default.contentsOfDirectory(at: root, includingPropertiesForKeys: nil) where receipt.pathExtension == "json" {
                let text = try String(contentsOf: receipt, encoding: .utf8)
                XCTAssertFalse(text.contains("https://"))
                XCTAssertFalse(text.contains("key.bin"))
            }
        }
    }
    func testAES128HLSDownloadsAndDecryptsOriginalFixture() async throws {
        let root = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString).resolvingSymlinksInPath()
        defer { try? FileManager.default.removeItem(at: root) }
        let fetcher = OfflineFixtureFetcher()
        let preparer = OfflineStreamPreparing(fetch: { try await fetcher.fetch($0, range: $1, maximum: $2) })
        let output = try await preparer.prepare(acquisition: StreamAcquisition(kind: .hls,
            manifestURL: URL(string: "https://audio.example.org/encrypted.m3u8")!), allowedHosts: ["audio.example.org"], workspace: root)
        _ = try await DownloadAudioValidator.shared.validate(output, expectedBytes: nil)
        let audio = try AVAudioFile(forReading: output)
        XCTAssertGreaterThan(Double(audio.length) / audio.processingFormat.sampleRate, 2.8)
    }
    func testLongAudiobookUsesCompressedBudgetWithoutPCMExpansion() throws {
        let duration = 48.0 * 3600
        let estimate = try XCTUnwrap(OfflineAudioBudget.encodedBytes(duration: duration))
        XCTAssertLessThan(estimate, 5 * 1024 * 1024 * 1024)
        XCTAssertGreaterThan(duration * 48000 * 2 * 4, Double(estimate) * 10)
        XCTAssertNotNil(OfflineAudioBudget.outputCapacity(available: 12 * 1024 * 1024 * 1024, libraryCopy: true))
        XCTAssertNil(OfflineAudioBudget.encodedBytes(duration: .infinity))
        XCTAssertNil(OfflineAudioBudget.encodedBytes(duration: 8 * 86400))
    }
    func testVorbisExpansionCapRejectsWithoutDeletingCompressedInput() async throws {
        let fixture = try XCTUnwrap(Bundle(for: Self.self).url(forResource: "tone", withExtension: "ogg"))
        let root = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString).resolvingSymlinksInPath()
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: root) }
        let input = root.appending(path: "original.ogg"), output = root.appending(path: "playable.m4b")
        try FileManager.default.copyItem(at: fixture, to: input)
        let original = try Data(contentsOf: input)
        do { _ = try await OfflineAudioPreparer.prepare(input: input, output: output, vorbis: true, maximumBytes: 1024); XCTFail("Expansion beyond the explicit storage cap must fail") }
        catch { }
        XCTAssertEqual(try Data(contentsOf: input), original)
        XCTAssertFalse(FileManager.default.fileExists(atPath: output.path))
    }
    private func toneEnergy(_ file: AVAudioFile, at seconds: Double, frequency: Double) throws -> Double {
        let rate = file.processingFormat.sampleRate
        file.framePosition = Int64(seconds * rate)
        let count = AVAudioFrameCount(rate * 0.1)
        let buffer = try XCTUnwrap(AVAudioPCMBuffer(pcmFormat: file.processingFormat, frameCapacity: count))
        try file.read(into: buffer, frameCount: count)
        let data = try XCTUnwrap(buffer.floatChannelData)[0]
        var sine = 0.0, cosine = 0.0
        for index in 0..<Int(buffer.frameLength) {
            let phase = 2 * Double.pi * frequency * Double(index) / rate
            sine += Double(data[index]) * sin(phase); cosine += Double(data[index]) * cos(phase)
        }
        return sine * sine + cosine * cosine
    }
    @MainActor func testDiscontinuousHLSAndMultiPeriodDASHRetainBothTonesAndFinalTail() async throws {
        for (filename, kind) in [("boundary.m3u8", StreamAcquisition.Kind.hls), ("boundary-remux.m3u8", .hls), ("boundary.mpd", .dash)] {
            let root = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString).resolvingSymlinksInPath()
            defer { try? FileManager.default.removeItem(at: root) }
            let fetcher = OfflineFixtureFetcher(failOnce: filename.hasSuffix("mpd") ? "period-b-00001.m4s" : filename == "boundary-remux.m3u8" ? "part-compatible.ts" : "part-b.ts")
            let preparer = OfflineStreamPreparing(fetch: { try await fetcher.fetch($0, range: $1, maximum: $2) })
            let acquisition = StreamAcquisition(kind: kind, manifestURL: URL(string: "https://audio.example.org/" + filename)!)
            do { _ = try await preparer.prepare(acquisition: acquisition, allowedHosts: ["audio.example.org"], workspace: root); XCTFail("Part-two interruption must prevent truncated publication") }
            catch is CancellationError { }
            let output = try await preparer.prepare(acquisition: acquisition, allowedHosts: ["audio.example.org"], workspace: root)
            let firstName = kind == .dash ? "period-a-init.mp4" : "part-a.ts"
            let count = await fetcher.count(firstName)
            XCTAssertEqual(count, 1)
            let audio = try AVAudioFile(forReading: output, commonFormat: .pcmFormatFloat32, interleaved: false)
            XCTAssertEqual(Double(audio.length) / audio.processingFormat.sampleRate, 4, accuracy: 0.25)
            XCTAssertGreaterThan(try toneEnergy(audio, at: 0.5, frequency: 440), try toneEnergy(audio, at: 0.5, frequency: 880) * 10)
            XCTAssertGreaterThan(try toneEnergy(audio, at: 3, frequency: 880), try toneEnergy(audio, at: 3, frequency: 440) * 10)
            XCTAssertGreaterThan(try toneEnergy(audio, at: 3.75, frequency: 880), try toneEnergy(audio, at: 3.75, frequency: 440) * 10)

        }
    }
    private func prepareCommonCodec(_ filename: String, kind: StreamAcquisition.Kind) async throws {
        let root = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString).resolvingSymlinksInPath()
        defer { try? FileManager.default.removeItem(at: root) }
        let fetcher = OfflineFixtureFetcher()
        let preparer = OfflineStreamPreparing(fetch: { try await fetcher.fetch($0, range: $1, maximum: $2) })
        let output = try await preparer.prepare(acquisition: StreamAcquisition(kind: kind,
            manifestURL: URL(string: "https://audio.example.org/" + filename)!), allowedHosts: ["audio.example.org"], workspace: root)
        XCTAssertEqual(output.pathExtension, "m4b")
        _ = try await DownloadAudioValidator.shared.validate(output, expectedBytes: nil)
        let audio = try AVAudioFile(forReading: output)
        XCTAssertEqual(Double(audio.length) / audio.processingFormat.sampleRate, 3, accuracy: 0.2)
    }
    func testMP3HLSPreparesPlayableCompressedAudio() async throws { try await prepareCommonCodec("mp3.m3u8", kind: .hls) }
    func testOpusWebMDASHPreparesPlayableCompressedAudio() async throws { try await prepareCommonCodec("opus.mpd", kind: .dash) }
    func testFragmentedWebMWithoutAudioCannotInventDuration() async throws {
        let root = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString).resolvingSymlinksInPath()
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: root) }
        let fixture = try XCTUnwrap(Bundle(for: Self.self).url(forResource: "opus-init", withExtension: "webm"))
        let input = root.appending(path: "header-only.webm"), output = root.appending(path: "invalid.m4b")
        try FileManager.default.copyItem(at: fixture, to: input)
        let original = try Data(contentsOf: input)
        do {
            _ = try await OfflineAudioPreparer.prepareParts(inputs: [input], output: output, maximumBytes: 64 * 1024 * 1024)
            XCTFail("An initialization header with no audio packets must not invent duration")
        } catch { }
        XCTAssertFalse(FileManager.default.fileExists(atPath: output.path))
        XCTAssertEqual(try Data(contentsOf: input), original)
    }
    func testFLACDASHPreparesPlayableCompressedAudio() async throws { try await prepareCommonCodec("flac.mpd", kind: .dash) }
    func testInheritedSegmentBaseSIDXPreparesPlayableCompressedAudio() async throws { try await prepareCommonCodec("sidx.mpd", kind: .dash) }
    func testHLSGapWithExistingPayloadPreparesPlayableCompressedAudio() async throws { try await prepareCommonCodec("gap.m3u8", kind: .hls) }
    @MainActor func testVorbisImportPreservesOriginalAndCreatesPlayableCompanion() async throws {
        let fixture = try XCTUnwrap(Bundle(for: Self.self).url(forResource: "tone", withExtension: "ogg"))
        let original = try Data(contentsOf: fixture)
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let database = try ModelContainer(for: schema, migrationPlan: LibraryMigrationPlan.self,
            configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        let root = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString).resolvingSymlinksInPath()
        defer { try? FileManager.default.removeItem(at: root) }
        let store = try LibraryStore(container: database, audioRoot: root)
        await store.importAudio([fixture])
        XCTAssertNil(store.errorMessage)
        let book = try XCTUnwrap(store.books.first)
        let playable = try XCTUnwrap(store.urls(for: book).first)
        _ = try await DownloadAudioValidator.shared.validate(playable, expectedBytes: nil)
        let compressed = playable.deletingLastPathComponent().appending(path: "0000.ogg")
        XCTAssertEqual(try Data(contentsOf: compressed), original)
        XCTAssertEqual(book.tracks.first?.originalFilename, "tone.ogg")
        XCTAssertEqual(try Data(contentsOf: fixture), original)
    }
}

/// These gates require an actual app-hosted XCTest process with a working UIApplication audio session.
/// Standalone simulator xctest can decode audio, but its RemoteIO service cannot provide app playback.
@MainActor final class PlaybackParityHostedAudioTests: XCTestCase {
    private func requireApplicationAudioHost() throws {
        guard ProcessInfo.processInfo.environment["MYAUDIOBOOKS_HOSTED_AUDIO"] == "1" else {
            throw XCTSkip("Run in the real app-hosted audio QA gate; standalone xctest has no UIApplication audio host.")
        }
    }
    func testPreparedMultipartStreamActuallyPlaysAndSeeksAcrossBoundary() async throws {
        try requireApplicationAudioHost()
        let root = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString).resolvingSymlinksInPath()
        defer { try? FileManager.default.removeItem(at: root) }
        let fetcher = OfflineFixtureFetcher()
        let preparer = OfflineStreamPreparing(fetch: { try await fetcher.fetch($0, range: $1, maximum: $2) })
        let output = try await preparer.prepare(acquisition: StreamAcquisition(kind: .hls,
            manifestURL: URL(string: "https://audio.example.org/boundary.m3u8")!), allowedHosts: ["audio.example.org"], workspace: root)
        let player = PlaybackService(defaults: UserDefaults(suiteName: UUID().uuidString)!)
        try player.load(bookID: "hosted-stream", title: "Original two-tone stream", urls: [output])
        defer { player.stop() }
        player.play(); try await Task.sleep(for: .milliseconds(700)); player.checkpointProgress()
        XCTAssertTrue(player.isPlaying); XCTAssertGreaterThan(player.positionSeconds, 0.1)
        player.pause(); player.seekBook(to: 3); player.play()
        try await Task.sleep(for: .milliseconds(350)); player.checkpointProgress()
        XCTAssertGreaterThan(player.positionSeconds, 3.1)
    }
}
