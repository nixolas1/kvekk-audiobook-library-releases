import SwiftData
import XCTest
@testable import MyAudiobooks

@MainActor final class PortableBackupParityTests: XCTestCase {
    private func library() throws -> LibraryStore {
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let model = try ModelContainer(for: schema, migrationPlan: LibraryMigrationPlan.self,
            configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        let root = URL.temporaryDirectory.appending(path: UUID().uuidString)
        addTeardownBlock { try? FileManager.default.removeItem(at: root) }
        return try LibraryStore(container: model, audioRoot: root)
    }

    private var empty: PortableBackup {
        PortableBackup(root: ["format": .string("my-audiobooks-backup"), "version": .integer(1),
                              "books": .array([]), "feedback": .array([]), "follows": .array([])])
    }

    private func audible(_ id: String, market: String? = nil) throws -> Data {
        var document = empty
        var book: [String: JSONValue] = ["id": .string(id), "title": .string("One Recording"),
            "author": .string("Writer"), "sourceId": .string("audible"), "sourceBookId": .string("B000000001")]
        if let market { book["sourceMarketplace"] = .string(market) }
        document.root["books"] = .array([.object(book)])
        document.root["lists"] = .array([.object(["id": .string("list-" + id), "name": .string("Imported")])])
        document.root["listMemberships"] = .array([.object(["listId": .string("list-" + id), "bookId": .string(id)])])
        document.root["bookmarks"] = .array([.object(["id": .string("mark-" + id), "bookId": .string(id),
            "title": .string("Marker"), "trackIndex": .integer(0), "positionMs": .integer(1001)])])
        return try document.encoded()
    }

    private func addEdition(_ market: String, in store: LibraryStore) throws -> LibraryBook {
        let book = LibraryBook(title: "One Recording", author: "Writer",
                               tracks: [AudioTrack(filename: "kept.wav", title: "One", duration: 900)])
        book.sourceID = "audible"
        book.sourceBookID = "B000000001"
        book.sourceMarketplace = market
        book.positionSeconds = 500
        store.context.insert(book)
        try store.context.save()
        try store.reload()
        return book
    }

    func testAndroidMissingMarketRemapsListsAndBookmarksOnlyToUniqueLocalRecording() throws {
        let store = try library(), existing = try addEdition("us", in: store)
        let data = try audible("imported")
        XCTAssertEqual(try store.restoreBackup(data, restoreSettings: false), RestoreResult(added: 0, kept: 1))
        XCTAssertEqual(store.books.map(\.id), [existing.id])
        XCTAssertEqual(existing.sourceMarketplace, "us")
        XCTAssertEqual(existing.positionSeconds, 500)
        XCTAssertEqual(existing.tracks.first?.filename, "kept.wav")
        XCTAssertEqual(store.bookmarks(for: existing.id).first?.id, "mark-imported")
        XCTAssertEqual(store.listIDs(for: existing.id), ["list-imported"])
    }

    func testAmbiguousRecordingsAndConflictingExplicitMarketsNeverMerge() throws {
        let store = try library(), us = try addEdition("us", in: store), uk = try addEdition("uk", in: store)
        XCTAssertEqual(try store.restoreBackup(audible("unknown"), restoreSettings: false), RestoreResult(added: 1, kept: 0))
        XCTAssertTrue(store.listIDs(for: us.id).isEmpty)
        XCTAssertTrue(store.listIDs(for: uk.id).isEmpty)
        XCTAssertEqual(store.listIDs(for: "unknown"), ["list-unknown"])
        XCTAssertNil(try XCTUnwrap(store.books.first { $0.id == "unknown" }).sourceMarketplace)
        XCTAssertEqual(try store.restoreBackup(audible("known", market: "uk"), restoreSettings: false), RestoreResult(added: 0, kept: 1))
        XCTAssertEqual(store.listIDs(for: uk.id), ["list-known"])
        XCTAssertThrowsError(try store.restoreBackup(audible(us.id, market: "uk"), restoreSettings: false))
        XCTAssertTrue(store.listIDs(for: us.id).isEmpty)
        XCTAssertEqual(store.books.count, 3)
        XCTAssertEqual(store.libraryLists.count, 2)
    }

    func testRequiredProseSurvivesWhileLocalLocatorsAndSignedLinksAreRedacted() throws {
        let original = try library(), restored = try library()
        let book = try original.createLocalBook(title: "file: chapter two", author: "content:odd")
        book.summary = "content://downloads/private-description"
        book.coverURL = "https://example.invalid/image.jpg?X-Amz-Signature=hidden-query"
        let note = "file: /Users/me/book.m4b"
        try original.addBookmark(bookID: book.id, trackIndex: 0, positionSeconds: 0, note: note)
        try original.addBookmark(bookID: book.id, trackIndex: 0, positionSeconds: 1, note: "https://example.invalid/?token=hidden-note")
        try original.createLibraryList(name: "content:odd", bookIDs: [book.id])
        let data = try original.exportBackup()
        let text = String(decoding: data, as: UTF8.self)
        for secret in ["hidden-query", "hidden-note", "private-description"] { XCTAssertFalse(text.contains(secret)) }
        _ = try restored.restoreBackup(data, restoreSettings: false)
        let saved = try XCTUnwrap(restored.books.first)
        XCTAssertNil(saved.coverURL)
        XCTAssertEqual(saved.summary, "[Private link removed]")
        XCTAssertEqual(saved.title, "file: chapter two")
        XCTAssertEqual(saved.author, "content:odd")
        XCTAssertEqual(restored.libraryLists.first?.name, "content:odd")
        XCTAssertEqual(restored.bookmarks(for: saved.id).map(\.note), [note, "[Private link removed]"])
        XCTAssertNoThrow(try restored.exportBackup())
    }

    func testFeedbackPreservesSafeBytesAndRemovesAuthorityOnImportAndExport() throws {
        let store = try library()
        let safe = #"{"title":"Book", "author":"Writer","sourceId":"fixture","id":"one"}"#
        let privateRow = #"{"title":"Other","author":"Writer","sourceId":"fixture","id":"two","_kvekkRatingEvent":"event","_kvekkFinishedRatingOrigin":{"records":[]},"providerToken":"not-for-export"}"#
        var backup = empty
        backup.root["feedback"] = .array([safe, privateRow].enumerated().map { index, raw in
            .object(["workKey": .string("work-\(index)"), "bookJson": .string(raw), "verdict": .string("liked"), "updatedAt": .integer(1)])
        })
        backup.root["providerToken"] = .string("never-import")
        backup.root["listLayout"] = .object(["selection": .string("default")])
        _ = try store.restoreBackup(backup.encoded(), restoreSettings: false)
        let state = try store.readState()
        XCTAssertNil(state.portable["providerToken"])
        XCTAssertNil(state.portable["listLayout"])
        XCTAssertEqual(store.discoveryFeedback.first?.text("bookJson"), safe)
        let sanitized = try XCTUnwrap(store.discoveryFeedback.last?.text("bookJson"))
        XCTAssertFalse(sanitized.contains("_kvekk"))
        XCTAssertFalse(sanitized.contains("not-for-export"))
        XCTAssertTrue(sanitized.contains("Other"))
        let first = try PortableBackup.decode(store.exportBackup())
        let second = try PortableBackup.decode(store.exportBackup())
        XCTAssertEqual(first.feedback, second.feedback)
        XCTAssertEqual(first.feedback.first?.text("bookJson"), safe)
        XCTAssertEqual(first.feedback.last?.text("bookJson"), sanitized)
    }

    func testRestoredRatingRecordIsProtectedWhenFeedbackIsCleared() throws {
        let store = try library()
        let source = LibraryBook(title: "Restored", author: "Writer")
        source.sourceID = "fixture"
        source.sourceBookID = "rated"
        let seed = source.sourceSeed
        _ = try store.rateFinishedBook(seed, verdict: "liked")
        let data = try store.exportBackup(), book = try XCTUnwrap(store.books.first)
        let id = book.id
        try store.remove(book, deleteAudio: false)
        _ = try store.restoreBackup(data, restoreSettings: false)
        try store.clearFeedback(workKey: seed.workKey)
        XCTAssertEqual(store.books.map(\.id), [id])
        XCTAssertTrue(try XCTUnwrap(store.books.first).finished)
        XCTAssertTrue(store.discoveryFeedback.isEmpty)
    }

    func testOneThousandAndOneMillisecondsSurvivesRepeatedRoundTrips() throws {
        let seconds = Double(1001) / 1000
        var store = try library()
        let book = LibraryBook(title: "Timing", tracks: [AudioTrack(filename: "", title: "One", duration: seconds)])
        book.addedAt = Date(timeIntervalSince1970: seconds)
        book.positionSeconds = seconds
        book.recordingDurationSeconds = seconds
        XCTAssertEqual(book.portableFields["durationMs"], .integer(1001))
        store.context.insert(book)
        try store.context.save()
        try store.reload()
        try store.addBookmark(bookID: book.id, trackIndex: 0, positionSeconds: seconds)
        for _ in 0..<3 {
            let data = try store.exportBackup(), document = try PortableBackup.decode(data)
            let row = try XCTUnwrap(document.books.first)
            for field in ["positionMs", "durationMs", "addedAt"] { XCTAssertEqual(row[field], .integer(1001)) }
            XCTAssertEqual(row["tracks"]?.array?.first?.object?["durationMs"], .integer(1001))
            XCTAssertEqual(document.bookmarks.first?["positionMs"], .integer(1001))
            store = try library()
            _ = try store.restoreBackup(data, restoreSettings: true)
        }
    }

    func testNestingLimitBeforeDecodeAlsoAppliesToEmbeddedJSONAndIgnoresQuotedBrackets() throws {
        let store = try library()
        func nested(_ count: Int) -> Data {
            let prefix = #"{"format":"my-audiobooks-backup","version":1,"books":[],"feedback":[],"follows":[],"extra":"#
            return Data((prefix + String(repeating: "[", count: count) + "0" + String(repeating: "]", count: count) + "}").utf8)
        }
        XCTAssertNoThrow(try PortableBackup.decode(nested(63)))
        XCTAssertThrowsError(try store.restoreBackup(nested(64), restoreSettings: true))
        XCTAssertThrowsError(try PortableBackup.decode(Data(repeating: 91, count: 100_000)))
        var document = empty
        document.root["quoted"] = .string(String(repeating: "[{\"\\", count: 300))
        XCTAssertNoThrow(try PortableBackup.decode(document.encoded()))
        document.root["feedback"] = .array([.object(["workKey": .string("one"), "verdict": .string("hidden"),
            "updatedAt": .integer(1), "bookJson": .string(String(repeating: "[", count: 65))])])
        XCTAssertThrowsError(try store.restoreBackup(document.encoded(), restoreSettings: false))
        XCTAssertTrue(store.books.isEmpty)
        XCTAssertTrue(store.discoveryFeedback.isEmpty)
    }

    func testLoudnessRoundTripAndMinimalBackupLeaveUnspecifiedPreferencesAlone() throws {
        let store = try library(), suite = UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        let player = PlaybackService(defaults: defaults)
        defer { player.stop(); defaults.removePersistentDomain(forName: suite) }
        var document = empty
        document.root["sound"] = .object(["loudnessLevel": .integer(3)])
        document.root["settings"] = .object(["theme": .string("DARK")])
        document.root["unmeteredOnly"] = .bool(true)
        _ = try store.restoreBackup(document.encoded(), restoreSettings: true)
        _ = BackupPreferencesAdapter.apply(store: store, player: player, currentAppearance: "light", defaults: defaults)
        XCTAssertEqual(player.preferences.loudnessLevel, 3)
        try BackupPreferencesAdapter.capture(store: store, player: player, appearance: "dark", defaults: defaults)
        let before = try store.readState().portable
        _ = try store.restoreBackup(empty.encoded(), restoreSettings: true)
        let after = try store.readState().portable
        for key in ["settings", "sound", "rewindSeconds", "rewindProfile", "seekIntervals", "unmeteredOnly"] {
            XCTAssertEqual(after[key], before[key])
        }
        let exported = try PortableBackup.decode(store.exportBackup())
        XCTAssertEqual(exported.root["sound"]?.object?["loudnessLevel"], .integer(3))
        document.root["sound"] = .object(["loudnessLevel": .string("3")])
        XCTAssertThrowsError(try store.restoreBackup(document.encoded(), restoreSettings: true))
        XCTAssertEqual(store.portableSound["loudnessLevel"], .integer(3))
    }
}
