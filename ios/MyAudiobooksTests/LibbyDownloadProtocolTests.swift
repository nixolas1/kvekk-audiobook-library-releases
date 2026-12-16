import Foundation
import XCTest
@testable import MyAudiobooks

private actor LibbyMetadataFixture {
    private var requests: [URL] = []
    func urls() -> [URL] { requests }
    func load(_ url: URL) throws -> (Data, [HTTPCookie]) {
        requests.append(url)
        let root: Any
        switch url.path {
        case "/roster":
            root = [["entries": [["url": "https://123.listen.libbyshelf.com/part-1?ticket=test", "bytes": 1234]]]]
        case "/openbook":
            root = ["spine": [
                ["-odread-spine-position": 1, "-odread-original-path": "second", "audio-duration": 20.0, "path": "/part-2"],
                ["-odread-spine-position": 0, "-odread-original-path": "first", "audio-duration": 10.0, "path": "/part-1"]
            ], "-odread-cmpt-params": ["part=a", "part=b"], "nav": ["toc": [
                ["path": "first#0", "title": "A &amp; B &#8212; &lt;day&gt;"],
                ["path": "second#0", "title": "&amp;amp; <literal> &unknown;"]
            ]]]
        default: throw LibbyError.unsafeURL
        }
        return (try JSONSerialization.data(withJSONObject: root), [])
    }
}

final class LibbyDownloadProtocolTests: XCTestCase {
    private let web = URL(string: "https://123.listen.libbyshelf.com/book/")!
    private let edition = "abcdefab-1234-4321-9876-987654321abc"
    private func part(_ index: Int, path: String) -> [String: Any] {
        ["-odread-spine-position": index, "-odread-original-path": "part-\(index).mp3", "path": path, "audio-duration": 10.0]
    }
    private func loan() -> LibbyLoan {
        LibbyLoan(titleID: "123", cardID: "cardA", title: "The Day", author: "Fixture", coverURL: nil,
                  libraryKey: "central", websiteID: "112", dueAt: nil, libraryName: "Central", reserveID: edition,
                  accountID: "fixture", libraryKeys: ["central", "central-alias"])
    }

    func testNativeRosterThenOpenbookCarriesOnlyPlayerPassportAndPreservesSpineAndEntities() async throws {
        let fixture = LibbyMetadataFixture()
        let resolver = LibbyPlayerResolver { url in try await fixture.load(url) }
        let authorization = LibbyPlaybackAuthorization(web: web, message: "ticket=sample%2Fabc",
            openBook: URL(string: "https://123.listen.libbyshelf.com/openbook"),
            rosters: URL(string: "https://123.listen.libbyshelf.com/roster"))
        let player = try await resolver.resolve(authorization)
        let requests = await fixture.urls()
        XCTAssertEqual(requests.map(\.path), ["/roster", "/openbook"])
        XCTAssertEqual(requests.first?.query, "ticket=sample%2Fabc")
        XCTAssertNil(requests.last?.query)
        XCTAssertEqual(player.plan.parts.map(\.expectedBytes), [1234, nil])
        XCTAssertEqual(player.plan.parts.map(\.url.path), ["/part-1", "/part-2"])
        XCTAssertEqual(player.plan.parts.map(\.url.query), ["part=a", "part=b"])
        XCTAssertEqual(player.plan.chapters.map(\.startSeconds), [0, 10])
        XCTAssertEqual(player.plan.chapters.map(\.title), ["A & B — <day>", "&amp; <literal> &unknown;"])
    }

