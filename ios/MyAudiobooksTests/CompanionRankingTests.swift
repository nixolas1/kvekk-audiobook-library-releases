import Foundation
import XCTest
@testable import MyAudiobooks

private actor CompanionSearchPages {
    let response: Data
    var requests: [(String, String?)] = []

    init(_ response: Data) { self.response = response }

    func get(_ url: URL) throws -> Data {
        let items = try XCTUnwrap(URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems)
        let query = try XCTUnwrap(items.first { $0.name == "req" }?.value)
        let page = items.first { $0.name == "page" }?.value
        requests.append((query, page))
        if query.hasSuffix(" illustrated") { return Data("<table id=\"tablelibgen\"></table>".utf8) }
        if page == nil { return Data(#"<table id="tablelibgen"></table><script>new Paginator("pages", 2, 25, 1)</script>"#.utf8) }
        return response
    }
}

final class CompanionRankingTests: XCTestCase {
    private let work = CompanionWork(title: "Night Passage", author: "Ada M. Reed")
    private let checksum = String(repeating: "a", count: 32)

    private func edition(_ digest: Character = "a", illustrated: Bool = false) -> CompanionCandidate {
        CompanionCandidate(title: "Night Passage", author: "Reed, Ada", series: nil,
                           year: 2020, language: "English", size: 5_000_000,
                           md5: String(repeating: String(digest), count: 32), illustratedQuery: illustrated)
    }

    private var resultPage: Data {
        func row(_ format: String) -> String {
            """
            <tr><td><b>Soundings 2</b><br><a href="edition.php?id=20">Night Passage <i>extra</i></a></td>
            <td>Reed, Ada</td><td>Harbor</td><td>2018</td><td>English</td><td>63</td>
            <td><a href="/file.php?id=20">6,4 MB</a></td><td>\(format)</td>
            <td><a title="libgen" href="/ads.php?md5=\(checksum)">Download</a></td></tr>
            """
        }
        return Data("<table id=\"tablelibgen\">\(row("pdf"))\(row("EPUB"))</table>".utf8)
    }

    func testOnlyAuthorAndWorkCompatibleEPUBsRankAndBestDuplicateWins() {
        var older = edition("b")
        older.size = 14_000_000
        var foreign = edition("c", illustrated: true)
        foreign.language = "German"
        var wrong = edition("d", illustrated: true)
        wrong.title = "Beyond Night Passage"
        var homonym = edition("e")
        homonym.author = "Otto Reed"
        let ranked = CompanionRanking.rank([edition(), foreign, homonym, wrong, older, edition(illustrated: true)], for: work)
        XCTAssertEqual(ranked.map(\.id), [checksum, older.id, foreign.id])
        XCTAssertEqual(ranked.first?.illustratedQuery, true)
        XCTAssertTrue(CompanionRanking.authorMatches("Áda M. Reed", "Reed, A. M."))
        XCTAssertFalse(CompanionRanking.authorMatches("Ada Reed", "Ada Reid"))
        XCTAssertFalse(CompanionRanking.authorMatches("Unknown author", "Unknown author"))
    }

    func testSeriesRecoveryRequiresMatchingVolumeAndAuthor() {
        let requested = CompanionWork(title: "Soundings Book 2 - Night Passage", author: "Ada M. Reed")
        XCTAssertEqual(requested.queries.first, "Night Passage")
        XCTAssertTrue(requested.queries.contains("Soundings 2"))
        XCTAssertTrue(requested.queries.contains("Soundings Ada M. Reed"))
        var item = edition()
        item.series = "Soundings Volume 2"
        XCTAssertTrue(CompanionRanking.compatible(requested, item))
        item.title = "Night Passsage"
        XCTAssertTrue(CompanionRanking.compatible(requested, item))
        item.series = "Soundings #3"
        XCTAssertFalse(CompanionRanking.compatible(requested, item))
        item.series = "An unrelated series 2"
        XCTAssertFalse(CompanionRanking.compatible(requested, item))
        item.title = "Soundings Book 3 - Night Passage"
        item.series = "Soundings #2"
        XCTAssertFalse(CompanionRanking.compatible(requested, item))
        item.title = "Night Passage"
        item.series = nil
        XCTAssertFalse(CompanionRanking.compatible(requested, item))
        XCTAssertFalse(CompanionRanking.compatible(CompanionWork(title: work.title, author: work.author, series: "Soundings #2"), item))
        XCTAssertEqual(CompanionRanking.series("Soundings, Book 2"), "Soundings #2")
        XCTAssertEqual(CompanionRanking.series("Soundings 02"), "Soundings #2")
        XCTAssertEqual(CompanionRanking.size("653 kB"), 653_000)
        XCTAssertNil(CompanionRanking.size("99999999999999999999 GB"))
    }

    func testIllustratedThenPlainSearchReadsLaterPagesWithoutNetwork() async throws {
        let pages = CompanionSearchPages(resultPage)
        let client = CompanionDiscovery { url, _ in try await pages.get(url) }
        let rows = try await client.search(work)
        XCTAssertEqual(rows.count, 1)
        XCTAssertEqual(rows.first?.title, "Night Passage")
        XCTAssertEqual(rows.first?.size, 6_400_000)
        XCTAssertEqual(rows.first?.series, "Soundings #2")
        XCTAssertEqual(rows.first?.year, 2018)
        let requests = await pages.requests
        XCTAssertEqual(requests.map(\.0), ["Night Passage illustrated", "Night Passage", "Night Passage"])
        XCTAssertEqual(requests.map(\.1), [nil, nil, "2"])
    }

    func testNoEditionsAndUnreachableAreSeparateResults() async {
        let empty = CompanionDiscovery { _, _ in Data(#"<table id="tablelibgen"></table>"#.utf8) }
        let unreachable = CompanionDiscovery { _, _ in Data("<html>Interruption</html>".utf8) }
        do { _ = try await empty.search(work); XCTFail("Expected an empty result") }
        catch { XCTAssertEqual(error as? CompanionError, .notFound) }
        do { _ = try await unreachable.search(work); XCTFail("Expected an unreadable source") }
        catch { XCTAssertEqual(error as? CompanionError, .unreachable) }
    }

    func testOnlySameMirrorKeyedLinkForRequestedDigestIsAccepted() throws {
        let page = try XCTUnwrap(URL(string: "https://libgen.la/ads.php?md5=\(checksum)"))
        let bad = """
        <a href="https://other.invalid/get.php?md5=\(checksum)&amp;key=X">foreign</a>
        <a href="/get.php?md5=wrong&amp;key=X">wrong</a>
        <a href="/get.php?md5=\(checksum)">no key</a>
        <a href="http://libgen.la/get.php?md5=\(checksum)&amp;key=Y">unsafe</a>
        """
        XCTAssertThrowsError(try CompanionDiscovery.downloadLink(Data(bad.utf8), page: page, digest: checksum))
        let valid = bad + "<a href=\"/get.php?md5=\(checksum)&amp;key=Z\">right</a>"
        let resolved = try CompanionDiscovery.downloadLink(Data(valid.utf8), page: page, digest: checksum)
        XCTAssertEqual(resolved.absoluteString, "https://libgen.la/get.php?md5=\(checksum)&key=Z")
        for url in ["https://127.0.0.1/data", "https://localhost/data", "https://user@example.com/data", "file:///etc/hosts"] {
            XCTAssertThrowsError(try DownloadURLPolicy.redirected(URLRequest(url: XCTUnwrap(URL(string: url))), count: 1))
        }
    }

    func testRangedResumeOnlyAppendsTheExactRemainder() throws {
        XCTAssertEqual(try CompanionRange.validate(status: 206, contentRange: "bytes 10-19/20", length: 10, existing: 10),
                       CompanionRange(offset: 10, end: 20, total: 20, complete: false))
        XCTAssertEqual(try CompanionRange.validate(status: 200, contentRange: nil, length: 20, existing: 10).offset, 0)
        XCTAssertTrue(try CompanionRange.validate(status: 416, contentRange: "bytes */20", length: 0, existing: 20).complete)
        for range in ["bytes 0-9/20", "bytes 10-20/20", "bytes 10-19/*", "bytes 10-19/4294967295", "bytes 10-15/20"] {
            XCTAssertThrowsError(try CompanionRange.validate(status: 206, contentRange: range, length: 10, existing: 10))
        }
        XCTAssertThrowsError(try CompanionRange.validate(status: 416, contentRange: "bytes */21", length: 0, existing: 20))
        XCTAssertThrowsError(try CompanionRange.validate(status: 200, contentRange: nil, length: Int64.max, existing: 0))
    }
}
