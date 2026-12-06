import Foundation
import SwiftData
import XCTest
@testable import MyAudiobooks

@MainActor final class DiscoveryCompletionTests: XCTestCase {
    private func book(_ id: String, source: String = "catalog", title: String = "Volume One", author: String = "Writer", number: Int = 1) -> SourceBook {
        SourceBook(sourceID: source, bookID: id, title: title, author: author, summary: "Catalog description", coverURL: nil,
                   series: "Saga #\(number)", narrator: "Different narrator", releaseDate: nil, durationSeconds: 500, sizeBytes: 999, price: nil, availability: nil, tags: [])
    }
    private func fixture() throws -> LibraryStore {
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let container = try ModelContainer(for: schema, migrationPlan: LibraryMigrationPlan.self,
            configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        let root = URL.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        addTeardownBlock { try? FileManager.default.removeItem(at: root) }
        return try LibraryStore(container: container, audioRoot: root)
    }
    func testFinishedActionPreservesRecordingFactsAudioProgressAndBookmarksAcrossSourceAlias() throws {
        let store = try fixture()
        let local = try store.saveCatalogBook(sourceID: "local", sourceBookID: "owned", title: "Volume One", author: "Writer", summary: "Keep local",
                                             coverURL: nil, series: "Saga #1", narrator: "Keep narrator", releaseDate: nil, durationSeconds: 90, sizeBytes: 123)
        local.tracks = [AudioTrack(filename: "original.m4b", title: "Recording", duration: 90)]
        store.checkpoint(bookID: local.id, trackIndex: 0, position: 23)
        try store.addBookmark(bookID: local.id, trackIndex: 0, positionSeconds: 17, note: "Keep note", title: "Keep name")
        let tracks = local.tracksData
        let alias = book("other", source: "other-source", title: "Volume One (Unabridged)")
        try store.markSeriesBooksRead([alias])
        XCTAssertEqual(store.books.count, 1)
        XCTAssertTrue(local.finished)
        XCTAssertEqual(local.positionSeconds, 23)
        XCTAssertEqual(local.tracksData, tracks)
        XCTAssertEqual(local.narrator, "Keep narrator")
        XCTAssertEqual(local.recordingDurationSeconds, 90)
        XCTAssertEqual(local.recordingSizeBytes, 123)
        XCTAssertEqual(store.bookmarks(for: local.id).first?.note, "Keep note")
        XCTAssertTrue(DiscoveryProjection.recommendations([alias, book("third", source: "third")], excluding: DiscoveryProjection.finishedWorkKeys(store)).isEmpty)
        XCTAssertEqual(DiscoveryProjection.recommendations([book("other-author", author: "Another Writer")], excluding: DiscoveryProjection.finishedWorkKeys(store)).count, 1)
    }
    func testUnknownFinishedWorkCreatesMetadataOnlyAndStaleRenderCannotReinsertIt() throws {
        let store = try fixture()
        let first = book("one"), second = book("two", title: "Volume Two", number: 2)
        let staleResults = [first, second]
        try store.markSeriesBooksRead([first])
        let saved = try XCTUnwrap(store.books.first)
        XCTAssertTrue(saved.finished)
        XCTAssertTrue(saved.tracks.isEmpty)
        XCTAssertNil(saved.audioDirectory)
        XCTAssertEqual(DiscoveryProjection.recommendations(staleResults, excluding: DiscoveryProjection.finishedWorkKeys(store)).map(\.bookID), ["two"])
        let snapshot = store.books.map { DiscoverySavedSnapshot(id: $0.id, book: $0.sourceSeed, finished: $0.finished) }
        let merged = try MergedDiscoverProjection.make(candidates: staleResults, additional: [], saved: snapshot, seeds: [], taste: [], follows: [], hidden: [], metadataOnly: [], authors: ["Writer"])
        XCTAssertFalse(merged.visible.contains { $0.workKey == first.workKey })
        let feed = try DiscoverFeedProjection.make(candidates: staleResults, saved: snapshot, feedback: [], authors: ["Writer"], followedAuthors: [], followedSeries: [], hidden: [], metadataOnly: [])
        XCTAssertFalse((feed.next + feed.releases + feed.related).contains { $0.workKey == first.workKey })
        XCTAssertEqual(merged.next.map(\.bookID), ["two"])
    }
    func testInvalidFinishedActionDoesNotHideOrSaveRecommendation() throws {
        let store = try fixture()
        let invalid = book("")
        XCTAssertThrowsError(try store.markSeriesBooksRead([invalid]))
        XCTAssertTrue(store.books.isEmpty)
        XCTAssertEqual(DiscoveryProjection.recommendations([invalid], excluding: DiscoveryProjection.finishedWorkKeys(store)), [invalid])
    }
    func testSeriesSelectionOnlyFinishesCheckedCanonicalWorks() throws {
        let store = try fixture()
        let first = book("one"), second = book("two", title: "Volume Two", number: 2)
        var draft = SeriesReadSelection()
        draft.merge([first, second, book("stranger", author: "Another Writer")], seed: first)
        draft.toggle(second.workKey)
        XCTAssertTrue(store.books.isEmpty, "Selection and cancellation do not mutate the library")
        try store.markSeriesBooksRead(draft.selectedBooks)
        XCTAssertEqual(store.books.count, 1)
        XCTAssertEqual(DiscoveryProjection.recommendations(draft.books, excluding: DiscoveryProjection.finishedWorkKeys(store)).map(\.bookID), ["two"])
    }
}
