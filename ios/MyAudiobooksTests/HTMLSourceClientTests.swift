import Foundation
import XCTest
@testable import MyAudiobooks

private actor HTMLFixturePages: HTMLSourcePageProvider {
    let search: Data, detail: Data
    var foreign = false, held = false
    var finalOverride: URL?
    var waiting: CheckedContinuation<Void, Never>?
    let onRequest: @Sendable () -> Void
    private(set) var requests: [URL] = []
    init(search: Data, detail: Data, onRequest: @escaping @Sendable () -> Void = {}) { self.search = search; self.detail = detail; self.onRequest = onRequest }
    func configure(foreign: Bool = false, held: Bool = false) { self.foreign = foreign; self.held = held }
    func setFinalURL(_ url: URL) { finalOverride = url }
    func release() { held = false; waiting?.resume(); waiting = nil }
    var requestCount: Int { requests.count }
    func page(_ url: URL, package: SourcePackage) async throws -> HTMLSourcePage {
        requests.append(url); onRequest()
        if held { await withCheckedContinuation { waiting = $0 } }
        return HTMLSourcePage(finalURL: finalOverride ?? (foreign ? URL(string: "https://foreign.example.org/")! : url), status: 200,
                              body: url.path.hasPrefix("/abss/") ? detail : search)
    }
}

final class HTMLSourceClientTests: XCTestCase {
    private func resource(_ name: String, _ ext: String) throws -> Data {
        let bundle = Bundle(for: Self.self)
        return try Data(contentsOf: XCTUnwrap(bundle.url(forResource: name, withExtension: ext, subdirectory: "HTMLSources") ?? bundle.url(forResource: name, withExtension: ext)))
    }
    private func package() throws -> SourcePackage { try SourcePackage(data: resource("audiobookbay-html.source", "json")) }
    private func provider() throws -> HTMLFixturePages { try HTMLFixturePages(search: resource("abb-public-search", "html"), detail: resource("abb-public-detail", "html")) }
    func testHTMLClientSearchDetailsAndResolveUseInjectedSessionProvider() async throws {
        let pages = try provider(), package = try package(), client = SourceClient(htmlPages: pages)
        let books = try await client.search("Synthetic Book", package: package)
        let book = try XCTUnwrap(books.first)
        let detail = try await client.details(book, package: package)
        XCTAssertEqual(detail, book, "Detail display must preserve search-mapped recording facts")
        guard case .torrent(let torrent) = try await client.resolve(book, package: package) else { return XCTFail("Not a torrent") }
        XCTAssertEqual(torrent.infoHash, "0123456789abcdef0123456789abcdef01234567")
        let requests = await pages.requests
        XCTAssertEqual(requests.count, 3)
        XCTAssertEqual(requests[1].absoluteString, "https://audiobookbay.lu/abss/synthetic-book/")
    }
    func testForeignFinalURLRejectedEvenByInjectedProvider() async throws {
        let pages = try provider(); await pages.configure(foreign: true)
        do { _ = try await SourceClient(htmlPages: pages).search("test", package: package()); XCTFail("Foreign origin accepted") }
        catch let error as SourceError { guard case .invalid = error else { return XCTFail("Wrong policy error") } }
    }
    func testCancelledHTMLCompletionCannotPublishResults() async throws {
        let started = expectation(description: "HTML fetch entered")
        let pages = try HTMLFixturePages(search: resource("abb-public-search", "html"), detail: resource("abb-public-detail", "html"), onRequest: { started.fulfill() })
        let package = try package(); await pages.configure(held: true)
        let task = Task { try await SourceClient(htmlPages: pages).search("test", package: package) }
        await fulfillment(of: [started], timeout: 3)
        let count = await pages.requestCount
        XCTAssertEqual(count, 1)
        task.cancel(); await pages.release()
        do { _ = try await task.value; XCTFail("Cancelled result published") } catch is CancellationError { }
    }
    func testProtectedVerificationNeedsPositiveEvidenceAndRejectsLoginRedirects() throws {
        let auth = try package().raw["authentication"]
        func classify(_ html: String) throws -> HTMLSourceVerification {
            try HTMLSourceRuntime.verify(page: HTMLSourcePage(finalURL: URL(string: "https://audiobookbay.lu/member/users/")!, status: 200, body: Data(html.utf8)), configurationRaw: auth)
        }
        guard case .authenticated = try classify("<a href='/member/logout.php'>Logout</a>") else { return XCTFail("Positive rule ignored") }
        guard case .inconclusive = try classify("<h1>Welcome</h1>") else { return XCTFail("Absence of login treated as success") }
        guard case .anonymous = try classify("<form><input name='username'><input type='password'></form><a href='logout'>Logout</a>") else { return XCTFail("Login form bypassed") }
        guard case .inconclusive = try classify("<a href='/member/logout'>Log out</a><form><input type=password name=password></form>") else { return XCTFail("Ambiguous password page falsely verified") }
        guard case .anonymous = try classify("<script>window.location.href='/member/login.php';</script><a href='logout'>Logout</a>") else { return XCTFail("Script redirect bypassed") }
        guard case .anonymous = try classify("<meta http-equiv='refresh' content='0;url=/member/login.php'><a href='logout'>Logout</a>") else { return XCTFail("Meta redirect bypassed") }
        guard case .inconclusive = try classify("<div class='cf-turnstile'>Challenge</div><a href='logout'>Logout</a>") else { return XCTFail("Challenge bypassed") }
        let lateRedirect = String(repeating: "<script>var harmless=1;</script>", count: 21) + "<script>location.replace('/member/login.php')</script><a href='logout'>Logout</a>"
        guard case .anonymous = try classify(lateRedirect) else { return XCTFail("Later script login redirect bypassed") }
        let longScript = "<script>" + String(repeating: " ", count: 50_001) + "location.href='/member/login.php';</script><a href='logout'>Logout</a>"
        guard case .anonymous = try classify(longScript) else { return XCTFail("Long script login redirect bypassed") }
    }
    func testCompoundPositiveRuleUsesWholeWordsAndAllConditions() throws {
        let auth = try package().raw["authentication"]
        func classify(_ text: String) throws -> HTMLSourceVerification {
            try HTMLSourceRuntime.verify(page: HTMLSourcePage(finalURL: URL(string: "https://audiobookbay.lu/member/users/")!, status: 200, body: Data(text.utf8)), configurationRaw: auth)
        }
        guard case .authenticated = try classify("<a href='/member/profile'>Profile</a><p>Ratio 1.0 Uploaded 1GB</p>") else { return XCTFail("Compound evidence ignored") }
        guard case .inconclusive = try classify("<a href='/member/profile'>Profile</a><p>irrational uploadedly</p>") else { return XCTFail("Substring falsely matched whole words") }
    }
    func testSameHostDifferentRecordingRedirectCannotResolveOrDisplaySelectedBook() async throws {
        let pages = try provider(), package = try package(), client = SourceClient(htmlPages: pages)
        let books = try await client.search("Synthetic", package: package)
        let book = try XCTUnwrap(books.first)
        await pages.setFinalURL(URL(string: "https://audiobookbay.lu/abss/different-recording/")!)
        do { _ = try await client.resolve(book, package: package); XCTFail("Wrong recording resolved") }
        catch let error as SourceError { guard case .invalid = error else { return XCTFail("Wrong identity error") } }
        do { _ = try await client.details(book, package: package); XCTFail("Wrong detail recording accepted") }
        catch let error as SourceError { guard case .invalid = error else { return XCTFail("Wrong identity error") } }
    }

}
