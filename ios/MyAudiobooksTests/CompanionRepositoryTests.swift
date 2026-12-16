#if DEBUG
import CryptoKit
import Foundation
import XCTest
@testable import MyAudiobooks

private actor CompanionFixtureProvider: CompanionProviding {
    let candidates: [CompanionCandidate]
    let bodies: [String: Data]
    private var interruptOnce: Bool
    private(set) var calls = [String]()
    private(set) var offsets = [Int]()
    private(set) var searches = 0

    init(_ files: [Data], interruptOnce: Bool = false, wrongFirstChecksum: Bool = false) {
        var choices = [CompanionCandidate](), content = [String: Data]()
        for (i, bytes) in files.enumerated() {
            let md5 = wrongFirstChecksum && i == 0 ? String(repeating: "f", count: 32)
                : Insecure.MD5.hash(data: bytes).map { String(format: "%02x", $0) }.joined()
            choices.append(CompanionCandidate(title: "Night Passage", author: "Kvekk", series: nil, year: 2020 + i,
                                              language: "English", size: bytes.count, md5: md5, illustratedQuery: i > 0))
            content[md5] = bytes
        }
        candidates = choices
        bodies = content
        self.interruptOnce = interruptOnce
    }

    func search(_ work: CompanionWork) async throws -> [CompanionCandidate] {
        searches += 1
        return candidates
    }

    func download(_ edition: CompanionCandidate, to file: URL, progress: @escaping @Sendable (Int, Int?) -> Void) async throws {
        calls.append(edition.id)
        let data = try XCTUnwrap(bodies[edition.id])
        let partial = (try? Data(contentsOf: file)) ?? Data()
        offsets.append(partial.count)
        if interruptOnce {
            interruptOnce = false
            try data.prefix(53).write(to: file)
            progress(53, data.count)
            throw CompanionError.transfer
        }
        XCTAssertTrue(data.starts(with: partial))
        try data.write(to: file)
        progress(data.count, data.count)
    }
}

final class CompanionRepositoryTests: XCTestCase {
    private let work = CompanionWork(title: "Night Passage", author: "Kvekk")
    private var book: Data { CompanionSample.archive(CompanionSample.entries(art: nil, ncx: false)) }

    private func temporaryRoot() throws -> URL {
        let root = URL.temporaryDirectory.appending(path: UUID().uuidString, directoryHint: .isDirectory)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        addTeardownBlock { try? FileManager.default.removeItem(at: root) }
        return root
    }

    func testInvalidAndWrongChecksumFilesFallBackThenCacheOpensOffline() async throws {
        let cache = CompanionCache(root: try temporaryRoot(), bookID: "../untrusted/identifier")
        let provider = CompanionFixtureProvider([Data("bad checksum".utf8), Data("not an epub".utf8), book,
                                                Data("unused".utf8)], wrongFirstChecksum: true)
        let repository = CompanionRepository(cache: cache, provider: provider)
        let ready = try await repository.acquire(work) { _ in }
        let calls = await provider.calls
        XCTAssertEqual(calls.count, 3)
        XCTAssertEqual(ready.edition.candidate?.md5, calls.last)
        XCTAssertEqual(ready.edition.alternatives.count, 1)
        XCTAssertNotNil(ready.edition.upgrade)
        XCTAssertFalse(cache.directory.path.contains("untrusted"))
        XCTAssertNil(cache.pending())
        let reopened = try await CompanionRepository(cache: cache, provider: provider).restore()
        XCTAssertEqual(reopened?.edition.generation, ready.edition.generation)
        XCTAssertEqual(reopened?.index.chapters.count, 4)
        let searches = await provider.searches
        XCTAssertEqual(searches, 1)
    }

    func testAutomaticFallbackStopsAfterThreeCandidates() async throws {
        let cache = CompanionCache(root: try temporaryRoot(), bookID: "first")
        let provider = CompanionFixtureProvider([Data([1]), Data([2]), Data([3]), book])
        do {
            _ = try await CompanionRepository(cache: cache, provider: provider).acquire(work) { _ in }
            XCTFail("A fourth download was attempted")
        } catch { XCTAssertEqual(error as? CompanionError, .invalidBook) }
        let calls = await provider.calls
        XCTAssertEqual(calls.count, 3)
        XCTAssertNil(try cache.restore())
        XCTAssertNil(cache.pending())
    }

    func testInterruptedProgressRestoresWithoutAnotherSearch() async throws {
        let cache = CompanionCache(root: try temporaryRoot(), bookID: "first")
        let provider = CompanionFixtureProvider([book], interruptOnce: true)
        let original = CompanionRepository(cache: cache, provider: provider)
        do {
            _ = try await original.acquire(work) { _ in }
            XCTFail("The first transfer should have been interrupted")
        } catch { XCTAssertEqual(error as? CompanionError, .transfer) }
        let nextLaunch = CompanionRepository(cache: cache, provider: provider)
        let resumable = await nextLaunch.resumeState(for: work)
        XCTAssertEqual(resumable?.1, 53)
        let unrelated = await nextLaunch.resumeState(for: CompanionWork(title: "Different author", author: "Other"))
        XCTAssertNil(unrelated)
        let ready = try await nextLaunch.acquire(work, resume: true) { _ in }
        XCTAssertEqual(ready.index.title, "Night Passage")
        let offsets = await provider.offsets
        let searches = await provider.searches
        XCTAssertEqual(offsets, [0, 53])
        XCTAssertEqual(searches, 1)
        XCTAssertNil(cache.pending())
    }

    func testLocalImportKeepsOriginalAndFailedReplacementKeepsWorkingEdition() throws {
        let root = try temporaryRoot()
        let url = root.appending(path: "source.epub")
        try book.write(to: url)
        let cache = CompanionCache(root: root, bookID: "first")
        let current = try cache.importBook(url)
        XCTAssertEqual(try Data(contentsOf: url), book)
        XCTAssertNil(current.edition.candidate)
        let rejected = root.appending(path: "other.epub")
        try Data("an invalid archive".utf8).write(to: rejected)
        XCTAssertThrowsError(try cache.importBook(rejected))
        let reopened = try XCTUnwrap(cache.restore())
        XCTAssertEqual(reopened.edition.generation, current.edition.generation)
        XCTAssertEqual(try Data(contentsOf: rejected), Data("an invalid archive".utf8))
        let sibling = CompanionCache(root: root, bookID: "second")
        XCTAssertNil(try sibling.restore())
        let cached = try FileManager.default.contentsOfDirectory(atPath: cache.directory.path)
        XCTAssertEqual(cached.filter { $0.hasSuffix(".epub") }.count, 1)
        XCTAssertFalse(cached.contains { $0.hasSuffix(".part") })
    }
}
#endif
