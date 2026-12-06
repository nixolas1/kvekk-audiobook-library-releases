import Foundation
import XCTest
@testable import MyAudiobooks

private actor PublicShelfFixtureTransport: SourceTransport {
    var pages: [Data]
    var urls: [URL] = []
    init(_ pages: [Data]) { self.pages = pages }
    func fetch(_ url: URL, hosts: Set<String>) async throws -> Data {
        urls.append(url)
        guard !pages.isEmpty else { throw SourceError.invalid("Synthetic transport failed.") }
        return pages.removeFirst()
    }
}
private actor SuspendedPublicShelfTransport: SourceTransport {
    let data: Data
    var continuation: CheckedContinuation<Data, Never>?
    var waiting: Bool { continuation != nil }
    private var requests = 0
    init(_ data: Data) { self.data = data }
    func fetch(_ url: URL, hosts: Set<String>) async throws -> Data {
        requests += 1
        if requests > 1 { return Data("<rss><channel/></rss>".utf8) }
        return await withCheckedContinuation { continuation = $0 }
    }
    func release() { continuation?.resume(returning: data); continuation = nil }
}

final class PublicShelfTests: XCTestCase {
    private func resource(_ name: String, ext: String) throws -> Data {
        try Data(contentsOf: XCTUnwrap(Bundle(for: Self.self).url(forResource: name, withExtension: ext)))
    }
    private func spec(edit: ((inout [String: Any]) -> Void)? = nil) throws -> PublicLibrarySpec {
        var json = try XCTUnwrap(JSONSerialization.jsonObject(with: resource("goodreads-public-library.source", ext: "json")) as? [String: Any])
        edit?(&json)
        let value = try JSONDecoder().decode(SourceJSON.self, from: JSONSerialization.data(withJSONObject: json))
        return try PublicLibrarySpec(sourceID: "goodreads", sourceName: "Goodreads", manifest: value, hosts: ["www.goodreads.com", "i.gr-assets.com"])
    }
    func testProfileInputAcceptsOnlyPublicIDOrExpectedProfileURL() {
        XCTAssertEqual(PublicLibrarySpec.profileID(" 1234 "), "1234")
        XCTAssertEqual(PublicLibrarySpec.profileID("https://www.goodreads.com/user/show/1234-fixture"), "1234")
        for value in ["0", "001", "-1", "123456789012345678901", "http://www.goodreads.com/user/show/1", "https://www.goodreads.com.attacker.test/user/show/1", "https://user@www.goodreads.com/user/show/1", "https://www.goodreads.com/book/show/1", "https://www.goodreads.com/user/show/1/extra", "https://www.goodreads.com:444/user/show/1"] {
            XCTAssertNil(PublicLibrarySpec.profileID(value))
        }
    }
    func testManifestRequiresRSSExactVariablesBaseHostAndDirectStringTags() throws {
        XCTAssertEqual(try spec().shelves, ["to-read", "currently-reading", "read"])
        for replacement: [String: Any] in [
            ["format": "html"], ["url": "https://www.goodreads.com/review/{profileId}?shelf={shelf}"],
            ["url": "https://i.gr-assets.com/{profileId}?shelf={shelf}&page={page}"],
            ["shelves": ["read", "read"]], ["shelves": [42]], ["goodreadsUrlTemplate": 42],
            ["fields": ["id": "book/id", "title": "title", "author": "author"]]
        ] {
            XCTAssertThrowsError(try spec { root in
                var block = root["publicLibrary"] as! [String: Any]
                replacement.forEach { block[$0.key] = $0.value }; root["publicLibrary"] = block
            })
        }
    }
    func testMappedRSSRetainsMetadataAndUserFactsWithoutInventingRecordingFacts() throws {
        let rows = try PublicShelfRSSParser.parse(resource("public-shelf-page", ext: "xml"), spec: spec(), shelf: "read")
        XCTAssertEqual(rows.count, 2)
        XCTAssertEqual(rows[0].book.title, "A Synthetic Book")
        XCTAssertEqual(rows[0].book.summary, "Original synthetic metadata & a description.")
        XCTAssertEqual(rows[0].shelves, ["read", "favorites"])
        XCTAssertEqual(rows[0].userRating, 5); XCTAssertEqual(rows[0].averageRating, 4.25)
        XCTAssertEqual(rows[0].goodreadsURL?.absoluteString, "https://www.goodreads.com/book/show/101")
        XCTAssertNil(rows[1].book.coverURL); XCTAssertNil(rows[1].userRating); XCTAssertNil(rows[1].averageRating)
        XCTAssertEqual(rows[0].book.durationSeconds, 0); XCTAssertNil(rows[0].book.narrator)
        XCTAssertEqual(rows[0].book.sizeBytes, 0); XCTAssertNil(rows[0].book.price)
    }
    func testRSSRejectsDTDExternalEntitiesOversizeAndUnmappableRows() throws {
        let spec = try spec()
        for xml in ["<!DOCTYPE rss [<!ENTITY x SYSTEM 'file:///never-read'>]><rss><channel/></rss>",
                    "<html><body>Sign in</body></html>", "<rss><channel><item><book_id>1</book_id></item></channel></rss>",
                    "<rss><channel><item><nested><book_id>1</book_id></nested><title>Title</title></item></channel></rss>"] {
            XCTAssertThrowsError(try PublicShelfRSSParser.parse(Data(xml.utf8), spec: spec, shelf: "read"))
        }
        XCTAssertThrowsError(try PublicShelfRSSParser.parse(Data(repeating: 32, count: PublicLibrarySpec.maxBytes + 1), spec: spec, shelf: "read"))
        let many = "<rss><channel>" + String(repeating: "<item><book_id>1</book_id><title>Fixture</title></item>", count: 101) + "</channel></rss>"
        XCTAssertThrowsError(try PublicShelfRSSParser.parse(Data(many.utf8), spec: spec, shelf: "read"))
    }
    func testPublicShelfPagingCompletesOnlyAfterEmptyPageAndUsesDeclaredURL() async throws {
        let transport = PublicShelfFixtureTransport([try resource("public-shelf-page", ext: "xml"), try resource("public-shelf-empty", ext: "xml")])
        let result = try await PublicShelfClient(transport: transport).load(spec: spec(), profileID: "123", shelf: "read")
        XCTAssertTrue(result.complete); XCTAssertEqual(result.entries.count, 2)
        let urls = await transport.urls
        XCTAssertEqual(urls.count, 2); XCTAssertEqual(urls[0].host, "www.goodreads.com")
        XCTAssertTrue(urls[1].absoluteString.contains("page=2"))
    }
    func testRepeatedPageAndFailedLaterPageReturnExplicitPartialResult() async throws {
        let page = try resource("public-shelf-page", ext: "xml")
        let repeated = PublicShelfFixtureTransport([page, page])
        let result = try await PublicShelfClient(transport: repeated).load(spec: spec(), profileID: "123", shelf: "read")
        XCTAssertFalse(result.complete); XCTAssertEqual(result.entries.count, 2); XCTAssertNotNil(result.warning)
        let failure = PublicShelfFixtureTransport([page])
        let partial = try await PublicShelfClient(transport: failure).load(spec: spec(), profileID: "123", shelf: "read")
        XCTAssertFalse(partial.complete); XCTAssertEqual(partial.entries.count, 2); XCTAssertNotNil(partial.warning)
    }
    func testPageLimitIsExplicitAndDoesNotPretendComplete() async throws {
        let pages = (1...PublicLibrarySpec.maxPages).map { page in
            Data("<rss><channel><item><book_id>\(page)</book_id><title>Fixture \(page)</title><author_name>Author</author_name></item></channel></rss>".utf8)
        }
        let transport = PublicShelfFixtureTransport(pages)
        let result = try await PublicShelfClient(transport: transport).load(spec: spec(), profileID: "123", shelf: "read")
        XCTAssertEqual(result.entries.count, PublicLibrarySpec.maxPages)
        XCTAssertFalse(result.complete)
        XCTAssertTrue(result.warning?.contains("50-page") == true)
        let requests = await transport.urls
        XCTAssertEqual(requests.count, 50)
    }
    @MainActor func testPartialShelfImportKeepsIncompleteWarningVisible() async throws {
        let suite = "PublicShelfTests." + UUID().uuidString
        let defaults = UserDefaults(suiteName: suite)!
        defer { defaults.removePersistentDomain(forName: suite) }
        let page = try resource("public-shelf-page", ext: "xml")
        let service = PublicShelfImportService(spec: try spec(), defaults: defaults,
            client: PublicShelfClient(transport: PublicShelfFixtureTransport([page, page])))
        service.changeProfile("123"); service.load()
        for _ in 0..<1000 { if !service.isLoading { break }; await Task.yield() }
        XCTAssertFalse(service.isLoading)
        XCTAssertTrue(service.incomplete)
        XCTAssertTrue(service.status?.contains("incomplete") == true)
        service.imported(added: 2, alreadyPresent: 0)
        XCTAssertTrue(service.status?.contains("incomplete shelf") == true)
        XCTAssertTrue(service.selected.isEmpty)
    }
    @MainActor func testSameValueProfileAndShelfCommitDoNotCancelActiveLoad() async throws {
        let suite = "PublicShelfTests." + UUID().uuidString
        let defaults = UserDefaults(suiteName: suite)!
        defer { defaults.removePersistentDomain(forName: suite) }
        let transport = SuspendedPublicShelfTransport(try resource("public-shelf-page", ext: "xml"))
        let service = PublicShelfImportService(spec: try spec(), defaults: defaults, client: PublicShelfClient(transport: transport))
        service.changeProfile("1234"); service.load()
        for _ in 0..<1000 { if await transport.waiting { break }; await Task.yield() }
        let waiting = await transport.waiting
        XCTAssertTrue(waiting)
        service.changeProfile("1234") // TextField commits when its disabled state dismisses the keyboard.
        service.changeShelf(service.shelf)
        XCTAssertTrue(service.isLoading)
        XCTAssertEqual(service.status, "Loading shelf…")
        await transport.release()
        for _ in 0..<1000 { if !service.isLoading { break }; await Task.yield() }
        XCTAssertFalse(service.isLoading)
        XCTAssertEqual(service.entries.count, 2)
        XCTAssertEqual(service.selected.count, 2)
        XCTAssertFalse(service.incomplete)
        XCTAssertEqual(defaults.string(forKey: "public-library.profile.goodreads"), "1234")
        XCTAssertTrue(service.status?.contains("2 books loaded") == true)
    }
    @MainActor func testChangingProfileCancelsAndRejectsStaleShelfCompletion() async throws {
        let suite = "PublicShelfTests." + UUID().uuidString
        let defaults = UserDefaults(suiteName: suite)!
        defer { defaults.removePersistentDomain(forName: suite) }
        let transport = SuspendedPublicShelfTransport(try resource("public-shelf-page", ext: "xml"))
        let service = PublicShelfImportService(spec: try spec(), defaults: defaults, client: PublicShelfClient(transport: transport))
        service.changeProfile("123"); service.load()
        for _ in 0..<1000 { if await transport.waiting { break }; await Task.yield() }
        let waiting = await transport.waiting
        XCTAssertTrue(waiting)
        service.changeProfile("456")
        await transport.release()
        for _ in 0..<10 { await Task.yield() }
        XCTAssertEqual(service.profileInput, "456"); XCTAssertTrue(service.entries.isEmpty); XCTAssertFalse(service.isLoading)
        XCTAssertNil(defaults.string(forKey: "public-library.profile.goodreads"))
    }
}
