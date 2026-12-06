import XCTest
@testable import MyAudiobooks

private struct FallbackSourceTransport: SourceTransport {
    var status: Int? = nil
    var malformed = false
    func fetch(_ url: URL, hosts: Set<String>) async throws -> Data {
        if let status { throw SourceError.response(status) }
        return Data((malformed ? "not JSON" : "{\"files\":[]}").utf8)
    }
}
final class SourceExternalFallbackParityTests: XCTestCase {
    private func package() throws -> SourcePackage {
        let root: [String: Any] = ["id": "org.test.free", "name": "Free", "version": "1", "protocolVersion": 1, "execution": "declarative-json", "capabilities": ["catalog.search", "acquisition.resolve"], "domains": ["archive.org"], "baseUrl": "https://archive.org/", "search": ["url": "https://archive.org/search?q={query}", "fields": ["id": "id", "title": "title"]], "acquisition": ["type": "files", "url": "https://archive.org/metadata/{id}", "filesPath": "files", "fileFields": ["name": "name"], "fileUrl": "https://archive.org/download/{id}/{name:path}", "maxFiles": 300, "externalUrl": "https://archive.org/details/{id}", "label": "Open on archive.org"]]
        return try SourcePackage(data: JSONSerialization.data(withJSONObject: root))
    }
    private var book: SourceBook { SourceBook(sourceID: "org.test.free", bookID: "public-book", title: "Book", author: "Author", summary: "", coverURL: nil, series: nil, narrator: nil, releaseDate: nil, durationSeconds: 0, sizeBytes: 0, price: nil, availability: nil, tags: []) }
    func testEmptyFilesAndNonretryableResponsesExposeDeclaredWebsite() async throws {
        let source = try package()
        for transport in [FallbackSourceTransport(), FallbackSourceTransport(status: 404), FallbackSourceTransport(malformed: true)] {
            let value = try await SourceClient(transport: transport).resolve(book, package: source)
            guard case .external(let url, let label) = value else { return XCTFail("Expected declared website fallback") }
            XCTAssertEqual(url.absoluteString, "https://archive.org/details/public-book")
            XCTAssertEqual(label, "Open on archive.org")
        }
    }
    func testTransientServerAndRateLimitFailuresRemainRetryableErrors() async throws {
        for status in [408, 429, 500, 503] {
            do { _ = try await SourceClient(transport: FallbackSourceTransport(status: status)).resolve(book, package: package()); XCTFail("Transient failure must not silently open a website") }
            catch { XCTAssertEqual(error as? SourceError, .response(status)) }
        }
    }
}
