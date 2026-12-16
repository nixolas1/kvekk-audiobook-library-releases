import XCTest
import UIKit
@testable import MyAudiobooks

private actor ArtworkFixture: BookArtworkFetching {
    let data: Data
    private(set) var calls: [URL] = []
    var fail = false
    var hold = false
    private var waiting: CheckedContinuation<Void, Never>?
    init(_ data: Data) { self.data = data }
    func configure(fail: Bool = false, hold: Bool = false) { self.fail = fail; self.hold = hold }
    func release() { waiting?.resume(); waiting = nil }
    func fetch(_ url: URL) async throws -> (Data, URLResponse) {
        calls.append(url)
        if hold { await withCheckedContinuation { waiting = $0 } }
        if fail { throw URLError(.notConnectedToInternet) }
        return (data, HTTPURLResponse(url: url, statusCode: 200, httpVersion: nil, headerFields: ["Content-Type": "image/png"])!)
    }
}
@MainActor final class BookArtworkLoaderTests: XCTestCase {
    private func fixture() -> Data {
        let format = UIGraphicsImageRendererFormat(); format.scale = 1
        return UIGraphicsImageRenderer(size: CGSize(width: 12, height: 16), format: format).pngData { context in
            UIColor.systemBlue.setFill(); context.fill(CGRect(x: 0, y: 0, width: 12, height: 16))
        }
    }
    func testCachedLibraryImageRemainsAvailableWhenNetworkFails() async throws {
        let fetcher = ArtworkFixture(fixture())
        let cache = URLCache(memoryCapacity: 1024 * 1024, diskCapacity: 0)
        let loader = BookArtworkLoader(fetcher: fetcher, cache: cache)
        let url = URL(string: "https://covers.example/" + UUID().uuidString + ".png")!
        _ = try await loader.image(for: url)
        await fetcher.configure(fail: true)
        let image = try await loader.image(for: url)
        XCTAssertEqual(image.image.size, CGSize(width: 12, height: 16))
        let calls = await fetcher.calls
        XCTAssertEqual(calls, [url])
    }
    func testCacheOnlyLookupUsesBothCachesWithoutFetchingOnMissOrCorruptData() async throws {
        let fetcher = ArtworkFixture(fixture())
        let local = URLCache(memoryCapacity: 1_048_576, diskCapacity: 0)
        let loader = BookArtworkLoader(fetcher: fetcher, cache: local)
        let url = try XCTUnwrap(URL(string: "https://covers.example/\(UUID().uuidString).png"))
        let request = URLRequest(url: url)
        defer { URLCache.shared.removeCachedResponse(for: request) }
        let response = try XCTUnwrap(HTTPURLResponse(url: url, statusCode: 200, httpVersion: nil, headerFields: nil))
        let miss = await loader.cachedImage(for: url)
        XCTAssertNil(miss)
        let cached = CachedURLResponse(response: response, data: fixture())
        local.storeCachedResponse(cached, for: request)
        let localHit = await loader.cachedImage(for: url)
        XCTAssertEqual(localHit?.image.size, CGSize(width: 12, height: 16))
        local.storeCachedResponse(CachedURLResponse(response: response, data: Data([0])), for: request)
        let corrupt = await loader.cachedImage(for: url)
        XCTAssertNil(corrupt)
        URLCache.shared.storeCachedResponse(cached, for: request)
        let sharedHit = await loader.cachedImage(for: url)
        XCTAssertEqual(sharedHit?.image.size, CGSize(width: 12, height: 16))
        let calls = await fetcher.calls
        XCTAssertTrue(calls.isEmpty)
    }
    func testChangedCoverURLFetchesNewImageRatherThanPreviousBookCache() async throws {
        let fetcher = ArtworkFixture(fixture())
        let loader = BookArtworkLoader(fetcher: fetcher, cache: URLCache(memoryCapacity: 1024 * 1024, diskCapacity: 0))
        let first = URL(string: "https://covers.example/first-" + UUID().uuidString + ".png")!
        let second = URL(string: "https://covers.example/second-" + UUID().uuidString + ".png")!
        _ = try await loader.image(for: first); _ = try await loader.image(for: second)
        let calls = await fetcher.calls
        XCTAssertEqual(calls, [first, second])
    }
    func testCanceledOldBookRequestCannotPublishNoncooperativeImageResult() async throws {
        let fetcher = ArtworkFixture(fixture()); await fetcher.configure(hold: true)
        let loader = BookArtworkLoader(fetcher: fetcher, cache: URLCache(memoryCapacity: 1024 * 1024, diskCapacity: 0))
        let url = URL(string: "https://covers.example/" + UUID().uuidString + ".png")!
        let old = Task { try await loader.image(for: url) }
        for _ in 0..<100 { if !(await fetcher.calls).isEmpty { break }; await Task.yield() }
        old.cancel(); await fetcher.release()
        do { _ = try await old.value; XCTFail("Canceled artwork must not be published") }
        catch { XCTAssertTrue(error is CancellationError) }
    }
    func testImagePolicyRejectsCredentialsAndPrivateHosts() {
        XCTAssertNil(BookArtworkLoader.address("https://user:secret@example.org/cover.png"))
        XCTAssertNil(BookArtworkLoader.address("https://127.0.0.1/cover.png"))
        XCTAssertNil(BookArtworkLoader.address("http://example.org/cover.png"))
        XCTAssertEqual(BookArtworkLoader.address("https://example.org/cover.png#image")?.fragment, nil)
    }
}
