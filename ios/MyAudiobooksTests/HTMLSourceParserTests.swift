import Foundation
import SwiftSoup
import XCTest
@testable import MyAudiobooks

/// Synthetic pages exercise the exact unchanged bundled ABB manifest. No network or account data.
final class HTMLSourceParserTests: XCTestCase {
    private let fixtureHash = "0123456789abcdef0123456789abcdef01234567"
    private func resource(_ name: String, _ ext: String) throws -> Data {
        try Data(contentsOf: XCTUnwrap(Bundle(for: Self.self).url(forResource: name, withExtension: ext, subdirectory: "HTMLSources") ?? Bundle(for: Self.self).url(forResource: name, withExtension: ext)))
    }
    private func package() throws -> SourcePackage {
        try SourcePackage(data: resource("audiobookbay-html.source", "json"))
    }
    private func book() throws -> SourceBook {
        try XCTUnwrap(HTMLSourceRuntime.search(resource("abb-public-search", "html"), package: package()).first)
    }
    func testExactBundledManifestAndPublicSearchQueryEncoding() throws {
        let data = try resource("audiobookbay-html.source", "json")
        let raw = try JSONDecoder().decode(SourceJSON.self, from: data)
        try HTMLSourceRules.validate(raw)
        XCTAssertEqual(try HTMLSourceRuntime.searchURL("  Synthetic  Book + One ", package: package()).absoluteString,
                       "https://audiobookbay.lu/?s=synthetic+book+%2B+one")
    }
    func testSearchExtractsRecordingFactsAndDropsAdsForeignCardsUnsafeCover() throws {
        let books = try HTMLSourceRuntime.search(resource("abb-public-search", "html"), package: package())
        XCTAssertEqual(books.count, 2)
        XCTAssertEqual(books[0].bookID, "/abss/synthetic-book/")
        XCTAssertEqual(books[0].title, "Synthetic Book"); XCTAssertEqual(books[0].author, "Fixture Author")
        XCTAssertEqual(books[0].sizeBytes, 1_342_177_280)
        XCTAssertEqual(books[0].coverURL, "https://covers.example.org/original.jpg")
        XCTAssertEqual(books[0].tags, ["Adventure", "Fantasy", "Fiction"])
        XCTAssertTrue(books[0].summary.contains("Language: English"))
        XCTAssertEqual(books[1].author, ""); XCTAssertNil(books[1].coverURL)
        XCTAssertNil(books[0].narrator); XCTAssertEqual(books[0].durationSeconds, 0)
    }
    func testRecognizedEmptySearchVersusLoginAndForeignChallenge() throws {
        XCTAssertTrue(try HTMLSourceRuntime.search(Data("<h1 class='archiveTitle'>No results</h1>".utf8), package: package()).isEmpty)
        XCTAssertThrowsError(try HTMLSourceRuntime.search(resource("abb-login-required", "html"), package: package()))
        XCTAssertThrowsError(try HTMLSourceRuntime.search(Data("<html>Just a moment</html>".utf8), package: package()))
    }
    func testInfoHashRowsBuildOnlyVerifiedMagnetWithDeduplicatedTrackers() throws {
        guard case .torrent(let torrent) = try HTMLSourceRuntime.torrent(resource("abb-public-detail", "html"), book: book(), package: package()) else { return XCTFail("Missing magnet") }
        XCTAssertEqual(torrent.infoHash, fixtureHash)
        XCTAssertEqual(torrent.trackers.count, 2)
        XCTAssertFalse(torrent.magnet.absoluteString.contains("dload"))
        XCTAssertFalse(torrent.magnet.absoluteString.contains("file.mp3"))
        XCTAssertFalse(torrent.magnet.absoluteString.contains("javascript"))
    }
    func testLateInfoHashAfterHundredsOfTrackersAndFilesRemainsAuthoritative() throws {
        let files = String(repeating: "<tr><td>File:</td><td>Track.mp3</td></tr>", count: 340)
        let invalid = String(repeating: "<tr><td>Tracker:</td><td>http://127.0.0.1/announce</td></tr>", count: 240)
        let rows = (0..<300).map {
            "<tr><td>Tracker:</td><td>https://t\($0 / 2).example.org/announce</td></tr>"
        }.joined()
        let page = "<div class='postTitle'><h1>Original</h1></div><table>" + files + invalid + rows +
            "<tr><td>Info Hash:</td><td>\(fixtureHash.uppercased())</td></tr></table>"
        let recording = try book()
        var raw = try XCTUnwrap(JSONSerialization.jsonObject(with: resource("audiobookbay-html.source", "json")) as? [String: Any])
        var detail = try XCTUnwrap(raw["detail"] as? [String: Any])
        for limit in [0, 3, 12] {
            detail["maxTrackers"] = limit
            raw["detail"] = detail
            let source = try SourcePackage(data: JSONSerialization.data(withJSONObject: raw))
            guard case .torrent(let result) = try HTMLSourceRuntime.torrent(Data(page.utf8), book: recording, package: source)
            else { return XCTFail("Missing hash after a long file list") }
            XCTAssertEqual(result.infoHash, fixtureHash)
            XCTAssertEqual(result.trackers.compactMap(\.host), (0..<limit).map { "t\($0).example.org" })
        }
        let conflict = "<a href='magnet:?xt=urn:btih:\(String(repeating: "0", count: 40))'>Magnet</a>" + page
        guard case .unavailable = try HTMLSourceRuntime.torrent(Data(conflict.utf8), book: recording, package: package())
        else { return XCTFail("A late conflicting hash must prevent acquisition") }
    }
    func testNumericTrackerHostSpellingsAreRejected() {
        for host in ["127.0.0.1", "0177.0.0.1", "127.0x1", "0x7f.0x0.0x0.0x1", "0x7f000001", "::1"] {
            XCTAssertFalse(SourceURLPolicy.validateHost(host), host)
        }
        XCTAssertTrue(SourceURLPolicy.validateHost("tracker.example.org"))
    }
    func testExplicitMagnetIdentityWinsAndConflictingHashIsUnavailable() throws {
        let raw = "magnet:?xt=urn:btih:" + fixtureHash + "&dn=Original&tr=udp%3A%2F%2Ftracker.example.org%3A6969%2Fannounce"
        let html = String(decoding: try resource("abb-public-detail", "html"), as: UTF8.self)
        let page = Data(("<a href='" + raw + "'>Magnet</a>" + html).utf8)
        guard case .torrent(let torrent) = try HTMLSourceRuntime.torrent(page, book: book(), package: package()) else { return XCTFail("Missing explicit magnet") }
        XCTAssertEqual(torrent.infoHash, fixtureHash)
        XCTAssertEqual(URLComponents(url: torrent.magnet, resolvingAgainstBaseURL: false)?.queryItems?.first(where: { $0.name == "dn" })?.value, "Original")
        let conflict = Data(("<a href='magnet:?xt=urn:btih:" + String(repeating: "0", count: 40) + "'>Magnet</a>" + html).utf8)
        guard case .unavailable = try HTMLSourceRuntime.torrent(conflict, book: book(), package: package()) else { return XCTFail("Conflicting identities accepted") }
    }
    func testUnsafeSavedBookPathsAreRejectedBeforeFetch() throws {
        for path in ["/abss/a/../b/", "/abss/a%2Fb/", "/abss/%2e%2e/", "https://foreign.example.org/abss/valid/", "//foreign.example.org/abss/valid/"] {
            XCTAssertThrowsError(try HTMLSourceRuntime.detailURL(path, package: package()))
        }
    }
    func testSelectorShorthandPicksFirstAndRegexSelectorsRemainForbidden() throws {
        let doc = try SwiftSoup.parse("<div><b>First</b><b>Second</b></div>")
        XCTAssertEqual(try HTMLSourceRules.values(.string("b"), in: doc), ["First"])
        XCTAssertThrowsError(try HTMLSourceRules.selector("a:matches(secret)"))
        XCTAssertThrowsError(try HTMLSourceRules.selector("a[data~=unsafe]"))
    }
    func testExplicitMagnetCannotSmuggleWebseedsOrPrivateTrackers() throws {
        let raw = "magnet:?xt=urn:btih:" + fixtureHash + "&ws=https%3A%2F%2Fforeign.example.org%2Fa&xs=https%3A%2F%2Fforeign.example.org%2Ft&x.pe=127.0.0.1%3A1234&tr=http%3A%2F%2F127.0.0.1%2Fannounce"
        let html = "<div class='postTitle'><h1>Original</h1></div><a href='" + raw + "'>Magnet</a>"
        guard case .torrent(let torrent) = try HTMLSourceRuntime.torrent(Data(html.utf8), book: book(), package: package()) else { return XCTFail("Missing identity") }
        let keys = URLComponents(url: torrent.magnet, resolvingAgainstBaseURL: false)?.queryItems?.map(\.name) ?? []
        XCTAssertEqual(keys, ["xt", "dn"])
        XCTAssertTrue(torrent.trackers.isEmpty)
    }
    func testHTMLCapabilityAndAuthenticationDeclarationsStayPaired() throws {
        var raw = try XCTUnwrap(JSONSerialization.jsonObject(with: resource("audiobookbay-html.source", "json")) as? [String: Any])
        raw["capabilities"] = ["catalog.search", "acquisition.resolve"]
        XCTAssertThrowsError(try SourcePackage(data: JSONSerialization.data(withJSONObject: raw)))
        raw["capabilities"] = ["catalog.search", "acquisition.resolve", "account.sign-in"]
        var auth = try XCTUnwrap(raw["authentication"] as? [String: Any]); auth["cookieHosts"] = ["foreign.example.org"]; raw["authentication"] = auth
        XCTAssertThrowsError(try SourcePackage(data: JSONSerialization.data(withJSONObject: raw)))
    }

