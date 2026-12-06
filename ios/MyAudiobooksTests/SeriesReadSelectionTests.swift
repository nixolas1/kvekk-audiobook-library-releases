import Foundation
import SwiftData
import XCTest
@testable import MyAudiobooks

@MainActor final class SeriesReadSelectionTests: XCTestCase {
    private func book(_ id: String, volume: Int, author: String = "Writer", series: String = "Saga") -> SourceBook {
        SourceBook(sourceID: "fixture", bookID: id, title: "Volume \(volume)", author: author, summary: "Metadata", coverURL: nil,
            series: "\(series) #\(volume)", narrator: "Recording narrator", releaseDate: nil, durationSeconds: 100, sizeBytes: 200, price: nil, availability: nil, tags: [])
    }
    func testAllKnownBooksSelectedOrderedAndDeduplicatedWithoutOtherSeriesOrAuthors() {
        let seed = book("2", volume: 2)
        var draft = SeriesReadSelection()
        draft.merge([seed, book("1", volume: 1), seed, book("3", volume: 3, author: "Other"), book("4", volume: 4, series: "Other")], seed: seed)
        XCTAssertEqual(draft.books.map(\.bookID), ["1", "2"])
        XCTAssertEqual(draft.selectedBooks.count, 2)
    }
    func testLateResultsSelectNewBooksWithoutReselectingUncheckedBooks() {
        let seed = book("1", volume: 1)
        var draft = SeriesReadSelection(); draft.merge([seed], seed: seed); draft.toggle(seed.workKey)
        draft.merge([seed, book("2", volume: 2)], seed: seed)
        XCTAssertEqual(draft.selectedBooks.map(\.bookID), ["2"])
        draft.selectAll(false); XCTAssertTrue(draft.selectedBooks.isEmpty)
        draft.selectAll(true); XCTAssertEqual(draft.selectedBooks.count, 2)
    }
    func testSelectedOnlySavePreservesExistingAudioProgressAndUncheckedCompletion() throws {
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let container = try ModelContainer(for: schema, migrationPlan: LibraryMigrationPlan.self,
            configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        let root = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let store = try LibraryStore(container: container, audioRoot: root)
        let first = book("1", volume: 1), second = book("2", volume: 2), third = book("3", volume: 3)
        let local = try store.saveCatalogBook(sourceID: first.sourceID, sourceBookID: first.bookID, title: first.title, author: first.author,
            summary: "Keep", coverURL: nil, series: first.series, narrator: "Original", releaseDate: nil, durationSeconds: 90, sizeBytes: 12)
        local.tracks = [AudioTrack(filename: "keep.m4b", title: "Audio", duration: 90)]
        local.positionSeconds = 23
        try store.context.save()
        let portable = local.portableData, tracks = local.tracksData
        var draft = SeriesReadSelection(); draft.merge([first, second, third], seed: first)
        draft.toggle(third.workKey)
        // A discarded draft has no side effects.
        XCTAssertFalse(local.finished); XCTAssertEqual(store.books.count, 1)
        try store.markSeriesBooksRead(draft.selectedBooks)
        XCTAssertTrue(local.finished); XCTAssertEqual(local.positionSeconds, 23)
        XCTAssertEqual(local.portableData, portable); XCTAssertEqual(local.tracksData, tracks)
        XCTAssertEqual(store.books.count, 2)
        let added = try XCTUnwrap(store.books.first { $0.sourceBookID == "2" })
        XCTAssertTrue(added.finished); XCTAssertTrue(added.tracks.isEmpty); XCTAssertEqual(added.narrator, second.narrator)
        XCTAssertEqual(DiscoveryProjection.nextSeries(candidates: draft.books, saved: store.books).map(\.bookID), ["3"])
        var uncheckedFinished = SeriesReadSelection()
        uncheckedFinished.merge([first, second], seed: first)
        uncheckedFinished.toggle(first.workKey)
        try store.markSeriesBooksRead(uncheckedFinished.selectedBooks)
        // A new context proves the completion and source facts were persisted.
        let reopened = try LibraryStore(container: container, audioRoot: root)
        let retained = try XCTUnwrap(reopened.books.first { $0.sourceBookID == "1" })
        XCTAssertTrue(retained.finished, "Unchecking a previously finished book must not mark it unread")
        XCTAssertEqual(retained.positionSeconds, 23); XCTAssertEqual(retained.tracksData, tracks)
        XCTAssertEqual(retained.portableData, portable); XCTAssertEqual(retained.narrator, "Original")
        let reloadedAdded = try XCTUnwrap(reopened.books.first { $0.sourceBookID == "2" })
        XCTAssertTrue(reloadedAdded.finished); XCTAssertTrue(reloadedAdded.tracks.isEmpty)
        XCTAssertEqual(reloadedAdded.narrator, second.narrator)
        XCTAssertEqual(reloadedAdded.recordingDurationSeconds, second.durationSeconds)
        XCTAssertEqual(reloadedAdded.recordingSizeBytes, second.sizeBytes)
        XCTAssertEqual(reloadedAdded.sourceID, second.sourceID)
        XCTAssertEqual(reloadedAdded.series, second.series)
    }
    func testSameTitleInDistinctSeriesDoesNotFinishUnrelatedSavedBook() throws {
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let container = try ModelContainer(for: schema, configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        let root = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let store = try LibraryStore(container: container, audioRoot: root)
        let unrelated = book("other", volume: 1, series: "Other saga")
        let saved = try store.saveCatalogBook(sourceID: unrelated.sourceID, sourceBookID: unrelated.bookID, title: unrelated.title, author: unrelated.author,
            summary: "Original", coverURL: nil, series: unrelated.series, narrator: nil, releaseDate: nil, durationSeconds: 0, sizeBytes: 0)
        try store.markSeriesBooksRead([book("selected", volume: 1)])
        XCTAssertFalse(saved.finished)
        XCTAssertEqual(store.books.count, 2)
        XCTAssertTrue(try XCTUnwrap(store.books.first { $0.sourceBookID == "selected" }).finished)
    }
    func testInvalidLaterSelectionDoesNotPartiallySave() throws {
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let container = try ModelContainer(for: schema, configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        let root = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let store = try LibraryStore(container: container, audioRoot: root)
        XCTAssertThrowsError(try store.markSeriesBooksRead([book("1", volume: 1), book("", volume: 2)]))
        XCTAssertTrue(store.books.isEmpty)
    }
}
