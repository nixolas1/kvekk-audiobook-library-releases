import Foundation
import XCTest
@testable import MyAudiobooks

struct DownpourUnusedSecrets: AccountSecretStore {
    func read(account: String) throws -> Data? { XCTFail("The web session is isolated from Keychain."); return nil }
    func write(_ data: Data, account: String) throws { XCTFail("No Downpour credentials should leave WebKit.") }
    func remove(account: String) throws { XCTFail("Disconnect should discard only the isolated session.") }
}

private actor DownpourCatalogFixture: SourceTransport {
    let search: Data?
    let predictive: Data?
    let html: Data?
    private(set) var requests: [URL] = []

    init(search: String? = nil, predictive: String? = nil, html: String? = nil) {
        self.search = search.map { Data($0.utf8) }
        self.predictive = predictive.map { Data($0.utf8) }
        self.html = html.map { Data($0.utf8) }
    }

    func fetch(_ url: URL, hosts: Set<String>) async throws -> Data {
        _ = try SourceURLPolicy.validate(url, hosts: hosts)
        requests.append(url)
        let data: Data?
        switch url.path {
        case "/bc-sf-filter/search":
            XCTAssertEqual(hosts, ["services.mybcapps.com"])
            data = search
        case "/search/suggest.json": data = predictive
        default: data = html
        }
        guard let data else { throw SourceError.response(429) }
        return data
    }
}

