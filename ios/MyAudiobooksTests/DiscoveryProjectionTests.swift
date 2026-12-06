import SwiftData
import XCTest
@testable import MyAudiobooks

@MainActor final class DiscoveryProjectionTests: XCTestCase {
    private func book(id: String, author: String = "Writer", series: String? = "Saga #2", date: String? = nil) -> SourceBook {
        SourceBook(sourceID: "fixture", bookID: id, title: "Volume " + id, author: author, summary: "", coverURL: nil,
            series: series, narrator: nil, releaseDate: date, durationSeconds: 0, sizeBytes: 0, price: nil, availability: nil, tags: [])
    }
    func testAuthorRolesAndOrderingProduceFullCanonicalSeriesIdentity() {
        XCTAssertEqual(LibraryPresentation.authors("Writer A - Author, Reader B - Narrator, Writer C (Author), Person D - Translator"), ["writer a", "writer c"])
        XCTAssertEqual(LibraryPresentation.seriesKey(book(id: "a", author: "Writer A and Writer C")),
                       LibraryPresentation.seriesKey(book(id: "b", author: "Writer C, Writer A")))
        XCTAssertNotEqual(LibraryPresentation.seriesKey(book(id: "a", author: "Writer A")), LibraryPresentation.seriesKey(book(id: "b", author: "Writer B")))
        XCTAssertNotEqual(LibraryPresentation.seriesKey(book(id: "a", author: "Unknown author")), LibraryPresentation.seriesKey(book(id: "b", author: "Unknown author")))
    }
    func testNextSeriesRequiresUniqueImmediateVolumeAndSameAuthors() throws {
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let container = try ModelContainer(for: schema, migrationPlan: LibraryMigrationPlan.self,
            configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        let root = URL.temporaryDirectory.appending(path: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let store = try LibraryStore(container: container, audioRoot: root)
        let saved = try store.saveCatalogBook(sourceID: "fixture", sourceBookID: "one", title: "Volume one", author: "Writer", summary: "", coverURL: nil,
            series: "Saga #1", narrator: nil, releaseDate: nil, durationSeconds: 0, sizeBytes: 0)
        saved.finished = true
        let two = book(id: "two"), three = book(id: "three", series: "Saga #3"), stranger = book(id: "other", author: "Other Writer")
        XCTAssertEqual(DiscoveryProjection.nextSeries(candidates: [two, three, stranger], saved: [saved]).map(\.bookID), ["two"])
        XCTAssertTrue(DiscoveryProjection.nextSeries(candidates: [three], saved: [saved]).isEmpty)
        XCTAssertTrue(DiscoveryProjection.nextSeries(candidates: [two, book(id: "another-two")], saved: [saved]).isEmpty)
    }
    func testReleasesExcludeUnknownOldAndWrongAuthorsAndSortUpcomingThenRecent() throws {
        let parser = ISO8601DateFormatter(); parser.formatOptions = [.withFullDate]
        let today = try XCTUnwrap(parser.date(from: "2026-10-24"))
        let books = [book(id: "old", date: "2025-01-01"), book(id: "unknown"), book(id: "recent", date: "2026-10-01"),
                     book(id: "later", date: "2027-02-01"), book(id: "next", date: "2026-11-01"), book(id: "wrong", author: "Another Writer", date: "2026-10-23")]
        XCTAssertEqual(DiscoveryProjection.releases(books, authors: ["writer"], today: today).map(\.bookID), ["next", "later", "recent"])
    }
    func testPreparedProjectionFiltersBeforeOrderingAndSeparatesSeriesAuthors() {
        func row(_ id: String, source: String, audio: Bool, key: String, position: Double) -> LibraryProjectionRow {
            LibraryProjectionRow(id: id, title: id, author: "Writer", searchable: "volume " + id, source: source, finished: false,
                audio: audio, added: Date(timeIntervalSince1970: position), played: .distantPast, seriesKey: key, seriesPosition: position)
        }
        let rows = [row("second", source: "abb", audio: true, key: "saga|writer", position: 2), row("first", source: "abb", audio: true, key: "saga|writer", position: 1),
                    row("other", source: "metadata", audio: false, key: "saga|other", position: 1)]
        let projection = PreparedLibraryProjection.prepare(rows: rows, query: "volume", status: "downloaded", source: "abb", sort: "added")
        XCTAssertEqual(projection.ids, ["second", "first"])
        XCTAssertEqual(projection.shelves, [["first", "second"]])
    }
}
