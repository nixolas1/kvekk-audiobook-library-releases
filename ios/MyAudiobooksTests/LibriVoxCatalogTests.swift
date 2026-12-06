import XCTest
@testable import MyAudiobooks

private struct OfficialLibriVoxTransport: SourceTransport {
    let payload: Data
    func fetch(_ url: URL, hosts: Set<String>) async throws -> Data {
        _ = try SourceURLPolicy.validate(url, hosts: hosts)
        guard url.host == "librivox.org", url.path == "/api/feed/audiobooks" else { throw SourceError.invalid("Unexpected official endpoint") }
        return payload
    }
}
final class LibriVoxCatalogTests: XCTestCase {
    private func response(sections: [[String: Any]]? = nil) throws -> Data {
        let sections = sections ?? [
            ["section_number": "2", "title": "Second reading", "listen_url": "https://www.archive.org/download/jabberwocky_librivox/second.mp3", "readers": [["display_name": "Second reader"]]],
            ["section_number": "1", "title": "First reading", "listen_url": "https://archive.org/download/jabberwocky_librivox/first.mp3", "readers": [["display_name": "First reader"]]]
        ]
        return try JSONSerialization.data(withJSONObject: ["books": [["id": "852", "title": "Jabberwocky", "authors": [["first_name": "Lewis", "last_name": "Carroll"]], "description": "Original volunteer readings.", "language": "English", "totaltimesecs": 3379, "url_librivox": "https://librivox.org/jabberwocky-by-lewis-carroll/", "sections": sections]]])
    }
    func testOfficialCatalogMapsCreditsAndOriginalOrderedSectionSelection() async throws {
        let data = try response(), transport = OfficialLibriVoxTransport(payload: data)
        let package = try LibriVoxCatalog.package()
        XCTAssertTrue(package.canDownload); XCTAssertTrue(LibriVoxCatalog.applies(package)); XCTAssertFalse(package.metadataOnly)
        let found = try await LibriVoxCatalog.search("Jabberwocky", transport: transport)
        let book = try XCTUnwrap(found.first)
        XCTAssertEqual(book.author, "Lewis Carroll"); XCTAssertEqual(book.price, "Free"); XCTAssertEqual(book.durationSeconds, 3379)
        XCTAssertEqual(book.language, "English"); XCTAssertEqual(book.sourceURL, "https://librivox.org/jabberwocky-by-lewis-carroll/")
        let details = try await LibriVoxCatalog.details(book, transport: transport)
        XCTAssertEqual(details.id, book.id)
        guard case .files(let files) = try await LibriVoxCatalog.resolve(book, transport: transport) else { return XCTFail("Expected real section choices") }
        XCTAssertEqual(files.map(\.title), ["1. First reading — First reader", "2. Second reading — Second reader"])
        XCTAssertEqual(files.map { $0.url.lastPathComponent }, ["first.mp3", "second.mp3"])
        XCTAssertTrue(files.allSatisfy { $0.url.host == "archive.org" && $0.expectedBytes == nil })
    }
    func testOfficialSectionsRejectWrongIdentityUnsafeHostsNonAudioAndOversizedLists() throws {
        let data = try response(), book = try XCTUnwrap(LibriVoxCatalog.books(data).first)
        let other = SourceBook(sourceID: book.sourceID, bookID: "999", title: book.title, author: book.author, summary: "", coverURL: nil, series: nil, narrator: nil, releaseDate: nil, durationSeconds: 0, sizeBytes: 0, price: nil, availability: nil, tags: [])
        XCTAssertThrowsError(try LibriVoxCatalog.files(recording: other, data: data))
        for url in ["https://example.com/download/book/audio.mp3", "http://archive.org/download/book/audio.mp3", "https://archive.org@evil.example/download/book/audio.mp3", "https://archive.org/download/book/cover.jpg"] {
            let malformed = try response(sections: [["section_number": "1", "title": "Invalid", "listen_url": url]])
            XCTAssertThrowsError(try LibriVoxCatalog.files(recording: book, data: malformed))
        }
        let many = Array(repeating: ["section_number": "1", "listen_url": "https://archive.org/download/book/audio.mp3"], count: 501)
        XCTAssertThrowsError(try LibriVoxCatalog.files(recording: book, data: response(sections: many)))
    }
    func testActualOfficialPublicCatalogFixtureRetainsThirtyFourOrderedReadings() throws {
        let url = try XCTUnwrap(Bundle(for: Self.self).url(forResource: "librivox-official-jabberwocky", withExtension: "json"))
        let data = try Data(contentsOf: url), book = try XCTUnwrap(LibriVoxCatalog.books(data).first)
        XCTAssertEqual(book.bookID, "852"); XCTAssertEqual(book.author, "Lewis Carroll")
        guard case .files(let files) = try LibriVoxCatalog.files(recording: book, data: data) else { return XCTFail("Expected original readings") }
        XCTAssertEqual(files.count, 34)
        XCTAssertEqual(files.first?.url.absoluteString, "https://archive.org/download/jabberwocky_librivox/jabberwocky_carroll_acp_64kb.mp3")
        XCTAssertTrue(files.first?.title.hasPrefix("1. Version 1") == true)
    }
    func testDuplicateOriginalURLsDoNotCreateDuplicateDownloads() throws {
        let section = ["section_number": "1", "title": "Version one", "listen_url": "https://archive.org/download/book/audio.mp3"]
        let data = try response(sections: [section, section]), book = try XCTUnwrap(LibriVoxCatalog.books(data).first)
        guard case .files(let files) = try LibriVoxCatalog.files(recording: book, data: data) else { return XCTFail("Expected sections") }
        XCTAssertEqual(files.count, 1)
    }
}
