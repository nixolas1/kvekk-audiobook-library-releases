import Foundation
import SwiftData
import XCTest
@testable import MyAudiobooks

@MainActor final class PublicShelfStoreTests: XCTestCase {
    private func makeStore() throws -> (LibraryStore, URL) {
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let container = try ModelContainer(for: schema, migrationPlan: LibraryMigrationPlan.self,
            configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        let root = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        return (try LibraryStore(container: container, audioRoot: root), root)
    }
    func testNewReadShelfIsFinishedAndDuplicateSourceOrWorkIsSkipped() throws {
        let (store, root) = try makeStore(); defer { try? FileManager.default.removeItem(at: root) }
        let result = try store.importPublicShelf(items: [
            PublicShelfImportItem(sourceID: "goodreads", sourceBookID: "1", title: "A Book", author: "An Author", summary: "Metadata", shelves: ["READ"]),
            PublicShelfImportItem(sourceID: "goodreads", sourceBookID: "1", title: "Different title", author: "Other"),
            PublicShelfImportItem(sourceID: "other", sourceBookID: "2", title: "A Book", author: "An Author")])
        XCTAssertEqual(result, PublicShelfImportResult(added: 1, alreadyPresent: 2))
        let book = try XCTUnwrap(store.books.first)
        XCTAssertTrue(book.finished); XCTAssertEqual(book.summary, "Metadata"); XCTAssertTrue(book.tracks.isEmpty)
    }
    func testExistingRecordingIsNotEnrichedOrMarkedFinished() throws {
        let (store, root) = try makeStore(); defer { try? FileManager.default.removeItem(at: root) }
        let existing = try store.saveCatalogBook(sourceID: "other", sourceBookID: "original", title: "A Book", author: "An Author", summary: "", coverURL: nil, series: nil, narrator: nil, releaseDate: nil, durationSeconds: 90, sizeBytes: 0)
        existing.tracks = [AudioTrack(filename: "existing.m4b", title: "Existing", duration: 90)]
        store.checkpoint(bookID: existing.id, trackIndex: 0, position: 18)
        let tracks = existing.tracksData, portable = existing.portableData
        let result = try store.importPublicShelf(items: [PublicShelfImportItem(sourceID: "goodreads", sourceBookID: "new", title: "A Book", author: "An Author", summary: "Must not replace", coverURL: "https://example.org/cover.jpg", shelves: ["read"])])
        XCTAssertEqual(result, PublicShelfImportResult(added: 0, alreadyPresent: 1))
        XCTAssertEqual(existing.tracksData, tracks); XCTAssertEqual(existing.portableData, portable)
        XCTAssertEqual(existing.positionSeconds, 18); XCTAssertFalse(existing.finished)
    }
    func testInvalidLaterEntryCannotPartiallyImportEarlierEntry() throws {
        let (store, root) = try makeStore(); defer { try? FileManager.default.removeItem(at: root) }
        XCTAssertThrowsError(try store.importPublicShelf(items: [
            PublicShelfImportItem(sourceID: "goodreads", sourceBookID: "1", title: "Valid", author: "Author"),
            PublicShelfImportItem(sourceID: "goodreads", sourceBookID: "", title: "Invalid", author: "Author")]))
        try store.reload(); XCTAssertTrue(store.books.isEmpty)
    }
}