    func testLoopbackTrackerRequiresExplicitDebugFixturePermission() throws {
        let html = "<div class='postTitle'><h1>Original</h1></div><a href='magnet:?xt=urn:btih:" + fixtureHash + "&amp;tr=http%3A%2F%2F127.0.0.1%3A46191%2Fannounce&amp;x.pe=127.0.0.1%3A1234'>Magnet</a>"
        let data = Data(html.utf8)
        guard case .torrent(let production) = try HTMLSourceRuntime.torrent(data, book: book(), package: package()) else { return XCTFail("Missing identity") }
        XCTAssertTrue(production.trackers.isEmpty)
        #if DEBUG
        guard case .torrent(let fixture) = try HTMLSourceRuntime.torrent(data, book: book(), package: package(), allowLocalTorrentFixture: true) else { return XCTFail("Missing fixture") }
        XCTAssertEqual(fixture.trackers.map(\.absoluteString), ["http://127.0.0.1:46191/announce"])
        XCTAssertFalse(fixture.magnet.absoluteString.contains("x.pe"))
        #endif
    }

    func testNestedEncodedTraversalIsRejectedAndSafeIDsRemainByteIdentical() throws {
        let package = try package()
        for id in ["/abss/%252e%252e/", "/abss/a%252fb/", "/abss/a%255cb/", "/abss/a%2500b/"] {
            XCTAssertThrowsError(try HTMLSourceRuntime.detailURL(id, package: package))
        }
        let original = "/abss/my%20book%41/"
        XCTAssertEqual(try HTMLSourceRuntime.bookID(original, package: package), original)
        XCTAssertEqual(try HTMLSourceRuntime.detailURL(original, package: package).absoluteString, "https://audiobookbay.lu" + original)
    }
    func testFinalDetailIdentityAllowsOnlyEquivalentSlashAndUnreservedEncoding() throws {
        let package = try package()
        try HTMLSourceRuntime.validateDetailIdentity(URL(string: "https://www.audiobookbay.lu/abss/synthetic-%62ook")!, bookID: "/abss/synthetic-book/", package: package)
        XCTAssertThrowsError(try HTMLSourceRuntime.validateDetailIdentity(URL(string: "https://audiobookbay.lu/abss/other/")!, bookID: "/abss/synthetic-book/", package: package))
    }
    func testAnyHTTPSCoversFollowOnlyUnmodifiedImageSourcesAndNeverSignedInPageText() throws {
        var root = try XCTUnwrap(JSONSerialization.jsonObject(with: resource("audiobookbay-html.source", "json")) as? [String: Any])
        XCTAssertEqual(root["coverPolicy"] as? String, "any-https")
        var search = try XCTUnwrap(root["search"] as? [String: Any]); let original = try XCTUnwrap(search["fields"] as? [String: Any])
        func cover(_ rule: [String: Any], page: Data? = nil, sessionCookies: Bool = false) throws -> String? {
            var fields = original; fields["cover"] = rule; search["fields"] = fields; root["search"] = search
            return try HTMLSourceRuntime.search(page ?? resource("abb-public-search", "html"), package: SourcePackage(data: JSONSerialization.data(withJSONObject: root)), sessionCookies: sessionCookies).first?.coverURL
        }
        let image: [String: Any] = ["selector": "p.center img[src]", "attr": "src"]
        // Anonymous pages may reuse the unmodified src of an actual image element from any public HTTPS host.
        XCTAssertEqual(try cover(image), "https://covers.example.org/original.jpg")
        // Signed-in page text never chooses the cover host, even through an unmodified image attribute.
        XCTAssertNil(try cover(image, sessionCookies: true))
        // Values built from page text by transforms stay on the declared hosts.
        XCTAssertNil(try cover(["selector": "p.center img[src]", "attr": "src", "transforms": [["type": "prefix", "text": "https://attacker.example.org/?d="]]]))
        let lazy = Data("<h1 class='archiveTitle'>Synthetic search</h1><div class='post'><div class='postTitle'><h2><a href='/abss/declared/'>Declared - Author</a></h2></div><p class='center'><img src='https://audiobookbay.lu/cover.jpg' data-src='https://covers.example.org/lazy.jpg'></p></div>".utf8)
        XCTAssertEqual(try cover(image, page: lazy, sessionCookies: true), "https://audiobookbay.lu/cover.jpg")
        // Only an image element's own src is a public image source; other attributes stay declared.
        XCTAssertNil(try cover(["selector": "p.center img", "attr": "data-src"], page: lazy))
    }

}
