import MediaPlayer
import SwiftData
import UIKit
import XCTest
@testable import MyAudiobooks

/// These exercise the real library, local audio parser and shared player without
/// impersonating an entitled CarPlay scene or requiring an attached vehicle.
@MainActor final class CarPlayTests: XCTestCase {
    private func fixture() throws -> CarPlayLibrary {
        let root = URL.temporaryDirectory.appending(path: UUID().uuidString, directoryHint: .isDirectory)
        addTeardownBlock { try? FileManager.default.removeItem(at: root) }
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let container = try ModelContainer(for: schema, migrationPlan: LibraryMigrationPlan.self,
            configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        let store = try LibraryStore(container: container, audioRoot: root.appending(path: "Audio"))
        let name = "CarPlayTests." + UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: name))
        addTeardownBlock { defaults.removePersistentDomain(forName: name) }
        let player = PlaybackService(defaults: defaults)
        player.onCheckpoint = { [weak store] id, track, position in
            store?.checkpoint(bookID: id, trackIndex: track, position: position)
        }
        return CarPlayLibrary(store: store, player: player, covers: UserCoverStore(root: root))
    }

    @discardableResult
    private func add(_ title: String, to store: LibraryStore, parts: Int = 1) throws -> LibraryBook {
        let fixture = try XCTUnwrap(Bundle(for: Self.self).url(forResource: "chapters", withExtension: "m4b"))
        let tracks = (0..<parts).map { AudioTrack(filename: "\($0).m4b", title: "Part \($0 + 1)", duration: 3) }
        let book = LibraryBook(title: title, author: "A. Reader", tracks: tracks)
        store.context.insert(book)
        for url in store.urls(for: book) {
            try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
            try FileManager.default.copyItem(at: fixture, to: url)
        }
        try store.context.save()
        try store.reload()
        return book
    }

    private func waitForChapters(_ player: PlaybackService) async throws {
        let deadline = ContinuousClock.now + .seconds(5)
        while player.chapterLoading, ContinuousClock.now < deadline { try await Task.sleep(for: .milliseconds(20)) }
        XCTAssertFalse(player.chapterLoading)
    }

    func testContinueUsesWholeBookProgressAndOnlyCompleteDecodableLocalRecordings() async throws {
        let library = try fixture()
        defer { library.player.stop() }
        let store = library.store
        let empty = await library.catalog()
        XCTAssertTrue(empty.downloaded.isEmpty)
        try add("Metadata only", to: store, parts: 0)
        let missing = try add("Missing second part", to: store, parts: 2)
        try FileManager.default.removeItem(at: XCTUnwrap(store.urls(for: missing).last))
        let broken = try add("Undecodable", to: store)
        try Data("Not audio".utf8).write(to: XCTUnwrap(store.urls(for: broken).first))
        let unsafe = try add("Unsafe path", to: store, parts: 2)
        unsafe.tracks[0].filename = "../outside.m4b"
        let wrongSize = try add("Truncated", to: store)
        wrongSize.tracks[0].sizeBytes = 1
        let finished = try add("A completed book", to: store)
        finished.finished = true
        finished.lastPlayedAt = Date(timeIntervalSince1970: 300)
        let first = try add("Volume 10", to: store, parts: 2)
        first.trackIndex = 1
        first.positionSeconds = 1.5
        first.lastPlayedAt = Date(timeIntervalSince1970: 200)
        let earlier = try add("Volume 2", to: store)
        earlier.lastPlayedAt = Date(timeIntervalSince1970: 100)
        let catalog = await library.catalog()
        XCTAssertEqual(catalog.featuredTitle, "Continue listening")
        XCTAssertEqual(catalog.featured.map(\.id), [first.id, earlier.id])
        XCTAssertEqual(catalog.downloaded.map(\.id), [finished.id, earlier.id, first.id])
        XCTAssertEqual(catalog.recent.map(\.id), [finished.id])
        XCTAssertEqual(catalog.featured.first?.progress, 0.75)
        XCTAssertEqual(catalog.featured.first?.subtitle, "A. Reader · 75% listened")
        XCTAssertEqual(catalog.downloaded.first?.progress, 1)
        XCTAssertNil(CarPlayBook.fraction(track: 1, seconds: 1, durations: [0, 3]))
        XCTAssertNil(CarPlayBook.fraction(track: 2, seconds: 0, durations: [3, 3]))
        XCTAssertNil(CarPlayBook.fraction(track: 0, seconds: .nan, durations: [3]))
        XCTAssertEqual(CarPlayBook.fraction(track: 1, seconds: 99, durations: [3, 3]), 1)
    }

    func testVoiceLookupUsesOnlyReadableDownloadsAndAsksForSpecificMatches() async throws {
        let library = try fixture(), store = library.store
        defer { library.player.stop() }
        let exact = try add("Long Journey", to: store)
        exact.author = "Åsa Lind"
        let sequel = try add("The Long Journey Home", to: store)
        sequel.author = "Sam Taylor"
        let missing = try add("Missing volume", to: store, parts: 2)
        try FileManager.default.removeItem(at: XCTUnwrap(store.urls(for: missing).last))
        try add("Remote result", to: store, parts: 0)
        let catalog = await library.catalog()
        XCTAssertThrowsError(try LocalListeningSelection.resume.resolve(in: catalog)) {
            XCTAssertEqual($0 as? LocalListeningError, .noRecentBook)
        }
        XCTAssertEqual(try LocalListeningSelection.named(" LONG   journey ").resolve(in: catalog).id, exact.id)
        XCTAssertEqual(try LocalListeningSelection.named("asa lind").resolve(in: catalog).id, exact.id)
        XCTAssertEqual(try LocalListeningSelection.named("Long Journey by Asa Lind").resolve(in: catalog).id, exact.id)
        XCTAssertEqual(try LocalListeningSelection.named("Journey Taylor").resolve(in: catalog).id, sequel.id)
        XCTAssertThrowsError(try LocalListeningSelection.named("Journey").resolve(in: catalog)) {
            XCTAssertEqual($0 as? LocalListeningError, .ambiguous)
        }
        for query in ["Remote result", "Missing volume", "   ", "Unrelated"] {
            XCTAssertThrowsError(try LocalListeningSelection.named(query).resolve(in: catalog)) {
                XCTAssertEqual($0 as? LocalListeningError, .noMatch)
            }
        }
        XCTAssertNil(library.player.currentBookID)
        XCTAssertEqual(store.books.count, 4)
        let duplicate = try add("Long Journey", to: store)
        duplicate.author = "Åsa Lind"
        let editions = await library.catalog()
        XCTAssertThrowsError(try LocalListeningSelection.named("Long Journey by Asa Lind").resolve(in: editions)) {
            XCTAssertEqual($0 as? LocalListeningError, .sameTitleAndAuthor)
        }
    }

    func testVoiceResumeSharesVerifiedPlaybackAndRejectsSupersededCommands() async throws {
        let library = try fixture(), store = library.store, player = library.player
        defer { player.stop() }
        let first = try add("Earlier book", to: store)
        first.lastPlayedAt = Date(timeIntervalSince1970: 10)
        let latest = try add("Latest book", to: store, parts: 2)
        latest.lastPlayedAt = Date(timeIntervalSince1970: 20)
        latest.trackIndex = 1
        let finished = try add("Finished book", to: store)
        finished.lastPlayedAt = Date(timeIntervalSince1970: 30)
        finished.finished = true
        let old = LocalListeningRequest(library: library)
        let catalog = await library.catalog()
        let current = LocalListeningRequest(library: library)
        XCTAssertThrowsError(try old.play(.named("Earlier book"), in: catalog, current: library)) {
            XCTAssertTrue($0 is CancellationError)
        }
        XCTAssertNil(player.currentBookID)
        try current.play(.resume, in: catalog, current: library)
        XCTAssertEqual(player.currentBookID, latest.id)
        XCTAssertEqual(player.currentTrackIndex, 1)
        XCTAssertTrue(player.matchesLocalAudio(bookID: latest.id, files: store.urls(for: latest)))
        let pending = LocalListeningRequest(library: library)
        player.pause()
        XCTAssertThrowsError(try pending.play(.named("Earlier book"), in: catalog, current: library)) {
            XCTAssertTrue($0 is CancellationError)
        }
        XCTAssertEqual(player.currentBookID, latest.id)
        XCTAssertFalse(player.isPlaying)
    }

    func testVoiceSelectionRevalidatesCurrentLibraryMetadataAndAudioBeforePlayback() async throws {
        let library = try fixture(), store = library.store
        defer { library.player.stop() }
        let book = try add("The original title", to: store)
        let catalog = await library.catalog()
        let request = LocalListeningRequest(library: library)
        let named = LocalListeningSelection.named("original title")
        XCTAssertThrowsError(try request.play(named, in: catalog, current: nil)) {
            XCTAssertTrue($0 is CancellationError)
        }
        book.title = "A replacement title"
        XCTAssertThrowsError(try request.play(named, in: catalog, current: library)) {
            XCTAssertEqual($0 as? LocalListeningError, .unavailable)
        }
        book.title = "The original title"
        try FileManager.default.removeItem(at: XCTUnwrap(store.urls(for: book).first))
        XCTAssertThrowsError(try request.play(named, in: catalog, current: library)) {
            XCTAssertEqual($0 as? LocalListeningError, .unavailable)
        }
        XCTAssertNil(library.player.currentBookID)
    }

    func testStartShelfAndSavedJacketWithoutNetwork() async throws {
        let library = try fixture()
        defer { library.player.stop() }
        for index in 1...4 {
            let book = try add("Book \(index)", to: library.store)
            book.addedAt = Date(timeIntervalSince1970: Double(index))
        }
        let catalog = await library.catalog()
        XCTAssertEqual(catalog.featuredTitle, "Start listening")
        XCTAssertEqual(catalog.featured.map(\.title), ["Book 4", "Book 3", "Book 2"])
        XCTAssertEqual(catalog.recent.map(\.title), ["Book 1"])
        let first = try XCTUnwrap(catalog.featured.first)
        let covers = try XCTUnwrap(library.covers)
        let data = UIGraphicsImageRenderer(size: CGSize(width: 16, height: 16)).pngData { context in
            UIColor.systemBlue.setFill()
            context.fill(CGRect(x: 0, y: 0, width: 16, height: 16))
        }
        try await covers.replace(data: data, bookID: first.id, stillExists: { true })
        let cover = await library.savedCover(for: first)
        XCTAssertNotNil(cover)
        let other = await library.savedCover(for: catalog.featured[1])
        XCTAssertNil(other)
    }

    func testEmbeddedChapterSeekIsTrackRelativeDurableAndUsesExistingSkipPreferences() async throws {
        let library = try fixture(), player = library.player
        defer { player.stop() }
        let book = try add("A two-part book", to: library.store, parts: 2)
        let catalog = await library.catalog()
        let row = try XCTUnwrap(catalog.downloaded.first)
        library.store.checkpoint(bookID: book.id, trackIndex: 0, position: 0.5)
        try library.prepare(row)
        XCTAssertEqual(player.positionSeconds, 0.5, accuracy: 0.01)
        try await waitForChapters(player)
        let chapter = try XCTUnwrap(player.chapters.last)
        XCTAssertEqual(chapter.trackIndex, 1)
        XCTAssertEqual(chapter.startSeconds, 1.5, accuracy: 0.01)
        let target = CarPlayChapterTarget(book: row, index: player.chapters.count - 1, chapter: chapter)
        XCTAssertFalse(library.seek(target, elapsed: 0.25), "A seek must match the chapter actually on screen")
        XCTAssertTrue(library.seek(target))
        XCTAssertTrue(library.seek(target, elapsed: 0.5))
        XCTAssertEqual(player.currentTrackIndex, 1)
        XCTAssertEqual(player.positionSeconds, 2, accuracy: 0.01)
        XCTAssertFalse(player.isPlaying)
        let wholeBook = try XCTUnwrap(player.bookPositionSeconds)
        XCTAssertEqual(wholeBook, player.trackDurations[0] + 2, accuracy: 0.01)
        let reopened = try LibraryStore(container: library.store.context.container, audioRoot: library.store.audioRoot)
        let persisted = try XCTUnwrap(reopened.books.first)
        XCTAssertEqual(persisted.trackIndex, 1)
        XCTAssertEqual(persisted.positionSeconds, 2, accuracy: 0.01)
        var preferences = player.preferences
        preferences.backwardSeconds = 2
        preferences.forwardSeconds = 1
        player.applyPreferences(preferences)
        player.handleRemoteSkip(forward: false)
        XCTAssertEqual(try XCTUnwrap(player.bookPositionSeconds), wholeBook - 2, accuracy: 0.01)
        player.handleRemoteSkip(forward: true)
        XCTAssertEqual(try XCTUnwrap(player.bookPositionSeconds), wholeBook - 1, accuracy: 0.01)
        var info: [String: Any] = [MPNowPlayingInfoPropertyElapsedPlaybackTime: wholeBook]
        CarPlaySceneDelegate.decorate(&info, player: player)
        XCTAssertEqual(info[MPNowPlayingInfoPropertyElapsedPlaybackTime] as? Double, wholeBook)
        XCTAssertFalse(CarPlaySceneDelegate.seek(to: 1, player: player))
    }

    func testStaleSelectionMissingAudioAndSameIDRelinkCannotRedirectPlayback() async throws {
        let library = try fixture(), player = library.player
        defer { player.stop() }
        let first = try add("First", to: library.store, parts: 2)
        let second = try add("Second", to: library.store)
        let catalog = await library.catalog()
        let a = try XCTUnwrap(catalog.downloaded.first { $0.id == first.id })
        let b = try XCTUnwrap(catalog.downloaded.first { $0.id == second.id })
        try library.prepare(a)
        try await waitForChapters(player)
        let chapter = try XCTUnwrap(player.chapters.first)
        let stale = CarPlayChapterTarget(book: a, index: 0, chapter: chapter)
        XCTAssertFalse(library.seek(.init(book: a, index: -1, chapter: chapter)))
        var changed = chapter
        changed.startSeconds += 0.5
        XCTAssertFalse(library.seek(.init(book: a, index: 0, chapter: changed)))
        try library.prepare(b)
        try await waitForChapters(player)
        player.seek(to: 0.75)
        XCTAssertFalse(library.seek(stale))
        try FileManager.default.removeItem(at: XCTUnwrap(a.files.last))
        XCTAssertThrowsError(try library.prepare(a))
        XCTAssertEqual(player.currentBookID, second.id)
        XCTAssertEqual(player.positionSeconds, 0.75, accuracy: 0.01)
        let replacement = UUID().uuidString
        try FileManager.default.copyItem(at: XCTUnwrap(b.files.first).deletingLastPathComponent(),
            to: library.store.audioRoot.appending(path: replacement, directoryHint: .isDirectory))
        second.audioDirectory = replacement
        XCTAssertTrue(library.store.hasAudio(second))
        XCTAssertThrowsError(try library.prepare(b))
        XCTAssertFalse(library.seek(.init(book: b, index: 0, chapter: try XCTUnwrap(player.chapters.first))))
        XCTAssertEqual(player.positionSeconds, 0.75, accuracy: 0.01)
    }

    func testClockClampsChapterOffsetsAndRejectsInvalidBounds() throws {
        let chapter = PlaybackChapter(title: "Second", trackIndex: 1, startSeconds: 20, endSeconds: 60)
        let clock = try XCTUnwrap(CarPlayChapterClock(chapter: chapter, track: 1, seconds: 29, trackDuration: 70))
        XCTAssertEqual(clock.elapsed, 9)
        XCTAssertEqual(clock.trackPosition(for: 7), 27)
        XCTAssertEqual(clock.trackPosition(for: -9), 20)
        XCTAssertEqual(clock.trackPosition(for: 400), 60)
        XCTAssertNil(clock.trackPosition(for: .infinity))
        XCTAssertNil(CarPlayChapterClock(chapter: chapter, track: 0, seconds: 29, trackDuration: 70))
        XCTAssertNil(CarPlayChapterClock(chapter: chapter, track: 1, seconds: .nan, trackDuration: 70))
        XCTAssertNil(CarPlayChapterClock(chapter: chapter, track: 1, seconds: 29, trackDuration: 30))
    }

    func testChapterPagesOpenAtCurrentChapterAndRetainEveryEarlierAndLaterItem() {
        let opened = CarPlayPage.range(count: 108, index: 79, origin: 78, limit: 12)
        XCTAssertEqual(opened, 78..<90)
        XCTAssertEqual(CarPlayPage.range(count: 108, index: 77, origin: 78, limit: 12), 66..<78)
        XCTAssertEqual(CarPlayPage.range(count: 108, index: 0, origin: 78, limit: 12), 0..<6)
        XCTAssertEqual(CarPlayPage.range(count: 108, index: 107, origin: 78, limit: 12), 102..<108)
        XCTAssertTrue(CarPlayPage.range(count: 0, index: 0, origin: 0, limit: 12).isEmpty)
        XCTAssertEqual(CarPlayPage.range(count: 2, index: 10, origin: 0, limit: 1), 1..<2)
    }
}
