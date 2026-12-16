import AVFoundation
import SwiftData
import XCTest
@testable import MyAudiobooks

@MainActor final class FolderLibraryTests: XCTestCase {
    private func fixture() throws -> (URL, URL, LibraryStore) {
        let root = URL.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        let source = root.appendingPathComponent("Originals")
        try FileManager.default.createDirectory(at: source, withIntermediateDirectories: true)
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let container = try ModelContainer(for: schema, migrationPlan: LibraryMigrationPlan.self, configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        return (root, source, try LibraryStore(container: container, audioRoot: root.appendingPathComponent("Managed/Audio")))
    }
    private func wav(_ url: URL) throws {
        try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
        let format = AVAudioFormat(standardFormatWithSampleRate: 8_000, channels: 1)!
        let buffer = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: 16_000)!
        buffer.frameLength = 16_000
        for index in 0..<Int(buffer.frameLength) { buffer.floatChannelData![0][index] = Float(sin(Double(index) * 0.1) * 0.05) }
        let writer = try AVAudioFile(forWriting: url, settings: format.settings); try writer.write(from: buffer)
    }
    func testScannerGroupsNaturallyAndSkipsSymlinksAndAppStorage() async throws {
        let (root, source, library) = try fixture(); defer { try? FileManager.default.removeItem(at: root) }
        try wav(source.appendingPathComponent("A/10.wav")); try wav(source.appendingPathComponent("A/2.wav"))
        try wav(source.appendingPathComponent("B/1.wav"))
        try FileManager.default.createSymbolicLink(at: source.appendingPathComponent("Linked"), withDestinationURL: library.audioRoot)
        let result = try await FolderScanner().scan(root: source, excluding: library.audioRoot)
        XCTAssertEqual(result.groups.map(\.relativeDirectory), ["A", "B"])
        XCTAssertEqual(result.groups[0].files.map { URL(fileURLWithPath: $0.relativePath).lastPathComponent }, ["2.wav", "10.wav"])
        XCTAssertGreaterThan(result.skipped, 0); XCTAssertFalse(result.warnings.isEmpty)
        XCTAssertThrowsError(try FolderScanner.fileURL(FolderAudioFile(relativePath: "../outside.wav", bytes: 1, modified: 0), root: source))
        XCTAssertThrowsError(try FolderScanner.fileURL(FolderAudioFile(relativePath: "A", bytes: 1, modified: 0), root: source))
    }
    func testImportAndRescanKeepIdentityProgressAndOriginalsWithoutDuplicates() async throws {
        let (root, source, library) = try fixture(); defer { try? FileManager.default.removeItem(at: root) }
        let original = source.appendingPathComponent("One/01.wav"); try wav(original)
        let bytes = try Data(contentsOf: original)
        let service = FolderImportService(library: library)
        await service.choose(source); XCTAssertNil(service.errorMessage); XCTAssertEqual(service.selected.count, 1)
        await service.importSelected(); XCTAssertNil(service.errorMessage)
        let book = try XCTUnwrap(library.books.first); let id = book.id
        library.checkpoint(bookID: id, trackIndex: 0, position: 0.5)
        await service.scan(id: try XCTUnwrap(service.folders.first?.id))
        XCTAssertEqual(service.candidates.first?.state, .unchanged); XCTAssertTrue(service.selected.isEmpty)
        await service.importSelected()
        XCTAssertEqual(library.books.map(\.id), [id]); XCTAssertEqual(book.positionSeconds, 0.5, accuracy: 0.01)
        XCTAssertEqual(try Data(contentsOf: original), bytes)
        // Choosing the same resource again retains the saved root and mapping.
        await service.choose(source, replacing: service.folders.first?.id)
        XCTAssertEqual(service.folders.count, 1); XCTAssertEqual(library.books.count, 1)
    }
    func testChoosingADifferentFolderPersistsSelectionWithoutDroppingOlderMappings() async throws {
        let (root, source, library) = try fixture(); defer { try? FileManager.default.removeItem(at: root) }
        let second = root.appending(path: "Second")
        try wav(source.appending(path: "One/01.wav"))
        try FileManager.default.createDirectory(at: second, withIntermediateDirectories: true)
        let service = FolderImportService(library: library)
        await service.choose(source)
        await service.importSelected()
        let original = try XCTUnwrap(service.folders.first)
        XCTAssertEqual(original.groups.count, 1)
        await service.choose(second)
        let reopened = FolderImportService(library: library)
        XCTAssertEqual(reopened.folders.map(\.name), ["Second", "Originals"])
        XCTAssertEqual(reopened.folders.last?.id, original.id)
        await reopened.choose(source)
        XCTAssertEqual(reopened.folders.count, 2)
        XCTAssertEqual(reopened.folders.first?.id, original.id)
        XCTAssertEqual(reopened.folders.first?.groups.count, 1)
        XCTAssertEqual(reopened.candidates.first?.state, .unchanged)
    }
    func testPartlyImportedChapterFolderIsNotSplitIntoANewRecording() async throws {
        let (root, source, library) = try fixture(); defer { try? FileManager.default.removeItem(at: root) }
        let first = source.appendingPathComponent("One/01.wav")
        let second = source.appendingPathComponent("One/02.wav")
        try wav(first); try wav(second)
        var different = try Data(contentsOf: second)
        different[different.count - 1] ^= 1
        try different.write(to: second)
        await library.importAudio([first])
        let original = try XCTUnwrap(library.books.first)
        library.checkpoint(bookID: original.id, trackIndex: 0, position: 0.5)
        let service = FolderImportService(library: library)
        await service.choose(source)
        XCTAssertNil(service.errorMessage)
        XCTAssertEqual(service.candidates.first?.state, .unchanged)
        XCTAssertTrue(service.selected.isEmpty)
        await service.importSelected()
        XCTAssertEqual(library.books.count, 1)
        XCTAssertEqual(original.positionSeconds, 0.5, accuracy: 0.01)
        XCTAssertTrue(FileManager.default.fileExists(atPath: first.path))
        XCTAssertTrue(FileManager.default.fileExists(atPath: second.path))
    }
    func testRemovalWhileCheckingFirstCopyCancelsBatchWithoutPublishingReceipts() async throws {
        let (root, source, library) = try fixture(); defer { try? FileManager.default.removeItem(at: root) }
        try wav(source.appendingPathComponent("One/01.wav"))
        try wav(source.appendingPathComponent("Two/02.wav"))
        let initial = library.removalGeneration
        let service = FolderImportService(library: library, verifyCopies: { urls in
            let fingerprints = try urls.map { try FolderContentFingerprint.fingerprint([$0]) }
            try await library.removeLibraryData()
            return fingerprints
        })
        await service.choose(source)
        XCTAssertEqual(service.selected.count, 2)
        await service.importSelected()
        XCTAssertNotEqual(initial, library.removalGeneration)
        XCTAssertTrue(library.books.isEmpty)
        XCTAssertTrue(service.selected.isEmpty)
        XCTAssertTrue(service.candidates.isEmpty)
        XCTAssertTrue(service.message?.contains("cancelled") == true)
        let groups = try XCTUnwrap(service.folders.first?.groups)
        XCTAssertEqual(groups.count, 1)
        XCTAssertFalse(try XCTUnwrap(groups.values.first).committed)
        let index = library.audioRoot.deletingLastPathComponent().appendingPathComponent("FolderLibrary/content-index.json")
        XCTAssertTrue(FolderContentCache.load(index).receipts.isEmpty)
        XCTAssertTrue(FileManager.default.fileExists(atPath: source.appendingPathComponent("Two/02.wav").path))
    }

