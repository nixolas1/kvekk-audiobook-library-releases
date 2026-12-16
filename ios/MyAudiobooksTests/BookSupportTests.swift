import XCTest
@testable import MyAudiobooks

private actor MerchantPages: SourceTransport {
    var requests: [String] = []
    private var offline = false
    func disconnect() { offline = true }
    func fetch(_ url: URL, hosts: Set<String>) async throws -> Data {
        guard hosts == BookMerchantLookup.hosts, url.host == "www.goodreads.com", url.query == nil else {
            throw URLError(.unsupportedURL)
        }
        requests.append(url.path)
        guard !offline else { throw URLError(.notConnectedToInternet) }
        switch url.path {
        case "/book/show/123":
            return Data(#"""
            <a href="https://foreign.example.org/work/editions/90">Wrong site</a>
            <a href="/work/editions/55-dune">All editions</a>
            """#.utf8)
        case "/work/editions/55-dune":
            return Data(#"""
            <div class="elementList"><span class="format">Paperback</span>
                <a class="bookTitle" href="/book/show/234-dune">Dune</a>
                <a class="authorName">Frank Herbert</a></div>
            <div class="elementList"><span class="editionFormat">Audiobook</span>
                <a class="bookTitle" href="/book/show/345-dune">Dune</a>
                <a class="authorName">Wrong Writer</a></div>
            <div class="elementList"><span itemprop="bookFormat">Audible Audio</span>
                <a class="bookTitle" href="/book/show/456-dune">Dune</a>
                <a class="authorName">Frank Herbert</a></div>
            """#.utf8)
        case "/book/456/get_a_copy":
            return Data(#"""
            <ol class="bookLink">
              <li><a class="actionLinkLite" href="/book_link/follow/1?book_id=456">Amazon</a></li>
              <li><a class="actionLinkLite" href="/book_link/follow/2?book_id=123">Audible</a></li>
              <li><a class="actionLinkLite" href="https://evil.example.org/book_link/follow/3?book_id=456">Apple Books</a></li>
              <li><a class="actionLinkLite" href="/book_link/follow/4?book_id=456&amp;book_id=789">Barnes &amp; Noble</a></li>
              <li><a class="actionLinkLite" href="/book_link/follow/5?book_id=456">Audible</a></li>
              <li><a class="actionLinkLite" href="/book_link/follow/6?book_id=456">Amazon</a></li>
              <li><a class="actionLinkLite" href="/book_link/follow/7?book_id=456">Kobo</a></li>
              <li><a class="actionLinkLite" href="/book_link/follow/8?book_id=456">Unrecognized</a></li>
              <li><a class="actionLinkLite" href="/somewhere/9?book_id=456">Google Play</a></li>
            </ol>
            """#.utf8)
        default: throw URLError(.badURL)
        }
    }
}

final class BookSupportTests: XCTestCase {
    private func edition(_ source: String = "audiobookbay", _ id: String = "dune",
                         title: String = "Dune", author: String = "Frank Herbert", page: String? = nil) -> SourceBook {
        SourceBook(sourceID: source, bookID: id, title: title, author: author, summary: "",
            coverURL: nil, series: nil, narrator: "Reader", releaseDate: nil, durationSeconds: 86_400,
            sizeBytes: 0, price: nil, availability: nil, tags: [], sourceURL: page)
    }

    func testEligibilityRequiresAllThreeIndependentSignals() {
        for finished in [true, false] {
            for feedback in ["liked", "disliked", "hidden", nil] {
                for source in ["audiobookbay", "audible", "soulseek", "local", nil] {
                    XCTAssertEqual(BookSupport.eligible(finished: finished, feedback: feedback, acquisitionSourceID: source),
                                   finished && feedback == "liked" && source == "audiobookbay")
                }
            }
        }
    }

    func testGoodreadsIdentityRejectsAmbiguityAndNonMatchingContributors() {
        let seed = edition(), first = edition("goodreads", "123")
        XCTAssertEqual(BookSupport.goodreadsID(seed: seed, offers: [first, first]), "123")
        XCTAssertNil(BookSupport.goodreadsID(seed: seed, offers: [first, edition("goodreads", "124")]))
        XCTAssertNil(BookSupport.goodreadsID(seed: seed, offers: [
            edition("goodreads", "123/../124"), edition("goodreads", "0"),
            edition("goodreads", "125", author: "Wrong Writer"), edition("goodreads", "126", title: "Dune Messiah")
        ]))
    }

    func testEnabledNativeRetailersRequireMatchingProductAndWork() {
        let kobo = edition("kobo", "dune", page: "https://www.kobo.com/us/en/audiobook/dune")
        let downpour = edition("downpour", "book-dune", page: "https://downpour.com/products/book-dune")
        let offers = [kobo, downpour, kobo, edition("kobo", "other", page: kobo.sourceURL),
                      edition("downpour", "book-other", page: downpour.sourceURL),
                      edition("kobo", "offsite", page: "https://kobo.example.org/audiobook/offsite"),
                      edition("downpour", "book-2", title: "Dune Messiah", page: "https://downpour.com/products/book-2")]
        XCTAssertEqual(BookSupport.nativeOffers(seed: edition(), offers: offers, enabled: ["kobo", "downpour"]), [kobo, downpour])
        XCTAssertEqual(BookSupport.nativeOffers(seed: edition(), offers: offers, enabled: ["downpour"]), [downpour])
        XCTAssertTrue(BookSupport.nativeOffers(seed: edition(), offers: offers, enabled: []).isEmpty)
    }

    func testWorldCatUsesValidatedISBNOrEscapedTitleAndKnownAuthorOnly() throws {
        var book = edition(title: "C++ & C#", author: "A. Writer")
        let url = try XCTUnwrap(BookSupport.worldCat(book))
        XCTAssertTrue(url.absoluteString.contains("C%2B%2B"))
        XCTAssertEqual(URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems,
                       [URLQueryItem(name: "q", value: "ti:C++ & C# au:A. Writer")])
        book.isbn = "0-14-143951-3"
        XCTAssertEqual(BookSupport.worldCat(book)?.absoluteString, "https://search.worldcat.org/isbn/9780141439518")
        let unknown = try XCTUnwrap(BookSupport.worldCat(edition(author: "Unknown author")))
        XCTAssertFalse(unknown.absoluteString.contains("au:"))
        XCTAssertNil(BookSupport.worldCat(edition(title: " ")))
    }

    func testLookupSelectsMatchingAudioEditionFiltersRetailersAndRetainsPreviouslyVerifiedLinksOffline() async throws {
        let pages = MerchantPages(), cache = BookMerchantCache()
        let lookup = BookMerchantLookup(transport: pages), seed = edition()
        let fresh = try await cache.links(seed: seed, id: "123", refresh: false, lookup: lookup)
        XCTAssertFalse(fresh.stale)
        XCTAssertEqual(fresh.links.map(\.name), ["Audible", "Amazon"])
        XCTAssertEqual(fresh.links.map(\.audiobook), [true, false])
        XCTAssertEqual(fresh.links.map(\.destination.path), ["/book_link/follow/5", "/book_link/follow/1"])
        await pages.disconnect()
        let cached = try await cache.links(seed: seed, id: "123", refresh: false, lookup: lookup)
        XCTAssertEqual(cached.links, fresh.links)
        XCTAssertFalse(cached.stale)
        let requests = await pages.requests
        XCTAssertEqual(requests, ["/book/show/123", "/work/editions/55-dune", "/book/456/get_a_copy"])
        let stale = try await cache.links(seed: seed, id: "123", refresh: true, lookup: lookup)
        XCTAssertTrue(stale.stale)
        XCTAssertEqual(stale.links, fresh.links)
        do {
            _ = try await cache.links(seed: seed, id: "124", refresh: false, lookup: lookup)
            XCTFail("Cached links must never be borrowed from another edition")
        } catch { XCTAssertEqual((error as? URLError)?.code, .notConnectedToInternet) }
    }
}
