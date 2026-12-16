import XCTest
@testable import MyAudiobooks

final class KoboProtocolTests: XCTestCase {
    private let product = URL(string: "https://www.kobo.com/NO/en/audiobook/exact-edition")!

    func testBrowserFallbackPreservesSubmittedQueryAndOnlyAcceptsAudiobookPages() throws {
        let url = try XCTUnwrap(KoboCatalog.searchURL("  Nåde   & C++   "))
        let query = try XCTUnwrap(URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems)
        XCTAssertEqual(query.first { $0.name == "query" }?.value, "Nåde & C++")
        XCTAssertEqual(query.first { $0.name == "fcmedia" }?.value, "AudioBook")
        XCTAssertTrue(url.absoluteString.contains("C%2B%2B"))
        let html = """
        <a href="/NO/en/audiobook/exact-edition?tracking=private"><span class="title">One &amp; Two</span></a>
        <a href="/NO/en/audiobook/exact-edition">Duplicate</a>
        <a href="https://www.kobo.com.evil.test/audiobook/foreign">Foreign</a>
        <a href="/ebook/text">Not audio</a>
        """
        let books = try KoboCatalog.parseSearch(Data(html.utf8), url: url)
        XCTAssertEqual(books.map(\.bookID), ["exact-edition"])
        XCTAssertEqual(books.first?.title, "One & Two")
        XCTAssertEqual(books.first?.sourceURL, product.absoluteString)
        XCTAssertNil(books.first?.audioURL)
        XCTAssertNil(books.first?.price)
        XCTAssertEqual(try KoboCatalog.parseSearch(Data("No results".utf8), url: url), [])
        for changed in ["<title>Just a moment…</title>", "<form id='challenge-form'></form>", "Checking your browser", "<div>Changed</div>"] {
            XCTAssertThrowsError(try KoboCatalog.parseSearch(Data(changed.utf8), url: url))
        }
        for bad in ["https://www.kobo.com/ebook/other", "https://user@www.kobo.com/audiobook/x",
                    "http://www.kobo.com/audiobook/x", "https://www.kobo.com:444/audiobook/x", "https://www.kobo.com/library"] {
            XCTAssertNil(KoboCatalog.productURL(bad))
            XCTAssertNil(KoboCatalog.searchURL(bad))
        }
    }

    func testExactProductPriceAndPreviewNeverBecomeOwnershipOrFullAudio() throws {
        let html = """
        <h1>One &amp; Two</h1><a href="/author/one">Maria Olsen</a>
        <a href="/narrator/one">Lee Young</a><p>Language: English ISBN: 9780000000001 4.2 Hours</p>
        <script type="application/ld+json">{"@graph":[
          {"@type":"Product","url":"\(product)","offers":{"priceCurrency":"USD","price":"12.50"}},
          {"@type":"Audiobook","url":"https://www.kobo.com/audiobook/other","offers":{"priceCurrency":"NOK","price":"1"}}
        ]}</script>
        <audio data-book-id="exact-edition"><source src="https://cdn.kobo.com/samples/sample.mp3"></audio>
        <audio data-book-id="foreign" src="https://cdn.kobo.com/sample.mp3"></audio>
        """
        let book = try KoboCatalog.parseProduct(Data(html.utf8), url: product)
        XCTAssertEqual(book.title, "One & Two")
        XCTAssertEqual(book.author, "Maria Olsen")
        XCTAssertEqual(book.narrator, "Lee Young")
        XCTAssertEqual(book.durationSeconds, 15_120, accuracy: 0.01)
        XCTAssertEqual(book.isbn, "9780000000001")
        XCTAssertEqual(book.language, "English")
        XCTAssertTrue(book.price?.contains("USD") == true)
        XCTAssertTrue(book.price?.contains("12.50") == true)
        XCTAssertEqual(book.sampleURL, "https://cdn.kobo.com/samples/sample.mp3")
        XCTAssertNil(book.audioURL)
        XCTAssertNil(book.availability)
        let other = "<link rel='canonical' href='/NO/en/audiobook/different'>" + html
        XCTAssertThrowsError(try KoboCatalog.parseProduct(Data(other.utf8), url: product))
        let partial = "<h1>Missing details</h1><audio src='https://cdn.kobo.com/exact-edition/sample.mp3?token=private'></audio><span>$4.99</span>"
        let unknown = try KoboCatalog.parseProduct(Data(partial.utf8), url: product)
        XCTAssertNil(unknown.price)
        XCTAssertNil(unknown.narrator)
        XCTAssertNil(unknown.sampleURL)
    }

