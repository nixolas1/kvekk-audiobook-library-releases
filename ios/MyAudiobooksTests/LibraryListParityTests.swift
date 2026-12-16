import AVFoundation
import SwiftData
import XCTest
@testable import MyAudiobooks

@MainActor final class LibraryListParityTests: XCTestCase {
    private func temporaryDirectory() throws -> URL {
        let url = URL.temporaryDirectory.appending(path: UUID().uuidString)
        try FileManager.default.createDirectory(at: url, withIntermediateDirectories: true)
        addTeardownBlock { try? FileManager.default.removeItem(at: url) }
        return url
    }
    private func database() throws -> ModelContainer {
        let schema = Schema(versionedSchema: LibrarySchema.self)
        return try ModelContainer(for: schema, migrationPlan: LibraryMigrationPlan.self,
                                  configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
    }
    private func library() throws -> LibraryStore {
        try LibraryStore(container: database(), audioRoot: temporaryDirectory())
    }
    private func source(_ id: String, source: String = "fixture", title: String? = nil,
                        narrator: String? = nil, series: String? = nil) -> SourceBook {
        SourceBook(sourceID: source, bookID: id, title: title ?? "Book \(id)", author: "Author Fixture", summary: "",
                   coverURL: nil, series: series, narrator: narrator, releaseDate: nil,
                   durationSeconds: 123, sizeBytes: 456, price: nil, availability: nil, tags: [])
    }

    func testExistingOnDiskLibraryKeepsUnknownDateAndRestoresSelectedListAfterRelaunch() throws {
        let root = try temporaryDirectory(), url = TemporaryLibraryDatabase.makeURL()
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let model = try ModelContainer(for: schema, migrationPlan: LibraryMigrationPlan.self,
            configurations: [ModelConfiguration(schema: schema, url: url)])
        let context = ModelContext(model)
        let legacy = LibraryBook(id: "legacy", title: "Existing book")
        legacy.addedAt = Date(timeIntervalSince1970: 0)
        legacy.finished = true
        legacy.positionSeconds = 57
        context.insert(legacy)
        context.insert(LibraryState(payload: Data(#"{"portable":{"settings":{"future":true}},"history":[]}"#.utf8)))
        try context.save()
        let store = try LibraryStore(container: model, audioRoot: root)
        XCTAssertTrue(store.libraryLists.isEmpty)
        XCTAssertFalse(try XCTUnwrap(store.books.first).isReadStatusOnly)
        let list = try store.createLibraryList(name: "  Family listening  ", bookIDs: ["legacy"])
        try store.selectLibraryList(list.id)
        let opened = try LibraryStore(container: model, audioRoot: root)
        XCTAssertEqual(opened.selectedLibraryListID, list.id)
        XCTAssertEqual(opened.libraryLists.first?.name, "Family listening")
        XCTAssertEqual(opened.listIDs(for: "legacy"), [list.id])
        XCTAssertEqual(opened.books.first?.positionSeconds, 57)
        XCTAssertEqual(opened.books.first?.finished, true)
        XCTAssertEqual(opened.portableSettings["future"], .bool(true))
        try opened.deleteLibraryList(id: list.id)
        XCTAssertNil(opened.selectedLibraryListID)
        XCTAssertEqual(opened.books.count, 1)
        XCTAssertTrue(opened.listIDs(for: "legacy").isEmpty)
    }

    func testLaunchChecksTheMostRecentListenBeforeEligibilityAndResolvesItsExactAlias() throws {
        let store = try library()
        func recording(_ id: String, title: String) throws -> LibraryBook {
            let book = LibraryBook(id: id, title: title, author: "Author Fixture",
                tracks: [AudioTrack(filename: "chapter.wav", title: "One", duration: 60)])
            let directory = store.audioRoot.appending(path: id)
            try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
            try Data([1, 2, 3]).write(to: directory.appending(path: "chapter.wav"))
            store.context.insert(book)
            return book
        }
        let earlier = try recording("a", title: "Earlier listen")
        let latest = try recording("z", title: "Current listen")
        latest.sourceID = "audiobookbay"; latest.sourceBookID = "audio"
        earlier.lastPlayedAt = Date(timeIntervalSince1970: 123)
        latest.lastPlayedAt = earlier.lastPlayedAt
        try store.context.save(); try store.reload()
        XCTAssertEqual(store.lastListenToRestore()?.id, latest.id, "A timestamp tie uses the stable ID")
        XCTAssertNil(store.lastListenToRestore(competingDestination: true))
        let metadata = try store.saveCatalogBook(sourceID: "audible.owned", sourceBookID: "saved",
            title: latest.title, author: latest.author, summary: "", coverURL: nil, series: nil,
            narrator: nil, releaseDate: nil, durationSeconds: 60, sizeBytes: 0)
        metadata.lastPlayedAt = Date(timeIntervalSince1970: 456)
        try store.context.save(); try store.reload()
        XCTAssertEqual(store.listAliases[metadata.id], latest.id)
        XCTAssertEqual(store.lastListenToRestore()?.id, latest.id)
        latest.finished = true
        XCTAssertNil(store.lastListenToRestore())
        latest.finished = false
        metadata.finished = true
        XCTAssertNil(store.lastListenToRestore())
        metadata.finished = false
        try store.remove(latest, deleteAudio: true)
        XCTAssertTrue(store.hasAudio(earlier))
        XCTAssertNil(store.lastListenToRestore())
    }

    func testListCreationAndReplacementAreAtomicAndRejectRemovedBookOrList() throws {
        let store = try library(), book = try store.createLocalBook(title: "One")
        let originalGeneration = store.removalGeneration
        let a = try store.createLibraryList(name: "A"), b = try store.createLibraryList(name: "B")
        try store.setBookLists(bookID: book.id, listIDs: [a.id, b.id])
        XCTAssertThrowsError(try store.setBookLists(bookID: book.id, listIDs: [a.id, "missing"], creating: ["No orphan"]))
        XCTAssertThrowsError(try store.createLibraryList(name: "Stale", bookIDs: [book.id, "gone"]))
        XCTAssertThrowsError(try store.createLibraryList(name: "Empty draft", bookIDs: []))
        for name in ["", "   ", "All lists", "DEFAULT", "Bad\nname", String(repeating: "a", count: 81)] {
            XCTAssertThrowsError(try store.createLibraryList(name: name))
        }
        XCTAssertEqual(store.libraryLists.count, 2)
        XCTAssertEqual(store.listIDs(for: book.id), [a.id, b.id])
        try store.setBookLists(bookID: book.id, listIDs: [b.id], creating: ["New"])
        XCTAssertEqual(store.libraryLists.count, 3)
        XCTAssertFalse(store.listIDs(for: book.id).contains(a.id))
        XCTAssertEqual(store.listIDs(for: book.id).count, 2)
        try store.remove(book, deleteAudio: false)
        XCTAssertTrue(store.listInventory.memberships.isEmpty)
        XCTAssertEqual(store.libraryLists.count, 3)
        XCTAssertEqual(store.removalGeneration, originalGeneration)
        try store.removeLibraryData()
        XCTAssertNotEqual(store.removalGeneration, originalGeneration)
        XCTAssertTrue(store.libraryLists.isEmpty)
    }

    func testReviewAndStaleRowCannotModifyReplacementWithSamePublicID() throws {
        let store = try library()
        let previous = try store.createLocalBook(title: "Original")
        let id = previous.id
        let review = try BookActionReview(.removeLibrary, books: [previous], library: store)
        try review.validate(in: store)
        try store.remove(previous, deleteAudio: false)
        let replacement = LibraryBook(id: id, title: "Replacement")
        store.context.insert(replacement)
        try store.context.save()
        try store.reload()
        let list = try store.createLibraryList(name: "Keep", bookIDs: [id])
        let mark = try store.addBookmark(bookID: id, trackIndex: 0, positionSeconds: 3)
        XCTAssertThrowsError(try review.validate(in: store))
        XCTAssertThrowsError(try BookActionReview(.finished, books: [previous], library: store))
        XCTAssertThrowsError(try store.setLibraryFinished(previous, true))
        XCTAssertThrowsError(try store.saveExistingRecording(previous))
        XCTAssertThrowsError(try store.remove(previous, deleteAudio: true))
        XCTAssertThrowsError(try store.remove(previous, deleteAudio: false))
        try store.reload()
        XCTAssertTrue(store.books.first === replacement)
        XCTAssertFalse(replacement.finished)
        XCTAssertEqual(store.listIDs(for: id), [list.id])
        XCTAssertEqual(store.bookmarks(for: id).map(\.id), [mark.id])
    }

    func testRatingOnlyAssignmentPromotesAndRetainsBookWhileEmptyAssignmentAllowsUndo() throws {
        for action in ["undo", "clear", "empty"] {
            let store = try library(), list = try store.createLibraryList(name: "My books")
            let seed = source(action)
            let undo = try store.rateFinishedBook(seed, verdict: "liked")
            let book = try XCTUnwrap(store.books.first)
            XCTAssertTrue(book.isReadStatusOnly)
            let id = book.id
            try store.setBookLists(bookID: id, listIDs: action == "empty" ? [] : [list.id])
            XCTAssertEqual(book.isReadStatusOnly, action == "empty")
            if action == "clear" { _ = try store.rateFinishedBook(seed, verdict: nil) }
            else { try store.undoDiscoveryMutation(undo) }
            if action == "empty" { XCTAssertTrue(store.books.isEmpty) }
            else {
                XCTAssertEqual(store.books.map(\.id), [id])
                XCTAssertEqual(store.listIDs(for: id), [list.id])
                XCTAssertFalse(book.isReadStatusOnly)
                XCTAssertTrue(book.finished)
            }
        }
    }

    func testReadOnlyBackupMarkerAndExplicitAddRetainExactIdentityAndProgress() throws {
        let store = try library(), seed = source("finished")
        try store.markSeriesBooksRead([seed])
        let book = try XCTUnwrap(store.books.first)
        XCTAssertTrue(book.isReadStatusOnly)
        let payload = try store.exportBackup()
        XCTAssertEqual(try PortableBackup.decode(payload).books.first?["addedAt"]?.int64, -1)
        let restored = try library()
        _ = try restored.restoreBackup(payload, restoreSettings: false)
        XCTAssertTrue(try XCTUnwrap(restored.books.first).isReadStatusOnly)
        book.positionSeconds = 39
        let saved = try store.acquisitionTarget(for: seed)
        XCTAssertEqual(saved.id, book.id)
        XCTAssertFalse(saved.isReadStatusOnly)
        XCTAssertTrue(saved.finished)
        XCTAssertEqual(saved.positionSeconds, 39)
        XCTAssertEqual(store.books.count, 1)
        try store.setLibraryFinished(saved, false)
        XCTAssertFalse(saved.finished)
        XCTAssertEqual(saved.positionSeconds, 39)
    }

    func testCatalogUnmarkRemovesOnlyPristineStatusWithUndoAndLibraryUnfinishPromotes() throws {
        let store = try library(), seed = source("done")
        _ = try store.setCatalogReadWithUndo(seed, finished: true)
        let id = try XCTUnwrap(store.books.first?.id)
        let undo = try store.setCatalogReadWithUndo(seed, finished: false)
        XCTAssertTrue(store.books.isEmpty)
        try store.undoDiscoveryMutation(undo)
        let book = try XCTUnwrap(store.books.first)
        XCTAssertEqual(book.id, id)
        XCTAssertTrue(book.finished)
        XCTAssertTrue(book.isReadStatusOnly)
        try store.setLibraryFinished(book, false)
        XCTAssertEqual(store.books.first?.id, id)
        XCTAssertFalse(book.finished)
        XCTAssertFalse(book.isReadStatusOnly)
        let second = source("bookmarked")
        _ = try store.setCatalogReadWithUndo(second, finished: true)
        let kept = try XCTUnwrap(store.books.first { $0.sourceBookID == second.bookID })
        let mark = try store.addBookmark(bookID: kept.id, trackIndex: 0, positionSeconds: 9)
        _ = try store.setCatalogReadWithUndo(second, finished: false)
        XCTAssertTrue(store.books.contains { $0.id == kept.id })
        XCTAssertFalse(kept.isReadStatusOnly)
        XCTAssertEqual(store.bookmarks(for: kept.id).first?.id, mark.id)
        let custom = source("cover")
        _ = try store.setCatalogReadWithUndo(custom, finished: true)
        let customized = try XCTUnwrap(store.books.first { $0.sourceBookID == custom.bookID })
        try store.retainForIndependentAction(bookID: customized.id)
        _ = try store.setCatalogReadWithUndo(custom, finished: false)
        XCTAssertTrue(store.books.contains { $0.id == customized.id })
        XCTAssertFalse(customized.isReadStatusOnly)
    }

    func testBackupMergesMembershipsByMappedIDAndKeepsNewerLocalNamesAndProgress() throws {
        let original = try library(), destination = try library()
        let seed = source("same")
        let remote = try original.acquisitionTarget(for: seed), local = try destination.acquisitionTarget(for: seed)
        local.positionSeconds = 23
        try destination.context.save()
        XCTAssertNotEqual(remote.id, local.id)
        let restored = try original.createLibraryList(name: "Original", bookIDs: [remote.id])
        try original.selectLibraryList(restored.id)
        let other = try destination.createLibraryList(name: "Other", bookIDs: [local.id])
        let payload = try original.exportBackup()
        let result = try destination.restoreBackup(payload, restoreSettings: false)
        XCTAssertEqual(result, RestoreResult(added: 0, kept: 1))
        XCTAssertNil(destination.selectedLibraryListID, "Selection is local, not portable.")
        try destination.renameLibraryList(id: restored.id, name: "Local name")
        _ = try destination.restoreBackup(payload, restoreSettings: false)
        XCTAssertEqual(destination.libraryLists.count, 2)
        XCTAssertEqual(destination.libraryLists.first { $0.id == restored.id }?.name, "Local name")
        XCTAssertEqual(destination.listIDs(for: local.id), [restored.id, other.id])
        XCTAssertTrue(destination.listIDs(for: remote.id).isEmpty)
        XCTAssertEqual(local.positionSeconds, 23)
        let exported = try PortableBackup.decode(destination.exportBackup())
        XCTAssertEqual(exported.root["listMemberships"]?.array?.count, 2)
        XCTAssertNil(exported.root["listLayout"])
        var corrupt = exported.root
        corrupt["listMemberships"] = .array([.object(["bookId": .string("missing"), "listId": .string(other.id)])])
        XCTAssertThrowsError(try destination.restoreBackup(PortableBackup(root: corrupt).encoded(), restoreSettings: false))
        XCTAssertEqual(destination.listIDs(for: local.id), [restored.id, other.id])
        corrupt["listMemberships"] = .array([])
        corrupt["lists"] = .array([.object(["id": .string("default"), "name": .string("Fake")])])
        XCTAssertThrowsError(try PortableBackup.decode(PortableBackup(root: corrupt).encoded()))
    }

    func testRestoredListProtectsAStatusOnlyMatchFromEarlierRatingUndo() throws {
        let local = try library(), remote = try library(), seed = source("filed")
        let undo = try local.rateFinishedBook(seed, verdict: "liked")
        let match = try XCTUnwrap(local.books.first)
        XCTAssertTrue(match.isReadStatusOnly)
        let saved = try remote.acquisitionTarget(for: seed)
        let list = try remote.createLibraryList(name: "Weekend", bookIDs: [saved.id])
        _ = try local.restoreBackup(remote.exportBackup(), restoreSettings: false)
        try local.undoDiscoveryMutation(undo)
        XCTAssertEqual(local.books.map(\.id), [match.id])
        XCTAssertTrue(match.finished)
        XCTAssertTrue(match.isReadStatusOnly, "Passive restore must not change local library membership.")
        XCTAssertEqual(local.listIDs(for: match.id), [list.id])
    }

    func testLegacyAliasesProtectRecordingFactsAcrossStaleMovesAndMultipleMemberships() throws {
        let store = try library()
        let saved = source("saved", source: "audible.owned", title: "A Library Journey", narrator: "One")
        try store.markSeriesBooksRead([saved])
        let status = try XCTUnwrap(store.books.first)
        let beforePairing = try BookActionReview(.removeLibrary, books: [status], library: store)
        let audio = LibraryBook(title: saved.title, author: saved.author,
                                tracks: [AudioTrack(filename: "file.m4b", title: "One", duration: 60)])
        audio.sourceID = "audiobookbay"; audio.sourceBookID = "download"; audio.narrator = "One"
        audio.positionSeconds = 31
        let other = LibraryBook(title: saved.title, author: saved.author)
        other.sourceID = "audiobookbay"; other.sourceBookID = "other"; other.narrator = "Two"
        store.context.insert(audio); store.context.insert(other)
        try store.context.save(); try store.reload()
        XCTAssertEqual(store.listAliases[status.id], audio.id)
        XCTAssertThrowsError(try beforePairing.validate(in: store))
        let afterPairing = try BookActionReview(.removeLibrary, books: [audio], library: store)
        XCTAssertEqual(afterPairing.ids, [audio.id, status.id])
        try afterPairing.validate(in: store)
        XCTAssertEqual(Set(store.presentedLibraryBooks.map(\.id)), [other.id, audio.id])
        XCTAssertTrue(store.libraryFinished(audio))
        XCTAssertFalse(audio.finished)
        XCTAssertEqual(store.books.count, 3)
        let a = try store.createLibraryList(name: "A"), b = try store.createLibraryList(name: "B")
        let c = try store.createLibraryList(name: "C")
        try store.moveLibraryBook(audio.id, from: "default", to: a.id)
        XCTAssertFalse(status.isReadStatusOnly)
        try store.setBookLists(bookID: status.id, listIDs: [a.id, b.id])
        try store.moveLibraryBook(audio.id, from: a.id, to: c.id)
        XCTAssertThrowsError(try store.moveLibraryBook(audio.id, from: a.id, to: "default"))
        XCTAssertThrowsError(try store.moveLibraryBook(audio.id, from: c.id, to: "default"))
        XCTAssertThrowsError(try store.moveLibraryBook(audio.id, from: b.id, to: "missing"))
        XCTAssertEqual(store.listIDs(for: status.id), [b.id, c.id])
        XCTAssertEqual(store.listIDs(for: audio.id), [b.id, c.id])
        XCTAssertTrue(store.listIDs(for: other.id).isEmpty)
        XCTAssertEqual(audio.positionSeconds, 31)
        XCTAssertEqual(other.narrator, "Two")
        other.narrator = "One"
        try store.context.save(); try store.reload()
        XCTAssertTrue(store.listAliases.isEmpty, "Ambiguous editions never share identity.")
        XCTAssertEqual(store.presentedLibraryBooks.count, 3)
    }

    func testAcquisitionOriginRequiresCommittedAudioAndNeverTravelsWithBackup() async throws {
        let store = try library()
        let target = try store.acquisitionTarget(for: source("store", source: "audible", title: "One title"))
        let offer = source("peer", source: "audiobookbay", title: "One title")
        let file = store.audioRoot.appending(path: "fixture.wav")
        let format = try XCTUnwrap(AVAudioFormat(standardFormatWithSampleRate: 8000, channels: 1))
        let buffer = try XCTUnwrap(AVAudioPCMBuffer(pcmFormat: format, frameCapacity: 8000))
        buffer.frameLength = 8000
        try XCTUnwrap(buffer.floatChannelData)[0].update(repeating: 0, count: 8000)
        let writer = try AVAudioFile(forWriting: file, settings: format.settings)
        try writer.write(from: buffer)
        writer.close()
        let track = DownloadedAudioFile(url: file, title: "Fixture", filename: "fixture.wav")
        XCTAssertNil(store.acquisitionSourceID(for: target.id))
        do {
            try await store.attachDownloadedAudio([track], to: target.id, acquisitionBook: offer) { false }
            XCTFail("Cancelled job attached audio")
        } catch { XCTAssertNil(store.acquisitionSourceID(for: target.id)) }
        try await store.attachDownloadedAudio([track], to: target.id, acquisitionBook: offer) { true }
        XCTAssertEqual(store.acquisitionSourceID(for: target.id), "audiobookbay")
        XCTAssertEqual(target.sourceID, "audible")
        let alternative = try store.acquisitionTarget(for: source("another", source: "audiobookbay", title: "One title"))
        XCTAssertNotEqual(alternative.id, target.id)
        XCTAssertTrue(store.hasAudio(target))
        let payload = try store.exportBackup()
        XCTAssertFalse(String(decoding: payload, as: UTF8.self).contains("acquisitionSources"))
        let restored = try library()
        _ = try restored.restoreBackup(payload, restoreSettings: false)
        XCTAssertNil(restored.acquisitionSourceID(for: target.id))
        try await store.attachDownloadedAudio([track], to: target.id) { true }
        XCTAssertNil(store.acquisitionSourceID(for: target.id))
        XCTAssertTrue(store.hasAudio(target))
    }

    func testBookshelfSupportsEmptyTargetsAndStableSlotsWhileFiltered() throws {
        let store = try library()
        let a = try store.createLocalBook(title: "Alice"), hidden = try store.createLocalBook(title: "Hidden")
        let b = try store.createLocalBook(title: "Bob")
        let list = try store.createLibraryList(name: "Empty")
        try store.orderLibraryBooks([a.id, hidden.id, b.id], in: "default")
        try store.orderLibraryBooks([b.id, a.id], in: "default")
        XCTAssertEqual(store.listInventory.layout.books["default"], [b.id, hidden.id, a.id])
        let visible: Set<String> = [a.id, b.id]
        let rows = LibraryListShelf.make(ordered: store.books.map(\.id), visible: visible,
                                         index: store.listInventory, aliases: [:], editing: true)
        XCTAssertEqual(rows.first?.list, list)
        XCTAssertEqual(rows.first?.bookIDs, [])
        XCTAssertEqual(rows.last?.bookIDs, [b.id, a.id])
        let before = store.listInventory
        _ = LibraryListShelf.moving(b.id, before: nil, in: [b.id, a.id])
        XCTAssertEqual(store.listInventory, before, "Cancelling a drag must never persist a preview.")
        try store.moveLibraryBook(b.id, from: "default", to: list.id)
        try store.orderLibraryShelves(["default", list.id])
        try store.reload()
        XCTAssertEqual(store.listInventory.layout.rows, ["default", list.id])
        XCTAssertEqual(store.listIDs(for: b.id), [list.id])
        XCTAssertTrue(store.listIDs(for: hidden.id).isEmpty)
    }
}

final class LibraryListProjectionTests: XCTestCase {
    func testHiddenSourceHasNoFilterAndItsSavedBooksRemainVisible() {
        let sources = ["hoopla", "libby"]
        XCTAssertTrue(LibrarySourceFilter.excluded(legacy: "hoopla", raw: "", available: sources).isEmpty)
        XCTAssertTrue(LibrarySourceFilter.excluded(legacy: "libby", raw: "", available: sources).isEmpty)
        XCTAssertEqual(LibrarySourceFilter.excluded(legacy: "all", raw: "hoopla|libby", available: sources), ["libby"])
        XCTAssertEqual(LibrarySourceFilter.label(id: "hoopla", name: "Hoopla"), "Saved books")
        let rows = sources.map { LibraryProjectionItem(id: $0, title: "Saved", author: "Author", source: $0,
            added: Date(), played: nil, finished: false, directory: $0, filenames: []) }
        let result = LibraryProjection.prepare(.init(items: rows, root: URL.temporaryDirectory,
            query: "", status: "all", source: "all", sort: "added"))
        XCTAssertEqual(Set(result.ids), Set(sources))
        XCTAssertEqual(result.sourceCounts, ["libby": 1])
    }

    func testSourceMigrationUsesWholeLibraryAndMenuCountsUseSelectedListBeforeOtherFilters() {
        let sources = ["libby", "audiobookbay", "local", "libby"]
        let excluded = LibrarySourceFilter.excluded(legacy: "libby", raw: "", available: sources)
        XCTAssertEqual(excluded, ["audiobookbay", "local"])
        XCTAssertEqual(LibrarySourceFilter.excluded(legacy: "libby", raw: "local", available: sources), ["local"])
        XCTAssertEqual(LibrarySourceFilter.excluded(legacy: "without_goodreads", raw: "", available: []), ["goodreads"])
        XCTAssertEqual(LibrarySourceFilter.label(id: "no.deichman.libby", name: "Other name"), "Libby")
        XCTAssertEqual(LibrarySourceFilter.label(id: "audiobookbay", name: " "), "Audiobook Bay")
        let rows = sources.enumerated().map { index, source in
            LibraryProjectionItem(id: String(index), title: "Title \(index)", author: "Writer", series: nil, source: source,
                                  added: Date(), played: nil, finished: index == 0, directory: String(index), filenames: [])
        }
        let scoped = LibraryProjection.prepare(.init(items: rows, root: URL.temporaryDirectory, query: "Title 0",
            status: "finished", source: "__exclude:" + excluded.sorted().joined(separator: "|"), sort: "added", selectedIDs: ["0", "1", "3"]))
        XCTAssertEqual(scoped.ids, ["0"])
        XCTAssertEqual(scoped.sourceCounts, ["libby": 2, "audiobookbay": 1])
        XCTAssertEqual(excluded.intersection(scoped.sourceCounts.keys), ["audiobookbay"])
        XCTAssertEqual(LibrarySourceFilter.excluded(legacy: "all", raw: excluded.sorted().joined(separator: "|"),
                                                    available: sources + ["new-provider"]), excluded)
    }
    func testSeriesActionsRespectSelectedListAndDefaultBeforeSearchStatusOrSourceFiltering() throws {
        let rows = (1...4).map { volume in
            LibraryProjectionItem(id: String(volume), title: "Volume \(volume)", author: "Writer", series: "Saga #\(volume)",
                                  source: volume.isMultiple(of: 2) ? "other" : "fixture", added: Date(), played: nil,
                                  finished: !volume.isMultiple(of: 2), directory: String(volume), filenames: [])
        }
        var index = LibraryListInventory()
        index.memberships = ["1": ["weekend"], "2": ["weekend"]]
        func members(_ list: String?, visible: String) throws -> Set<String> {
            let selected = Set(rows.filter { index.contains(bookID: $0.id, in: list, aliases: [:]) }.map(\.id))
            let result = LibraryProjection.prepare(.init(items: rows, root: URL.temporaryDirectory, query: "Volume \(visible)",
                status: "finished", source: "fixture", sort: "added", selectedIDs: selected))
            XCTAssertEqual(result.ids, [visible])
            let key = try XCTUnwrap(result.keys.first)
            return Set(try XCTUnwrap(result.allSeriesMembers[key]))
        }
        XCTAssertEqual(try members("weekend", visible: "1"), ["1", "2"])
        XCTAssertEqual(try members("default", visible: "3"), ["3", "4"])
        XCTAssertEqual(try members(nil, visible: "1"), ["1", "2", "3", "4"])
    }

    func testPreviouslyReadStaysLastNarratorTermsAndUnknownSortValues() {
        func row(_ id: String, narrator: String?, added: Date = Date()) -> LibraryProjectionItem {
            LibraryProjectionItem(id: id, title: "The Sailor", author: "Book Writer", series: "Sea #2", source: "fixture",
                                  added: added, played: nil, finished: added == LibraryBook.readStatusDate,
                                  directory: id, filenames: [], narrator: narrator)
        }
        let values = [row("unknown", narrator: nil), row("z", narrator: "Zoe"), row("a", narrator: "Ava"),
                      row("past", narrator: "Aaron", added: LibraryBook.readStatusDate)]
        func project(_ query: String = "", status: String = "all", descending: Bool = false) -> LibraryProjectionResult {
            LibraryProjection.prepare(.init(items: values, root: URL.temporaryDirectory, query: query,
                status: status, source: "all", sort: "narrator", descending: descending))
        }
        XCTAssertEqual(project().ids, ["a", "z", "unknown", "past"])
        XCTAssertEqual(project(descending: true).ids, ["z", "a", "unknown", "past"])
        XCTAssertEqual(project().shelves["read-status"], ["past"])
        XCTAssertEqual(project("Zoe sailor").ids, ["z"])
        XCTAssertFalse(project(status: "missing").ids.contains("past"))
    }

    func testContinueUsesRealProgressIncludingUndatedImportsAndCloudHasIndependentScope() {
        func row(_ id: String, started: Bool, played: Date?) -> LibraryProjectionItem {
            LibraryProjectionItem(id: id, title: "Book", author: "Author", series: nil, source: "audiobookshelf",
                added: Date(), played: played, finished: false, directory: id, filenames: [], started: started)
        }
        let items = [row("import", started: true, played: nil), row("just-opened", started: false, played: Date()),
                     row("recent", started: true, played: Date()), row("not-mapped", started: true, played: Date())]
        let cloud: Set<String> = ["import", "just-opened", "recent"]
        let result = LibraryProjection.prepare(.init(items: items, root: URL.temporaryDirectory, query: "",
            status: "cloud", source: "all", sort: "added", cloudIDs: cloud))
        XCTAssertEqual(result.continueIDs, ["recent", "import"])
        XCTAssertFalse(result.ids.contains("not-mapped"))
        let selected = LibraryProjection.prepare(.init(items: items, root: URL.temporaryDirectory, query: "",
            status: "all", source: "all", sort: "recent", selectedIDs: ["import", "recent"], cloudIDs: cloud))
        XCTAssertEqual(selected.ids, ["recent"])
    }
}
