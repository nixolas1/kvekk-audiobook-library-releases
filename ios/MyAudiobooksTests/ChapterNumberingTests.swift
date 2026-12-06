import XCTest
@testable import MyAudiobooks

final class ChapterNumberingTests: XCTestCase {
    func testOriginalTitlesRemainAtZeroAndIntroCountIsBounded() {
        XCTAssertEqual(ChapterNumbering().title(original: "Prologue", index: 0, count: 4), "Prologue")
        XCTAssertEqual(ChapterNumbering(introCount: 99).bounded(count: 3).introCount, 2)
        XCTAssertEqual(ChapterNumbering(introCount: -2).bounded(count: 3).introCount, 0)
        XCTAssertEqual(ChapterNumbering(introCount: 4).bounded(count: 0).introCount, 0)
    }
    func testIntroDisplayDoesNotChangeRawChapterIdentityOrBoundaries() {
        let raw = PlaybackChapter(title: "Original", trackIndex: 2, startSeconds: 15, endSeconds: 30)
        let numbering = ChapterNumbering(introCount: 2)
        XCTAssertEqual(numbering.title(original: raw.title, index: 0, count: 5), "Intro 1")
        XCTAssertEqual(numbering.title(original: raw.title, index: 2, count: 5), "Chapter 1")
        XCTAssertEqual(numbering.gutter(index: 0, count: 5), "—")
        XCTAssertEqual(numbering.gutter(index: 2, count: 5), "1")
        XCTAssertEqual(raw.title, "Original")
        XCTAssertEqual(raw.id, "2:15.0")
        XCTAssertEqual(raw.durationSeconds, 15)
    }
}