    func testMalformedManifestAndUnexpectedOriginsFailClosed() throws {
        for raw in ["https://123.listen.libbyapp.com.fake.example/", "http://123.listen.libbyapp.com/",
                    "https://user@123.listen.libbyapp.com/", "https://123.listen.libbyapp.com:8443/",
                    "https://sentry.libbyapp.com/", "https://libbyapp.com/"] {
            XCTAssertFalse(LibbyDownloadOrigin.player(try XCTUnwrap(URL(string: raw))))
        }
        XCTAssertThrowsError(try LibbyDownloadOrigin.queryURL(web, message: "abc#bad"))
        XCTAssertThrowsError(try LibbyDownloadOrigin.queryURL(web, message: "invalid%zz"))
        XCTAssertThrowsError(try LibbyDownloadManifest.audio(["spine": [part(0, path: "/a"), part(2, path: "/b")]], web: web))
        XCTAssertThrowsError(try LibbyDownloadManifest.audio(["spine": [part(0, path: "/a?x=1"), part(1, path: "/a?x=2")]], web: web))
        XCTAssertThrowsError(try LibbyDownloadManifest.audio(["spine": [part(0, path: "/a")],
            "-odread-cmpt-params": ["#bad"]], web: web))
        XCTAssertThrowsError(try LibbyDownloadManifest.audio(["spine": [part(0, path: "https://evil.example/f.mp3")]], web: web))
        XCTAssertThrowsError(try LibbyPartBatch.expectedBytes([LibbyAudioPart(url: web, expectedBytes: .max, durationSeconds: 2)]))
    }

    func testWebRequiresCurrentOwnerCardLibraryEditionReaderAndParent() throws {
        let expected = loan()
        let proof = ["state": "ready", "cardID": "cardA", "titleID": "123", "libraryKey": "central-alias",
                     "websiteID": "112", "origin": "https://123.listen.libbyshelf.com"]
        let origin = try LibbyBrowserProof.parent(proof, loan: expected)
        for field in ["cardID", "titleID", "libraryKey", "websiteID", "origin", "state"] {
            var wrong = proof
            wrong[field] = "other"
            XCTAssertThrowsError(try LibbyBrowserProof.parent(wrong, loan: expected))
        }
        let snapshot: [String: Any] = ["page": web.absoluteString, "title": " The   Day ", "reserveID": edition.uppercased(),
                                       "book": ["spine": [part(0, path: "/a")]]]
        let (_, plan) = try LibbyBrowserProof.reader(snapshot, loan: expected, origin: origin)
        XCTAssertEqual(plan.parts.count, 1)
        for field in ["page", "title", "reserveID", "titleID", "loanKey"] {
            var wrong = snapshot
            wrong[field] = "mismatch"
            XCTAssertThrowsError(try LibbyBrowserProof.reader(wrong, loan: expected, origin: origin))
        }
        var other = expected
        other.accountID = "another account"
        XCTAssertThrowsError(try LibbyDownloadLoan.confirm(expected, in: [other]))
        XCTAssertThrowsError(try LibbyDownloadLoan.confirm(expected, in: [expected, expected]))
        XCTAssertThrowsError(try LibbyDownloadLoan.confirm(expected, in: []))
        XCTAssertNoThrow(try LibbyDownloadLoan.confirm(expected, in: [expected]))
    }

    func testSignedMediaCandidatesArePerPartAndNeverReused() throws {
        let part = LibbyAudioPart(url: web.appending(path: "01.mp3"), expectedBytes: nil, durationSeconds: 10)
        let direct = "https://123.listen.libbyshelf.com/book/01.mp3?ticket=renewed"
        let cdn = "https://bank.cdn.overdrive.com/media/01.mp3?ticket=test"
        let observed = [direct, cdn, direct, "https://bank.cdn.overdrive.com/media/02.mp3",
                        "https://evil.example/media/01.mp3", "https://123.listen.libbyshelf.com/book/02.mp3"]
        let candidates = LibbyBrowserProof.candidates(observed, for: part, web: web, claimed: [])
        XCTAssertEqual(candidates.map(\.absoluteString), [direct, cdn, part.url.absoluteString])
        XCTAssertTrue(LibbyBrowserProof.candidates(observed, for: part, web: web,
            claimed: [part.url.path, "/media/01.mp3"]).isEmpty)
    }

