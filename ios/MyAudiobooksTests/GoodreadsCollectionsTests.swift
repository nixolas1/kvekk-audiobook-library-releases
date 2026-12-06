import XCTest
@testable import MyAudiobooks

private actor CollectionsFixtureTransport: GoodreadsCollectionsTransport {
    let data: Data
    let status: Int
    let finalURL: URL?
    private(set) var requests: [URL] = []
    init(_ data: Data, status: Int = 200, finalURL: URL? = nil) { self.data = data; self.status = status; self.finalURL = finalURL }
    func fetch(_ url: URL) async throws -> GoodreadsCollectionsResponse {
        requests.append(url)
        return .init(data: data, url: finalURL ?? url, status: status)
    }
}
private actor HeldCollectionsTransport: GoodreadsCollectionsTransport {
    private var continuation: CheckedContinuation<Void, Never>?
    var waiting: Bool { continuation != nil }
    func release() { continuation?.resume(); continuation = nil }
    func fetch(_ url: URL) async throws -> GoodreadsCollectionsResponse {
        await withCheckedContinuation { continuation = $0 }
        return .init(data: Data("<h1>Books</h1><div class='noResults'>No books found.</div>".utf8), url: url, status: 200)
    }
}
final class GoodreadsCollectionsTests: XCTestCase {
    private let shelf = URL(string: "https://www.goodreads.com/shelf/show/space-opera")!
    private let list = URL(string: "https://www.goodreads.com/list/show/1.Best_Books_Ever")!
    private func fixture(_ name: String) throws -> Data {
        let bundle = Bundle(for: Self.self)
        return try Data(contentsOf: XCTUnwrap(bundle.url(forResource: name, withExtension: "html", subdirectory: "HTMLSources") ?? bundle.url(forResource: name, withExtension: "html")))
    }
    func testRealShelfMetadataRetainsFiftyBooksAndTruthfulListsNavigation() throws {
        let page = try GoodreadsCollectionsParser.parse(fixture("goodreads-space-opera-shelf"), url: shelf)
        XCTAssertEqual(page.title, "Space Opera Books")
        XCTAssertEqual(page.books.count, 50)
        XCTAssertEqual(page.books.first?.bookID, "8855321")
        XCTAssertEqual(page.books.first?.author, "James S.A. Corey")
        XCTAssertEqual(page.collections.first?.url.absoluteString, "https://www.goodreads.com/list/tag/space-opera")
        XCTAssertEqual(page.collections.first?.kind, .category)
        XCTAssertTrue(page.books.allSatisfy { $0.sourceID == "goodreads" && $0.audioURL == nil && $0.sizeBytes == 0 && $0.availability == nil })
    }
    func testRealListPreservesHundredBookDocumentOrderAndSafeNextPage() throws {
        let page = try GoodreadsCollectionsParser.parse(fixture("goodreads-best-books-list"), url: list)
        XCTAssertEqual(page.title, "Best Books Ever")
        XCTAssertEqual(page.books.count, 100)
        XCTAssertEqual(Array(page.books.prefix(3).map(\.bookID)), ["2767052", "1885", "2657"])
        XCTAssertEqual(page.books.first?.title, "The Hunger Games (The Hunger Games, #1)")
        XCTAssertEqual(page.nextURL?.absoluteString, "https://www.goodreads.com/list/show/1.Best_Books_Ever?page=2")
        XCTAssertFalse(page.nextURL?.absoluteString.contains("title=") ?? true)
    }
    func testRealCategoryListsDeduplicateThumbLinksAndKeepCounts() throws {
        let url = URL(string: "https://www.goodreads.com/list/tag/fantasy")!
        let page = try GoodreadsCollectionsParser.parse(fixture("goodreads-fantasy-tag"), url: url)
        XCTAssertEqual(page.collections.count, 30)
        XCTAssertEqual(page.collections.first?.id, "list:50")
        XCTAssertEqual(page.collections.first?.bookCount, 4878)
        XCTAssertEqual(page.nextURL?.absoluteString, "https://www.goodreads.com/list/tag/fantasy?page=2")
        XCTAssertTrue(page.books.isEmpty)
    }
    func testDuplicateBookIDsOffHostCardsAndInvalidNextAreRejectedWithoutInventingFacts() throws {
        let html = "<h1>Space Opera Books</h1><div class='elementList'><a class='bookTitle' href='/book/show/1-a'>First</a></div><div class='elementList'><a class='bookTitle' href='/book/show/1-b'>Duplicate</a></div><div class='elementList'><a class='bookTitle' href='https://evil.example/book/show/2'>Foreign</a></div><a class='next_page' href='https://evil.example/shelf/show/space-opera?page=2'>Next</a>"
        let page = try GoodreadsCollectionsParser.parse(Data(html.utf8), url: shelf)
        XCTAssertEqual(page.books.map(\.bookID), ["1"])
        XCTAssertEqual(page.books.first?.title, "First")
        XCTAssertNil(page.nextURL); XCTAssertNotNil(page.warning)
    }
    func testBlockedUnrecognizedAndGenuineEmptyAreDifferent() throws {
        XCTAssertThrowsError(try GoodreadsCollectionsParser.parse(Data("<title>Just a moment</title><form id='challenge-form'></form>".utf8), url: shelf)) { XCTAssertTrue($0 is GoodreadsCollectionsError) }
        XCTAssertThrowsError(try GoodreadsCollectionsParser.parse(Data("<h1>Unexpected page</h1>".utf8), url: shelf))
        let empty = try GoodreadsCollectionsParser.parse(Data("<h1>Empty Books</h1><div class='noResults'>No books found.</div>".utf8), url: shelf)
        XCTAssertTrue(empty.books.isEmpty)
        XCTAssertEqual(empty.collections.first?.kind, .category)
    }
    func testURLPolicyRejectsCredentialsOffHostEncodedPathsUnsupportedEndpointsAndUnboundedPages() throws {
        for raw in ["http://www.goodreads.com/list/show/1", "https://www.goodreads.com.evil.example/list/show/1", "https://user:secret@www.goodreads.com/list/show/1", "https://www.goodreads.com/list/search?q=fantasy", "https://www.goodreads.com/list/show/1?page=1001", "https://www.goodreads.com/list/show/1?page=2&page=3", "https://www.goodreads.com/list/show/1?token=secret", "https://www.goodreads.com/list/show/%31", "https://www.goodreads.com/shelf/show/../private", "https://www.goodreads.com/list/show/1#fragment"] {
            XCTAssertThrowsError(try GoodreadsCollectionsURLPolicy.validate(XCTUnwrap(URL(string: raw))), raw)
        }
        for query in ["smut", "erotica", "dark romance", "dark-fantasy", "romantasy", "paranormal-romance"] {
            XCTAssertNoThrow(try GoodreadsCollectionsURLPolicy.categoryURL(query))
        }
        XCTAssertThrowsError(try GoodreadsCollectionsURLPolicy.categoryURL("https://evil.example/"))
    }
    func testPaginationCannotRepeatSkipOrSwitchCollectionIdentity() throws {
        let body = "<h1>Books</h1><div class='elementList'><a class='bookTitle' href='/book/show/1-a'>A</a></div>"
        for next in ["/shelf/show/space-opera?page=1", "/shelf/show/space-opera?page=3", "/shelf/show/fantasy?page=2", "/shelf/show/space-opera?page=2&amp;page=3"] {
            let page = try GoodreadsCollectionsParser.parse(Data((body + "<a class='next_page' href='" + next + "'>Next</a>").utf8), url: shelf)
            XCTAssertNil(page.nextURL); XCTAssertNotNil(page.warning)
        }
    }
    func testClientCancellationFinishesBeforeNoncooperativeTransportReturns() async throws {
        let transport = HeldCollectionsTransport()
        // Keep the same injected transport so the gate is always released after assertion.
        let heldClient = GoodreadsCollectionsClient(transport: transport)
        let task = Task { try await heldClient.load(shelf) }
        let deadline = ContinuousClock.now.advanced(by: .seconds(2))
        while !(await transport.waiting), ContinuousClock.now < deadline { try await Task.sleep(for: .milliseconds(5)) }
        let waiting = await transport.waiting; XCTAssertTrue(waiting)
        task.cancel()
        do { _ = try await task.value; XCTFail("Cancelled lookup must not publish a page") } catch is CancellationError {} catch { XCTFail("Unexpected error: \(error)") }
        await transport.release()
    }
    func testAcceptedButIncompleteHTTPResponseIsNotSuccessfulEmptyCollection() async throws {
        let client = GoodreadsCollectionsClient(transport: CollectionsFixtureTransport(Data(), status: 202))
        do { _ = try await client.load(shelf); XCTFail("HTTP202 cannot be an empty successful collection") }
        catch SourceError.response(202) {} catch { XCTFail("Unexpected error: \(error)") }
    }
    func testClientUsesDirectTagListsAndSupportsExplicitListURL() async throws {
        let transport = try CollectionsFixtureTransport(fixture("goodreads-fantasy-tag"))
        let client = GoodreadsCollectionsClient(transport: transport)
        let lists = try await client.searchCategory("  Space   Opera  ")
        let requests = await transport.requests
        XCTAssertEqual(requests.map(\.absoluteString), ["https://www.goodreads.com/list/tag/space-opera"])
        XCTAssertEqual(lists.collections.count, 30)
        XCTAssertTrue(lists.books.isEmpty)
        let listTransport = try CollectionsFixtureTransport(fixture("goodreads-best-books-list"))
        let result = try await GoodreadsCollectionsClient(transport: listTransport).searchCategory(list.absoluteString)
        XCTAssertEqual(result.books.count, 100)
    }
    func testClientRejectsBlockedResponseAndForeignOrDifferentCollectionRedirect() async throws {
        for response in [CollectionsFixtureTransport(Data(), status: 403), CollectionsFixtureTransport(Data(), finalURL: URL(string: "https://evil.example/list/show/1")!), CollectionsFixtureTransport(Data(), finalURL: URL(string: "https://www.goodreads.com/shelf/show/fantasy")!)] {
            do { _ = try await GoodreadsCollectionsClient(transport: response).load(shelf); XCTFail("Unsafe or blocked response accepted") } catch { XCTAssertTrue(error is GoodreadsCollectionsError) }
        }
    }
}
