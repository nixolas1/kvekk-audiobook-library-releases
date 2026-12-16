import AVFoundation
import SwiftData
import XCTest
@testable import MyAudiobooks

@MainActor private final class WeeklyTestScheduler: WeeklyBackupScheduling {
    var launch: (@MainActor () async -> Bool)?
    var earliest: Date?
    var available = true
    var cancellations = 0

    func register(_ perform: @escaping @MainActor () async -> Bool) -> Bool {
        launch = perform
        return true
    }
    func schedule(earliest: Date) throws {
        guard available else { throw CocoaError(.featureUnsupported) }
        self.earliest = earliest
    }
    func cancel() { cancellations += 1; earliest = nil }
}

@MainActor private final class WeeklyTestSession {
    let directory: URL
    let defaults: UserDefaults
    let scheduler = WeeklyTestScheduler()
    var now = Date(timeIntervalSince1970: 1_800_000_000)
    var title = "First recording"
    var captures = 0

    init(directory: URL, defaults: UserDefaults) { self.directory = directory; self.defaults = defaults }
    var file: URL { directory.appending(path: "Chosen.json") }
    var privateDirectory: URL { directory.appending(path: "Private", directoryHint: .isDirectory) }

    func bytes() throws -> Data {
        try PortableBackup(root: [
            "format": .string("my-audiobooks-backup"), "version": .integer(1),
            "books": .array([.object(["id": .string("one"), "title": .string(title)])]),
            "follows": .array([]), "feedback": .array([])
        ]).encoded()
    }

    func manager(document: WeeklyBackupDocument? = nil) -> WeeklyBackupManager {
        WeeklyBackupManager(defaults: defaults, document: document ?? WeeklyBackupDocument(directory: privateDirectory),
                            scheduler: scheduler, now: { self.now }) {
            self.captures += 1
            return try self.bytes()
        }
    }

    func create(_ manager: WeeklyBackupManager) async throws {
        let began = await manager.beginSelection(create: true)
        XCTAssertTrue(began)
        let draft = try XCTUnwrap(manager.draftURL)
        XCTAssertEqual(try Data(contentsOf: draft), try bytes())
        try FileManager.default.moveItem(at: draft, to: file)
        let saved = await manager.finishSelection(file)
        XCTAssertTrue(saved, manager.errorMessage ?? "")
        XCTAssertFalse(FileManager.default.fileExists(atPath: draft.deletingLastPathComponent().path))
    }
}

