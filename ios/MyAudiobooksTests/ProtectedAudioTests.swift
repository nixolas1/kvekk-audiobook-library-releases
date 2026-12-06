import AVFoundation
import XCTest
@testable import MyAudiobooks

private final class ProtectedProgressProbe: @unchecked Sendable {
    private let lock = NSLock()
    private var values: [Double] = []
    func record(_ value: Double) { lock.withLock { values.append(value) } }
    var count: Int { lock.withLock { values.count } }
}

@MainActor final class ProtectedAudioTests: XCTestCase {
    private var aaxc: ProtectedAudioPreparation { .aaxc(key: Data(0..<16), iv: Data(16..<32)) }
    private var aax: ProtectedAudioPreparation { .aax(activationBytes: Data([17, 34, 51, 68])) }
    private func fixture(_ format: String) throws -> URL {
        try XCTUnwrap(Bundle(for: Self.self).url(forResource: "synthetic", withExtension: format))
    }
    private func ownedFixture(_ format: String, root: URL) throws -> URL {
        let url = root.appending(path: "input." + format)
        try FileManager.default.copyItem(at: fixture(format), to: url)
        return url
    }
    private func preparedFiles(_ root: URL) throws -> [String] {
        try FileManager.default.contentsOfDirectory(atPath: root.path).filter { $0.hasSuffix(".m4b") }
    }
    private func directory() throws -> URL {
        let value = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        try FileManager.default.createDirectory(at: value, withIntermediateDirectories: true)
        return value.resolvingSymlinksInPath()
    }
    private func verify(_ format: String, preparation: ProtectedAudioPreparation) async throws {
        let root = try directory(); defer { try? FileManager.default.removeItem(at: root) }
        let input = try ownedFixture(format, root: root), original = try Data(contentsOf: input)
        let output = try await ProtectedAudioPreparer(directory: root).prepare(input: input, preparation: preparation,
            chapters: [], expectedBytes: Int64(original.count), progress: { _ in })
        XCTAssertEqual(output.inputBytes, Int64(original.count)); XCTAssertGreaterThan(output.outputBytes, 0)
        XCTAssertEqual(output.duration, 3, accuracy: 0.25)
        let audio = try AVAudioFile(forReading: output.url)
        XCTAssertGreaterThan(audio.length, 0)
        let asset = AVURLAsset(url: output.url)
        let locales = try await asset.load(.availableChapterLocales)
        let locale = try XCTUnwrap(locales.first, "Prepared chapter track must declare an actual locale")
        let groups = try await asset.loadChapterMetadataGroups(withTitleLocale: locale, containingItemsWithCommonKeys: [])
        if groups.count != 2 {
            let attachment = XCTAttachment(data: try Data(contentsOf: output.url), uniformTypeIdentifier: "public.mpeg-4-audio")
            attachment.name = "prepared-" + format + ".m4b"
            attachment.lifetime = .keepAlways
            add(attachment)
        }
        let tracks = try await asset.load(.tracks)
        XCTAssertEqual(groups.count, 2, "Preserve existing embedded chapters; locales=\(locales), tracks=\(tracks.map { $0.mediaType.rawValue })")
        let loaded = await ChapterLoader.load(url: output.url, track: 0, duration: output.duration, preferredLanguages: ["zz-ZZ"])
        XCTAssertEqual(loaded.map(\.title), ["Opening", "Finale"])
        XCTAssertEqual(loaded.count, 2)
        if loaded.count == 2 {
            XCTAssertEqual(loaded[0].startSeconds, 0, accuracy: 0.01)
            XCTAssertEqual(loaded[1].startSeconds, 1.5, accuracy: 0.01)
        }
        XCTAssertEqual(try Data(contentsOf: input), original)
        XCTAssertEqual(output.url.pathExtension, "m4b")
    }
    func testSyntheticAAXCProducesNativelyDecodedM4BAndPreservesChapters() async throws { try await verify("aaxc", preparation: aaxc) }
    func testSyntheticAAXProducesNativelyDecodedM4BAndPreservesChapters() async throws { try await verify("aax", preparation: aax) }

