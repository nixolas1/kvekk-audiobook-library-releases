import WebKit
import XCTest
@testable import MyAudiobooks

enum DownpourFixture {
    static let book = SourceBook(sourceID: "downpour", bookID: "book-jsm3", title: "Automatic Noodle",
        author: "Annalee Newitz", summary: "", coverURL: nil, series: nil, narrator: "Em Grosland",
        releaseDate: nil, durationSeconds: 0, sizeBytes: 0, price: nil, availability: nil, tags: [],
        sourceURL: "https://downpour.com/products/book-jsm3", isbn: "9781250395627")
    static let entry = DownpourEntry(handle: book.bookID, title: book.title, author: book.author,
                                     isbn: book.isbn, audiobook: true, download: true)
}

final class DownpourAccessTests: XCTestCase {
    private let book = DownpourFixture.book
    private let now = Date(timeIntervalSince1970: 1000)

    func testLibraryEntryRequiresTheSelectedRecordingAndFullAudioControl() {
        var entry = DownpourFixture.entry
        XCTAssertEqual(entry.access(for: book), .downloadable)
        entry.download = false
        entry.play = true
        XCTAssertEqual(entry.access(for: book), .playOnly)
        entry.appOnly = true
        entry.download = true
        XCTAssertEqual(entry.access(for: book), .appOnly)
        entry.unowned = true
        XCTAssertEqual(entry.access(for: book), .unowned)

        for wrong in [
            DownpourEntry(handle: "book-other", title: book.title, isbn: book.isbn, audiobook: true, download: true),
            DownpourEntry(handle: book.bookID, isbn: "9781508287056", audiobook: true, download: true),
            DownpourEntry(handle: book.bookID, title: book.title, download: true),
            DownpourEntry(title: book.title, author: book.author, audiobook: true, download: true),
            DownpourEntry(handle: book.bookID, isbn: book.isbn, conflictingFormat: true, download: true)
        ] {
            XCTAssertEqual(wrong.access(for: book), .unverified)
        }
        XCTAssertEqual(DownpourEntry(isbn: book.isbn, audiobook: true, download: true).access(for: book), .downloadable)
        let shelf = DownpourShelf.loaded([DownpourFixture.entry, DownpourFixture.entry])
        XCTAssertEqual(shelf.books.map(\.bookID), [book.bookID])
        XCTAssertNil(shelf.books.first?.audioURL)
    }

    func testShelfHydrationAndFiltersCannotConferOrDenyOwnership() {
        let library = DownpourCatalog.library
        var reader = DownpourShelfReader()
        var page = DownpourSnapshot(library: true, empty: true, settled: true)
        XCTAssertEqual(reader.observe(page, at: library, now: now), .unverified)
        XCTAssertEqual(reader.observe(page, at: library, now: now.addingTimeInterval(1)), .unverified)
        page.hasItems = true
        page.entries = [DownpourEntry(handle: "book-other", title: book.title, audiobook: true, play: true)]
        let hydrated = reader.observe(page, at: library, now: now.addingTimeInterval(2))
        XCTAssertTrue(hydrated.signedIn)
        XCTAssertEqual(hydrated.access(for: book), .unverified)
        XCTAssertTrue(DownpourSnapshot(productPlay: true).confirmsPlay(at: DownpourCatalog.product(book.bookID)!, for: book, shelf: hydrated))
        XCTAssertFalse(DownpourSnapshot(productPlay: true).confirmsPlay(at: DownpourCatalog.product(book.bookID)!, for: book, shelf: .signedOut))
        XCTAssertFalse(DownpourSnapshot(productPlay: true).confirmsPlay(at: DownpourCatalog.product("book-other")!, for: book, shelf: hydrated))
        for blocked in [
            DownpourSnapshot(library: true, empty: true, filtered: true, settled: true),
            DownpourSnapshot(library: true, empty: true, loading: true, settled: true),
            DownpourSnapshot(library: true, empty: true, settled: false),
            DownpourSnapshot(library: true, empty: true, settled: true, hasItems: true)
        ] {
            for index in 0..<4 {
                XCTAssertEqual(reader.observe(blocked, at: library, now: now.addingTimeInterval(Double(index))), .unverified)
            }
        }
        let empty = DownpourSnapshot(library: true, empty: true, settled: true)
        for index in 0..<3 {
            let status = reader.observe(empty, at: library, now: now.addingTimeInterval(Double(index)))
            XCTAssertEqual(status, index == 2 ? .empty : .unverified)
        }
        XCTAssertEqual(reader.observe(.init(library: true, signedOut: true), at: library, now: now), .signedOut)
        for url in ["https://downpour.com.bad.example/pages/my-library", "https://downpour.com/account/orders", "https://downpour.com:444/pages/my-library"] {
            XCTAssertEqual(reader.observe(.init(library: true, signedOut: true), at: URL(string: url)!, now: now), .unverified)
        }
    }