@MainActor final class DownpourCatalogTests: XCTestCase {
    // Public Boost fixture shape from time-war-storefront-price.json. Its CD,
    // vendor and generic price must not supply facts for the audiobook.
    private let mixed = #"""
    {"products":[{"handle":"book-d1i2","title":"This Is How You Lose The Time War","price_min":"1.00","vendor":"Publisher",
    "metafields":[{"namespace":"author","key":"name","value":"[\"Amal El-Mohtar\",\"Max Gladstone\"]"},
                  {"namespace":"narrator","key":"name","value":"[\"Mixed narrator\"]"}],
    "variants":[{"title":"Audiobook","sku":"BDd1i2","id":49347162079536,"price_usd":"17.99","barcode":"9781508287056","available":true},
                {"title":"Audio CD","price_usd":"29.99","barcode":"9781508287070"}]},
    {"handle":"book-physical","title":"Print edition","variants":[{"title":"Hardcover"}]},
    {"handle":"../account","title":"Bad path"}]}
    """#
    private let product = #"""
    <link rel="canonical" href="https://www.downpour.com/products/book-d1i2">
    <div class="flex-container"><span>Read by:</span> <a class="product-meta__author-link">Narrator</a></div>
    <div class="tab-item-content__product-details"><div class="product-details__col">Runtime:</div>
    <div class="product-details__col"><span data-variant-options="Audio CD">99h 59m</span><span data-variant-options="Audiobook">4h 47m</span></div>
    <div class="product-details__col">Release:</div><div class="product-details__col">2025-08-05</div></div>
    <main><div class="product-form"><audio src="https://cdn.shopify.com/samples/d1i2.mp3"></audio></div></main>
    <script type="application/json">{"handle":"book-d1i2","variants":[{"id":49347162079536,"sku":"BDd1i2","title":"Audiobook","available":true},
        {"id":49347162112304,"sku":"10d1i2","title":"Audio CD"}]}</script>
    <script type="application/ld+json">{"@type":"Product","url":"https://downpour.com/products/book-d1i2",
        "offers":[{"@type":"Offer","sku":"BDd1i2","url":"https://downpour.com/products/book-d1i2?variant=49347162079536","price":"14.40","priceCurrency":"USD"},
        {"@type":"Offer","sku":"10d1i2","price":"29.99","priceCurrency":"USD"}]}</script>
    """#

    func testProtocolSearchDetailAndAcquisitionNeverGrantOwnershipOrTransferPreview() async throws {
        let fixture = DownpourCatalogFixture(search: mixed, html: product)
        let provider = DownpourProvider(defaults: .standard, secrets: DownpourUnusedSecrets(), client: .init(transport: fixture))
        let source: any NativeSourceProvider = provider
        XCTAssertEqual(source.id, "downpour")
        let results = try await source.search("  Time   War & Æther +  ")
        let requests = await fixture.requests
        XCTAssertEqual(requests.count, 1)
        let query = URLComponents(url: try XCTUnwrap(requests.first), resolvingAgainstBaseURL: false)?.queryItems
        XCTAssertEqual(query?.first { $0.name == "q" }?.value, "Time War & Æther +")
        XCTAssertEqual(query?.first { $0.name == "shop" }?.value, "572864-5.myshopify.com")
        XCTAssertEqual(results.count, 1)
        let book = try XCTUnwrap(results.first)
        XCTAssertEqual(book.author, "Amal El-Mohtar, Max Gladstone")
        XCTAssertEqual(book.price, "USD 17.99 (list price)")
        XCTAssertEqual(book.isbn, "9781508287056")
        XCTAssertNil(book.narrator)
        XCTAssertNil(book.audioURL)
        let detail = try await source.details(book)
        XCTAssertEqual(detail.narrator, "Narrator")
        XCTAssertEqual(detail.durationSeconds, 17_220)
        XCTAssertEqual(detail.releaseDate, "2025-08-05")
        XCTAssertEqual(detail.price, "USD 14.40")
        XCTAssertEqual(detail.sampleURL, "https://cdn.shopify.com/samples/d1i2.mp3")
        XCTAssertNil(detail.audioURL)
        XCTAssertEqual(provider.access(for: detail), .unverified)
        let acquisition = try await source.resolve(detail)
        guard case .external(let url, _) = acquisition else { return XCTFail("Public catalog resolution cannot hand off audio.") }
        XCTAssertEqual(url.absoluteString, "https://downpour.com/products/book-d1i2")
    }

    func testPredictiveFallbackUsesCanonicalProductsAndDoesNotInventPrices() async throws {
        let predictive = #"{"resources":{"results":{"products":[{"title":"Automatic Noodle","handle":"book-jsm3","type":"","price":"9.99","vendor":"Publisher","image":"https://invalid.test/x.jpg","audioURL":"https://invalid.test/paid.mp3"}]}}}"#
        let fixture = DownpourCatalogFixture(predictive: predictive,
            html: #"<div class="flex-container">By: <a class="product-meta__author-link">Annalee Newitz</a></div>"#)
        let client = DownpourCatalog(transport: fixture)
        for query in ["  ", String(repeating: "x", count: 201), "title\u{0000}suffix"] {
            do { _ = try await client.search(query); XCTFail("Invalid query reached the network.") }
            catch { XCTAssertTrue(error is SourceError) }
        }
        let results = try await client.search("Automatic Noodle")
        let requests = await fixture.requests
        XCTAssertEqual(requests.map(\.path), ["/bc-sf-filter/search", "/search/suggest.json", "/products/book-jsm3"])
        let book = try XCTUnwrap(results.first)
        XCTAssertEqual(book.author, "Annalee Newitz")
        XCTAssertNil(book.coverURL)
        XCTAssertNil(book.price)
        XCTAssertNil(book.audioURL)
    }

    func testConflictingOffersAndSignedSamplesCannotReplacePublicFacts() async throws {
        let book = try XCTUnwrap(DownpourCatalog.parse(Data(mixed.utf8)).first)
        let missing = DownpourCatalog(transport: DownpourCatalogFixture())
        let result = try await missing.detail(book)
        XCTAssertEqual(result, book)
        for html in [
            product.replacingOccurrences(of: "variant=49347162079536", with: "variant=49347162112304"),
            product.replacingOccurrences(of: #""price":"14.40""#, with: #""price":"14.40","eligibleCustomerType":"Member""#),
            product.replacingOccurrences(of: "www.downpour.com", with: "downpour.com.bad.example"),
            product.replacingOccurrences(of: "book-d1i2", with: "book-other")
        ] {
            XCTAssertEqual(try DownpourCatalog.enrich(book, html: html)?.price, book.price)
        }
        for value in ["NaN", "-1", "1e2147483647"] {
            let bad = mixed.replacingOccurrences(of: "17.99", with: value)
            XCTAssertNil(try DownpourCatalog.parse(Data(bad.utf8)).first?.price)
        }
        let unavailable = mixed.replacingOccurrences(of: #""available":true"#, with: #""available":false"#)
        XCTAssertNil(try DownpourCatalog.parse(Data(unavailable.utf8)).first?.price)
        for sample in ["https://downpour.com/audio/full.mp3", "https://downpour.com/samples/a.mp3?private=1",
                       "https://downpour.com.invalid.test/sample.mp3", "http://downpour.com/sample.mp3"] {
            XCTAssertNil(DownpourCatalog.sample(sample))
        }
    }
}
