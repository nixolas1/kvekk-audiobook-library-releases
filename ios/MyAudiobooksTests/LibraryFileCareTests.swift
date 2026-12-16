import XCTest
import AVFoundation
import SwiftData
@testable import MyAudiobooks

final class BackupAudioReconnectTests: XCTestCase {
    func testRequiresWholeUniqueRecordingAndNeverTitleOrPartialMatch() {
        let a = BackupReconnectTrack(name: "01.m4b", bytes: 100, duration: 20)
        let b = BackupReconnectTrack(name: "02.m4b", bytes: 200, duration: 30)
        XCTAssertEqual(BackupAudioReconnect.uniqueMatches(expected: [[a,b]], groups: [[b,a]]), [0:0])
        XCTAssertTrue(BackupAudioReconnect.uniqueMatches(expected: [[a,b]], groups: [[a]]).isEmpty)
        XCTAssertTrue(BackupAudioReconnect.uniqueMatches(expected: [[a]], groups: [[a],[a]]).isEmpty)
        XCTAssertTrue(BackupAudioReconnect.uniqueMatches(expected: [[a],[a]], groups: [[a]]).isEmpty)
        XCTAssertTrue(BackupAudioReconnect.uniqueMatches(expected: [[a]], groups: [[.init(name: "01.m4b", bytes: 100, duration: 40)]]).isEmpty)
        XCTAssertTrue(BackupAudioReconnect.uniqueMatches(expected: [[.init(name: "01.m4b", bytes: 0, duration: 20)]], groups: [[a]]).isEmpty)
    }
}
@MainActor final class AudioFileDeletionTests: XCTestCase {
    private func setup() throws -> (LibraryStore, LibraryBook, URL) {
        let root = URL.temporaryDirectory.appending(path: UUID().uuidString)
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let container = try ModelContainer(for: schema, migrationPlan: LibraryMigrationPlan.self, configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        let library = try LibraryStore(container: container, audioRoot: root.appending(path: "Audio"))
        let book = LibraryBook(title: "Original", author: "QA", tracks: [.init(filename: "one.wav", title: "One", duration: 30, originalFilename: "one.wav", sizeBytes: 4), .init(filename: "two.wav", title: "Two", duration: 40, originalFilename: "two.wav", sizeBytes: 4)])
        book.positionSeconds = 12; book.trackIndex = 1
        library.context.insert(book); try library.context.save(); try library.reload()
        let dir = library.audioRoot.appending(path: book.id); try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        try Data([1,2,3,4]).write(to: dir.appending(path: "one.wav")); try Data([4,3,2,1]).write(to: dir.appending(path: "two.wav"))
        addTeardownBlock { try? FileManager.default.removeItem(at: root) }
        return (library, book, root)
    }
    func testIndividualRemovalKeepsOtherFilesMetadataAndPosition() throws {
        let (library, book, _) = try setup(); let plan = AudioFileDeletion.preview(bookID: book.id, library: library)
        let item = try XCTUnwrap(plan.first { $0.url.lastPathComponent == "one.wav" })
        let result = AudioFileDeletion.execute(item, bookID: book.id, library: library)
        XCTAssertTrue(result.removed); XCTAssertFalse(FileManager.default.fileExists(atPath: item.url.path))
        XCTAssertTrue(FileManager.default.fileExists(atPath: plan[1].url.path))
        XCTAssertEqual(book.positionSeconds,12); XCTAssertEqual(book.trackIndex,1); XCTAssertEqual(book.tracks[0].duration,30); XCTAssertEqual(book.tracks[0].filename,"")
        XCTAssertFalse(library.hasAudio(book)); XCTAssertEqual(book.title,"Original")
        XCTAssertFalse(book.canReceiveNewAudio)
    }
    func testLastVerifiedDeletionDetachesTheDirectoryWithoutClaimingSiblingFiles() throws {
        let (library, book, _) = try setup()
        let prior = library.audioRoot.appending(path: book.id)
        let folder = library.audioRoot.appending(path: UUID().uuidString)
        try FileManager.default.moveItem(at: prior, to: folder)
        book.audioDirectory = folder.lastPathComponent
        try library.context.save()
        try FileManager.default.createDirectory(at: prior, withIntermediateDirectories: true)
        let unrelated = prior.appending(path: "unrelated.wav")
        let unreviewed = folder.appending(path: "unreviewed.wav")
        for url in [unrelated, unreviewed] { try Data("untouched".utf8).write(to: url) }
        let plan = AudioFileDeletion.preview(bookID: book.id, library: library)
        XCTAssertEqual(plan.count, 2)
        XCTAssertTrue(AudioFileDeletion.execute(plan[0], bookID: book.id, library: library).removed)
        XCTAssertFalse(book.canReceiveNewAudio)
        XCTAssertEqual(book.audioDirectory, folder.lastPathComponent)
        XCTAssertTrue(AudioFileDeletion.execute(plan[1], bookID: book.id, library: library).removed)
        XCTAssertTrue(book.canReceiveNewAudio)
        XCTAssertNil(book.audioDirectory)
        XCTAssertEqual(book.tracks.map(\.originalFilename), ["one.wav", "two.wav"])
        XCTAssertEqual(book.trackIndex, 1)
        XCTAssertEqual(book.positionSeconds, 12)
        try library.remove(book, deleteAudio: true)
        XCTAssertNil(try library.readState().ownedAudioDirectories[book.id])
        for url in [unrelated, unreviewed] { XCTAssertEqual(try Data(contentsOf: url), Data("untouched".utf8)) }
    }
    func testChangedSharedHardlinkedAndSymlinkFilesStayUntouched() throws {
        let (library, book, root) = try setup(); let initial = AudioFileDeletion.preview(bookID: book.id, library: library)
        let item = try XCTUnwrap(initial.first)
        try Data([9,9,9,9,9]).write(to:item.url)
        XCTAssertFalse(AudioFileDeletion.execute(item, bookID:book.id, library:library).removed)
        let other = LibraryBook(title:"Alias",author:"QA",tracks:book.tracks);other.audioDirectory=book.id
        library.context.insert(other);try library.context.save();try library.reload()
        XCTAssertTrue(AudioFileDeletion.preview(bookID:book.id,library:library).allSatisfy { $0.blocked != nil })
        let hard = root.appending(path:"hard.wav");try FileManager.default.linkItem(at:initial[1].url,to:hard)
        XCTAssertThrowsError(try AudioFileDeletion.stamp(initial[1].url))
        let symlink=root.appending(path:"linked.wav");try FileManager.default.createSymbolicLink(at:symlink,withDestinationURL:item.url)
        XCTAssertThrowsError(try AudioFileDeletion.stamp(symlink))
        XCTAssertTrue(FileManager.default.fileExists(atPath:item.url.path))
    }
    func testOriginalRequiresAuthorityAndHashAndDoesNotBreakManagedCopy() async throws {
        let (library,book,root)=try setup();let plan=AudioFileDeletion.preview(bookID:book.id,library:library)
        let external=root.appending(path:"picked.wav");try Data([1,2,3,4]).write(to:external)
        do { _ = try await AudioFileDeletion.original(external,matching:plan,granted:false);XCTFail("No authority") } catch {}
        let original=try await AudioFileDeletion.original(external,matching:plan,granted:true)
        let copy = try XCTUnwrap(plan.first { $0.url.lastPathComponent == "one.wav" })
        XCTAssertTrue(AudioFileDeletion.confirmation([copy]).contains("app copy of “one.wav”"))
        XCTAssertTrue(AudioFileDeletion.confirmation([original]).contains("original “picked.wav”"))
        XCTAssertTrue(AudioFileDeletion.confirmation([copy, original]).contains("1 app copy and 1 original"))
        XCTAssertTrue(AudioFileDeletion.confirmation(plan).contains("2 app copies"))
        XCTAssertFalse(AudioFileDeletion.execute(original,bookID:book.id,library:library).removed)
        XCTAssertTrue(AudioFileDeletion.execute(original,bookID:book.id,library:library,originals:[external]).removed)
        XCTAssertTrue(library.hasAudio(book));XCTAssertFalse(FileManager.default.fileExists(atPath:external.path))
        let wrong=root.appending(path:"wrong.wav");try Data([8,8,8,8]).write(to:wrong)
        do { _ = try await AudioFileDeletion.original(wrong,matching:plan,granted:true);XCTFail("Different content") } catch {}
    }
    func testRepeatedTrackReferencesAreOnePhysicalReviewItem() throws {
        let (library,book,_) = try setup()
        book.tracks.append(book.tracks[0]); try library.context.save()
        XCTAssertEqual(AudioFileDeletion.preview(bookID: book.id, library: library).count, 2)
    }
    func testBulkReviewDeduplicatesSelectedAliasesButKeepsUnselectedReferences() throws {
        let (library, book, _) = try setup()
        let alias = LibraryBook(title: "Selected alias", author: "QA", tracks: book.tracks)
        alias.audioDirectory = book.id; library.context.insert(alias); try library.context.save(); try library.reload()
        let ids: Set<String> = [book.id, alias.id]
        let reviewed = AudioFileDeletion.preview(bookIDs: ids, library: library)
        XCTAssertEqual(reviewed.count, 2); XCTAssertTrue(reviewed.allSatisfy { $0.blocked == nil })
        let outside = LibraryBook(title: "Unselected", author: "QA", tracks: book.tracks)
        outside.audioDirectory = book.id; library.context.insert(outside); try library.context.save(); try library.reload()
        XCTAssertFalse(AudioFileDeletion.execute(reviewed[0], bookID: book.id, library: library, selectedBookIDs: ids).removed)
        library.context.delete(outside); try library.context.save(); try library.reload()
        let fresh = AudioFileDeletion.preview(bookIDs: ids, library: library)
        XCTAssertTrue(AudioFileDeletion.execute(fresh[0], bookID: book.id, library: library, selectedBookIDs: ids).removed)
        XCTAssertEqual(book.tracks[0].filename, ""); XCTAssertEqual(alias.tracks[0].filename, "")
        XCTAssertEqual(book.positionSeconds, 12); XCTAssertEqual(book.tracks[0].duration, 30)
        XCTAssertTrue(FileManager.default.fileExists(atPath: fresh[1].url.path))
    }
    func testCancelledOperationRemovesNothing() async throws {
        let (library,book,_)=try setup();let item=try XCTUnwrap(AudioFileDeletion.preview(bookID:book.id,library:library).first)
        let task=Task { @MainActor in
            while !Task.isCancelled { await Task.yield() }
            return AudioFileDeletion.execute(item,bookID:book.id,library:library)
        }
        task.cancel();let result=await task.value
        XCTAssertFalse(result.removed);XCTAssertTrue(FileManager.default.fileExists(atPath:item.url.path));XCTAssertTrue(library.hasAudio(book))
    }
}

@MainActor final class BackupAudioReconnectIntegrationTests: XCTestCase {
    func testReviewedExactAudioReconnectKeepsCurrentProgressBookmarkAndRejectsStaleTracks() async throws {
        let root=URL.temporaryDirectory.appending(path:UUID().uuidString)
        defer { try? FileManager.default.removeItem(at:root) }
        let folder=root.appending(path:"Original/Recording");try FileManager.default.createDirectory(at:folder,withIntermediateDirectories:true)
        let url=folder.appending(path:"01.wav")
        let format=try XCTUnwrap(AVAudioFormat(standardFormatWithSampleRate:8000,channels:1))
        let buffer=try XCTUnwrap(AVAudioPCMBuffer(pcmFormat:format,frameCapacity:80000));buffer.frameLength=80000
        buffer.floatChannelData![0].update(repeating:0.01,count:80000)
        do { let file=try AVAudioFile(forWriting:url,settings:format.settings);try file.write(from:buffer) }
        let bytes=Int64(try url.resourceValues(forKeys:[.fileSizeKey]).fileSize!)
        let schema=Schema(versionedSchema:LibrarySchema.self)
        let container=try ModelContainer(for:schema,migrationPlan:LibraryMigrationPlan.self,configurations:[ModelConfiguration(schema:schema,isStoredInMemoryOnly:true)])
        let library=try LibraryStore(container:container,audioRoot:root.appending(path:"Managed"))
        let book=LibraryBook(title:"Restored",author:"QA",tracks:[.init(filename:"",title:"Chapter",duration:10,originalFilename:"01.wav",sizeBytes:bytes)])
        book.positionSeconds=2;library.context.insert(book);try library.context.save();try library.reload()
        _ = try library.addBookmark(bookID:book.id,trackIndex:0,positionSeconds:3,note:"Original note",title:"Kept")
        let matches=try await BackupAudioReconnect.review(root:root.appending(path:"Original"),library:library)
        var candidate=try XCTUnwrap(matches.first);XCTAssertEqual(matches.count,1)
        let original = try Data(contentsOf: url)
        try Data([9,9,9]).write(to: url)
        do { try await BackupAudioReconnect.reconnect(candidate,library:library);XCTFail("Changed reviewed source must be rejected") } catch {}
        XCTAssertFalse(library.hasAudio(book))
        try original.write(to: url)
        let refreshed = try await BackupAudioReconnect.review(root: root.appending(path:"Original"), library: library)
        candidate = try XCTUnwrap(refreshed.first)
        book.positionSeconds=4;book.author="Edited after preview";try library.context.save()
        try await BackupAudioReconnect.reconnect(candidate,library:library)
        XCTAssertTrue(library.hasAudio(book));XCTAssertEqual(book.positionSeconds,4);XCTAssertEqual(book.author,"Edited after preview")
        XCTAssertEqual(library.bookmarks(for:book.id).first?.note,"Original note");XCTAssertTrue(FileManager.default.fileExists(atPath:url.path))
        do { try await BackupAudioReconnect.reconnect(candidate,library:library);XCTFail("Changed tracks must reject stale review") } catch {}
    }
}
