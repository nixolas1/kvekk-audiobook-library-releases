import XCTest
@testable import MyAudiobooks

private actor CollectionStoreFixture: GoodreadsCollectionsServing {
    let responses: [String: GoodreadsCollectionPage]
    private(set) var queries: [String] = []
    private(set) var held = false
    private var continuation: CheckedContinuation<GoodreadsCollectionPage, Never>?
    init(_ responses: [String: GoodreadsCollectionPage]) { self.responses = responses }
    func searchCategory(_ query: String) async throws -> GoodreadsCollectionPage {
        queries.append(query)
        if query == "slow" {
            held = true
            return await withCheckedContinuation { continuation = $0 }
        }
        guard let page = responses[query] else { throw SourceError.invalid("Fixture category missing") }
        return page
    }
    func load(_ url: URL) async throws -> GoodreadsCollectionPage {
        queries.append(url.absoluteString)
        guard let page = responses[url.absoluteString] else { throw SourceError.invalid("Fixture page missing") }
        return page
    }
    func release(_ page: GoodreadsCollectionPage) { continuation?.resume(returning: page); continuation = nil; held = false }
}

@MainActor final class GoodreadsCollectionsStoreTests: XCTestCase {
    private func book(_ id: String) -> SourceBook {
        SourceBook(sourceID: "goodreads", bookID: id, title: "Book " + id, author: "Author", summary: "", coverURL: nil, series: nil, narrator: nil, releaseDate: nil, durationSeconds: 0, sizeBytes: 0, price: nil, availability: nil, tags: [])
    }
    private func page(_ name: String, ids: [String], next: URL? = nil) -> GoodreadsCollectionPage {
        GoodreadsCollectionPage(title: name, url: URL(string: "https://www.goodreads.com/list/show/1.Test?page=" + name)!, books: ids.map(book), collections: [], nextURL: next, warning: nil)
    }
    private func wait(_ condition: @MainActor () -> Bool) async throws {
        for _ in 0..<400 { if condition() { return }; try await Task.sleep(for: .milliseconds(5)) }
        XCTFail("Collection state did not settle")
    }
    func testPaginationPreservesOrderDeduplicatesAndStopsRepeatedEntries() async throws {
        let second = URL(string: "https://www.goodreads.com/list/show/1.Test?page=2")!
        let third = URL(string: "https://www.goodreads.com/list/show/1.Test?page=3")!
        let fixture = CollectionStoreFixture(["smut": page("1", ids: ["1", "2"], next: second), second.absoluteString: page("2", ids: ["2", "3"], next: third), third.absoluteString: page("3", ids: ["3"], next: nil)])
        let store = GoodreadsCollectionsStore(client: fixture)
        store.setEnabled(true); store.input = "smut"; store.submit()
        try await wait { !store.isLoading }
        store.loadMore(); try await wait { !store.isLoading }
        XCTAssertEqual(store.books.map(\.bookID), ["1", "2", "3"])
        store.loadMore(); try await wait { !store.isLoading }
        XCTAssertNil(store.nextURL)
        XCTAssertNotNil(store.warning)
        XCTAssertEqual(store.books.map(\.bookID), ["1", "2", "3"])
    }
    func testNewQueryCannotBeReplacedByOldNoncooperativeResponse() async throws {
        let latest = page("2", ids: ["new"]), obsolete = page("1", ids: ["old"])
        let fixture = CollectionStoreFixture(["romantasy": latest])
        let store = GoodreadsCollectionsStore(client: fixture)
        store.setEnabled(true); store.input = "slow"; store.submit()
        for _ in 0..<200 { if await fixture.held { break }; try await Task.sleep(for: .milliseconds(5)) }
        store.input = "romantasy"; store.submit(); try await wait { !store.isLoading }
        let latestTerminal = store.terminalEvent
        XCTAssertNotNil(latestTerminal)
        await fixture.release(obsolete)
        try await Task.sleep(for: .milliseconds(30))
        XCTAssertEqual(store.books.map(\.bookID), ["new"])
        XCTAssertEqual(store.terminalEvent, latestTerminal)
    }
    func testDisabledGoodreadsNeverFetchesAndCancelsRetainedLookup() async throws {
        let fixture = CollectionStoreFixture([:])
        let store = GoodreadsCollectionsStore(client: fixture)
        store.input = "smut"; store.submit()
        let initialRequests = await fixture.queries
        XCTAssertTrue(initialRequests.isEmpty)
        store.setEnabled(true); store.input = "slow"; store.submit()
        for _ in 0..<200 { if await fixture.held { break }; try await Task.sleep(for: .milliseconds(5)) }
        store.setEnabled(false)
        await fixture.release(page("1", ids: ["old"]))
        try await Task.sleep(for: .milliseconds(30))
        XCTAssertFalse(store.isLoading)
        XCTAssertTrue(store.books.isEmpty)
        XCTAssertNil(store.terminalEvent)
        XCTAssertNil(store.page)
    }
    func testNoncooperativeLookupHasVisibleDeadlineError() async throws {
        let fixture = CollectionStoreFixture([:])
        let store = GoodreadsCollectionsStore(client: fixture, timeout: 0.02)
        store.setEnabled(true); store.input = "slow"; store.submit()
        try await wait { !store.isLoading }
        XCTAssertNotNil(store.error)
        XCTAssertTrue(store.books.isEmpty)
        await fixture.release(page("1", ids: ["late"]))
    }
    func testInvalidSubmissionCancelsOldNoncooperativeRequest() async throws {
        let obsolete = page("1", ids: ["old"])
        let fixture = CollectionStoreFixture([:])
        let store = GoodreadsCollectionsStore(client: fixture)
        store.setEnabled(true); store.input = "slow"; store.submit()
        for _ in 0..<200 { if await fixture.held { break }; try await Task.sleep(for: .milliseconds(5)) }
        store.input = String(repeating: "x", count: 161); store.submit()
        XCTAssertNotNil(store.error)
        XCTAssertFalse(store.isLoading)
        await fixture.release(obsolete)
        try await Task.sleep(for: .milliseconds(30))
        XCTAssertTrue(store.books.isEmpty)

    }

    func testRetryUsesFailedRequestRatherThanEditedInput() async throws {
        let fixture = CollectionStoreFixture([:])
        let store = GoodreadsCollectionsStore(client: fixture)
        store.setEnabled(true); store.input = "missing"; store.submit()
        try await wait { !store.isLoading }
        XCTAssertNotNil(store.error)
        store.input = "edited but not submitted"; store.retry()
        try await wait { !store.isLoading }
        let queries = await fixture.queries
        XCTAssertEqual(queries, ["missing", "missing"])
    }

}
