import SwiftData
import XCTest
@testable import MyAudiobooks

final class PlaybackParityPresentationTests: XCTestCase {
    func testLegacyPreferencesGetAndroidThreeClockDefaults() throws {
        let prefs = try JSONDecoder().decode(PlaybackPreferences.self, from: Data(#"{"rate":1.25,"timeMode":"book"}"#.utf8))
        XCTAssertEqual(prefs.leftTime, .chapterElapsed)
        XCTAssertEqual(prefs.middleTime, .bookRemaining)
        XCTAssertEqual(prefs.rightTime, .chapterDuration)
        XCTAssertFalse(prefs.adjustTimeForRate)
        XCTAssertEqual(prefs.rate, 1.25)
    }
    func testCustomClockSlotsRoundTripAndUnknownChoiceUsesDefault() throws {
        var prefs = PlaybackPreferences()
        prefs.leftTime = .hidden; prefs.middleTime = .bookDuration; prefs.rightTime = .chapterRemaining
        XCTAssertEqual(try JSONDecoder().decode(PlaybackPreferences.self, from: JSONEncoder().encode(prefs)), prefs)
        let future = try JSONDecoder().decode(PlaybackPreferences.self, from: Data(#"{"leftTime":"FUTURE"}"#.utf8))
        XCTAssertEqual(future.leftTime, .chapterElapsed)
    }
    func testListeningTimeOnlyAdjustsRemainingClocks() {
        func text(_ kind: PlayerTimeDisplay, listening: Bool = true) -> String {
            PlayerTimePresentation.text(kind, elapsed: 60, duration: 180, bookElapsed: 3600, bookDuration: 7200, rate: 2, listeningTime: listening)
        }
        XCTAssertEqual(text(.chapterElapsed), "1:00")
        XCTAssertEqual(text(.chapterDuration), "3:00")
        XCTAssertEqual(text(.chapterRemaining), "−1:00")
        XCTAssertEqual(text(.chapterRemaining, listening: false), "−2:00")
        XCTAssertEqual(text(.bookRemaining), "30 min left")
        XCTAssertEqual(text(.bookDuration), "2:00:00")
        XCTAssertEqual(text(.hidden), "")
    }
    func testUnknownClockNeverInventsDuration() {
        XCTAssertEqual(PlayerTimePresentation.text(.bookRemaining, elapsed: 3, duration: nil, bookElapsed: nil, bookDuration: nil, rate: 1, listeningTime: false), "--:--")
        XCTAssertEqual(PlayerTimePresentation.length(89), "1 min")
        XCTAssertEqual(PlayerTimePresentation.length(90), "2 min")
        XCTAssertEqual(PlayerTimePresentation.speedLabel(1.25), "1.25×")
        XCTAssertEqual(PlayerSettingChoices.speed(1.276), 1.3, accuracy: 0.001)
        XCTAssertEqual(PlayerSettingChoices.sleepMinutes, [5,10,15,20,25,30,40,50,60,75,90,120,150,180])
    }
    func testHistoryReturnLabelsUseCurrentChapterAndDirection() {
        let current = PlaybackLocation(trackIndex: 0, positionSeconds: 30, chapterTitle: "One")
        XCTAssertEqual(PlaybackHistoryPresentation.returnLabel(target: .init(trackIndex: 0, positionSeconds: 20, chapterTitle: "One"), current: current), "10 sec back")
        XCTAssertEqual(PlaybackHistoryPresentation.returnLabel(target: .init(trackIndex: 0, positionSeconds: 40, chapterTitle: "One"), current: current), "10 sec forward")
        XCTAssertEqual(PlaybackHistoryPresentation.returnLabel(target: .init(trackIndex: 1, positionSeconds: 0, chapterTitle: "Two"), current: current), "Two")
    }
}

@MainActor final class PlaybackParityRecordPresentationTests: XCTestCase {
    private func withStore(_ body: (LibraryStore, LibraryBook) throws -> Void) throws {
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let container = try ModelContainer(for: schema, migrationPlan: LibraryMigrationPlan.self, configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        let root = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let store = try LibraryStore(container: container, audioRoot: root)
        let book = LibraryBook(title: "Record test", author: "Author")
        store.context.insert(book); try store.context.save(); try store.reload()
        try body(store, book)
    }
    func testJournalOrderSurvivesClockGoingBackwardsAndLaterInsert() throws {
        try withStore { store, book in
            let newerClock = PlaybackHistoryEvent(bookID: book.id, kind: "play", occurredAt: Date(timeIntervalSince1970: 200), location: .init(trackIndex: 0, positionSeconds: 1))
            let laterAction = PlaybackHistoryEvent(bookID: book.id, kind: "pause", occurredAt: Date(timeIntervalSince1970: 100), location: .init(trackIndex: 0, positionSeconds: 2))
            try store.recordHistory(event: newerClock); try store.recordHistory(event: laterAction)
            XCTAssertEqual(store.history(for: book.id).map(\.id), [laterAction.id, newerClock.id])
            try store.recordHistory(event: .init(bookID: book.id, kind: "seek", occurredAt: Date(timeIntervalSince1970: 50), location: .init(trackIndex: 0, positionSeconds: 3)))
            XCTAssertEqual(Array(store.history(for: book.id).suffix(2)).map(\.id), [laterAction.id, newerClock.id])
        }
    }
    func testCanonicalStoredJournalDisplaysNewestFirstWithoutClockSorting() throws {
        try withStore { store, book in
            let first = PlaybackHistoryEvent(bookID: book.id, kind: "pause", occurredAt: Date(timeIntervalSince1970: 100), location: .init(trackIndex: 0, positionSeconds: 2))
            let second = PlaybackHistoryEvent(bookID: book.id, kind: "play", occurredAt: Date(timeIntervalSince1970: 200), location: .init(trackIndex: 0, positionSeconds: 1))
            var state = try store.readState(); state.history = [first, second]; try store.writeState(state)
            XCTAssertEqual(store.history(for: book.id).map(\.id), [second.id, first.id])
        }
    }
    func testBookmarkEditingTrimsNamePreservesNoteAndKeepsPosition() throws {
        try withStore { store, book in
            let mark = try store.addBookmark(bookID: book.id, trackIndex: 0, positionSeconds: 37, title: "  First  ")
            try store.updateBookmark(id: mark.id, title: "  Renamed  ", note: "  Details  ")
            let changed = try XCTUnwrap(store.bookmarks(for: book.id).first)
            XCTAssertEqual(changed.title, "Renamed"); XCTAssertEqual(changed.note, "  Details  "); XCTAssertEqual(changed.positionSeconds, 37)
            try store.updateBookmark(id: mark.id, title: " \n ", note: "")
            XCTAssertEqual(store.bookmarks(for: book.id).first?.title, "0:37")
            XCTAssertThrowsError(try store.updateBookmark(id: mark.id, title: String(repeating: "x", count: 10_001), note: ""))
            XCTAssertThrowsError(try store.updateBookmark(id: mark.id, title: "Name", note: String(repeating: "x", count: 100_001)))
        }
    }
}
