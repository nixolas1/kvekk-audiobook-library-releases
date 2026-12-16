import Foundation
import XCTest
@testable import MyAudiobooks

final class LibraryRecoveryTests: XCTestCase {
    private func fixtureRoot() throws -> URL {
        let root = URL.temporaryDirectory.appending(path: UUID().uuidString, directoryHint: .isDirectory)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: false)
        addTeardownBlock { try? FileManager.default.removeItem(at: root) }
        return root
    }

    func testPrivateCopyIsJustTheSelectedDatabaseAndExistingSQLiteSidecars() throws {
        let root = try fixtureRoot()
        let store = root.appending(path: "default.store")
        let files = [
            "default.store": Data(repeating: 0x5a, count: 256 * 1024 + 37),
            "default.store-wal": Data("uncheckpointed changes".utf8),
            "default.store-shm": Data()
        ]
        for (name, bytes) in files { try bytes.write(to: root.appending(path: name)) }
        for name in ["other.store", "default.store-wal.copy", "library.store", "FolderRegistry.json", "episode.m4b"] {
            try Data("unrelated private bytes".utf8).write(to: root.appending(path: name))
        }
        let source = try XCTUnwrap(LibraryRecoverySource(storeURL: store, namespace: "personal", supportDirectory: root))
        let copy = try source.prepare()
        defer { copy.discard() }
        let archive = try CompanionArchive(url: copy.url)
        let bytes = try Data(contentsOf: copy.url)
        let end = Array(bytes.suffix(22))
        XCTAssertEqual(end.count, 22)
        guard end.count == 22 else { return }
        XCTAssertEqual(Int(end[10]) + 256 * Int(end[11]), files.count)
        XCTAssertNil(bytes.range(of: Data("unrelated private bytes".utf8)))
        XCTAssertNil(bytes.range(of: Data(root.path.utf8)))
        for (name, value) in files {
            XCTAssertEqual(try archive.read(name), value, name)
        }
        XCTAssertThrowsError(try PortableBackup.decode(bytes))
        let second = try source.prepare()
        defer { second.discard() }
        XCTAssertNotEqual(copy.url, second.url)
        copy.discard()
        XCTAssertFalse(FileManager.default.fileExists(atPath: copy.url.path))
        XCTAssertTrue(FileManager.default.fileExists(atPath: second.url.path))
        for (name, value) in files {
            XCTAssertEqual(try Data(contentsOf: root.appending(path: name)), value, name)
        }
    }

    func testQAConfigurationCannotCrossNamespacesOrFallBackToPersonal() throws {
        let support = try fixtureRoot()
        let qa = UUID().uuidString, other = UUID().uuidString
        let root = support.appending(path: "QA/" + qa, directoryHint: .isDirectory)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        let store = root.appending(path: "library.store")
        let personal = support.appending(path: "default.store")
        try Data("unrelated personal library".utf8).write(to: personal)
        XCTAssertNil(LibraryRecoverySource(storeURL: personal, namespace: "qa." + qa, supportDirectory: support))
        XCTAssertNil(LibraryRecoverySource(storeURL: store, namespace: "personal", supportDirectory: support))
        XCTAssertNil(LibraryRecoverySource(storeURL: store, namespace: "qa." + other, supportDirectory: support))
        XCTAssertNil(LibraryRecoverySource(storeURL: store, namespace: "qa.invalid", supportDirectory: support))
        XCTAssertNil(LibraryRecoverySource(storeURL: support.appending(path: "audio.mp3"), namespace: "personal", supportDirectory: support))
        let source = try XCTUnwrap(LibraryRecoverySource(storeURL: store, namespace: "qa." + qa, supportDirectory: support))
        XCTAssertThrowsError(try source.prepare()) { XCTAssertEqual($0 as? LibraryRecoveryError, .missing) }
        let journal = Data("interrupted fixture journal".utf8)
        try journal.write(to: root.appending(path: "library.store-journal"))
        let copy = try source.prepare()
        defer { copy.discard() }
        let archive = try CompanionArchive(url: copy.url)
        XCTAssertEqual(try archive.read("library.store-journal"), journal)
        XCTAssertNil(archive.canonical("default.store"))
        XCTAssertNil(archive.canonical("library.store"))
        XCTAssertNil(try Data(contentsOf: copy.url).range(of: Data(qa.utf8)))
    }

    func testEscapingLinksAndNonRegularFilesAbortTheWholeExport() throws {
        let root = try fixtureRoot(), outside = try fixtureRoot()
        let target = outside.appending(path: "external.store")
        let store = root.appending(path: "default.store"), sidecar = root.appending(path: "default.store-wal")
        let privateBytes = Data("outside fixture".utf8)
        try privateBytes.write(to: target)
        try Data("base".utf8).write(to: store)
        let source = try XCTUnwrap(LibraryRecoverySource(storeURL: store, namespace: "personal", supportDirectory: root))
        try FileManager.default.createSymbolicLink(at: sidecar, withDestinationURL: target)
        XCTAssertThrowsError(try source.prepare()) { XCTAssertEqual($0 as? LibraryRecoveryError, .unsafe) }
        try FileManager.default.removeItem(at: sidecar)
        try FileManager.default.linkItem(at: target, to: sidecar)
        XCTAssertThrowsError(try source.prepare()) { XCTAssertEqual($0 as? LibraryRecoveryError, .unsafe) }
        try FileManager.default.removeItem(at: sidecar)
        try FileManager.default.createDirectory(at: sidecar, withIntermediateDirectories: false)
        XCTAssertThrowsError(try source.prepare()) { XCTAssertEqual($0 as? LibraryRecoveryError, .unsafe) }
        XCTAssertEqual(try Data(contentsOf: target), privateBytes)

        let id = UUID().uuidString
        try FileManager.default.createSymbolicLink(at: root.appending(path: "QA"), withDestinationURL: outside)
        try FileManager.default.createDirectory(at: outside.appending(path: id), withIntermediateDirectories: false)
        try privateBytes.write(to: outside.appending(path: id + "/library.store"))
        let escape = root.appending(path: "QA/" + id + "/library.store")
        let qa = try XCTUnwrap(LibraryRecoverySource(storeURL: escape, namespace: "qa." + id, supportDirectory: root))
        XCTAssertThrowsError(try qa.prepare()) { XCTAssertEqual($0 as? LibraryRecoveryError, .unsafe) }
    }

    func testDiagnosticsRestrictFieldsAndLinkToThePublicSupportRepository() {
        let preview = SupportDiagnostics.preview(systemVersion: "secret-token", at: Date(timeIntervalSince1970: 0),
            installed: ["kobo", "librofm", "private-source", "user@example.org", "https://example.org/private"],
            enabled: ["librofm", "private-source"], failures: 2)
        XCTAssertEqual(preview.timestamp, "1970-01-01T00:00:00Z")
        XCTAssertEqual(preview.systemVersion, "Unknown")
        XCTAssertTrue(preview.text.contains("Kobo · disabled"))
        XCTAssertTrue(preview.text.contains("Libro.fm · enabled"))
        XCTAssertTrue(preview.text.contains("Other sources · 1 of 3 enabled"))
        for token in ["secret", "private", "user@", "example.org"] { XCTAssertFalse(preview.text.contains(token)) }
        let base = "https://github.com/nixolas1/kvekk-audiobook-library-releases"
        XCTAssertEqual(KvekkSupportLinks.project.absoluteString, base)
        XCTAssertEqual(KvekkSupportLinks.issues.absoluteString, base + "/issues")
        XCTAssertEqual(KvekkSupportLinks.sources.absoluteString, base + "/tree/main/marketplace")
        XCTAssertEqual(KvekkSupportLinks.notices.absoluteString, base + "/blob/main/OPEN_SOURCE_NOTICES.txt")
        XCTAssertEqual(KvekkSupportLinks.sourceRequests.absoluteString, base + "/issues?q=is%3Aissue+label%3Asource-request")
    }
}
