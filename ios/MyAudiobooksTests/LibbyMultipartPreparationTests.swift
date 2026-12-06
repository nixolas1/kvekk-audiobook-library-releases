import AVFoundation
import Foundation
import XCTest
@testable import MyAudiobooks

final class LibbyMultipartPreparationTests: XCTestCase {
    func testAuthorizedMultipartOrderAndExplicitChaptersSurviveCompressedPreparation() async throws {
        let root = URL.temporaryDirectory.appending(path: UUID().uuidString)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: root) }
        let format = try XCTUnwrap(AVAudioFormat(standardFormatWithSampleRate: 48000, channels: 1))
        var inputs: [URL] = []
        for (index, frequency) in [440.0, 880.0].enumerated() {
            let url = root.appending(path: "part\(index).m4a")
            let buffer = try XCTUnwrap(AVAudioPCMBuffer(pcmFormat: format, frameCapacity: 48000)); buffer.frameLength = 48000
            let samples = try XCTUnwrap(buffer.floatChannelData)[0]
            for frame in 0..<48000 { samples[frame] = Float(sin(Double(frame) * frequency * 2 * .pi / 48000) * 0.2) }
            do { let file = try AVAudioFile(forWriting: url, settings: [AVFormatIDKey: kAudioFormatMPEG4AAC, AVSampleRateKey: 48000, AVNumberOfChannelsKey: 1, AVEncoderBitRateKey: 128000], commonFormat: .pcmFormatFloat32, interleaved: false); try file.write(from: buffer) }
            inputs.append(url)
        }
        let output = root.appending(path: "book.m4b")
        let chapters = [ProtectedAudioChapter(title: "First", startSeconds: 0, durationSeconds: 1), ProtectedAudioChapter(title: "Second", startSeconds: 1, durationSeconds: 1)]
        _ = try await OfflineAudioPreparer.prepareParts(inputs: inputs, output: output, maximumBytes: 64 * 1024 * 1024, chapters: chapters)
        let file = try AVAudioFile(forReading: output)
        let duration = Double(file.length) / file.processingFormat.sampleRate
        XCTAssertEqual(duration, 2, accuracy: 0.1)
        let asset = AVURLAsset(url: output)
        let locales = try await asset.load(.availableChapterLocales)
        let locale = try XCTUnwrap(locales.first, "Prepared chapter track must declare an actual locale")
        let groups = try await asset.loadChapterMetadataGroups(withTitleLocale: locale, containingItemsWithCommonKeys: [])
        if groups.count != 2 {
            let attachment = XCTAttachment(data: try Data(contentsOf: output), uniformTypeIdentifier: "public.mpeg-4-audio")
            attachment.name = "libby-multipart-chapters.m4b"; attachment.lifetime = .keepAlways; add(attachment)
        }
        XCTAssertEqual(groups.count, 2)
        XCTAssertEqual(groups.map { CMTimeGetSeconds($0.timeRange.start) }, [0, 1])
        let loaded = await ChapterLoader.load(url: output, track: 0, duration: duration, preferredLanguages: ["zz-ZZ"])
        XCTAssertEqual(loaded.map(\.title), ["First", "Second"], "Production loader must recover the real chapter locale")
        XCTAssertEqual(loaded.map(\.startSeconds), [0, 1])
        let buffer = try XCTUnwrap(AVAudioPCMBuffer(pcmFormat: file.processingFormat, frameCapacity: 4096))
        var crossings: [Int] = []
        for seconds in [0.3, 1.3] {
            file.framePosition = Int64(seconds * file.processingFormat.sampleRate)
            try file.read(into: buffer)
            let values = try XCTUnwrap(buffer.floatChannelData)[0]
            var count = 0
            for i in 1..<Int(buffer.frameLength) where values[i - 1] <= 0 && values[i] > 0 { count += 1 }
            crossings.append(count)
        }
        XCTAssertGreaterThan(crossings[0], 20)
        XCTAssertGreaterThan(crossings[1], crossings[0] * 3 / 2, "Second tone must remain after multipart boundary")
    }
}
