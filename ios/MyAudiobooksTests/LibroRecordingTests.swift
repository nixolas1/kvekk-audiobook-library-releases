import XCTest
@testable import MyAudiobooks

@MainActor final class LibroRecordingTests: XCTestCase {
    private typealias F = LibroFixture

    func testPublicCatalogUsesExactISBNAndNeverTurnsSampleOrPurchaseFlagsIntoAudio() async throws {
        let search = LibroReply(#"{"audiobook_collection":{"audiobooks":[\#(F.row),\#(F.sibling),\#(F.row),{"title":"Missing ISBN"}]}}"#)
        let detail = LibroReply(#"{"data":{"audiobook":\#(F.row),"purchase_info":{"for_sale":true,"price":"22.0","owned":true},"sample_url":"https://samples.libro.fm/9780593825969_sample.m4a","related":[\#(F.sibling)]}}"#)
        let fixture = LibroFixtureSession([F.search: [search], F.detail(F.isbn): [detail], F.detail(F.other): [detail]])
        defer { fixture.cleanUp() }
        let books = try await fixture.provider.search("  a witch's guide  ")
        XCTAssertEqual(books.map(\.bookID), [F.isbn, F.other])
        let book = try XCTUnwrap(books.first)
        XCTAssertEqual(book.sourceID, "librofm")
        XCTAssertEqual(book.isbn, F.isbn)
        XCTAssertEqual(book.sourceURL, "https://libro.fm/audiobooks/" + F.isbn)
        XCTAssertEqual(book.sampleURL, "https://samples.libro.fm/9780593825969_sample.m4a")
        XCTAssertNil(book.audioURL)
        XCTAssertNil(book.audioKind)
        XCTAssertEqual(book.summary, "Fixture & summary")
        XCTAssertEqual(book.narrator, "Samara MacLaren")
        XCTAssertEqual(book.language, "eng")
        XCTAssertEqual(book.tags, ["Fantasy"])
        XCTAssertEqual(book.releaseDate, "2025-07-15")
        XCTAssertEqual(book.durationSeconds, 35_585)
        XCTAssertEqual(book.sizeBytes, 232_869_290)
        XCTAssertEqual(book.coverURL, "https://covers.libro.fm/9780593825969_1120.jpg")
        XCTAssertEqual(book.price, "USD 22.00")
        XCTAssertNil(books.last?.price)
        XCTAssertNil(books.last?.sampleURL)
        XCTAssertEqual(books.last?.narrator, "Another reader")
        XCTAssertEqual(books.last?.durationSeconds, 0)
        let access = try await fixture.provider.check(book)
        XCTAssertEqual(access, .signedOut)
        var spoofed = book
        spoofed.sourceURL = "https://libro.fm.attacker.test/audiobooks/" + F.other
        let resolved = try await fixture.provider.resolve(spoofed)
        guard case .external(let url, _) = resolved else { return XCTFail("Expected exact product page") }
        XCTAssertEqual(url.absoluteString, book.sourceURL)
        let requests = await fixture.http.requests
        XCTAssertEqual(requests.first?.url?.query, "q=a+witch%27s+guide&page=1")
        XCTAssertTrue(requests.allSatisfy {
            $0.url?.host == "libro.fm" && $0.value(forHTTPHeaderField: "Accept") == "application/json" &&
            $0.value(forHTTPHeaderField: "X-LibroFm-AppVer") == "7.37.4" &&
            $0.value(forHTTPHeaderField: "Cookie") == nil && $0.value(forHTTPHeaderField: "Authorization") == nil
        })
    }

    func testOnlyExactCashOfferContributesPriceAndOnlyExactPreviewIsKept() throws {
        func detail(_ purchase: String) throws -> LibroRecording {
            let raw = #"{"data":{"audiobook":\#(F.row),"purchase_info":\#(purchase),"sample_url":"https://samples.libro.fm/9781399709927_sample.mp3"}}"#
            return try LibroRecording.detail(F.json(raw), isbn: F.isbn)
        }
        let cad = try detail(#"{"price":"9.875","price_currency":"cad","for_sale":true}"#)
        XCTAssertEqual(cad.book.price, "CAD 9.88")
        XCTAssertNil(cad.book.sampleURL)
        XCTAssertEqual(try detail(#"{"price":20,"currency":"EUR","for_sale":true}"#).book.price, "EUR 20.00")
        for raw in [#"{"price":"10.0","for_sale":false}"#, #"{"price":"1e999","for_sale":true}"#,
                    #"{"price":true,"for_sale":true}"#, #"{"isbn":9781399709927,"price":4,"for_sale":true}"#] {
            XCTAssertNil(try detail(raw).book.price)
        }
        XCTAssertThrowsError(try LibroRecording.detail(F.json(#"{"data":{"audiobook":\#(F.row)}}"#), isbn: F.other))
        XCTAssertThrowsError(try LibroRecording.product("9780593825969/../"))
    }

    func testOnlyAttributedRecommendationsAndUnsignedSafeCoverAndSampleAreAccepted() throws {
        let quote = #"{"review":"<p>A fixture</p>","reviewer":"Reader","org":"Bookshop"}"#
        let raw = #"{"data":{"audiobook":{"isbn":9780593825969,"title":"Fixture","cover_url":"https://covers.libro.fm/cover?Signature=private","recommendations":[\#(quote),\#(quote),{"review":"Unattributed"}]},"sample_url":"https://samples.libro.fm/9780593825969_sample.mp3?Signature=private"}}"#
        let detail = try LibroRecording.detail(F.json(raw), isbn: F.isbn)
        XCTAssertNil(detail.book.coverURL)
        XCTAssertNil(detail.book.sampleURL)
        XCTAssertEqual(detail.recommendations, [.init(text: "A fixture", reviewer: "Reader", bookshop: "Bookshop")])
    }

    func testSparseSearchHitCanUseOnlyItsOwnLibraryFacts() throws {
        let saved = try F.book()
        let hit = try F.book(#"{"isbn":9780593825969,"title":"Title","publication_date":"2025-14-41"}"#)
        let sibling = try F.book(F.sibling)
        XCTAssertNil(hit.releaseDate)
        XCTAssertEqual(LibroRecording.supplement(hit, from: saved).durationSeconds, 35_585)
        XCTAssertEqual(LibroRecording.supplement(sibling, from: saved), sibling)
    }

    func testDenialOrChangedCatalogIsDistinctFromAnEmptySearchAndFallsBackToOwnedMatches() async throws {
        let empty = try F.json(#"{"audiobook_collection":{"audiobooks":[]}}"#)
        XCTAssertTrue(try LibroRecording.search(empty).isEmpty)
        XCTAssertThrowsError(try LibroRecording.search([:]))
        XCTAssertThrowsError(try LibroRecording.search(F.json(#"{"audiobook_collection":{"audiobooks":[{"isbn":"bad"}]}}"#)))
        let fixture = LibroFixtureSession([F.search: [LibroReply("blocked", status: 403)], F.token: [F.login], F.library: [F.owned]])
        defer { fixture.cleanUp() }
        do { _ = try await fixture.provider.search("witch"); XCTFail("Expected search failure") }
        catch { XCTAssertEqual(error as? LibroError, .catalog) }
        try await fixture.signIn()
        let matches = try await fixture.provider.search("guide Mandanna")
        XCTAssertEqual(matches.map(\.bookID), [F.isbn])
        let requests = await fixture.http.requests
        XCTAssertTrue(requests.filter { $0.url?.path == F.search }.allSatisfy { $0.value(forHTTPHeaderField: "Authorization") == nil })
    }

    func testEveryAudioRedirectIsCheckedAndCarriesNoBearerOrCookie() throws {
        for raw in ["https://cdn.libro.fm/full.m4b", "https://bucket.s3.amazonaws.com/blob?X-Amz-Signature=fixture",
                    "https://cdn.cloudfront.net/file?Signature=fixture"] {
            var request = URLRequest(url: try XCTUnwrap(URL(string: raw)))
            request.setValue("Bearer synthetic", forHTTPHeaderField: "Authorization")
            request.setValue("synthetic", forHTTPHeaderField: "Cookie")
            let clean = try DownloadURLPolicy.redirected(request, count: 1, policy: .libroFM)
            XCTAssertNil(clean.value(forHTTPHeaderField: "Authorization"))
            XCTAssertNil(clean.value(forHTTPHeaderField: "Cookie"))
        }
        for raw in ["http://cdn.libro.fm/a.m4b", "https://cdn.libro.fm.evil.test/full.m4b", "https://cdn.libro.fm/file.zip",
                    "https://samples.libro.fm/9780593825969_sample.m4a", "https://key@cdn.libro.fm/file",
                    "https://cdn.libro.fm/file?Access_Token=fixture", "https://cdn.libro.fm/file?refresh_token=fixture",
                    "https://cdn.cloudfront.net/unsigned.m4b", "https://bucket.s3.amazonaws.com/object?Signature="] {
            let url = try XCTUnwrap(URL(string: raw))
            XCTAssertThrowsError(try DownloadRedirectPolicy.libroFM.validate(url))
        }
    }
}