@MainActor final class WeeklyBackupTests: XCTestCase {
    private func session() throws -> WeeklyTestSession {
        let root = URL.temporaryDirectory.appending(path: UUID().uuidString, directoryHint: .isDirectory)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: false)
        let suite = "WeeklyBackupTests." + UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        addTeardownBlock {
            defaults.removePersistentDomain(forName: suite)
            try? FileManager.default.removeItem(at: root)
        }
        return WeeklyTestSession(directory: root, defaults: defaults)
    }

    func testNewFileOptInRelaunchDueTimeShorterSnapshotAndDisable() async throws {
        let fixture = try session(), manager = fixture.manager()
        XCTAssertFalse(manager.enabled)
        XCTAssertNil(fixture.scheduler.earliest)
        let idle = await manager.runIfDue()
        XCTAssertTrue(idle)
        XCTAssertEqual(fixture.captures, 0)
        fixture.title = String(repeating: "A", count: 1_000)
        try await fixture.create(manager)
        XCTAssertEqual(fixture.captures, 1)
        XCTAssertEqual(manager.schedule?.destination.name, "Chosen.json")
        let original = try Data(contentsOf: fixture.file)
        let due = fixture.now.addingTimeInterval(7 * 24 * 60 * 60)
        XCTAssertEqual(fixture.scheduler.earliest, due)
        let reopened = fixture.manager()
        XCTAssertEqual(reopened.schedule, manager.schedule)
        fixture.title = "Short"
        fixture.now = due.addingTimeInterval(-1)
        let early = await fixture.scheduler.launch?()
        XCTAssertEqual(early, true)
        XCTAssertEqual(try Data(contentsOf: fixture.file), original)
        XCTAssertEqual(fixture.captures, 1)
        fixture.now = due
        let saved = await fixture.scheduler.launch?()
        XCTAssertEqual(saved, true, reopened.errorMessage ?? "")
        XCTAssertEqual(try Data(contentsOf: fixture.file), try fixture.bytes())
        XCTAssertEqual(reopened.schedule?.lastSuccess, due)
        XCTAssertEqual(fixture.captures, 2)
        XCTAssertEqual(fixture.scheduler.earliest, due.addingTimeInterval(WeeklyBackupSchedule.interval))
        reopened.disable()
        XCTAssertNil(fixture.scheduler.earliest)
        XCTAssertEqual(fixture.scheduler.cancellations, 1)
        XCTAssertFalse(fixture.manager().enabled)
        XCTAssertEqual(try Data(contentsOf: fixture.file), try fixture.bytes())
    }

    func testExistingFileRequiresConfirmationAndFailedChangeKeepsOriginalSchedule() async throws {
        let fixture = try session(), manager = fixture.manager()
        try await fixture.create(manager)
        let old = manager.schedule
        let other = fixture.directory.appending(path: "Other.json")
        let otherData = Data(#"{"unrelated":true}"#.utf8)
        try otherData.write(to: other)
        _ = await manager.beginSelection(create: false)
        let declined = await manager.finishSelection(other)
        XCTAssertFalse(declined)
        XCTAssertFalse(manager.busy)
        XCTAssertEqual(manager.schedule, old)
        XCTAssertEqual(try Data(contentsOf: other), otherData)
        _ = await manager.beginSelection(create: true)
        let draft = try XCTUnwrap(manager.draftURL)
        let wrongResult = await manager.finishSelection(other)
        XCTAssertFalse(wrongResult)
        XCTAssertFalse(FileManager.default.fileExists(atPath: draft.path))
        XCTAssertEqual(try Data(contentsOf: other), otherData)
        XCTAssertEqual(manager.schedule, old)
        _ = await manager.beginSelection(create: false)
        let replaced = await manager.finishSelection(other, overwriteConfirmed: true)
        XCTAssertTrue(replaced, manager.errorMessage ?? "")
        XCTAssertEqual(try Data(contentsOf: other), try fixture.bytes())
        XCTAssertEqual(manager.schedule?.destination.name, "Other.json")
        fixture.title = "Changed"
        let saved = await manager.runNow()
        XCTAssertTrue(saved)
        XCTAssertEqual(try Data(contentsOf: other), try fixture.bytes())
        XCTAssertNotEqual(try Data(contentsOf: fixture.file), try fixture.bytes())
    }

    func testExternalEditIsNeverClobberedAndFailureSurvivesRelaunchUntilConfirmedReselection() async throws {
        let fixture = try session(), manager = fixture.manager()
        try await fixture.create(manager)
        let original = fixture.now
        fixture.title = "Another device’s valid backup"
        let external = try fixture.bytes()
        try external.write(to: fixture.file)
        fixture.title = "Local revision"
        fixture.now.addTimeInterval(WeeklyBackupSchedule.interval)
        let success = await manager.runIfDue()
        XCTAssertFalse(success)
        XCTAssertEqual(manager.errorMessage, WeeklyBackupError.changed.localizedDescription)
        XCTAssertEqual(manager.schedule?.lastSuccess, original)
        XCTAssertEqual(try Data(contentsOf: fixture.file), external)
        let retry = fixture.now.addingTimeInterval(WeeklyBackupSchedule.retryDelay)
        XCTAssertEqual(fixture.scheduler.earliest, retry)
        let reopened = fixture.manager()
        XCTAssertEqual(reopened.errorMessage, manager.errorMessage)
        fixture.now = retry.addingTimeInterval(-1)
        let before = fixture.captures
        _ = await reopened.runIfDue()
        XCTAssertEqual(fixture.captures, before)
        _ = await reopened.beginSelection(create: false)
        let confirmed = await reopened.finishSelection(fixture.file, overwriteConfirmed: true)
        XCTAssertTrue(confirmed)
        XCTAssertNil(reopened.errorMessage)
        XCTAssertEqual(try Data(contentsOf: fixture.file), try fixture.bytes())
    }

    func testUnavailableSchedulerUsesForegroundCatchUpAndDeletedFileRequiresNewSelection() async throws {
        let fixture = try session()
        fixture.scheduler.available = false
        let manager = fixture.manager()
        try await fixture.create(manager)
        XCTAssertTrue(manager.foregroundOnly)
        fixture.now.addTimeInterval(WeeklyBackupSchedule.interval + 120)
        fixture.title = "Foreground"
        let saved = await manager.runIfDue()
        XCTAssertTrue(saved)
        XCTAssertEqual(try Data(contentsOf: fixture.file), try fixture.bytes())
        try FileManager.default.removeItem(at: fixture.file)
        let missing = await manager.runNow()
        XCTAssertFalse(missing)
        XCTAssertNotNil(manager.errorMessage)
        XCTAssertFalse(FileManager.default.fileExists(atPath: fixture.file.path))
        fixture.scheduler.available = true
        try await fixture.create(manager)
        XCTAssertFalse(manager.foregroundOnly)
        XCTAssertNil(manager.errorMessage)
        fixture.now.addTimeInterval(-60)
        XCTAssertEqual(manager.schedule?.nextAttempt(now: fixture.now), fixture.now)
    }

    func testInvalidSnapshotAndOversizedTargetLeaveOriginalIntact() async throws {
        let fixture = try session(), document = WeeklyBackupDocument(directory: fixture.privateDirectory)
        let original = Data("untouched".utf8)
        try original.write(to: fixture.file)
        var malformed = try PortableBackup.decode(fixture.bytes())
        malformed.root["settings"] = .object(["playerArtworkGradient": .string("false")])
        XCTAssertThrowsError(try PortableBackup.decode(malformed.encoded()))
        do {
            _ = try await document.save(Data("{}".utf8), to: .replaceConfirmed(fixture.file))
            XCTFail("Invalid snapshot was accepted")
        } catch is BackupError {}
        XCTAssertEqual(try Data(contentsOf: fixture.file), original)
        let handle = try FileHandle(forWritingTo: fixture.file)
        try handle.truncate(atOffset: UInt64(PortableBackup.maximumBytes + 1))
        try handle.close()
        do {
            _ = try await document.save(fixture.bytes(), to: .replaceConfirmed(fixture.file))
            XCTFail("Oversized destination was accepted")
        } catch let error as WeeklyBackupError { XCTAssertEqual(error, .tooLarge) }
        XCTAssertEqual(try fixture.file.resourceValues(forKeys: [.fileSizeKey]).fileSize, PortableBackup.maximumBytes + 1)
        XCTAssertFalse(document.hasRecovery)
    }

    func testInterruptedRunAndPickerBlockWritesUntilManualRetry() async throws {
        let fixture = try session(), manager = fixture.manager()
        try await fixture.create(manager)
        let original = try Data(contentsOf: fixture.file)
        fixture.title = "Ready to retry"
        fixture.now.addTimeInterval(WeeklyBackupSchedule.interval)
        _ = await manager.beginSelection(create: false)
        let whilePicking = await manager.runIfDue()
        XCTAssertFalse(whilePicking)
        XCTAssertEqual(try Data(contentsOf: fixture.file), original)
        manager.cancelSelection()
        let attempt = Task { @MainActor in await manager.runNow() }
        attempt.cancel()
        let interrupted = await attempt.value
        XCTAssertFalse(interrupted)
        XCTAssertFalse(manager.busy)
        XCTAssertEqual(try Data(contentsOf: fixture.file), original)
        let retried = await manager.runNow()
        XCTAssertTrue(retried, manager.errorMessage ?? "")
        XCTAssertNil(manager.errorMessage)
        XCTAssertEqual(try Data(contentsOf: fixture.file), try fixture.bytes())
    }

    func testUnresolvableBookmarkDoesNotFallBackToAFileName() async throws {
        let fixture = try session(), document = WeeklyBackupDocument(directory: fixture.privateDirectory)
        let marker = Data("original".utf8)
        try marker.write(to: fixture.file)
        let invalid = WeeklyBackupDestination(bookmark: Data("invalid".utf8), name: fixture.file.lastPathComponent, digest: Data())
        do {
            _ = try await document.save(fixture.bytes(), to: .update(invalid))
            XCTFail("A file name cannot authorize writing")
        } catch let error as WeeklyBackupError { XCTAssertEqual(error, .access) }
        XCTAssertEqual(try Data(contentsOf: fixture.file), marker)
    }

    func testFailedVerificationRestoresPreviousContents() async throws {
        let fixture = try session()
        let original = Data(#"{"my":"original"}"#.utf8)
        try original.write(to: fixture.file)
        let document = WeeklyBackupDocument(directory: fixture.privateDirectory) { bytes, file in
            let written = bytes == original ? bytes : Data("short write".utf8)
            try written.write(to: file, options: .atomic)
        }
        do {
            _ = try await document.save(fixture.bytes(), to: .replaceConfirmed(fixture.file))
            XCTFail("A short write cannot be marked successful")
        } catch let error as WeeklyBackupError { XCTAssertEqual(error, .verification) }
        XCTAssertEqual(try Data(contentsOf: fixture.file), original)
        XCTAssertFalse(document.hasRecovery)
    }

    func testFailedRollbackKeepsPrivateRecoveryAcrossRelaunchAndBlocksFurtherWrites() async throws {
        let fixture = try session()
        let original = Data(#"{"my":"original"}"#.utf8)
        try original.write(to: fixture.file)
        let document = WeeklyBackupDocument(directory: fixture.privateDirectory) { _, file in
            try Data("incomplete".utf8).write(to: file)
            throw CocoaError(.fileWriteUnknown)
        }
        let manager = fixture.manager(document: document)
        _ = await manager.beginSelection(create: false)
        let saved = await manager.finishSelection(fixture.file, overwriteConfirmed: true)
        XCTAssertFalse(saved)
        XCTAssertFalse(manager.enabled)
        let recovered = fixture.manager()
        XCTAssertTrue(recovered.hasRecovery)
        XCTAssertEqual(try recovered.recoveryData(), original)
        let blocked = await recovered.beginSelection(create: true)
        XCTAssertFalse(blocked)
        XCTAssertThrowsError(try recovered.didExportRecovery(Data()))
        XCTAssertTrue(recovered.hasRecovery)
        try recovered.didExportRecovery(original)
        XCTAssertFalse(recovered.hasRecovery)
        XCTAssertFalse(document.hasRecovery)
    }

    func testPortablePreferencesAndRemovalStopPlaybackFenceTransfersAndRetainAudioAndLastBackup() async throws {
        let fixture = try session()
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let container = try ModelContainer(for: schema, migrationPlan: LibraryMigrationPlan.self,
            configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        let store = try LibraryStore(container: container, audioRoot: fixture.directory.appending(path: "Audio"))
        let player = PlaybackService(defaults: fixture.defaults)
        defer { player.stop() }
        let audio = fixture.directory.appending(path: "Fixture.wav")
        let format = try XCTUnwrap(AVAudioFormat(standardFormatWithSampleRate: 16_000, channels: 1))
        let buffer = try XCTUnwrap(AVAudioPCMBuffer(pcmFormat: format, frameCapacity: 16_000))
        buffer.frameLength = 16_000
        buffer.floatChannelData![0].update(repeating: 0, count: 16_000)
        try AVAudioFile(forWriting: audio, settings: format.settings).write(from: buffer)
        let imported = await store.importAudio([audio])
        let id = try XCTUnwrap(imported)
        let book = try XCTUnwrap(store.books.first)
        let copy = try XCTUnwrap(store.urls(for: book).first)
        let savedAudio = try Data(contentsOf: copy)
        try store.createLibraryList(name: "Keep in backup", bookIDs: [id])
        try player.load(bookID: id, title: book.title, urls: [copy])
        let manager = WeeklyBackupManager(store: store, player: player, defaults: fixture.defaults, backgroundEnabled: false)
        XCTAssertEqual(BackupPreferencesAdapter.portableSort("recent"), "RECENT")
        XCTAssertEqual(BackupPreferencesAdapter.portableSort("played"), "RECENT")
        XCTAssertEqual(BackupPreferencesAdapter.nativeSort("NARRATOR"), "narrator")
        try BackupPreferencesAdapter.capture(store: store, player: player, appearance: "system", defaults: fixture.defaults)
        XCTAssertEqual(store.portableSettings["playerArtworkGradient"]?.bool, true)
        fixture.defaults.set("narrator", forKey: "library.sort")
        fixture.defaults.set(false, forKey: "playerArtworkGradient")
        fixture.defaults.set("private-fixture", forKey: "account.credential")
        _ = await manager.beginSelection(create: true)
        try FileManager.default.moveItem(at: XCTUnwrap(manager.draftURL), to: fixture.file)
        let enabled = await manager.finishSelection(fixture.file)
        XCTAssertTrue(enabled, manager.errorMessage ?? "")
        let saved = try Data(contentsOf: fixture.file)
        let preview = try BackupRestorePreview(url: fixture.file)
        XCTAssertEqual(preview.books, 1)
        XCTAssertEqual(preview.lists, 1)
        XCTAssertEqual(preview.data, saved)
        let backup = try PortableBackup.decode(saved)
        XCTAssertEqual(backup.root["lists"]?.array?.count, 1)
        XCTAssertEqual(backup.root["listMemberships"]?.array?.count, 1)
        XCTAssertEqual(backup.root["settings"]?.object?["playerArtworkGradient"]?.bool, false)
        XCTAssertEqual(backup.root["settings"]?.object?["librarySort"]?.string, "NARRATOR")
        XCTAssertFalse(String(decoding: saved, as: UTF8.self).contains("private-fixture"))
        XCTAssertFalse(String(decoding: saved, as: UTF8.self).contains(copy.path))
        fixture.defaults.set(true, forKey: "playerArtworkGradient")
        fixture.defaults.set("title", forKey: "library.sort")
        _ = BackupPreferencesAdapter.apply(store: store, player: player, currentAppearance: "dark", defaults: fixture.defaults)
        XCTAssertFalse(fixture.defaults.bool(forKey: "playerArtworkGradient"))
        XCTAssertEqual(fixture.defaults.string(forKey: "library.sort"), "narrator")
        XCTAssertThrowsError(try BackupLibraryRemoval.perform(store: store, player: player, weekly: manager,
            servicesBusy: true, cancelTransfers: { XCTFail("Busy guard ran too late") }))
        XCTAssertEqual(player.currentBookID, id)
        XCTAssertTrue(manager.enabled)
        var state = try store.readState()
        state.pendingAudioImports["in-progress"] = id
        try store.writeState(state)
        XCTAssertThrowsError(try BackupLibraryRemoval.perform(store: store, player: player, weekly: manager,
            servicesBusy: false, cancelTransfers: { XCTFail("A pending audio import must block removal") }))
        XCTAssertEqual(player.currentBookID, id)
        state.pendingAudioImports = [:]
        try store.writeState(state)
        var fenced = false
        try BackupLibraryRemoval.perform(store: store, player: player, weekly: manager, servicesBusy: false) {
            XCTAssertNil(player.currentBookID)
            XCTAssertEqual(store.books.first?.id, id)
            fenced = true
        }
        XCTAssertTrue(fenced)
        XCTAssertTrue(store.books.isEmpty)
        XCTAssertTrue(store.libraryLists.isEmpty)
        XCTAssertFalse(manager.enabled)
        XCTAssertEqual(try Data(contentsOf: copy), savedAudio)
        XCTAssertEqual(try Data(contentsOf: audio), savedAudio)
        XCTAssertEqual(try Data(contentsOf: fixture.file), saved)
        XCTAssertEqual(fixture.defaults.string(forKey: "account.credential"), "private-fixture")
    }
}
