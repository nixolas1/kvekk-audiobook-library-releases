import XCTest
import SwiftData
@testable import MyAudiobooks

@MainActor final class RatingFoundationTests: XCTestCase {
    private func library() throws -> LibraryStore {
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let container = try ModelContainer(for: schema, migrationPlan: LibraryMigrationPlan.self, configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        return try LibraryStore(container: container, audioRoot: URL.temporaryDirectory.appending(path: UUID().uuidString))
    }
    private func source(_ id: String = "one", source: String = "goodreads") -> SourceBook {
        SourceBook(sourceID: source, bookID: id, title: "A Real Work", author: "Author Name", summary: "", coverURL: nil, series: nil, narrator: nil, releaseDate: nil, durationSeconds: 0, sizeBytes: 0, price: nil, availability: nil, tags: [])
    }
    func testCatalogCompletionIsExplicitAndUndoRestoresTasteAndInterestWithoutListening() throws {
        let store = try library(), book = source()
        try store.toggleInterested(book)
        try store.setFeedback(workKey: book.workKey, bookJSON: book.portableFeedbackJSON(), verdict: "liked")
        XCTAssertTrue(store.books.isEmpty)
        let undo = try store.rateFinishedBook(book, verdict: "disliked", explicitCompletion: true)
        let status = try XCTUnwrap(store.books.first)
        XCTAssertTrue(status.isReadStatusOnly)
        XCTAssertTrue(status.finished)
        XCTAssertNil(status.lastPlayedAt)
        XCTAssertEqual(status.positionSeconds, 0)
        XCTAssertTrue(store.isInterested(book))
        XCTAssertEqual(store.feedback(for: book), "disliked")
        try store.undoDiscoveryMutation(undo)
        XCTAssertTrue(store.books.isEmpty)
        XCTAssertTrue(store.isInterested(book))
        XCTAssertEqual(store.feedback(for: book), "liked")
        try store.toggleInterested(book)
        XCTAssertFalse(store.isInterested(book))
    }

    func testCatalogCompletionUsesTheSelectedEditionAndRetainedAliasOnly() throws {
        let store = try library()
        let saved = LibraryBook(title: "A Real Work", author: "Author Name")
        saved.sourceID = "audible.owned"; saved.sourceBookID = "save"
        let audio = LibraryBook(title: saved.title, author: saved.author,
                                tracks: [AudioTrack(filename: "audio.m4b", title: "One", duration: 60)])
        audio.sourceID = "audiobookbay"; audio.sourceBookID = "copy"; audio.positionSeconds = 18
        let other = LibraryBook(title: saved.title, author: saved.author)
        other.sourceID = "elsewhere"; other.sourceBookID = "second"
        for book in [saved, audio, other] { store.context.insert(book) }
        try store.context.save(); try store.reload()
        let rows = CatalogSearchLocalSnapshot.presented(in: store)
        XCTAssertEqual(Set(rows.map(\.id)), [audio.id, other.id])
        XCTAssertEqual(rows.first { $0.id == audio.id }?.aliasID, saved.id)
        let undo = try store.rateFinishedBook(saved.sourceSeed, verdict: "liked", explicitCompletion: true, savedID: audio.id)
        XCTAssertTrue(saved.finished && audio.finished)
        XCTAssertFalse(other.finished)
        let unread = try store.setCatalogReadWithUndo(saved.sourceSeed, finished: false, savedID: audio.id)
        XCTAssertFalse(saved.finished || audio.finished)
        try store.undoDiscoveryMutation(unread)
        XCTAssertTrue(saved.finished && audio.finished)
        try store.undoDiscoveryMutation(undo)
        XCTAssertTrue(saved.finished && audio.finished, "A later completion choice revokes the rating's authority.")
        XCTAssertEqual(audio.positionSeconds, 18)
        XCTAssertFalse(other.finished)
        XCTAssertThrowsError(try store.rateFinishedBook(saved.sourceSeed, verdict: "liked", explicitCompletion: true, savedID: "removed"))
    }

    func testEditionSwitchPreservesOriginalBaselineAndClearRemovesPristineRatingAddition() throws {
        let store = try library(), first = source(), edition = source("two", source: "archive")
        _ = try store.rateFinishedBook(first, verdict: "liked")
        XCTAssertEqual(store.books.count, 1); XCTAssertTrue(store.books[0].finished)
        _ = try store.rateFinishedBook(edition, verdict: "disliked")
        XCTAssertEqual(store.books.count, 1)
        _ = try store.rateFinishedBook(first, verdict: nil)
        XCTAssertTrue(store.books.isEmpty)
    }
    func testClearPreservesPlaybackBookmarksAndIndependentSave() throws {
        let store = try library(), book = source()
        _ = try store.rateFinishedBook(book, verdict: "liked")
        let saved = try XCTUnwrap(store.books.first)
        saved.positionSeconds = 15; saved.lastPlayedAt = Date()
        _ = try store.addBookmark(bookID: saved.id, trackIndex: 0, positionSeconds: 15)
        _ = try store.acquisitionTarget(for: book)
        _ = try store.rateFinishedBook(book, verdict: nil)
        XCTAssertEqual(store.books.first?.id, saved.id)
        XCTAssertEqual(saved.positionSeconds, 15); XCTAssertTrue(saved.finished)
    }
    func testIndependentUnchangedSaveRetainsMembershipAndExplicitCompletionWinsUndo() throws {
        let store = try library(), book = source()
        let undo = try store.rateFinishedBook(book, verdict: "liked")
        let saved = try store.acquisitionTarget(for: book)
        store.setFinished(saved, true)
        try store.undoFinishedRating(undo, source: book)
        XCTAssertEqual(store.books.first?.id, saved.id); XCTAssertTrue(saved.finished)
        XCTAssertNil(store.feedback(for: book))
    }
    func testUndoClearRestoresPristineRecordButDoesNotReplaceLaterSavedEdition() throws {
        let store = try library(), book = source()
        _ = try store.rateFinishedBook(book, verdict: "liked")
        let original = try XCTUnwrap(store.books.first?.id)
        let clear = try store.rateFinishedBook(book, verdict: nil)
        XCTAssertTrue(store.books.isEmpty)
        try store.undoFinishedRating(clear, source: book)
        XCTAssertEqual(store.books.first?.id, original)
        XCTAssertEqual(store.feedback(for: book), "liked")
    }
    func testUndoRestoresHiddenFeedbackAndKeepsLaterPlayback() throws {
        let store = try library(), book = source()
        try store.setFeedback(workKey: book.workKey, bookJSON: book.portableFeedbackJSON(), verdict: "hidden")
        let undo = try store.rateFinishedBook(book, verdict: "liked")
        let saved = try XCTUnwrap(store.books.first)
        saved.positionSeconds = 42; saved.lastPlayedAt = Date()
        try store.undoFinishedRating(undo, source: book)
        XCTAssertEqual(store.feedback(for: book), "hidden")
        XCTAssertEqual(saved.positionSeconds, 42); XCTAssertTrue(saved.finished)
    }
    func testUndoClearDoesNotReplaceIndependentNewEdition() throws {
        let store = try library(), book = source()
        _ = try store.rateFinishedBook(book, verdict: "liked")
        let undo = try store.rateFinishedBook(book, verdict: nil)
        let independent = try store.acquisitionTarget(for: source("two", source: "archive"))
        try store.undoFinishedRating(undo, source: book)
        XCTAssertEqual(store.books.map(\.id), [independent.id]); XCTAssertFalse(independent.finished)
    }
    func testInterestedPortableRoundTripIsSeparateAndIdempotent() throws {
        let first = try library(), second = try library(), book = source()
        try first.toggleInterested(book)
        let data = try first.exportBackup()
        _ = try second.restoreBackup(data, restoreSettings: false)
        _ = try second.restoreBackup(data, restoreSettings: false)
        XCTAssertEqual(second.interestedBooks.count, 1)
        XCTAssertTrue(second.books.isEmpty); XCTAssertNil(second.feedback(for: book))
    }
    func testImportedLegacyFeedbackNeverGrantsRemovalAuthorityAndExportStripsLocalAuthority() throws {
        let store = try library(), book = source()
        _ = try store.acquisitionTarget(for: book)
        try store.setFeedback(workKey: book.workKey, bookJSON: book.portableFeedbackJSON(), verdict: "liked")
        _ = try store.rateFinishedBook(book, verdict: nil)
        XCTAssertEqual(store.books.count, 1)
        _ = try store.rateFinishedBook(book, verdict: "liked")
        let export = String(decoding: try store.exportBackup(), as: UTF8.self)
        XCTAssertFalse(export.contains("discoveryLocal")); XCTAssertFalse(export.contains("fingerprint"))
        let old = try JSONDecoder().decode(StoredLibraryState.self, from: Data("{}".utf8))
        XCTAssertNil(old.discoveryLocal)
    }
    func testExportRemovesImportedAndroidAuthorityWithoutDroppingOtherMetadata() throws {
        let store = try library(), book = source()
        var metadata = try JSONDecoder().decode([String: JSONValue].self, from: Data(book.portableFeedbackJSON().utf8))
        metadata["_kvekkFinishedRatingOrigin"] = .object(["records": .array([])])
        metadata["_kvekkRatingEvent"] = .string("local-event")
        metadata["customFact"] = .string("kept")
        try store.setFeedback(workKey: book.workKey, bookJSON: String(decoding: JSONEncoder().encode(metadata), as: UTF8.self), verdict: "liked")
        let exported = try PortableBackup.decode(store.exportBackup())
        let json = try XCTUnwrap(exported.feedback.first?["bookJson"]?.string)
        XCTAssertFalse(json.contains("_kvekkFinishedRatingOrigin")); XCTAssertFalse(json.contains("_kvekkRatingEvent"))
        XCTAssertTrue(json.contains("customFact"))
    }
    func testRapidOptimisticRatingFailureRollsBackToLastDurableVerdict() async throws {
        let store = try library(), book = source()
        let actions = DiscoveryRatingActions(library: store) { book, verdict in
            if verdict == "disliked" { throw SourceError.invalid("Fixture persistence failure") }
            return try store.rateFinishedBook(book, verdict: verdict)
        }
        actions.rate(book, verdict: "liked"); actions.rate(book, verdict: "disliked")
        XCTAssertEqual(actions.overrides[book.workKey]?.verdict, "disliked")
        await actions.settled()
        XCTAssertEqual(store.feedback(for: book), "liked")
        XCTAssertNil(actions.overrides[book.workKey]); XCTAssertNotNil(actions.error)
        actions.clearError(); XCTAssertNil(actions.error)
    }
    func testUndoQueuedAfterRapidDifferentBooksTargetsLastCommittedIntent() async throws {
        let store = try library(), first = source()
        let second = SourceBook(sourceID: "goodreads", bookID: "different", title: "Another Work", author: "Different Writer", summary: "", coverURL: nil, series: nil, narrator: nil, releaseDate: nil, durationSeconds: 0, sizeBytes: 0, price: nil, availability: nil, tags: [])
        let actions = DiscoveryRatingActions(library: store)
        actions.rate(first, verdict: "liked"); actions.rate(second, verdict: "liked"); actions.undoLast()
        await actions.settled()
        XCTAssertEqual(store.feedback(for: first), "liked"); XCTAssertNil(store.feedback(for: second))
    }
    func testInterestedIsSeparateAndOrderedWritesSurviveSessionExit() async throws {
        let store = try library(), book = source()
        try store.toggleInterested(book)
        XCTAssertTrue(store.isInterested(source("edition", source: "archive")))
        XCTAssertTrue(store.books.isEmpty); XCTAssertNil(store.feedback(for: book))
        let actions = DiscoveryRatingActions(library: store)
        actions.rate(book, verdict: "liked"); actions.rate(book, verdict: "disliked")
        await actions.settled()
        XCTAssertEqual(store.feedback(for: book), "disliked")
        XCTAssertEqual(store.books.count, 1)
        var session = DiscoveryRetainedPrefix(); session.reached("a"); session.reached("b")
        XCTAssertEqual(session.ordered(["c", "b", "a", "d", "c"]), ["a", "b", "c", "d"])
    }
}