    func testStrongWeakAndMissingValidatorsAllowOnlyCompleteAudio() throws {
        func response(_ code: Int, _ headers: [String: String] = [:]) throws -> HTTPURLResponse {
            let fields = ["Content-Type": "audio/mpeg", "Content-Length": "12"].merging(headers) { _, new in new }
            return try XCTUnwrap(HTTPURLResponse(url: web, statusCode: code, httpVersion: "HTTP/1.1", headerFields: fields))
        }
        let weak = try response(206, ["Content-Range": "bytes 0-11/12", "ETag": "W/\"one\""])
        let probe = try LibbyMediaPolicy.representation(weak, probe: true)
        XCTAssertEqual(probe.bytes, 12)
        XCTAssertNoThrow(try LibbyMediaPolicy.representation(weak, probe: false, actual: 12, expected: 12, validator: "\"one\""))
        XCTAssertNoThrow(try LibbyMediaPolicy.representation(response(200), probe: false, actual: 12, validator: probe.validator))
        XCTAssertThrowsError(try LibbyMediaPolicy.representation(weak, probe: false, actual: 12, validator: "\"other\""))
        XCTAssertThrowsError(try LibbyMediaPolicy.representation(weak, probe: false, actual: 11))
        XCTAssertThrowsError(try LibbyMediaPolicy.representation(response(206, ["Content-Range": "bytes 1-12/13"]), probe: false, actual: 12))
        XCTAssertThrowsError(try LibbyMediaPolicy.representation(response(200, ["Content-Type": "text/html"]), probe: false, actual: 12))
        XCTAssertThrowsError(try LibbyMediaPolicy.representation(response(200, ["Content-Range": "bytes 0-11/24"]), probe: false, actual: 12))
        XCTAssertFalse(LibbyMediaPolicy.retryable(LibbyError.denied))
        XCTAssertTrue(LibbyMediaPolicy.retryable(URLError(.timedOut)))
    }

    func testCookiesAreRecomputedForEachRedirectAndNeverSentOutsideMediaHosts() throws {
        let cookie = try XCTUnwrap(HTTPCookie(properties: [.name: "test", .value: "sample", .path: "/book",
            .domain: "123.listen.libbyshelf.com", .secure: "TRUE"]))
        let original = try LibbyMediaPolicy.request(url: web.appending(path: "1.mp3"), web: web, cookies: [cookie], probe: false)
        XCTAssertNotNil(original.value(forHTTPHeaderField: "Cookie"))
        for url in ["https://123.listen.libbyshelf.com/bookcase/file", "https://a.cdn.overdrive.com/book/file"] {
            let request = try LibbyMediaPolicy.request(url: XCTUnwrap(URL(string: url)), web: web, cookies: [cookie], probe: true)
            XCTAssertNil(request.value(forHTTPHeaderField: "Cookie"))
            XCTAssertNil(request.value(forHTTPHeaderField: "Authorization"))
            XCTAssertEqual(request.value(forHTTPHeaderField: "Range"), "bytes=0-1023")
        }
        XCTAssertThrowsError(try LibbyMediaPolicy.request(url: XCTUnwrap(URL(string: "https://a.cdn.overdrive.com.evil.example/file")),
            web: web, cookies: [cookie], probe: false))
    }

    func testProgressRejectsLateAttemptsAndCountsReusedPartsOnlyOnce() {
        var progress = LibbyTransferProgress()
        func update(_ attempt: Int, _ bytes: Int64, done: Bool = false) -> LibbyPartProgress {
            .init(index: 0, attempt: attempt, bytes: bytes, complete: done, reused: false)
        }
        XCTAssertTrue(progress.apply(update(1, 900)))
        XCTAssertTrue(progress.apply(update(2, 0)))
        XCTAssertFalse(progress.apply(update(1, 1_200)))
        XCTAssertTrue(progress.apply(update(2, 1_100, done: true)))
        XCTAssertFalse(progress.apply(update(2, 1_300, done: true)))
        XCTAssertTrue(progress.apply(.init(index: 1, attempt: 0, bytes: 500, complete: true, reused: true)))
        XCTAssertEqual(progress.bytes, 1_600)
        XCTAssertEqual(progress.completed, 2)
    }
}
