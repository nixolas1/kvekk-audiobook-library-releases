import Foundation
import SwiftData
import XCTest
@testable import MyAudiobooks

@MainActor final class AudibleReleaseDateTests: XCTestCase {
    private func item(_ value: Any?) throws -> AudibleLibraryItem {
        var json: [String: Any] = ["asin": "B000000001", "title": "Owned book", "authors": [["name": "Author"]]]
        if let value { json["release_date"] = value }
        return try XCTUnwrap(AudibleAPI.libraryItem(json))
    }
    func testAndroidDatePrefixAndGregorianValidation() throws {
        for (raw, expected) in [("2024-02-29", "2024-02-29"), ("2024-02-29T12:34:56Z", "2024-02-29"),
                                ("2000-02-29extra", "2000-02-29"), ("0000-01-01", "0000-01-01")] {
            XCTAssertEqual(try item(raw).releaseDate, expected)
        }
        for invalid in ["", "2023-02-29", "1900-02-29", "2024-13-01", "2024-00-01", "2024-01-00", "2024-04-31", "2024-2-01", " 2024-01-01", "not a date"] {
            XCTAssertNil(try item(invalid).releaseDate)
        }
        XCTAssertNil(try item(nil).releaseDate); XCTAssertNil(try item(123).releaseDate)
    }
    func testPresentDateRefreshesExistingRecordWithoutChangingListeningState() throws {
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let container = try ModelContainer(for: schema, migrationPlan: LibraryMigrationPlan.self,
            configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        let root = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let store = try LibraryStore(container: container, audioRoot: root)
        let book = try store.saveCatalogBook(sourceID: "audible", sourceBookID: "B000000001", title: "Owned book", author: "Author", summary: "", coverURL: nil, series: nil, narrator: nil, releaseDate: "2020-01-01", durationSeconds: 120, sizeBytes: 0)
        book.tracks = [AudioTrack(filename: "existing.m4b", title: "Audio", duration: 120)]
        book.positionSeconds = 18; book.finished = true
        try store.context.save()
        let id = book.id, tracks = book.tracksData
        _ = try AudibleLibrarySyncCoordinator(store: store).apply(AudibleLibrarySnapshot(market: AudibleMarket.all[0], items: [try item("2024-02-29T00:00:00Z")]))
        let reopened = try LibraryStore(container: container, audioRoot: root)
        let saved = try XCTUnwrap(reopened.books.first)
        XCTAssertEqual(saved.releaseDate, "2024-02-29"); XCTAssertEqual(saved.id, id)
        XCTAssertEqual(saved.tracksData, tracks); XCTAssertEqual(saved.positionSeconds, 18); XCTAssertTrue(saved.finished)
    }
    func testAbsentOrMalformedDatePreservesExistingDateAndLeavesNewDateUnknown() throws {
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let container = try ModelContainer(for: schema, migrationPlan: LibraryMigrationPlan.self,
            configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        let root = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let store = try LibraryStore(container: container, audioRoot: root)
        let sync = AudibleLibrarySyncCoordinator(store: store)
        _ = try sync.apply(AudibleLibrarySnapshot(market: AudibleMarket.all[0], items: [try item("2023-02-29")]))
        let book = try XCTUnwrap(store.books.first); XCTAssertNil(book.releaseDate)
        book.releaseDate = "2020-01-01"; try store.context.save()
        let unknownDates: [String?] = [nil, "not a date"]
        for value in unknownDates {
            _ = try sync.apply(AudibleLibrarySnapshot(market: AudibleMarket.all[0], items: [try item(value)]))
            XCTAssertEqual(book.releaseDate, "2020-01-01")
        }
    }
}
