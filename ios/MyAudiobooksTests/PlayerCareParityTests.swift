import SwiftData
import XCTest
@testable import MyAudiobooks

@MainActor final class PlayerCareParityTests: XCTestCase {
    private func library() throws -> LibraryStore {
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let container = try ModelContainer(for: schema, migrationPlan: LibraryMigrationPlan.self, configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        return try LibraryStore(container: container)
    }
    private func book(_ store: LibraryStore) throws -> LibraryBook {
        try store.saveCatalogBook(sourceID: "fixture", sourceBookID: UUID().uuidString, title: "Original book", author: "QA author", summary: "", coverURL: nil, series: nil, narrator: nil, releaseDate: nil, durationSeconds: 0, sizeBytes: 0)
    }
    func testBookmarkRenameKeepsCapturedPositionAndOtherBookmarks() throws {
        let store = try library(), saved = try book(store)
        let mark = try store.addBookmark(bookID: saved.id, trackIndex: 2, positionSeconds: 45, note: "Original note", title: "Original name")
        let original = try XCTUnwrap(store.bookmarks(for: saved.id).first { $0.id == mark.id })
        let other = try store.addBookmark(bookID: saved.id, trackIndex: 0, positionSeconds: 9, note: String(repeating: "a", count: 600), title: "Other")
        try store.updateBookmark(id: mark.id, title: "Renamed", note: "New note")
        let result = try XCTUnwrap(store.bookmarks(for: saved.id).first { $0.id == mark.id })
        XCTAssertEqual(result.title, "Renamed"); XCTAssertEqual(result.note, "New note")
        XCTAssertEqual(result.trackIndex, 2); XCTAssertEqual(result.positionSeconds, 45); XCTAssertEqual(result.createdAt, original.createdAt)
        XCTAssertEqual(store.bookmarks(for: saved.id).first { $0.id == other.id }?.note.count, 600)
        try store.updateBookmark(id: mark.id, title: " ", note: "New note")
        XCTAssertEqual(store.bookmarks(for: saved.id).first { $0.id == mark.id }?.title, "0:45")
        try store.removeBookmark(id: mark.id)
        XCTAssertEqual(store.bookmarks(for: saved.id).map(\.id), [other.id])
    }
    func testLegacyHistoryMigratesOncePreservingPriorDisplayOrder() throws {
        let newest = PlaybackHistoryEvent(id: "new", bookID: "book", kind: "pause", occurredAt: Date(timeIntervalSince1970: 200), location: PlaybackLocation(trackIndex: 0, positionSeconds: 2))
        let older = PlaybackHistoryEvent(id: "old", bookID: "book", kind: "play", occurredAt: Date(timeIntervalSince1970: 100), location: PlaybackLocation(trackIndex: 0, positionSeconds: 1))
        let encoded = try JSONEncoder().encode([newest, older])
        let historyJSON = try XCTUnwrap(String(data: encoded, encoding: .utf8))
        let legacy = Data(("{\"history\":" + historyJSON + "}").utf8)
        let migrated = try JSONDecoder().decode(StoredLibraryState.self, from: legacy)
        XCTAssertEqual(migrated.history.map(\.id), ["old", "new"])
        let reopened = try JSONDecoder().decode(StoredLibraryState.self, from: JSONEncoder().encode(migrated))
        XCTAssertEqual(reopened.history, migrated.history)
        XCTAssertEqual(reopened.historyJournalVersion, 1)
    }
    func testNewHistoryOrderAndRetentionIgnoreWallClockCorrections() throws {
        let store = try library(), saved = try book(store)
        var state = try store.readState()
        state.history = (0..<2000).map { i in PlaybackHistoryEvent(id: String(i), bookID: saved.id, kind: "play", occurredAt: Date(timeIntervalSince1970: Double(i + 1000)), location: PlaybackLocation(trackIndex: 0, positionSeconds: Double(i))) }
        try store.writeState(state)
        let latest = PlaybackHistoryEvent(id: "clock-back", bookID: saved.id, kind: "sleep_snooze", occurredAt: Date(timeIntervalSince1970: 1), location: PlaybackLocation(trackIndex: 0, positionSeconds: 7))
        try store.recordHistory(event: latest)
        let rows = store.history(for: saved.id)
        XCTAssertEqual(rows.count, 2000); XCTAssertEqual(rows.first?.id, "clock-back")
        XCTAssertFalse(rows.contains { $0.id == "0" }); XCTAssertEqual(rows[1].id, "1999")
        XCTAssertEqual(PlaybackHistoryPresentation.title("sleep_snooze"), "Snoozed sleep timer")
        let reopened = try JSONDecoder().decode(StoredLibraryState.self, from: JSONEncoder().encode(store.readState()))
        XCTAssertEqual(reopened.history.last?.id, "clock-back")
    }
    func testBackupAppliesAndroidTimeMetadataAndAllSortChoicesWithoutLocalIDs() throws {
        let store = try library(); _ = try book(store)
        let suite = "PlayerCare." + UUID().uuidString, defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let player = PlaybackService(defaults: defaults)
        try store.updatePortablePreferences(settings: ["hideNowPlayingMetadata": .bool(true), "librarySort": .string("RELEASE_DATE"), "leftTime": .string("BOOK_ELAPSED"), "middleTime": .string("HIDDEN"), "rightTime": .string("CHAPTER_REMAINING")])
        _ = BackupPreferencesAdapter.apply(store: store, player: player, currentAppearance: "dark", defaults: defaults)
        XCTAssertEqual(defaults.string(forKey: "library.sort"), "release")
        XCTAssertTrue(player.preferences.hideNowPlayingMetadata)
        XCTAssertEqual(player.preferences.leftTime, .bookElapsed); XCTAssertEqual(player.preferences.middleTime, .hidden); XCTAssertEqual(player.preferences.rightTime, .chapterRemaining)
        for (native, portable) in [("release", "RELEASE_DATE"), ("duration", "DURATION"), ("size", "SIZE"), ("played", "RECENT"), ("title", "TITLE"), ("author", "AUTHOR"), ("added", "ADDED")] {
            defaults.set(native, forKey: "library.sort")
            try BackupPreferencesAdapter.capture(store: store, player: player, appearance: "dark", defaults: defaults)
            XCTAssertEqual(store.portableSettings["librarySort"]?.string, portable)
            XCTAssertEqual(BackupPreferencesAdapter.nativeSort(portable), native)
        }
        let copy = try PortableBackup.decode(store.exportBackup())
        XCTAssertEqual(copy.root["settings"]?.object?["hideNowPlayingMetadata"]?.bool, true)
        XCTAssertEqual(copy.root["settings"]?.object?["middleTime"]?.string, "HIDDEN")
    }
    func testTimeChoicesRespectUnknownDurationsHiddenAndListeningRate() throws {
        func text(_ choice: PlayerTimeChoice, duration: Double? = 100, rate: Double = 2) -> String {
            choice.text(chapterElapsed: 20, chapterDuration: duration, bookElapsed: 120, bookDuration: duration.map { $0 + 200 }, speed: rate, listeningTime: true)
        }
        XCTAssertEqual(text(.chapterElapsed), "0:20"); XCTAssertEqual(text(.chapterRemaining), "−0:40")
        XCTAssertEqual(text(.chapterDuration), "1:40"); XCTAssertEqual(text(.bookElapsed), "2:00")
        XCTAssertEqual(text(.bookRemaining), "1:30 left"); XCTAssertEqual(text(.bookDuration), "5:00")
        XCTAssertEqual(text(.hidden), ""); XCTAssertEqual(text(.bookRemaining, duration: nil), "--:--")
        XCTAssertEqual(text(.chapterRemaining, duration: .nan), "--:--"); XCTAssertEqual(text(.chapterRemaining, rate: .nan), "−1:20")
        let legacy = try JSONDecoder().decode(PlaybackPreferences.self, from: Data("{\"timeMode\":\"book\",\"leftTime\":\"INVALID\"}".utf8))
        XCTAssertEqual(legacy.timeMode, "book"); XCTAssertEqual(legacy.leftTime, .chapterElapsed)
        XCTAssertEqual(legacy.middleTime, .bookRemaining); XCTAssertEqual(legacy.rightTime, .chapterDuration)
    }
    func testMissingValuesSortLastAndTiesAreDeterministic() {
        func row(_ id: String, title: String, release: String?, duration: Double, size: Int64) -> LibraryProjectionRow {
            LibraryProjectionRow(id: id, title: title, author: "QA", searchable: "", source: "fixture", finished: false, audio: false, added: .distantPast, played: .distantPast, seriesKey: "", seriesPosition: 0, release: release, duration: duration, size: size)
        }
        let rows = [row("unknown", title: "A", release: "2025-02-30", duration: 0, size: 0), row("b", title: "Same", release: "2025-01-02", duration: 10, size: 30), row("a", title: "Same", release: "2025-01-02", duration: 10, size: 30), row("new", title: "Z", release: "2026-01-01", duration: 20, size: 50)]
        func ids(_ sort: String) -> [String] { PreparedLibraryProjection.prepare(rows: rows, query: "", status: "all", source: "all", sort: sort).ids }
        XCTAssertEqual(ids("release"), ["new", "a", "b", "unknown"])
        XCTAssertEqual(ids("duration"), ["a", "b", "new", "unknown"])
        XCTAssertEqual(ids("size"), ["new", "a", "b", "unknown"])
        XCTAssertEqual(ids("played"), [])
        XCTAssertEqual(PreparedLibraryProjection.validRelease("2024-02-29"), "2024-02-29")
        XCTAssertNil(PreparedLibraryProjection.validRelease("1900-02-29"))
    }
    func testSupportPreviewAndBundledNoticesAreOfflineAndMinimal() {
        let bundle = ProcessInfo.processInfo.environment["MYAUDIOBOOKS_TEST_APP_BUNDLE"].flatMap { Bundle(path: $0) } ?? Bundle.main
        XCTAssertEqual(bundle.bundleIdentifier, "app.mybooks.ios", "Resources must come from the actual built app")
        let preview = SupportDiagnostics.preview(bundle: bundle, systemVersion: "26.5")
        XCTAssertTrue(preview.text.contains("26.5"))
        XCTAssertEqual(SupportDiagnostics.preview(bundle: bundle, systemVersion: "secret/path user@example.org").systemVersion, "Unknown")
        for notice in BundledNotice.all { XCTAssertFalse((notice.text(bundle: bundle) ?? "").isEmpty, notice.filename) }
    }
}
