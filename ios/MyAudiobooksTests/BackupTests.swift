import AVFoundation
import Observation
import SwiftData
import XCTest
@testable import MyAudiobooks

@MainActor
final class BackupTests: XCTestCase {
    private func temporaryDirectory() throws -> URL {
        let root = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        return root
    }
    private func container() throws -> ModelContainer {
        let schema = Schema(versionedSchema: LibrarySchema.self)
        return try ModelContainer(for: schema, migrationPlan: LibraryMigrationPlan.self,
            configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
    }
    private func androidFixture() throws -> Data {
        let bundle = Bundle(for: BackupTests.self)
        let fixture = bundle.url(forResource: "android-backup-v1", withExtension: "json")
            ?? bundle.url(forResource: "android-backup-v1", withExtension: "json", subdirectory: "Fixtures")
            ?? URL(fileURLWithPath: ProcessInfo.processInfo.environment["MYAUDIOBOOKS_ANDROID_BACKUP_FIXTURE"]
                ?? "/tmp/myaudiobooks-ios-batch1/android-backup-v1.json")
        return try Data(contentsOf: fixture)
    }
    private func rootJSON(_ data: Data) throws -> [String: JSONValue] { try XCTUnwrap(JSONDecoder().decode(JSONValue.self, from: data).object) }
    private func encode(_ root: [String: JSONValue]) throws -> Data { try JSONEncoder().encode(JSONValue.object(root)) }

    func testLegacyAndroidFixtureWithoutNamedListsOrTrackChaptersStillRestores() throws {
        let bundle = Bundle(for: BackupTests.self)
        let fixture = try XCTUnwrap(bundle.url(forResource: "android-backup-v1-legacy", withExtension: "json")
            ?? bundle.url(forResource: "android-backup-v1-legacy", withExtension: "json", subdirectory: "Fixtures"))
        let data = try Data(contentsOf: fixture)
        let legacy = try rootJSON(data)
        XCTAssertNil(legacy["lists"])
        XCTAssertNil(legacy["listMemberships"])
        XCTAssertNil(legacy["books"]?.array?.first?.object?["tracks"]?.array?.first?.object?["chapters"])
        let root = try temporaryDirectory(); defer { try? FileManager.default.removeItem(at: root) }
        let store = try LibraryStore(container: container(), audioRoot: root)
        XCTAssertEqual(try store.restoreBackup(data, restoreSettings: true), RestoreResult(added: 1, kept: 0))
        let book = try XCTUnwrap(store.books.first)
        XCTAssertTrue(store.libraryLists.isEmpty)
        XCTAssertTrue(book.canReceiveNewAudio)
        XCTAssertEqual(book.trackIndex, 1)
        XCTAssertEqual(book.positionSeconds, 47)
        XCTAssertEqual(store.bookmarks(for: book.id).first?.note, "Keep this note")
    }

    func testUnmeteredPortableBoolPreservesUnknownSettingsAndHonorsRestoreSettingsFalse() throws {
        let root = try temporaryDirectory(); defer { try? FileManager.default.removeItem(at: root) }
        let store = try LibraryStore(container: container(), audioRoot: root)
        try store.updatePortablePreferences(settings: ["futurePortableMode": .string("unknown-value")], unmeteredOnly: true)
        var incoming = try rootJSON(androidFixture()); incoming["unmeteredOnly"] = .bool(false)
        _ = try store.restoreBackup(encode(incoming), restoreSettings: false)
        XCTAssertTrue(store.portableUnmeteredOnly)
        XCTAssertEqual(store.portableSettings["futurePortableMode"], .string("unknown-value"))
        let exported = try rootJSON(store.exportBackup())
        XCTAssertEqual(exported["unmeteredOnly"], .bool(true))
        XCTAssertEqual(exported["settings"]?.object?["futurePortableMode"], .string("unknown-value"))
        _ = try store.restoreBackup(encode(incoming), restoreSettings: true)
        XCTAssertFalse(store.portableUnmeteredOnly)
    }
    func testProductionAndroidFixtureRestoresAndExportsForAndroidReverseCheck() throws {
        let root = try temporaryDirectory(); defer { try? FileManager.default.removeItem(at: root) }
        let store = try LibraryStore(container: container(), audioRoot: root)
        let result = try store.restoreBackup(androidFixture(), restoreSettings: true)
        XCTAssertEqual(result, RestoreResult(added: 1, kept: 0))
        let book = try XCTUnwrap(store.books.first)
        XCTAssertEqual(book.id, "android-golden-book")
        XCTAssertEqual(book.sourceID, "librivox"); XCTAssertEqual(book.sourceBookID, "recording-42")
        XCTAssertEqual(book.summary, "Portable metadata from the production Android codec.")
        XCTAssertEqual(book.narrator, "Fixture Narrator"); XCTAssertEqual(book.series, "Fixture Series")
        XCTAssertEqual(book.releaseDate, "2026-09-01"); XCTAssertEqual(book.durationSeconds, 300)
        XCTAssertEqual(book.recordingSizeBytes, 3_072)
        XCTAssertEqual(book.trackIndex, 1); XCTAssertEqual(book.positionSeconds, 47)
        XCTAssertTrue(book.canReceiveNewAudio)
        XCTAssertFalse(store.hasAudio(book)); XCTAssertTrue(store.urls(for: book).isEmpty)
        XCTAssertEqual(store.bookmarks(for: book.id).first?.note, "Keep this note")
        XCTAssertEqual(store.follows.count, 2)
        let exported = try store.exportBackup()
        let json = try rootJSON(exported)
        XCTAssertEqual(json["lists"], .array([]))
        XCTAssertEqual(json["listMemberships"], .array([]))
        XCTAssertEqual(json["books"]?.array?.first?.object?["tracks"]?.array?.first?.object?["chapters"], .array([]))
        XCTAssertEqual(json["settings"]?.object?["playbackSpeed"]?.double, 1.25)
        XCTAssertEqual(json["sound"]?.object?["balance"]?.double, -0.25)
        let output = URL(fileURLWithPath: ProcessInfo.processInfo.environment["MYAUDIOBOOKS_SWIFT_BACKUP_FIXTURE"]
            ?? "/tmp/myaudiobooks-ios-batch1/swift-backup-v1.json")
        try FileManager.default.createDirectory(at: output.deletingLastPathComponent(), withIntermediateDirectories: true)
        try exported.write(to: output, options: .atomic)
    }

    func testSourceIdentityMergeKeepsExistingAudioAndProgressAndRemapsBookmarks() throws {
        let root = try temporaryDirectory(); defer { try? FileManager.default.removeItem(at: root) }
        let database = try container()
        let context = ModelContext(database)
        let existing = LibraryBook(title: "Local title", author: "Local author", tracks: [AudioTrack(filename: "kept.wav", title: "Local", duration: 900)])
        existing.sourceID = "librivox"; existing.sourceBookID = "recording-42"
        existing.positionSeconds = 500; existing.finished = true
        context.insert(existing); try context.save()
        let store = try LibraryStore(container: database, audioRoot: root)
        let directory = root.appending(path: existing.id)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let file = directory.appending(path: "kept.wav"), bytes = Data("keep my audio".utf8)
        try bytes.write(to: file)
        let result = try store.restoreBackup(androidFixture(), restoreSettings: false)
        XCTAssertEqual(result, RestoreResult(added: 0, kept: 1))
        let retained = try XCTUnwrap(store.books.first)
        XCTAssertEqual(retained.id, existing.id); XCTAssertEqual(retained.title, "Local title")
        XCTAssertEqual(retained.positionSeconds, 500); XCTAssertTrue(retained.finished)
        XCTAssertTrue(store.hasAudio(retained)); XCTAssertEqual(try Data(contentsOf: file), bytes)
        XCTAssertEqual(store.bookmarks(for: existing.id).first?.bookID, existing.id)
        XCTAssertTrue(store.portableSettings.isEmpty)
    }

    func testInvalidDocumentCannotPartiallyRestoreOrChangePreferences() throws {
        let root = try temporaryDirectory(); defer { try? FileManager.default.removeItem(at: root) }
        let store = try LibraryStore(container: container(), audioRoot: root)
        try store.updatePortablePreferences(settings: ["future": .string("keep")])
        var json = try rootJSON(androidFixture())
        var marks = json["bookmarks"]!.array!
        var mark = marks[0].object!; mark["bookId"] = .string("not-in-backup")
        marks[0] = .object(mark); json["bookmarks"] = .array(marks)
        XCTAssertThrowsError(try store.restoreBackup(encode(json), restoreSettings: true))
        XCTAssertTrue(store.books.isEmpty); XCTAssertEqual(store.portableSettings["future"], .string("keep"))
        XCTAssertTrue(try FileManager.default.contentsOfDirectory(atPath: root.path).isEmpty)
    }

    func testUnknownPortableValuesSurviveButSecretsPathsAndAuthorityDoNot() throws {
        let root = try temporaryDirectory(); defer { try? FileManager.default.removeItem(at: root) }
        let store = try LibraryStore(container: container(), audioRoot: root)
        var json = try rootJSON(androidFixture())
        var settings = json["settings"]!.object!
        settings["futurePreference"] = .object(["mode": .string("experimental"), "precision": .number(Decimal(string: "1234567890123456789")!)])
        settings["providerToken"] = .string("never-export-secret")
        settings["folder"] = .string("content://private/grant")
        json["settings"] = .object(settings)
        var book = json["books"]!.array![0].object!
        let plantedMagnet = "magnet:?xt=urn:btih:" + String(repeating: "0", count: 40)
        book["acquisitionUri"] = .string("https://private/?token=secret")
        book["audioUrl"] = .string(plantedMagnet); book["audioKind"] = .string("torrent"); book["sourceUrl"] = .string("https://foreign.example.org/recording")
        var tracks = book["tracks"]!.array!, first = tracks[0].object!
        first["uri"] = .string("file:///private/original.wav"); first["managed"] = .bool(true)
        tracks[0] = .object(first); book["tracks"] = .array(tracks)
        json["books"] = .array([.object(book)])
        json["interestedBooks"] = .array([.string(#"{"sourceId":"librivox","id":"recording-42","title":"Android Golden Book","author":"Fixture Author","audioURL":"\#(plantedMagnet)","audioKind":"torrent","sourceURL":"https://foreign.example.org/recording","sourceUrl":"https://foreign.example.org/recording"}"#)])
        _ = try store.restoreBackup(encode(json), restoreSettings: true)
        let exported = try store.exportBackup(), text = String(decoding: exported, as: UTF8.self)
        let result = try rootJSON(exported)
        XCTAssertEqual(result["settings"]?.object?["futurePreference"], settings["futurePreference"])
        XCTAssertFalse(text.contains("never-export-secret")); XCTAssertFalse(text.contains("/private/original"))
        let portable = result["books"]!.array![0].object!
        XCTAssertEqual(portable["acquisitionUri"], .null)
        XCTAssertEqual(portable["tracks"]?.array?[0].object?["uri"], .string("missing://audio/0"))
        XCTAssertEqual(portable["tracks"]?.array?[0].object?["managed"], .bool(false))
        // Restored books and shortlist entries stay descriptive: no locator or recording link survives.
        XCTAssertFalse(text.contains("magnet:?")); XCTAssertFalse(text.contains("foreign.example.org/recording"))
        let seed = SourceBook(libraryBook: try XCTUnwrap(store.books.first))
        XCTAssertNil(seed.audioURL); XCTAssertNil(seed.audioKind); XCTAssertNil(seed.sourceURL)
        let entry = try XCTUnwrap(store.interestedBooks.first)
        XCTAssertEqual(entry.bookID, "recording-42"); XCTAssertNil(entry.audioURL); XCTAssertNil(entry.audioKind); XCTAssertNil(entry.sourceURL)
        XCTAssertEqual(result["interestedBooks"]?.array?.count, 1)
    }

    func testBookmarksAndHistoryPersistButOnlyBookmarksArePortable() throws {
        let root = try temporaryDirectory(); defer { try? FileManager.default.removeItem(at: root) }
        let database = try container(), store = try LibraryStore(container: database, audioRoot: root)
        _ = try store.restoreBackup(androidFixture(), restoreSettings: true)
        let id = store.books[0].id
        let mark = try store.addBookmark(bookID: id, trackIndex: 1, positionSeconds: 80, note: "First")
        try store.updateBookmarkNote(id: mark.id, note: "Edited")
        let event = PlaybackHistoryEvent(bookID: id, kind: "seek", location: PlaybackLocation(trackIndex: 1, positionSeconds: 80), before: PlaybackLocation(trackIndex: 1, positionSeconds: 47))
        try store.recordHistory(event: event)
        let reloaded = try LibraryStore(container: database, audioRoot: root)
        XCTAssertEqual(reloaded.bookmarks(for: id).last?.note, "Edited")
        XCTAssertEqual(reloaded.history(for: id).first?.before?.positionSeconds, 47)
        let json = try rootJSON(store.exportBackup())
        XCTAssertNil(json["history"])
        try reloaded.remove(try XCTUnwrap(reloaded.books.first), deleteAudio: false)
        XCTAssertTrue(reloaded.bookmarks(for: id).isEmpty); XCTAssertTrue(reloaded.history(for: id).isEmpty)
    }

    func testRewindAndInvalidHistoryBoundariesPersistWithoutLosingExistingActions() throws {
        let root = try temporaryDirectory(); defer { try? FileManager.default.removeItem(at: root) }
        let database = try container(), store = try LibraryStore(container: database, audioRoot: root)
        _ = try store.restoreBackup(androidFixture(), restoreSettings: true)
        XCTAssertEqual(store.portableRewindSeconds, 10)
        try store.updatePortablePreferences(rewindSeconds: 999)
        XCTAssertEqual(store.portableRewindSeconds, 30)
        let id = store.books[0].id
        var event = PlaybackHistoryEvent(bookID: id, kind: "seek", location: PlaybackLocation(trackIndex: 0, positionSeconds: 10))
        try store.recordHistory(event: event)
        event.id = UUID().uuidString
        event.before = PlaybackLocation(trackIndex: 0, positionSeconds: -.infinity)
        XCTAssertThrowsError(try store.recordHistory(event: event))
        event.before = nil; event.remainingSeconds = -1
        XCTAssertThrowsError(try store.recordHistory(event: event))
        let reloaded = try LibraryStore(container: database, audioRoot: root)
        XCTAssertEqual(reloaded.history(for: id).count, 1)
        XCTAssertEqual(reloaded.portableRewindSeconds, 30)
    }

    func testPortableStateCommitInvalidatesDerivedFollowObservation() async throws {
        let root = try temporaryDirectory(); defer { try? FileManager.default.removeItem(at: root) }
        let store = try LibraryStore(container: container(), audioRoot: root)
        let changed = expectation(description: "Follow UI observes a successful state commit")
        withObservationTracking { _ = store.follows } onChange: { changed.fulfill() }
        try store.follow(kind: "author", name: "Observable Author")
        await fulfillment(of: [changed], timeout: 1)
        XCTAssertEqual(store.follows.first?.name, "Observable Author")
        let revision = store.stateRevision
        XCTAssertThrowsError(try store.follow(kind: "invalid", name: "No change"))
        XCTAssertEqual(store.stateRevision, revision, "A rejected mutation must not announce a committed state")
    }

    func testOnDiskDeployedV1SchemaMigratesWithoutLosingBookOrAudio() throws {
        let root = try temporaryDirectory(); defer { try? FileManager.default.removeItem(at: root) }
        let databaseURL = root.appending(path: "deployed.store"), audioRoot = root.appending(path: "Audio")
        let bookID = "legacy-book"
        try autoreleasepool {
            let schema = Schema(versionedSchema: LibrarySchemaV1.self)
            let old = try ModelContainer(for: schema, configurations: [ModelConfiguration(schema: schema, url: databaseURL)])
            let context = ModelContext(old)
            let book = LibrarySchemaV1.LibraryBook(id: bookID, title: "My deployed library", author: "Legacy Author")
            book.tracksData = Data("[{\"filename\":\"chapter.wav\",\"title\":\"Chapter\",\"duration\":120}]".utf8)
            book.positionSeconds = 37.5; book.lastPlayedAt = Date(timeIntervalSince1970: 1_790_000_000)
            context.insert(book); try context.save()
        }
        let original = audioRoot.appending(path: bookID).appending(path: "chapter.wav")
        try FileManager.default.createDirectory(at: original.deletingLastPathComponent(), withIntermediateDirectories: true)
        let bytes = Data("legacy managed audio".utf8); try bytes.write(to: original)
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let upgraded = try ModelContainer(for: schema, migrationPlan: LibraryMigrationPlan.self,
            configurations: [ModelConfiguration(schema: schema, url: databaseURL)])
        let store = try LibraryStore(container: upgraded, audioRoot: audioRoot), book = try XCTUnwrap(store.books.first)
        XCTAssertEqual(book.id, bookID); XCTAssertEqual(book.title, "My deployed library")
        XCTAssertEqual(book.positionSeconds, 37.5); XCTAssertEqual(book.durationSeconds, 120)
        XCTAssertTrue(store.hasAudio(book)); XCTAssertEqual(try Data(contentsOf: original), bytes)
        XCTAssertTrue(try rootJSON(store.exportBackup())["books"]?.array?.count == 1)
    }
}
