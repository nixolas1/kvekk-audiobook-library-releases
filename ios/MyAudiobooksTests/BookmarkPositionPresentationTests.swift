import Foundation
import SwiftData
import XCTest
@testable import MyAudiobooks

@MainActor final class BookmarkPositionPresentationTests: XCTestCase {
    private let chapters = [
        PlaybackChapter(title: "Prologue", trackIndex: 0, startSeconds: 0, endSeconds: 30),
        PlaybackChapter(title: "The journey", trackIndex: 0, startSeconds: 30, endSeconds: 90),
        PlaybackChapter(title: "Another file", trackIndex: 1, startSeconds: 0, endSeconds: 60)]
    func testOutOfRangeStoredIndicesRemainDisplayable() {
        let current = PlaybackLocation(trackIndex: 0, positionSeconds: 0)
        for index in [Int.min, Int.max] {
            let location = PlaybackLocation(trackIndex: index, positionSeconds: 45)
            XCTAssertEqual(BookmarkPositionPresentation.label(location: location, chapters: chapters), "Unknown file, 0:45")
            XCTAssertEqual(PlaybackHistoryPresentation.returnLabel(target: location, current: current), "Unknown file")
        }
    }
    func testNewBookmarkTitleUsesTheSameClockAsItsPosition() {
        let boundary = PlaybackLocation(trackIndex: 0, positionSeconds: 30)
        let inside = PlaybackLocation(trackIndex: 0, positionSeconds: 45)
        XCTAssertEqual(BookmarkPositionPresentation.defaultTitle(location: boundary, chapters: chapters), "Bookmark at 0:00")
        XCTAssertEqual(BookmarkPositionPresentation.defaultTitle(location: inside, chapters: chapters), "Bookmark at 0:15")
        XCTAssertEqual(BookmarkPositionPresentation.defaultTitle(location: inside, chapters: []), "Bookmark at 0:45")
    }
    func testKnownChapterUsesRelativePositionAndBoundaryChoosesNewChapter() {
        XCTAssertEqual(BookmarkPositionPresentation.label(location: .init(trackIndex: 0, positionSeconds: 45), chapters: chapters), "The journey, 0:15")
        XCTAssertEqual(BookmarkPositionPresentation.label(location: .init(trackIndex: 0, positionSeconds: 30), chapters: chapters), "The journey, 0:00")
        XCTAssertEqual(BookmarkPositionPresentation.label(location: .init(trackIndex: 1, positionSeconds: 15), chapters: chapters), "Another file, 0:15")
    }
    func testMissingWrongTrackOrOutOfRangeChapterKeepsFilePosition() {
        let location = PlaybackLocation(trackIndex: 2, positionSeconds: 45)
        XCTAssertEqual(BookmarkPositionPresentation.label(location: location, chapters: chapters), "File 3, 0:45")
        XCTAssertEqual(BookmarkPositionPresentation.label(location: .init(trackIndex: 0, positionSeconds: 100), chapters: chapters), "File 1, 1:40")
        XCTAssertEqual(BookmarkPositionPresentation.label(location: .init(trackIndex: 0, positionSeconds: 45), chapters: []), "File 1, 0:45")
    }
    func testBlankNameRetainsExistingTimestampDefaultAndNoteWithoutChangingProgress() throws {
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let container = try ModelContainer(for: schema, migrationPlan: LibraryMigrationPlan.self,
            configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        let root = URL.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let store = try LibraryStore(container: container, audioRoot: root)
        let book = LibraryBook(title: "Book", author: "Writer", tracks: [AudioTrack(filename: "keep.m4b", title: "Keep", duration: 90)])
        store.context.insert(book); try store.context.save(); try store.reload()
        store.checkpoint(bookID: book.id, trackIndex: 0, position: 42)
        let mark = try store.addBookmark(bookID: book.id, trackIndex: 0, positionSeconds: 17, note: "Original note", title: "  ")
        XCTAssertEqual(mark.title, "0:17")
        try store.updateBookmark(id: mark.id, title: "Renamed", note: "Updated note")
        XCTAssertEqual(book.positionSeconds, 42)
        XCTAssertEqual(store.bookmarks(for: book.id).first?.positionSeconds, 17)
        XCTAssertEqual(store.bookmarks(for: book.id).first?.note, "Updated note")
    }
}
