import Foundation
import SwiftData
import XCTest
@testable import MyAudiobooks

@MainActor final class AudibleLibrarySyncTests: XCTestCase {
    private func fixture() throws -> (LibraryStore, ModelContainer, URL) {
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let container = try ModelContainer(for: schema, migrationPlan: LibraryMigrationPlan.self,
            configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        let root = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        return (try LibraryStore(container: container, audioRoot: root), container, root)
    }
    private func entry(_ asin: String, title: String = "Owned recording", duration: Double? = 120) -> AudibleLibrarySyncEntry {
        AudibleLibrarySyncEntry(asin: asin, title: title, author: "Remote author", summary: "Remote description",
            coverURL: "https://example.org/cover.jpg", series: "Series #2", narrator: "Narrator", durationSeconds: duration)
    }
    func testRefreshOmittingSeriesPreservesKnownSeriesAndProgress() throws {
        let (store, _, root) = try fixture(); defer { try? FileManager.default.removeItem(at: root) }
        _ = try store.mergeAudibleLibrary([entry("B000000001")], marketplace: "us")
        let book = try XCTUnwrap(store.books.first)
        store.checkpoint(bookID: book.id, trackIndex: 0, position: 17)
        for series in [nil, "  "] as [String?] {
            let missing = AudibleLibrarySyncEntry(asin: "B000000001", title: "Updated", author: "Remote author", summary: "", coverURL: nil, series: series, narrator: nil, durationSeconds: nil)
            _ = try store.mergeAudibleLibrary([missing], marketplace: "us")
            XCTAssertEqual(book.series, "Series #2")
            XCTAssertEqual(book.positionSeconds, 17)
            XCTAssertEqual(store.books.count, 1)
        }
    }
    func testSameASINInDifferentMarketDoesNotRetargetExistingRecording() throws {
        let (store, _, root) = try fixture(); defer { try? FileManager.default.removeItem(at: root) }
        let entry = AudibleLibrarySyncEntry(asin: "B012345678", title: "Book", author: "Author", summary: "", coverURL: nil, series: nil, narrator: nil, durationSeconds: 60, releaseDate: nil)
        _ = try store.mergeAudibleLibrary([entry], marketplace: "us")
        let original = try XCTUnwrap(store.books.first); original.positionSeconds = 12
        _ = try store.mergeAudibleLibrary([entry], marketplace: "uk")
        XCTAssertEqual(store.books.count, 2)
        XCTAssertEqual(original.sourceMarketplace, "us"); XCTAssertEqual(original.positionSeconds, 12)
        XCTAssertTrue(store.books.contains { $0.sourceMarketplace == "uk" })
    }
    func testCompleteSnapshotAddsAllValidOwnedItemsWithoutAudioOrListeningState() throws {
        let (store, _, root) = try fixture(); defer { try? FileManager.default.removeItem(at: root) }
        let snapshot = AudibleLibrarySnapshot(market: AudibleMarket.all[0], items: [
            AudibleLibraryItem(id: "B000000001", title: "Travel by Bullet", author: "Author", narrator: "Narrator", summary: "Summary", coverURL: nil, durationSeconds: 120, isPlayable: true, isFinished: true),
            AudibleLibraryItem(id: "B000000002", title: "Reborn as the Fated Villain 2", author: "Author", narrator: nil, summary: "Summary", coverURL: nil, durationSeconds: nil, isPlayable: false, isFinished: false)])
        let result = try AudibleLibrarySyncCoordinator(store: store).apply(snapshot)
        XCTAssertEqual(result, AudibleLibrarySyncResult(added: 2, updated: 0))
        XCTAssertEqual(Set(store.books.compactMap(\.sourceBookID)), ["B000000001", "B000000002"])
        for book in store.books {
            XCTAssertEqual(book.sourceID, "audible.owned"); XCTAssertEqual(book.sourceMarketplace, "us")
            XCTAssertTrue(book.tracks.isEmpty); XCTAssertNil(book.lastPlayedAt); XCTAssertEqual(book.positionSeconds, 0)
            XCTAssertFalse(book.finished, "Android sync does not overwrite listening state from remote flags")
        }
    }
    func testAliasSyncRetainsManualRecordAudioProgressBookmarksHistoryAndMeasuredFacts() throws {
        let (store, container, root) = try fixture(); defer { try? FileManager.default.removeItem(at: root) }
        let local = try store.saveCatalogBook(sourceID: "audible", sourceBookID: "B000000001", title: "Old title", author: "Old author", summary: "Old", coverURL: nil, series: nil, narrator: nil, releaseDate: "2020", durationSeconds: 300, sizeBytes: 999)
        local.tracks = [AudioTrack(filename: "local.m4b", title: "My chapter", duration: 300, sizeBytes: 999)]
        local.trackIndex = 0; local.positionSeconds = 18; local.finished = true; local.lastPlayedAt = Date(timeIntervalSince1970: 123)
        local.audioDirectory = UUID().uuidString
        try store.context.save()
        let originalID = local.id, tracks = local.tracksData, directory = local.audioDirectory
        let mark = try store.addBookmark(bookID: local.id, trackIndex: 0, positionSeconds: 10)
        let event = PlaybackHistoryEvent(bookID: local.id, kind: "seek", location: PlaybackLocation(trackIndex: 0, positionSeconds: 18))
        try store.recordHistory(event: event)
        let result = try store.mergeAudibleLibrary([entry("B000000001", title: "Travel by Bullet", duration: 9999)], marketplace: "us")
        XCTAssertEqual(result, AudibleLibrarySyncResult(added: 0, updated: 1))
        let reopened = try LibraryStore(container: container, audioRoot: root)
        let book = try XCTUnwrap(reopened.books.first)
        XCTAssertEqual(book.id, originalID); XCTAssertEqual(book.tracksData, tracks); XCTAssertEqual(book.audioDirectory, directory)
        XCTAssertEqual(book.positionSeconds, 18); XCTAssertTrue(book.finished); XCTAssertEqual(book.lastPlayedAt, Date(timeIntervalSince1970: 123))
        XCTAssertEqual(book.recordingDurationSeconds, 300); XCTAssertEqual(book.recordingSizeBytes, 999); XCTAssertEqual(book.releaseDate, "2020")
        XCTAssertEqual(book.title, "Travel by Bullet"); XCTAssertEqual(book.narrator, "Narrator"); XCTAssertEqual(book.series, "Series #2")
        XCTAssertEqual(reopened.bookmarks(for: book.id).first?.id, mark.id); XCTAssertEqual(reopened.history(for: book.id).first?.id, event.id)
    }
    func testRepeatedSnapshotDeduplicatesASINAndDoesNotDeleteAbsentOrUnrelatedBooks() throws {
        let (store, _, root) = try fixture(); defer { try? FileManager.default.removeItem(at: root) }
        let local = try store.saveCatalogBook(sourceID: "other", sourceBookID: "same", title: "Local", author: "Author", summary: "", coverURL: nil, series: nil, narrator: nil, releaseDate: nil, durationSeconds: 0, sizeBytes: 0)
        let first = try store.mergeAudibleLibrary([entry("B000000001"), entry("B000000001"), entry("B000000002")], marketplace: "us")
        XCTAssertEqual(first.added, 2)
        let ids = Set(store.books.map(\.id))
        let second = try store.mergeAudibleLibrary([entry("B000000001")], marketplace: "us")
        XCTAssertEqual(second, AudibleLibrarySyncResult(added: 0, updated: 1))
        XCTAssertEqual(Set(store.books.map(\.id)), ids); XCTAssertTrue(store.books.contains { $0.id == local.id })
        XCTAssertEqual(store.books.first { $0.sourceBookID == "B000000001" }?.sourceMarketplace, "us")
        XCTAssertEqual(store.books.first { $0.sourceBookID == "B000000002" }?.sourceMarketplace, "us")
    }
    func testInvalidLaterEntryDoesNotPartiallyMutateLibrary() throws {
        let (store, _, root) = try fixture(); defer { try? FileManager.default.removeItem(at: root) }
        _ = try store.mergeAudibleLibrary([entry("B000000001", title: "Original")], marketplace: "us")
        XCTAssertThrowsError(try store.mergeAudibleLibrary([entry("B000000001", title: "Must not change"), entry("invalid")], marketplace: "us"))
        try store.reload(); XCTAssertEqual(store.books.count, 1); XCTAssertEqual(store.books.first?.title, "Original")
    }
    func testCancelledSnapshotDoesNotMutateLibrary() async throws {
        let (store, _, root) = try fixture(); defer { try? FileManager.default.removeItem(at: root) }
        let task = Task { @MainActor in
            return try store.mergeAudibleLibrary([self.entry("B000000001")], marketplace: "us")
        }
        task.cancel()
        do { _ = try await task.value; XCTFail("Expected cancellation") } catch is CancellationError { }
        XCTAssertTrue(store.books.isEmpty)
    }
}