    func testPendingReservationRecoversAfterCopyWithoutDuplicateAndRemovedNeedsExplicitReimport() async throws {
        let (root, source, library) = try fixture(); defer { try? FileManager.default.removeItem(at: root) }
        try wav(source.appendingPathComponent("One/01.wav"))
        let service = FolderImportService(library: library)
        await service.choose(source); await service.importSelected()
        let book = try XCTUnwrap(library.books.first), oldID = book.id
        let registry = FolderLibraryRegistry(url: library.audioRoot.deletingLastPathComponent().appendingPathComponent("FolderLibrary/registry.json"))
        var saved = try registry.load(); saved[0].groups["One"]?.committed = false; try registry.save(saved)
        let restarted = FolderImportService(library: library)
        await restarted.scan(id: saved[0].id)
        XCTAssertEqual(restarted.candidates.first?.state, .unchanged); await restarted.importSelected()
        XCTAssertEqual(library.books.map(\.id), [oldID])
        XCTAssertEqual(try registry.load()[0].groups["One"]?.committed, true)
        try library.remove(book, deleteAudio: false)
        let removed = FolderImportService(library: library)
        await removed.scan(id: saved[0].id)
        XCTAssertEqual(removed.candidates.first?.state, .removed); XCTAssertTrue(removed.selected.isEmpty)
        await removed.importSelected(); XCTAssertTrue(library.books.isEmpty)
        removed.selected = ["One"]; await removed.importSelected()
        XCTAssertEqual(library.books.count, 1); XCTAssertNotEqual(library.books.first?.id, oldID)
    }
    func testChangedRecordingIsReviewOnlyAndMissingCopyRelinksPreservingProgress() async throws {
        let (root, source, library) = try fixture(); defer { try? FileManager.default.removeItem(at: root) }
        try wav(source.appendingPathComponent("One/01.wav"))
        let service = FolderImportService(library: library); await service.choose(source); await service.importSelected()
        let book = try XCTUnwrap(library.books.first), folderID = try XCTUnwrap(service.folders.first?.id)
        library.checkpoint(bookID: book.id, trackIndex: 0, position: 0.5)
        try library.remove(book, deleteAudio: true)
        await service.scan(id: folderID)
        XCTAssertEqual(service.candidates.first?.state, .missingCopy)
        var prepared = false
        await service.relink(try XCTUnwrap(service.candidates.first)) { _ in prepared = true }
        XCTAssertTrue(prepared); XCTAssertTrue(library.hasAudio(book)); XCTAssertEqual(book.positionSeconds, 0.5, accuracy: 0.01)
        try wav(source.appendingPathComponent("One/02.wav")); await service.scan(id: folderID)
        XCTAssertEqual(service.candidates.first?.state, .changed); XCTAssertTrue(service.selected.isEmpty)
        await service.importSelected(); XCTAssertEqual(library.books.count, 1); XCTAssertEqual(book.tracks.count, 1)
        await service.relink(try XCTUnwrap(service.candidates.first)) { _ in }
        XCTAssertNotNil(service.errorMessage); XCTAssertEqual(book.tracks.count, 1); XCTAssertEqual(book.positionSeconds, 0.5, accuracy: 0.01)
    }
    func testChangedSelectedRootCannotImportPreviouslyScannedCandidates() async throws {
        let (root, source, library) = try fixture(); defer { try? FileManager.default.removeItem(at: root) }
        try wav(source.appendingPathComponent("One/01.wav"))
        let service = FolderImportService(library: library); await service.choose(source)
        XCTAssertEqual(service.selected.count, 1)
        let moved = root.appendingPathComponent("MovedOriginals")
        try FileManager.default.moveItem(at: source, to: moved)
        let outside = root.appendingPathComponent("Outside")
        try FileManager.default.createDirectory(at: outside, withIntermediateDirectories: true)
        try FileManager.default.copyItem(at: moved.appendingPathComponent("One"), to: outside.appendingPathComponent("One"))
        try FileManager.default.createSymbolicLink(at: source, withDestinationURL: outside)
        await service.importSelected()
        XCTAssertTrue(library.books.isEmpty)
        XCTAssertTrue(FileManager.default.fileExists(atPath: moved.appendingPathComponent("One/01.wav").path))
        XCTAssertTrue(FileManager.default.fileExists(atPath: outside.appendingPathComponent("One/01.wav").path))
    }
    func testFolderImportRejectsSourceOutsideExpectedRootBeforeCopy() async throws {
        let (root, source, library) = try fixture(); defer { try? FileManager.default.removeItem(at: root) }
        let outside = root.appendingPathComponent("Outside/01.wav"); try wav(outside)
        do {
            try await library.importFolderAudio([outside], title: "Must not import", importBookID: UUID().uuidString, expectedRoot: source)
            XCTFail("Outside-root audio must be rejected")
        } catch { }
        XCTAssertTrue(library.books.isEmpty); XCTAssertTrue(FileManager.default.fileExists(atPath: outside.path))
    }
    func testMissingFolderAndPartialInvalidAudioNeverRemoveExistingBooks() async throws {
        let (root, source, library) = try fixture(); defer { try? FileManager.default.removeItem(at: root) }
        try wav(source.appendingPathComponent("Good/01.wav"))
        try FileManager.default.createDirectory(at: source.appendingPathComponent("Bad"), withIntermediateDirectories: true)
        try Data("invalid audio".utf8).write(to: source.appendingPathComponent("Bad/01.wav"))
        let service = FolderImportService(library: library); await service.choose(source); await service.importSelected()
        XCTAssertEqual(library.books.count, 1); XCTAssertFalse(service.warnings.isEmpty)
        let id = try XCTUnwrap(library.books.first?.id), folderID = try XCTUnwrap(service.folders.first?.id)
        try FileManager.default.removeItem(at: source); await service.scan(id: folderID)
        XCTAssertNotNil(service.errorMessage); XCTAssertEqual(library.books.map(\.id), [id]); XCTAssertTrue(library.hasAudio(try XCTUnwrap(library.books.first)))
    }
}