    func testWrongAAXAndAAXCSecretsCannotPublishOutputOrModifyInput() async throws {
        for (format, secret) in [("aax", ProtectedAudioPreparation.aax(activationBytes: Data(repeating: 0, count: 4))),
                                 ("aaxc", ProtectedAudioPreparation.aaxc(key: Data(repeating: 0, count: 16), iv: Data(16..<32)))] {
            let root = try directory(); defer { try? FileManager.default.removeItem(at: root) }
            let input = try ownedFixture(format, root: root), original = try Data(contentsOf: input)
            do {
                _ = try await ProtectedAudioPreparer(directory: root).prepare(input: input, preparation: secret, chapters: [], expectedBytes: nil, progress: { _ in })
                XCTFail("Incorrect synthetic credentials must fail")
            } catch { XCTAssertFalse(error is CancellationError) }
            XCTAssertTrue(try preparedFiles(root).isEmpty)
            XCTAssertEqual(try Data(contentsOf: input), original)
        }
    }
    func testTruncatedCiphertextAndWrongDeclaredSizeCannotPublishPartialAudio() async throws {
        let root = try directory(); defer { try? FileManager.default.removeItem(at: root) }
        let original = try Data(contentsOf: fixture("aaxc"))
        let truncated = root.appending(path: "truncated.aaxc")
        try original.prefix(original.count / 2).write(to: truncated)
        let outputRoot = root.appending(path: "Output")
        for expected in [Int64(original.count), Int64(original.count / 2)] {
            do {
                _ = try await ProtectedAudioPreparer(directory: outputRoot, inputRoot: root).prepare(input: truncated, preparation: aaxc,
                    chapters: [], expectedBytes: expected, progress: { _ in })
                XCTFail("An incomplete protected recording must fail even without a matching full size")
            } catch { }
        }
        if FileManager.default.fileExists(atPath: outputRoot.path) { XCTAssertTrue(try FileManager.default.contentsOfDirectory(atPath: outputRoot.path).isEmpty) }
        XCTAssertEqual(try Data(contentsOf: truncated), original.prefix(original.count / 2))
    }
    func testCancellationDuringNativePreparationRemovesOnlyOwnedOutput() async throws {
        let root = try directory(); defer { try? FileManager.default.removeItem(at: root) }
        let input = try ownedFixture("aaxc", root: root), original = try Data(contentsOf: input)
        let preparation = aaxc, probe = ProtectedProgressProbe()
        let preparer = ProtectedAudioPreparer(directory: root)
        let task = Task {
            try await preparer.prepare(input: input, preparation: preparation, chapters: [], expectedBytes: nil) { fraction in
                probe.record(fraction)
                withUnsafeCurrentTask { $0?.cancel() }
            }
        }
        do { _ = try await task.value; XCTFail("Cancellation during remux must fail") }
        catch { XCTAssertTrue(error is CancellationError) }
        XCTAssertGreaterThan(probe.count, 0, "Cancellation was triggered from the actual native packet loop")
        XCTAssertTrue(try preparedFiles(root).isEmpty)
        XCTAssertEqual(try Data(contentsOf: input), original)
    }
    func testSourceChaptersCanBeProvidedWithoutChangingDecodedAudioDuration() async throws {
        let root = try directory(); defer { try? FileManager.default.removeItem(at: root) }
        let chapters = [ProtectedAudioChapter(title: "Provider opening", startSeconds: 0, durationSeconds: 1),
                        ProtectedAudioChapter(title: "Provider ending", startSeconds: 1, durationSeconds: 2)]
        let input = try ownedFixture("aaxc", root: root)
        let output = try await ProtectedAudioPreparer(directory: root).prepare(input: input, preparation: aaxc,
            chapters: chapters, expectedBytes: nil, progress: { _ in })
        let loaded = await ChapterLoader.load(url: output.url, track: 0, duration: output.duration, preferredLanguages: ["zz-ZZ"])
        XCTAssertEqual(loaded.count, 2)
        XCTAssertEqual(loaded.map(\.title), ["Provider opening", "Provider ending"])
        if loaded.count == 2 {
            XCTAssertEqual(loaded[0].startSeconds, 0, accuracy: 0.01)
            XCTAssertEqual(loaded[1].startSeconds, 1, accuracy: 0.01)
        }
        XCTAssertEqual(output.duration, 3, accuracy: 0.25)
    }
    func testCredentialsHaveRedactedDescriptionsAndExactLengthValidation() throws {
        XCTAssertEqual(String(describing: aaxc), "ProtectedAudioPreparation(aaxc, redacted)")
        XCTAssertEqual(String(reflecting: aax), "ProtectedAudioPreparation(aax, redacted)")
        XCTAssertThrowsError(try ProtectedAudioPreparation.aax(activationBytes: Data()).validate())
        XCTAssertThrowsError(try ProtectedAudioPreparation.aaxc(key: Data(repeating: 1, count: 15), iv: Data(repeating: 1, count: 16)).validate())
    }
}
