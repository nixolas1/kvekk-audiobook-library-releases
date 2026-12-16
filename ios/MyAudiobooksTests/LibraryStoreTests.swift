import AVFoundation
import SwiftData
import XCTest
@testable import MyAudiobooks

@MainActor
final class LibraryStoreTests: XCTestCase {
    private func container() throws -> ModelContainer {
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let configuration = ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)
        return try ModelContainer(for: schema, migrationPlan: LibraryMigrationPlan.self,
                                  configurations: [configuration])
    }

    private func temporaryDirectory() throws -> URL {
        let directory = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        return directory
    }

    private func seedBook(in container: ModelContainer) throws -> String {
        let context = ModelContext(container)
        context.autosaveEnabled = false
        let book = LibraryBook(title: "A saved recording", author: "Original author", tracks: [
            AudioTrack(filename: "chapter1.wav", title: "Chapter one", duration: 120),
            AudioTrack(filename: "chapter2.wav", title: "Chapter two", duration: 180)
        ])
        book.trackIndex = 1
        book.positionSeconds = 47.25
        book.finished = true
        context.insert(book)
        try context.save()
        return book.id
    }

    private func createManagedFiles(for book: LibraryBook, store: LibraryStore) throws {
        let urls = store.urls(for: book)
        XCTAssertEqual(urls.count, book.tracks.count, "Valid fixture tracks must resolve before file safety checks")
        for url in urls {
            try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
            try Data("managed fixture".utf8).write(to: url)
        }
    }

    private func writeWAV(at url: URL, seconds: Int = 4) throws {
        let format = try XCTUnwrap(AVAudioFormat(standardFormatWithSampleRate: 8_000, channels: 1))
        let frames = AVAudioFrameCount(8_000 * seconds)
        let buffer = try XCTUnwrap(AVAudioPCMBuffer(pcmFormat: format, frameCapacity: frames))
        buffer.frameLength = frames
        try XCTUnwrap(buffer.floatChannelData)[0].update(repeating: 0, count: Int(frames))
        let writer = try AVAudioFile(forWriting: url, settings: format.settings)
        try writer.write(from: buffer)
    }

    func testRelinkPreservesBookIdentityProgressMetadataAndOriginals() async throws {
        let root = try temporaryDirectory(); defer { try? FileManager.default.removeItem(at: root) }
        let database = try container(), audio = root.appending(path: "one.wav")
        try writeWAV(at: audio)
        let originalBytes = try Data(contentsOf: audio)
        let store = try LibraryStore(container: database, audioRoot: root.appending(path: "managed"))
        await store.importAudio([audio])
        let book = try XCTUnwrap(store.books.first), id = book.id
        book.series = "Preserved Series"; book.narrator = "Preserved Narrator"
        store.checkpoint(bookID: id, trackIndex: 0, position: 1.25)
        let bookmark = try store.addBookmark(bookID: id, trackIndex: 0, positionSeconds: 1)
        try store.remove(book, deleteAudio: true)
        XCTAssertFalse(store.hasAudio(book))
        XCTAssertTrue(book.canReceiveNewAudio)
        XCTAssertEqual(book.tracks.first?.filename, "")
        XCTAssertEqual(book.tracks.first?.originalFilename, "one.wav")
        XCTAssertNil(book.audioDirectory)

        await store.importAudio([audio], relinkBookID: id)

        let reloaded = try LibraryStore(container: database, audioRoot: store.audioRoot)
        let linked = try XCTUnwrap(reloaded.books.first)
        XCTAssertEqual(reloaded.books.count, 1); XCTAssertEqual(linked.id, id)
        XCTAssertEqual(linked.positionSeconds, 1.25); XCTAssertEqual(linked.trackIndex, 0)
        XCTAssertEqual(linked.series, "Preserved Series"); XCTAssertEqual(linked.narrator, "Preserved Narrator")
        XCTAssertTrue(reloaded.hasAudio(linked)); XCTAssertNil(store.errorMessage)
        XCTAssertFalse(linked.canReceiveNewAudio)
        XCTAssertEqual(reloaded.bookmarks(for: id).first?.id, bookmark.id)
        XCTAssertEqual(try Data(contentsOf: audio), originalBytes)
    }

    func testReceivingAudioRequiresDecodableDetachedEmptyReferences() throws {
        let book = LibraryBook(title: "Saved")
        XCTAssertTrue(book.canReceiveNewAudio)
        let missing = AudioTrack(filename: "", title: "Chapter", duration: 30, originalFilename: "one.m4b")
        book.tracks = [missing, missing]
        XCTAssertTrue(book.canReceiveNewAudio)
        book.audioDirectory = "unverified"
        XCTAssertFalse(book.canReceiveNewAudio)
        book.audioDirectory = nil
        book.tracks = [missing, AudioTrack(filename: "remaining.m4b", title: "Two", duration: 30)]
        XCTAssertFalse(book.canReceiveNewAudio)
        book.tracks = [AudioTrack(filename: "missing-on-disk.m4b", title: "One", duration: 30)]
        XCTAssertFalse(book.canReceiveNewAudio)
        book.tracks = [AudioTrack(filename: "", title: "Invalid", duration: -1)]
        XCTAssertFalse(book.canReceiveNewAudio)
        for corrupt in [Data(), Data("{}".utf8), Data("[{}]".utf8), Data("[null]".utf8)] {
            book.tracksData = corrupt
            XCTAssertTrue(book.tracks.isEmpty)
            XCTAssertFalse(book.canReceiveNewAudio)
        }
    }

    func testMissingOrCorruptReferencesNeverAuthorizeDeletionOrNewAudio() throws {
        let root = try temporaryDirectory(); defer { try? FileManager.default.removeItem(at: root) }
        let database = try container()
        _ = try seedBook(in: database)
        let store = try LibraryStore(container: database, audioRoot: root)
        let book = try XCTUnwrap(store.books.first)
        let originalData = book.tracksData
        XCTAssertThrowsError(try store.remove(book, deleteAudio: true))
        XCTAssertFalse(book.canReceiveNewAudio)
        try createManagedFiles(for: book, store: store)
        let files = store.urls(for: book)
        try FileManager.default.removeItem(at: files[0])
        XCTAssertThrowsError(try store.remove(book, deleteAudio: true))
        XCTAssertEqual(book.tracksData, originalData)
        XCTAssertTrue(FileManager.default.fileExists(atPath: files[1].path))
        book.tracksData = Data("corrupt".utf8)
        XCTAssertThrowsError(try store.remove(book, deleteAudio: true))
        XCTAssertFalse(book.canReceiveNewAudio)
        XCTAssertTrue(FileManager.default.fileExists(atPath: files[1].path))
    }

    func testReservedFolderImportIDCannotClaimAnExistingDirectory() async throws {
        let root = try temporaryDirectory(); defer { try? FileManager.default.removeItem(at: root) }
        let store = try LibraryStore(container: container(), audioRoot: root.appending(path: "Audio"))
        let id = UUID().uuidString
        let orphan = store.audioRoot.appending(path: id).appending(path: "0000.wav")
        try FileManager.default.createDirectory(at: orphan.deletingLastPathComponent(), withIntermediateDirectories: true)
        try Data("kept".utf8).write(to: orphan)
        let input = root.appending(path: "one.wav")
        try writeWAV(at: input)
        do {
            try await store.importFolderAudio([input], title: "One", importBookID: id)
            XCTFail("An import claimed an unrelated existing folder.")
        } catch LibraryError.unsafePath { }
        XCTAssertTrue(store.books.isEmpty)
        XCTAssertTrue(try store.readState().pendingAudioImports.isEmpty)
        XCTAssertTrue(try store.readState().ownedAudioDirectories.isEmpty)
        XCTAssertEqual(try Data(contentsOf: orphan), Data("kept".utf8))
    }

    func testLegacyFileReferencesCannotClaimUntrackedSiblingOnRelinkOrDeletion() async throws {
        let root = try temporaryDirectory(); defer { try? FileManager.default.removeItem(at: root) }
        let store = try LibraryStore(container: container(), audioRoot: root.appending(path: "Audio"))
        let book = LibraryBook(title: "Legacy", tracks: [AudioTrack(filename: "one.wav", title: "one", duration: 4)])
        store.context.insert(book)
        try store.context.save()
        try store.reload()
        try createManagedFiles(for: book, store: store)
        let legacy = try XCTUnwrap(store.urls(for: book).first)
        let sibling = legacy.deletingLastPathComponent().appending(path: "other.wav")
        try Data("unrelated".utf8).write(to: sibling)
        XCTAssertThrowsError(try store.remove(book, deleteAudio: true))
        XCTAssertTrue(store.hasAudio(book))
        let original = root.appending(path: "one.wav")
        try writeWAV(at: original)
        let id = await store.importAudio([original], relinkBookID: book.id)
        XCTAssertEqual(id, book.id)
        XCTAssertFalse((try store.readState().ownedAudioDirectories[book.id] ?? []).contains(book.id))
        try store.remove(book, deleteAudio: true)
        XCTAssertEqual(try Data(contentsOf: sibling), Data("unrelated".utf8))
        XCTAssertEqual(try Data(contentsOf: legacy), Data("managed fixture".utf8))
        XCTAssertTrue(FileManager.default.fileExists(atPath: original.path))
    }

    func testRedownloadPreservesEditionAndElapsedTimeWithoutClaimingOrphanedFolder() async throws {
        let root = try temporaryDirectory(); defer { try? FileManager.default.removeItem(at: root) }
        let database = try container()
        let store = try LibraryStore(container: database, audioRoot: root.appending(path: "Audio"))
        let book = LibraryBook(title: "Restored", author: "Writer", tracks: [
            AudioTrack(filename: "", title: "Part 1", duration: 2, originalFilename: "01.wav"),
            AudioTrack(filename: "", title: "Part 2", duration: 2, originalFilename: "02.wav")
        ])
        book.trackIndex = 1
        book.positionSeconds = 1.25
        book.sourceID = "librofm"
        book.sourceBookID = "original"
        store.context.insert(book)
        try store.context.save()
        try store.reload()
        let originalID = book.id
        let bookmark = try store.addBookmark(bookID: originalID, trackIndex: 1, positionSeconds: 0.5, note: "Keep me")
        let event = PlaybackHistoryEvent(bookID: originalID, kind: "seek",
            location: PlaybackLocation(trackIndex: 1, positionSeconds: 1, chapterTitle: "Second"),
            before: PlaybackLocation(trackIndex: 0, positionSeconds: 0.25))
        try store.recordHistory(event: event)
        let orphan = store.audioRoot.appending(path: book.id).appending(path: "unrelated.wav")
        try FileManager.default.createDirectory(at: orphan.deletingLastPathComponent(), withIntermediateDirectories: true)
        try Data("unrelated".utf8).write(to: orphan)
        try store.remove(book, deleteAudio: true)
        XCTAssertTrue(book.canReceiveNewAudio)
        let source = root.appending(path: "whole.wav")
        try writeWAV(at: source)
        let file = DownloadedAudioFile(url: source, title: "Whole", filename: "whole.wav")
        let wrong = SourceBook(sourceID: "librofm", bookID: "another-edition", title: book.title, author: book.author,
            summary: "", coverURL: nil, series: nil, narrator: nil, releaseDate: nil, durationSeconds: 4, sizeBytes: 0,
            price: nil, availability: nil, tags: [])
        XCTAssertThrowsError(try store.acquisitionTarget(for: wrong, targetBookID: originalID))
        do {
            try await store.attachDownloadedAudio([file], to: originalID, acquisitionBook: wrong) { true }
            XCTFail("A different edition replaced the restored recording.")
        } catch LibraryError.staleAttachment { }
        XCTAssertTrue(book.canReceiveNewAudio)
        let edition = book.sourceSeed
        book.portableFields["tags"] = .array([.string("Existing tag")])
        XCTAssertEqual(try store.acquisitionTarget(for: edition).id, originalID)
        try await store.attachDownloadedAudio([file], to: originalID, acquisitionBook: edition) { true }
        XCTAssertEqual(book.sourceSeed.tags, ["Existing tag"])
        XCTAssertTrue(store.hasAudio(book))
        XCTAssertEqual(book.trackIndex, 0)
        XCTAssertEqual(book.positionSeconds, 3.25, accuracy: 0.01)
        let moved = try XCTUnwrap(store.bookmarks(for: originalID).first)
        XCTAssertEqual(moved.id, bookmark.id)
        XCTAssertEqual(moved.note, "Keep me")
        XCTAssertEqual(moved.trackIndex, 0)
        XCTAssertEqual(moved.positionSeconds, 2.5)
        let movedEvent = try XCTUnwrap(store.history(for: originalID).first)
        XCTAssertEqual(movedEvent.id, event.id)
        XCTAssertEqual(movedEvent.location, PlaybackLocation(trackIndex: 0, positionSeconds: 3, chapterTitle: "Second"))
        XCTAssertEqual(movedEvent.before, event.before)
        XCTAssertEqual(store.acquisitionSourceID(for: originalID), "librofm")
        XCTAssertFalse(try store.readState().ownedAudioDirectories[originalID]?.contains(originalID) == true)
        try store.remove(book, deleteAudio: true)
        let reopened = try LibraryStore(container: database, audioRoot: store.audioRoot)
        let kept = try XCTUnwrap(reopened.books.first)
        XCTAssertNil(kept.audioDirectory)
        XCTAssertTrue(kept.canReceiveNewAudio)
        XCTAssertNil(reopened.acquisitionSourceID(for: originalID))
        XCTAssertEqual(kept.sourceBookID, "original")
        XCTAssertEqual(kept.tracks.first?.originalFilename, "whole.wav")
        try await reopened.attachDownloadedAudio([file], to: originalID, acquisitionBook: edition) { true }
        XCTAssertEqual(kept.positionSeconds, 3.25, accuracy: 0.01)
        XCTAssertEqual(try Data(contentsOf: orphan), Data("unrelated".utf8))
    }

    func testDeleteAudioCleansPersistedSupersededCopiesWithoutTouchingOriginal() async throws {
        let root = try temporaryDirectory(); defer { try? FileManager.default.removeItem(at: root) }
        let database = try container(), original = root.appending(path: "one.wav")
        try writeWAV(at: original)
        let originalBytes = try Data(contentsOf: original)
        let store = try LibraryStore(container: database, audioRoot: root.appending(path: "managed"))
        await store.importAudio([original])
        let book = try XCTUnwrap(store.books.first), id = book.id
        let superseded = try XCTUnwrap(store.urls(for: book).first)
        await store.importAudio([original], relinkBookID: id)
        let current = try XCTUnwrap(store.urls(for: book).first)
        XCTAssertNotEqual(current, superseded)
        XCTAssertTrue(FileManager.default.fileExists(atPath: superseded.path))
        let exportText = String(decoding: try store.exportBackup(), as: UTF8.self)
        XCTAssertFalse(exportText.contains("ownedAudioDirectories"))
        XCTAssertFalse(exportText.contains(store.audioRoot.path))
        let reloaded = try LibraryStore(container: database, audioRoot: store.audioRoot)

        try reloaded.remove(try XCTUnwrap(reloaded.books.first), deleteAudio: true)

        XCTAssertFalse(FileManager.default.fileExists(atPath: current.path))
        XCTAssertFalse(FileManager.default.fileExists(atPath: superseded.path))
        XCTAssertEqual(try Data(contentsOf: original), originalBytes)
        XCTAssertEqual(reloaded.books.first?.id, id)
        XCTAssertFalse(reloaded.hasAudio(try XCTUnwrap(reloaded.books.first)))
    }

    func testDeleteAudioCannotRemoveCopyReferencedByAnotherLiveBook() async throws {
        let root = try temporaryDirectory(); defer { try? FileManager.default.removeItem(at: root) }
        let database = try container(), original = root.appending(path: "one.wav")
        try writeWAV(at: original)
        let store = try LibraryStore(container: database, audioRoot: root.appending(path: "managed"))
        await store.importAudio([original])
        let first = try XCTUnwrap(store.books.first), shared = try XCTUnwrap(store.urls(for: first).first)
        let context = ModelContext(database)
        let second = LibraryBook(title: "Other live recording", tracks: first.tracks)
        second.audioDirectory = first.audioDirectory ?? first.id
        context.insert(second); try context.save(); try store.reload()

        XCTAssertThrowsError(try store.remove(try XCTUnwrap(store.books.first(where: { $0.id == first.id })), deleteAudio: true))

        XCTAssertTrue(FileManager.default.fileExists(atPath: shared.path))
        XCTAssertTrue(store.hasAudio(try XCTUnwrap(store.books.first(where: { $0.id == second.id }))))
    }

    func testFailedRelinkKeepsExistingPlayableFilesAndProgress() async throws {
        let root = try temporaryDirectory(); defer { try? FileManager.default.removeItem(at: root) }
        let source = root.appending(path: "one.wav")
        try writeWAV(at: source)
        let store = try LibraryStore(container: container(), audioRoot: root.appending(path: "managed"))
        await store.importAudio([source])
        let book = try XCTUnwrap(store.books.first), originalManaged = try XCTUnwrap(store.urls(for: book).first)
        let managedBytes = try Data(contentsOf: originalManaged)
        store.checkpoint(bookID: book.id, trackIndex: 0, position: 2)
        let invalidDirectory = root.appending(path: "invalid")
        try FileManager.default.createDirectory(at: invalidDirectory, withIntermediateDirectories: true)
        let invalid = invalidDirectory.appending(path: "one.wav")
        try Data("invalid audio".utf8).write(to: invalid)

        await store.importAudio([invalid], relinkBookID: book.id)

        XCTAssertNotNil(store.errorMessage); XCTAssertTrue(store.hasAudio(book))
        XCTAssertEqual(book.positionSeconds, 2)
        XCTAssertEqual(store.urls(for: book).first, originalManaged)
        XCTAssertEqual(try Data(contentsOf: originalManaged), managedBytes)
    }

    func testDeletingManagedAudioPreservesBookMetadataProgressAndExternalOriginal() throws {
        let root = try temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: root) }
        let database = try container()
        let id = try seedBook(in: database)
        let store = try LibraryStore(container: database, audioRoot: root.appending(path: "managed"))
        let book = try XCTUnwrap(store.books.first)
        let original = root.appending(path: "external-original.wav")
        let originalBytes = Data("untouched original".utf8)
        try originalBytes.write(to: original)
        try createManagedFiles(for: book, store: store)
        let managedURLs = store.urls(for: book)
        XCTAssertTrue(store.hasAudio(book))

        try store.remove(book, deleteAudio: true)

        let reloaded = try LibraryStore(container: database, audioRoot: store.audioRoot)
        let retained = try XCTUnwrap(reloaded.books.first)
        XCTAssertEqual(reloaded.books.count, 1)
        XCTAssertEqual(retained.id, id)
        XCTAssertEqual(retained.title, "A saved recording")
        XCTAssertEqual(retained.author, "Original author")
        XCTAssertEqual(retained.trackIndex, 1)
        XCTAssertEqual(retained.positionSeconds, 47.25)
        XCTAssertTrue(retained.finished)
        XCTAssertEqual(retained.tracks, book.tracks)
        XCTAssertEqual(retained.durationSeconds, 300)
        XCTAssertEqual(retained.tracks.count, 2)
        XCTAssertFalse(reloaded.hasAudio(retained))
        XCTAssertTrue(managedURLs.allSatisfy { !FileManager.default.fileExists(atPath: $0.path) })
        XCTAssertEqual(try Data(contentsOf: original), originalBytes)
    }

    func testRemovingLibraryRecordKeepsManagedAudio() throws {
        let root = try temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: root) }
        let database = try container()
        _ = try seedBook(in: database)
        let store = try LibraryStore(container: database, audioRoot: root)
        let book = try XCTUnwrap(store.books.first)
        try createManagedFiles(for: book, store: store)
        let managedURLs = store.urls(for: book)
        let bytesBefore = try managedURLs.map { try Data(contentsOf: $0) }

        try store.remove(book, deleteAudio: false)

        let reloaded = try LibraryStore(container: database, audioRoot: root)
        XCTAssertTrue(reloaded.books.isEmpty)
        XCTAssertEqual(try managedURLs.map { try Data(contentsOf: $0) }, bytesBefore)
    }

    func testCheckpointPersistsAcrossRepositoryReload() throws {
        let root = try temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: root) }
        let database = try container()
        let id = try seedBook(in: database)
        let store = try LibraryStore(container: database, audioRoot: root)

        store.checkpoint(bookID: id, trackIndex: 1, position: 91.75)

        let reloaded = try LibraryStore(container: database, audioRoot: root)
        let book = try XCTUnwrap(reloaded.books.first)
        XCTAssertEqual(book.id, id)
        XCTAssertEqual(book.trackIndex, 1)
        XCTAssertEqual(book.positionSeconds, 91.75)
        XCTAssertNil(book.lastPlayedAt, "Persisting a paused position is not listening activity")
        XCTAssertNil(store.errorMessage)
    }

    func testPlaybackStartPersistsRecencyAndIdleCheckpointsCannotRefreshIt() throws {
        let root = try temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: root) }
        let database = try container()
        let id = try seedBook(in: database)
        let store = try LibraryStore(container: database, audioRoot: root)
        let book = try XCTUnwrap(store.books.first)
        XCTAssertNil(book.lastPlayedAt)
        let before = Date()

        store.markPlayed(bookID: id)

        let startedAt = try XCTUnwrap(book.lastPlayedAt)
        XCTAssertGreaterThanOrEqual(startedAt, before)
        store.checkpoint(bookID: id, trackIndex: 1, position: 80)
        store.checkpoint(bookID: id, trackIndex: 1, position: 80)
        let reloaded = try LibraryStore(container: database, audioRoot: root)
        let saved = try XCTUnwrap(reloaded.books.first)
        XCTAssertEqual(saved.lastPlayedAt, startedAt)
        XCTAssertEqual(saved.positionSeconds, 80)
        XCTAssertNil(store.errorMessage)
    }

    func testMissingOneTrackDoesNotCountAsPlayableAudio() throws {
        let root = try temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: root) }
        let database = try container()
        _ = try seedBook(in: database)
        let store = try LibraryStore(container: database, audioRoot: root)
        let book = try XCTUnwrap(store.books.first)
        XCTAssertFalse(store.hasAudio(book))
        try createManagedFiles(for: book, store: store)
        XCTAssertTrue(store.hasAudio(book))

        try FileManager.default.removeItem(at: try XCTUnwrap(store.urls(for: book).last))

        XCTAssertFalse(store.hasAudio(book))
        XCTAssertEqual(book.tracks.count, 2)
        XCTAssertEqual(book.positionSeconds, 47.25)
    }

    func testUnsafeBookAndTrackPathsCannotEscapeManagedRoot() throws {
        let root = try temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: root) }
        let database = try container()
        let context = ModelContext(database)
        let unsafe = LibraryBook(id: "../originals", title: "Unsafe", tracks: [
            AudioTrack(filename: "original.wav", title: "Original", duration: 10)
        ])
        context.insert(unsafe)
        try context.save()
        let originals = root.appending(path: "originals")
        try FileManager.default.createDirectory(at: originals, withIntermediateDirectories: true)
        let original = originals.appending(path: "original.wav")
        let bytes = Data("keep this original".utf8)
        try bytes.write(to: original)
        let store = try LibraryStore(container: database, audioRoot: root.appending(path: "managed"))
        let loaded = try XCTUnwrap(store.books.first)
        XCTAssertTrue(store.urls(for: loaded).isEmpty)
        XCTAssertFalse(store.hasAudio(loaded))
        XCTAssertThrowsError(try store.remove(loaded, deleteAudio: true))
        XCTAssertEqual(try Data(contentsOf: original), bytes)

        loaded.id = UUID().uuidString
        loaded.tracks = [AudioTrack(filename: "../original.wav", title: "Traversal", duration: 10)]
        XCTAssertTrue(store.urls(for: loaded).isEmpty)
        XCTAssertFalse(store.hasAudio(loaded))
    }

    func testSymlinkedBookDirectoryCannotDeleteExternalFiles() throws {
        let root = try temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: root) }
        let database = try container()
        let id = try seedBook(in: database)
        let store = try LibraryStore(container: database, audioRoot: root.appending(path: "managed"))
        let outside = root.appending(path: "originals")
        try FileManager.default.createDirectory(at: outside, withIntermediateDirectories: true)
        let original = outside.appending(path: "chapter1.wav")
        let bytes = Data("keep external bytes".utf8)
        try bytes.write(to: original)
        try FileManager.default.createSymbolicLink(at: store.audioRoot.appending(path: id), withDestinationURL: outside)
        let book = try XCTUnwrap(store.books.first)

        XCTAssertTrue(store.urls(for: book).isEmpty)
        XCTAssertFalse(store.hasAudio(book))
        XCTAssertThrowsError(try store.remove(book, deleteAudio: true))
        XCTAssertEqual(try Data(contentsOf: original), bytes)
    }

    func testDirectoryAndEmptyFileDoNotCountAsAudio() throws {
        let root = try temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: root) }
        let database = try container()
        _ = try seedBook(in: database)
        let store = try LibraryStore(container: database, audioRoot: root)
        let book = try XCTUnwrap(store.books.first)
        try createManagedFiles(for: book, store: store)
        let first = try XCTUnwrap(store.urls(for: book).first)
        try Data().write(to: first)
        XCTAssertFalse(store.hasAudio(book))
        try FileManager.default.removeItem(at: first)
        try FileManager.default.createDirectory(at: first, withIntermediateDirectories: false)
        XCTAssertFalse(store.hasAudio(book))
    }

    func testInvalidImportRollsBackPartialCopyAndPreservesOriginalsAndExistingLibrary() async throws {
        let root = try temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: root) }
        let database = try container()
        let existingID = try seedBook(in: database)
        let store = try LibraryStore(container: database, audioRoot: root.appending(path: "managed"))
        let existingBook = try XCTUnwrap(store.books.first)
        try createManagedFiles(for: existingBook, store: store)
        let existingFiles = store.urls(for: existingBook)
        let existingBytes = try existingFiles.map { try Data(contentsOf: $0) }

        // The valid first file ensures a later decode failure must remove partial managed output.
        let valid = root.appending(path: "01-valid.wav")
        let format = try XCTUnwrap(AVAudioFormat(standardFormatWithSampleRate: 8_000, channels: 1))
        let buffer = try XCTUnwrap(AVAudioPCMBuffer(pcmFormat: format, frameCapacity: 800))
        buffer.frameLength = 800
        try XCTUnwrap(buffer.floatChannelData)[0].update(repeating: 0, count: 800)
        do {
            let writer = try AVAudioFile(forWriting: valid, settings: format.settings)
            try writer.write(from: buffer)
        }
        let invalid = root.appending(path: "02-invalid.wav")
        try Data("not an audio recording".utf8).write(to: invalid)
        let originals = try [valid, invalid].map { try Data(contentsOf: $0) }

        await store.importAudio([invalid, valid])

        XCTAssertFalse(store.isImporting)
        XCTAssertNotNil(store.errorMessage)
        XCTAssertEqual(try [valid, invalid].map { try Data(contentsOf: $0) }, originals)
        let reloaded = try LibraryStore(container: database, audioRoot: store.audioRoot)
        XCTAssertEqual(reloaded.books.map(\.id), [existingID])
        XCTAssertEqual(reloaded.books.first?.positionSeconds, 47.25)
        XCTAssertEqual(try existingFiles.map { try Data(contentsOf: $0) }, existingBytes)
        let remainingDirectories = try FileManager.default.contentsOfDirectory(atPath: store.audioRoot.path)
        XCTAssertEqual(remainingDirectories, [existingID])
    }
    func testRestartRecoversOnlyJournaledUncommittedImportDirectory() throws {
        let root = try temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: root) }
        let databaseURL = TemporaryLibraryDatabase.makeURL()
        let audioRoot = root.appending(path: "Audio")
        let pending = UUID().uuidString
        let retained = UUID().uuidString
        let external = root.appending(path: "original.wav")
        try Data("original".utf8).write(to: external)
        do {
            let schema = Schema(versionedSchema: LibrarySchema.self)
            let database = try ModelContainer(for: schema, migrationPlan: LibraryMigrationPlan.self,
                configurations: [ModelConfiguration(schema: schema, url: databaseURL)])
            let store = try LibraryStore(container: database, audioRoot: audioRoot)
            for name in [pending, retained] {
                let directory = audioRoot.appending(path: name)
                try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
                try Data("partial".utf8).write(to: directory.appending(path: "chapter.wav"))
            }
            var state = try store.readState()
            state.pendingAudioImports[pending] = "unfinished-book"
            try store.writeState(state)
            // Simulate termination after durable journal/copy, before attachment commit.
        }
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let database = try ModelContainer(for: schema, migrationPlan: LibraryMigrationPlan.self,
            configurations: [ModelConfiguration(schema: schema, url: databaseURL)])
        let restarted = try LibraryStore(container: database, audioRoot: audioRoot)
        XCTAssertFalse(FileManager.default.fileExists(atPath: audioRoot.appending(path: pending).path))
        XCTAssertTrue(FileManager.default.fileExists(atPath: audioRoot.appending(path: retained).path))
        XCTAssertEqual(try Data(contentsOf: external), Data("original".utf8))
        XCTAssertTrue(try restarted.readState().pendingAudioImports.isEmpty)
    }

    func testRecoveryKeepsNonImportPathsAndConflictingOwnershipEvenWithNoLiveBook() throws {
        let root = try temporaryDirectory(); defer { try? FileManager.default.removeItem(at: root) }
        let database = try container()
        let store = try LibraryStore(container: database, audioRoot: root)
        var state = try store.readState()
        let retained = UUID().uuidString
        state.ownedAudioDirectories["former-book"] = [retained]
        for name in [retained, "other-files"] {
            let directory = root.appending(path: name)
            try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
            try Data("keep".utf8).write(to: directory.appending(path: "audio.wav"))
            state.pendingAudioImports[name] = "stale-import"
        }
        try store.writeState(state)
        let restarted = try LibraryStore(container: database, audioRoot: root)
        XCTAssertTrue(try restarted.readState().pendingAudioImports.isEmpty)
        for name in [retained, "other-files"] {
            XCTAssertEqual(try Data(contentsOf: root.appending(path: name).appending(path: "audio.wav")), Data("keep".utf8))
        }
    }

    func testRecoveryNeverDeletesCommittedAudioEvenWithStaleJournal() throws {
        let root = try temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: root) }
        let database = try container()
        let id = try seedBook(in: database)
        let store = try LibraryStore(container: database, audioRoot: root)
        let book = try XCTUnwrap(store.books.first)
        try createManagedFiles(for: book, store: store)
        let originals = try store.urls(for: book).map { try Data(contentsOf: $0) }
        var state = try store.readState()
        // Model the most conservative recovery: attachment committed but stale journal remains.
        state.pendingAudioImports[id] = id
        try store.writeState(state)
        let restarted = try LibraryStore(container: database, audioRoot: root)
        let restored = try XCTUnwrap(restarted.books.first)
        XCTAssertTrue(restarted.hasAudio(restored))
        XCTAssertEqual(try restarted.urls(for: restored).map { try Data(contentsOf: $0) }, originals)
        XCTAssertEqual(restored.positionSeconds, 47.25)
        XCTAssertTrue(try restarted.readState().pendingAudioImports.isEmpty)
    }

    func testSuccessfulAttachmentClearsPendingJournalInCommittedState() async throws {
        let root = try temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: root) }
        let source = root.appending(path: "source.wav")
        try writeWAV(at: source)
        let database = try container()
        let store = try LibraryStore(container: database, audioRoot: root.appending(path: "Audio"))
        await store.importAudio([source])
        XCTAssertNil(store.errorMessage)
        XCTAssertEqual(store.books.count, 1)
        XCTAssertTrue(try store.readState().pendingAudioImports.isEmpty)
        let restarted = try LibraryStore(container: database, audioRoot: store.audioRoot)
        XCTAssertTrue(restarted.hasAudio(try XCTUnwrap(restarted.books.first)))
        XCTAssertTrue(FileManager.default.fileExists(atPath: source.path))
    }

    func testMarketplaceProvenanceDoesNotForkRecordingIdentityOrChangeProgress() throws {
        let root = try temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: root) }
        let database = try container()
        let store = try LibraryStore(container: database, audioRoot: root)
        let book = try store.saveCatalogBook(sourceID: "audible", sourceBookID: "SYNTHETIC-ASIN", title: "Owned book", author: "Author", summary: "", coverURL: nil, series: nil, narrator: nil, releaseDate: nil, durationSeconds: 60, sizeBytes: 0)
        store.checkpoint(bookID: book.id, trackIndex: 0, position: 18)
        XCTAssertNil(book.sourceMarketplace)
        try store.setSourceMarketplace(bookID: book.id, marketplace: " DE ")
        let restored = try LibraryStore(container: database, audioRoot: root)
        let same = try XCTUnwrap(restored.books.first)
        XCTAssertEqual(same.sourceMarketplace, "de"); XCTAssertEqual(same.id, book.id)
        XCTAssertEqual(same.positionSeconds, 18); XCTAssertEqual(same.sourceBookID, "SYNTHETIC-ASIN")
        XCTAssertThrowsError(try restored.setSourceMarketplace(bookID: same.id, marketplace: "de/token"))
        XCTAssertEqual(same.sourceMarketplace, "de")
    }

}
