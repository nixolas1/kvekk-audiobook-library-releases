import XCTest
@testable import MyAudiobooks

final class WelcomeStateTests: XCTestCase {
    @MainActor func testFreePresetExplainsEnabledCatalogsAndExcludesStaleIDsAndPeerSources() throws {
        let name = "welcome-test-" + UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: name))
        defer { defaults.removePersistentDomain(forName: name) }
        let catalog = SourceCatalog(defaults: defaults)
        let packages = catalog.packages
        let free = WelcomeSourceSelection.freeIDs(in: packages)
        XCTAssertEqual(free, ["org.archive.librivox", "org.librivox.official", "goodreads", "org.openlibrary.metadata", "audiobookdb"])
        XCTAssertEqual(WelcomeSourceSelection.summary(sources: packages, draft: free.union(["removed"])),
                       "2 LibriVox catalogs and 3 sources for book details")
        XCTAssertEqual(WelcomeSourceSelection.summary(sources: packages, draft: ["audible"]), "Audible")
        XCTAssertEqual(WelcomeSourceSelection.summary(sources: packages, draft: []), "")
    }

    @MainActor func testFirstRunResumesAndExplicitEmptySourceDraftSurvives() throws {
        let name="welcome-test-"+UUID().uuidString, defaults=try XCTUnwrap(UserDefaults(suiteName:name))
        defer { defaults.removePersistentDomain(forName:name) }
        let state=WelcomeState(defaults:defaults,existingInstallation:false)
        XCTAssertEqual(state.disposition,.pending)
        state.move(to:2); state.saveDraft([])
        let restored=WelcomeState(defaults:defaults,existingInstallation:true)
        XCTAssertEqual(restored.step,2); XCTAssertEqual(restored.draft,[]); XCTAssertEqual(restored.disposition,.pending)
        restored.finish(skipped:true)
        XCTAssertEqual(WelcomeState(defaults:defaults,existingInstallation:false).disposition,.skipped)
    }
    @MainActor func testExistingEmptyStoreBypassesButNewQANamespaceDoesNot() throws {
        let name="welcome-test-"+UUID().uuidString, defaults=try XCTUnwrap(UserDefaults(suiteName:name))
        defer { defaults.removePersistentDomain(forName:name) }
        let root=FileManager.default.temporaryDirectory.appending(path:UUID().uuidString)
        defer { try? FileManager.default.removeItem(at:root) }
        try FileManager.default.createDirectory(at:root,withIntermediateDirectories:true)
        let url=root.appending(path:"library.store")
        XCTAssertFalse(WelcomeState.hasExistingInstallation(defaults:defaults,libraryURL:url))
        try Data().write(to:url)
        XCTAssertTrue(WelcomeState.hasExistingInstallation(defaults:defaults,libraryURL:url))
        XCTAssertEqual(WelcomeState(defaults:defaults,existingInstallation:true).disposition,.existing)
    }
    @MainActor func testReplayCanKeepOriginalDispositionAndPageUntouched() throws {
        let name="welcome-test-"+UUID().uuidString, defaults=try XCTUnwrap(UserDefaults(suiteName:name))
        defer { defaults.removePersistentDomain(forName:name) }
        let state=WelcomeState(defaults:defaults,existingInstallation:true)
        state.move(to:3)
        // Replay owns its local page; construction must not rewrite persisted disposition.
        let replayState=WelcomeState(defaults:defaults,existingInstallation:false)
        XCTAssertEqual(replayState.disposition,.existing); XCTAssertEqual(replayState.step,3)
    }
    @MainActor func testNamespacedSettingsBypassEvenWithoutDatabase() throws {
        let name = "welcome-test-" + UUID().uuidString, defaults = try XCTUnwrap(UserDefaults(suiteName: name))
        defer { defaults.removePersistentDomain(forName: name) }
        let absent = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString + ".store")
        defaults.set([], forKey: "sources.enabled.v1")
        XCTAssertTrue(WelcomeState.hasExistingInstallation(defaults: defaults, libraryURL: absent))
    }

}