    func testEntitlementsRequireFullUnprotectedPurchaseAndReplayRevocationsAcrossPages() throws {
        let valid = """
        {"NewEntitlement":{"AudiobookEntitlement":{"Accessibility":"Full","CrossRevisionId":"work"},
         "AudiobookMetadata":{"RevisionId":"edition","Title":"My Book","CoverImageId":"cover-ID",
          "ContributorRoles":[{"Role":"Author","Name":"Ada"},{"Role":"Narrator","Name":"Max"}],
          "DownloadUrls":[{"DrmType":"None","Url":"https://storedownloads.kobo.com/manifest?token=private"}]}}}
        """
        var shelf = KoboShelf()
        try shelf.apply(Data("[\(valid)]".utf8))
        let owned = try XCTUnwrap(shelf.recordings.first)
        XCTAssertEqual(owned.book.author, "Ada")
        XCTAssertEqual(owned.book.narrator, "Max")
        XCTAssertEqual(owned.book.coverURL, "https://cdn.kobo.com/book-images/cover-ID/600/600/False/image.jpg")
        XCTAssertFalse(String(decoding: try JSONEncoder().encode(owned.book), as: UTF8.self).contains("private"))
        try shelf.apply(Data(#"[{"DeletedEntitlement":{"Id":"work"}}]"#.utf8))
        XCTAssertTrue(shelf.recordings.isEmpty)
        for extra in [#""IsRemoved":true"#, #""IsBorrowed":true"#, #""IsSubscription":true"#, #""IsLocked":true"#] {
            let revoked = valid.replacingOccurrences(of: "NewEntitlement", with: "ChangedEntitlement")
                .replacingOccurrences(of: #""Accessibility":"Full""#, with: #""Accessibility":"Full","# + extra)
            try shelf.apply(Data("[\(valid),\(revoked)]".utf8))
            XCTAssertTrue(shelf.recordings.isEmpty)
        }
        for (key, value) in [("Full", "Preview"), ("None", "Protected"), ("storedownloads.kobo.com", "untrusted.test"),
                             ("token=private", "access_token=secret"), ("DrmType", #"Format":"Sample","DrmType"#)] {
            var rejected = KoboShelf()
            try rejected.apply(Data("[\(valid.replacingOccurrences(of: key, with: value))]".utf8))
            XCTAssertTrue(rejected.recordings.isEmpty)
        }
    }

    func testSameTitleIsOnlyAnAlternativeAndOnlyForKnownAuthors() throws {
        func book(_ id: String, _ author: String, _ source: String = "kobo") -> SourceBook {
            SourceBook(sourceID: source, bookID: id, title: "Étoile", author: author, summary: "", coverURL: nil,
                       series: nil, narrator: nil, releaseDate: nil, durationSeconds: 0, sizeBytes: 0, price: nil, availability: nil, tags: [])
        }
        let owned = book("revision", "Ann")
        XCTAssertEqual(KoboOwnership.match(book("revision", "Unknown author"), in: [owned]), .exact(owned))
        XCTAssertEqual(KoboOwnership.match(book("slug", "ANN"), in: [owned]), .alternatives([owned]))
        XCTAssertEqual(KoboOwnership.match(book("revision", "Ann", "other"), in: [owned]), .alternatives([owned]))
        XCTAssertEqual(KoboOwnership.match(book("slug", "Unknown author"), in: [owned]), .unverified)
        XCTAssertEqual(KoboOwnership.match(book("slug", "Mia"), in: [owned]), .unverified)
    }

    func testSpineUsesNumericOrderAndOnlyUnambiguousZeroOffsetNavigation() throws {
        let json = """
        {"Spine":[
          {"Id":"10","FileExtension":"mp3","Url":"https://storedownloads.kobo.com/ten","Title":"Credits"},
          {"Id":2,"FileExtension":"m4a","Url":"https://storedownloads.kobo.com/two"},
          {"Id":3,"FileExtension":"m4a","Url":"https://storedownloads.kobo.com/three"},
          {"Id":4,"FileExtension":"m4a","Url":"https://storedownloads.kobo.com/four"}],
         "Navigation":[{"PartId":2,"Offset":0,"Title":"Opening"},
          {"PartId":3,"Offset":0,"Title":"First internal chapter"},{"PartId":3,"Offset":55,"Title":"Second"},
          {"PartId":4,"Offset":1,"Title":"Late label"}]}
        """
        let chapters = try KoboChapter.parse(Data(json.utf8))
        XCTAssertEqual(chapters.map(\.id), [2, 3, 4, 10])
        XCTAssertEqual(chapters.map(\.title), ["Opening", "Chapter 2", "Chapter 3", "Credits"])
        let plan = try KoboChapter.plan(chapters, revision: "edition-1", accessToken: "fixture")
        let changed = try KoboChapter.plan(chapters, revision: "edition-2", accessToken: "fixture")
        XCTAssertEqual(Set(plan.files.compactMap(\.stableIdentity)).count, chapters.count)
        XCTAssertTrue(Set(plan.files.compactMap(\.stableIdentity)).isDisjoint(with: changed.files.compactMap(\.stableIdentity)))
        XCTAssertThrowsError(try KoboChapter.plan(chapters, revision: "", accessToken: "fixture"))
        XCTAssertEqual(plan.files.map(\.filename), ["00001.m4a", "00002.m4a", "00003.m4a", "00004.mp3"])
        XCTAssertTrue(plan.files.allSatisfy { $0.redirectPolicy.nativeSourceID == "kobo" })
        for altered in [
            json.replacingOccurrences(of: #""Spine""#, with: #""ContentKeys":[],"Spine""#),
            json.replacingOccurrences(of: #""Id":2"#, with: #""Id":2,"DRMType":"Wrapped""#),
            json.replacingOccurrences(of: #""Id":2"#, with: #""Id":3"#),
            json.replacingOccurrences(of: #""Id":2"#, with: #""Id":true"#),
            json.replacingOccurrences(of: "m4a", with: "zip"),
            json.replacingOccurrences(of: "storedownloads.kobo.com", with: "evil.test")
        ] { XCTAssertThrowsError(try KoboChapter.parse(Data(altered.utf8))) }
    }

    func testAccountHeadersAreRebuiltPerHopAndSignedS3NeverGetsBearer() throws {
        let origin = URL(string: "https://storedownloads.kobo.com/chapter?token=private")!
        let auth = try KoboDownloadAuthorization(url: origin, accessToken: "fixture-bearer")
        let first = try DownloadURLPolicy.request(origin, policy: .kobo(auth))
        XCTAssertEqual(first.value(forHTTPHeaderField: "Authorization"), "Bearer fixture-bearer")
        let s3 = URL(string: "https://bucket.s3.eu-west-1.amazonaws.com/a?X-Amz-Signature=fixture")!
        let cdn = URL(string: "https://audio.kobo.com/a?Signature=fixture")!
        for destination in [s3, cdn] {
            let redirected = try DownloadURLPolicy.request(destination, policy: .kobo(auth), redirects: 1)
            XCTAssertNil(redirected.value(forHTTPHeaderField: "Authorization"))
            XCTAssertEqual(redirected.value(forHTTPHeaderField: "x-amz-request-payer"), "requester")
            XCTAssertThrowsError(try auth.request(destination, redirects: 0))
        }
        let direct = try KoboDownloadAuthorization(url: s3, accessToken: "fixture-bearer")
        XCTAssertNil(try direct.request(s3, redirects: 0).value(forHTTPHeaderField: "Authorization"))
        XCTAssertThrowsError(try direct.request(cdn, redirects: 1))
        XCTAssertThrowsError(try auth.request(s3, redirects: 6))
        XCTAssertThrowsError(try KoboDownloadAuthorization(url: cdn, accessToken: "fixture-bearer"))
        for raw in ["https://s3.amazonaws.com.evil.test/x?Signature=x", "https://www.kobo.com.evil.test/x?Signature=x",
                    "https://a.kobo.com/x", "https://s3.amazonaws.com/x?Signature=x&%75serKey=private",
                    "https://user@storedownloads.kobo.com/x", "http://storedownloads.kobo.com/x",
                    "https://storedownloads.kobo.com:444/x", "https://storedownloads.kobo.com/x#secret"] {
            XCTAssertThrowsError(try auth.request(XCTUnwrap(URL(string: raw)), redirects: 1))
        }
        XCTAssertFalse(String(reflecting: auth).contains("fixture-bearer"))
        XCTAssertFalse(String(describing: auth).contains("private"))
    }

    func testTechnicalTitleRepairKeepsFilenamesTimingMetadataAndCustomTitles() {
        let tracks = ["001 - 00001.mp3", "002-00002", "003 - Opening scene.mp3", "My title"].enumerated().map {
            AudioTrack(filename: "\($0.offset).mp3", title: $0.element, duration: 55, originalFilename: "raw", sizeBytes: 100, portableData: Data([3]))
        }
        XCTAssertEqual(KoboMetadata.repair(tracks, names: ["mismatch"]).map(\.title), ["Chapter 1", "Chapter 2", "Opening scene", "My title"])
        let repaired = KoboMetadata.repair(tracks, names: ["A", "B", "C", "D"])
        XCTAssertEqual(repaired.map(\.title), ["A", "B", "C", "My title"])
        for index in tracks.indices {
            var original = repaired[index]
            original.title = tracks[index].title
            XCTAssertEqual(original, tracks[index])
        }
        XCTAssertFalse(KoboMetadata.mayUpdateCover("file:///chosen.jpg"))
        XCTAssertFalse(KoboMetadata.mayUpdateCover("https://other.test/cover.jpg"))
    }
}
