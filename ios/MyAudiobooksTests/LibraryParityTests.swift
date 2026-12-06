import XCTest
@testable import MyAudiobooks

final class LibraryParityTests: XCTestCase {
    func testCanonicalSeriesMembershipRetainsCompleteAuthorSet() {
        let a = LibraryProjection.seriesKey(series: "Example #1", author: "Alice (Author), Bob (Narrator)", id: "1")
        let b = LibraryProjection.seriesKey(series: "Example #2", author: "Alice", id: "2")
        XCTAssertEqual(a, b)
        XCTAssertNotEqual(a, LibraryProjection.seriesKey(series: "Example #3", author: "Alice, Carol", id: "3"))
        XCTAssertEqual(LibraryProjection.authors("Carol, Alice"), LibraryProjection.authors("Alice (Author); Carol — Author"))
    }
    func testFolderScanKeepsBooksSeparateAndIgnoresSymlinks() async throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: root.appendingPathComponent("Book"), withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: root) }
        for name in ["10.mp3", "2.mp3", "notes.txt"] { try Data([1]).write(to: root.appendingPathComponent("Book/" + name)) }
        let outside = root.deletingLastPathComponent().appendingPathComponent(UUID().uuidString + ".mp3")
        try Data().write(to: outside)
        defer { try? FileManager.default.removeItem(at: outside) }
        try FileManager.default.createSymbolicLink(at: root.appendingPathComponent("linked.mp3"), withDestinationURL: outside)
        let scan = try await FolderScanner().scan(root: root, excluding: root.appendingPathComponent("unused-app-audio"))
        XCTAssertEqual(scan.groups.count, 1)
        XCTAssertEqual(scan.groups.first?.files.map { URL(fileURLWithPath: $0.relativePath).lastPathComponent }, ["2.mp3", "10.mp3"])
        XCTAssertGreaterThan(scan.skipped, 0)
        XCTAssertTrue(FileManager.default.fileExists(atPath: outside.path))
    }
    func testFolderRootFilesAreSeparateAndFingerprintsIgnoreLocation() async throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: root.appendingPathComponent("Nested"), withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: root) }
        for name in ["a.mp3", "b.mp3", "Nested/one.mp3", "Nested/two.mp3"] { try Data(name.utf8).write(to: root.appendingPathComponent(name)) }
        let result = try await FolderScanner().scan(root: root, excluding: root.appendingPathComponent("unused-app-audio"))
        XCTAssertEqual(result.groups.count, 3)
        XCTAssertEqual(result.groups.filter { $0.relativeDirectory.hasPrefix("file:") }.count, 2)
        XCTAssertEqual(result.groups.first { $0.title == "Nested" }?.files.count, 2)
        let copy = root.appendingPathComponent("copy.mp3")
        try FileManager.default.copyItem(at: root.appendingPathComponent("a.mp3"), to: copy)
        XCTAssertEqual(try FolderContentFingerprint.fingerprint([copy]), try FolderContentFingerprint.fingerprint([root.appendingPathComponent("a.mp3")]))
        XCTAssertNotEqual(try FolderContentFingerprint.fingerprint([copy]), try FolderContentFingerprint.fingerprint([root.appendingPathComponent("b.mp3")]))
    }
    func testProjectionPreservesStandaloneSortAndFiltersWithoutStaleMembership() {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        let items = [
            LibraryProjectionItem(id: "b", title: "Zulu", author: "Alice", series: nil, source: "one", added: .distantPast, played: nil, finished: false, directory: "b", filenames: []),
            LibraryProjectionItem(id: "a", title: "Alpha", author: "Bob", series: nil, source: "two", added: .distantPast, played: nil, finished: true, directory: "a", filenames: [])
        ]
        let all = LibraryProjection.prepare(LibraryProjectionRequest(items: items, root: root, query: "", status: "all", source: "all", sort: "title"))
        XCTAssertEqual(all.ids, ["a", "b"])
        XCTAssertEqual(all.shelves["standalone"], ["a", "b"])
        let filtered = LibraryProjection.prepare(LibraryProjectionRequest(items: items, root: root, query: "Zulu", status: "unfinished", source: "one", sort: "title"))
        XCTAssertEqual(filtered.ids, ["b"])
        XCTAssertTrue(filtered.audioIDs.isEmpty)
    }
    func testUnknownAuthorsNeverShareBatchMembership() {
        XCTAssertNotEqual(LibraryProjection.seriesKey(series: "Example #1", author: "Unknown author", id: "1"), LibraryProjection.seriesKey(series: "Example #2", author: "Unknown author", id: "2"))
        XCTAssertNil(LibraryProjection.seriesKey(series: nil, author: "Alice", id: "1"))
    }
}