    func testAuthorityExpiresOnSessionChangeTimeoutAndClockRollback() {
        let session = UUID()
        let check = DownpourVerification(session: session, observedAt: now, shelf: .loaded([DownpourFixture.entry]))
        XCTAssertEqual(check.access(for: book, session: session, now: now), .downloadable)
        XCTAssertEqual(check.access(for: book, session: UUID(), now: now), .unverified)
        XCTAssertEqual(check.access(for: book, session: session, now: now.addingTimeInterval(121)), .unverified)
        XCTAssertEqual(check.access(for: book, session: session, now: now.addingTimeInterval(-1)), .unverified)
    }

    /// No network navigation or account. Exercise the same isolated-world reader
    /// on a synthetic DOM, including a programmatic click that must not authorize.
    @MainActor func testVisiblePageIgnoresHiddenControlsRecommendationsAndSyntheticClicks() async throws {
        let config = WKWebViewConfiguration()
        config.websiteDataStore = .nonPersistent()
        let view = WKWebView(frame: CGRect(x: 0, y: 0, width: 390, height: 750), configuration: config)
        view.loadHTMLString("<!doctype html><html><body></body></html>", baseURL: nil)
        let until = ContinuousClock.now.advanced(by: .seconds(5))
        while view.isLoading, ContinuousClock.now < until { try await Task.sleep(for: .milliseconds(10)) }
        let html = #"""
        <section class="shopify-section--my-library"><div class="bookshelf-data-container">
        <product-item><a href="https://downpour.com/products/book-jsm3">Automatic Noodle</a>
        <span data-format="audiobook">Audiobook</span>
        <button disabled>Download</button><button hidden>Download title</button>
        <button style="opacity:0">Download</button><button aria-disabled="true">Download</button>
        <button>Download sample</button><button aria-label="Download sample">Download</button>
        <button data-action="play-book">Play</button></product-item>
        <div class="recommendations"><article><a href="https://downpour.com/products/book-other">Other</a>
        <button>Download</button></article></div>
        <article><a href="https://downpour.com/products/book-another">Another</a>
        <span data-format="audiobook">Audiobook</span><button id="full">Download full audiobook</button></article>
        </div></section>
        """#
        let script = """
        const location = new URL(page);
        document.body.innerHTML = html;
        \(DownpourVisiblePage.script)
        document.getElementById('full').click();
        """
        _ = try await view.callAsyncJavaScript(script,
            arguments: ["html": html, "page": DownpourCatalog.library.absoluteString], in: nil, contentWorld: .defaultClient)
        let destination = try XCTUnwrap(URL(string: "https://downpour.com/file.mp3"))
        let gesture = try await DownpourVisiblePage.takeGesture(in: view, destination: destination)
        XCTAssertNil(gesture, "A programmatic click cannot authorize delivery.")
        let result = try await DownpourVisiblePage.readSnapshot(in: view)
        let raw = try XCTUnwrap(result)
        let snapshot = try JSONDecoder().decode(DownpourSnapshot.self, from: Data(raw.utf8))
        XCTAssertEqual(snapshot.entries.count, 2)
        XCTAssertEqual(snapshot.entries.first?.access(for: book), .playOnly)
        XCTAssertEqual(snapshot.entries.last?.download, true)

        // Exercise the successful value bridge independently of physical input.
        // A page-world response must never shadow the isolated client result.
        _ = try await view.evaluateJavaScript("window.takeDownpourGesture = () => 'page'; true",
            in: nil, contentWorld: .page)
        _ = try await view.evaluateJavaScript("window.takeDownpourGesture = destination => destination; true",
            in: nil, contentWorld: .defaultClient)
        let reply = try await DownpourVisiblePage.takeGesture(in: view, destination: destination)
        XCTAssertEqual(reply, destination.absoluteString)
    }
}
