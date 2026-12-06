import Foundation
import XCTest
@testable import MyAudiobooks

final class LibbyProtocolTests: XCTestCase {
    func testLoansRemainCardScopedAndExcludeEbooksAndRepeatedSameLoan() throws {
        let row: [String: Any] = ["id": "123", "cardId": "card_A", "title": "Original", "firstCreatorName": "Author", "type": ["id": "audiobook"]]
        var second = row; second["cardId"] = "card_B"
        var ebook = row; ebook["type"] = "ebook"
        let loans = try LibbyProtocol.loans(["loans": [row, row, second, ebook], "cards": [["cardId": "card_A", "advantageKey": "deichman", "library": ["name": "Library", "websiteId": "7"]]]])
        XCTAssertEqual(loans.map(\.id), ["card_A:123", "card_B:123"])
        XCTAssertEqual(loans[0].libraryKey, "deichman"); XCTAssertEqual(loans[0].websiteID, "7")
    }
    func testPartsOrderAndChapterOffsetsUseManifestNotFilename() throws {
        let web = URL(string: "https://a.listen.libbyapp.com/book/")!
        func part(_ position: Int, _ path: String, _ seconds: Double) -> [String: Any] {
            ["-odread-spine-position": position, "path": path, "-odread-original-path": path, "audio-duration": seconds, "-odread-file-bytes": 100]
        }
        let root: [String: Any] = ["spine": [part(1, "part02.mp3", 20), part(0, "part01.mp3", 10)],
            "-odread-cmpt-params": ["sig=first", "sig=second"], "nav": ["toc": [["title": "One", "path": "part01.mp3#2"], ["title": "Two", "path": "part02.mp3#3"]]]]
        let plan = try LibbyProtocol.audio(root, web: web)
        XCTAssertEqual(plan.parts.map(\.durationSeconds), [10, 20])
        XCTAssertEqual(plan.parts.map { $0.url.query }, ["sig=first", "sig=second"])
        XCTAssertEqual(plan.chapters.map(\.startSeconds), [2, 13])
        XCTAssertEqual(plan.chapters.map(\.durationSeconds), [11, 17])
    }
    func testStagingRevisionIgnoresSignedQueriesButChangesWithOrderDurationOrRepresentation() {
        func part(_ path: String, _ query: String, _ seconds: Double = 10) -> LibbyAudioPart {
            LibbyAudioPart(url: URL(string: "https://123.listen.libbyapp.com/" + path + "?" + query)!, expectedBytes: 1000, durationSeconds: seconds)
        }
        let first = LibbyAudioPlan(parts: [part("a", "signature=old"), part("b", "signature=old")], chapters: [])
        let renewed = LibbyAudioPlan(parts: [part("a", "signature=new"), part("b", "signature=new")], chapters: [])
        XCTAssertEqual(first.revision, renewed.revision)
        XCTAssertNotEqual(first.revision, LibbyAudioPlan(parts: Array(renewed.parts.reversed()), chapters: []).revision)
        XCTAssertNotEqual(first.revision, LibbyAudioPlan(parts: [part("a", "signature=new", 11), part("b", "signature=new")], chapters: []).revision)
        XCTAssertNotEqual(first.revision, LibbyAudioPlan(parts: [part("replacement", "signature=new"), part("b", "signature=new")], chapters: []).revision)
    }
    func testMediaHostAndMalformedDurationFailClosed() {
        let web = URL(string: "https://a.listen.libbyapp.com/book/")!
        for path in ["https://evil.example/part.mp3", "http://a.listen.libbyapp.com/part.mp3", "https://a.listen.libbyapp.com.evil.example/a"] {
            XCTAssertThrowsError(try LibbyProtocol.audio(["spine": [["-odread-spine-position": 0, "path": path, "-odread-original-path": "p", "audio-duration": 10.0]]], web: web))
        }
        XCTAssertFalse(LibbyProtocol.trustedPlayer(URL(string: "https://libbyapp.com.evil.example/")!))
        XCTAssertThrowsError(try LibbyProtocol.audio(["spine": [["-odread-spine-position": 0, "path": "p", "-odread-original-path": "p", "audio-duration": Double.infinity]]], web: web))
    }
}
