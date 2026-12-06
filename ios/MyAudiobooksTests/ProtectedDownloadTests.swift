import AVFoundation
import SwiftData
import XCTest
@testable import MyAudiobooks

private final class ProtectedTransferFixture: DownloadTransferring, @unchecked Sendable {
    var onEvent: (@Sendable (DownloadTransferEvent) -> Void)?
    var tokens: [DownloadToken] = []
    func start(url: URL, token: DownloadToken, resumeData: Data?, policy: DownloadRedirectPolicy) -> Int { tokens.append(token); return tokens.count }
    func cancel(id: Int) {}
    func invalidate() {}
}
private actor HeldProtectedPreparation: ProtectedAudioPreparing {
    let output: URL
    let started: @Sendable () -> Void
    var release: CheckedContinuation<Void, Never>?
    init(output: URL, started: @escaping @Sendable () -> Void) { self.output = output; self.started = started }
    func resume() { release?.resume(); release = nil }
    func prepare(input: URL, preparation: ProtectedAudioPreparation, chapters: [ProtectedAudioChapter], expectedBytes: Int64?,
                 progress: @escaping @Sendable (Double) -> Void) async throws -> PreparedProtectedAudio {
        await withCheckedContinuation { release = $0; started() }
        // Deliberately ignore cancellation to exercise the queue's independent generation guard.
        return PreparedProtectedAudio(url: output, inputBytes: 1, outputBytes: Int64(try Data(contentsOf: output).count), duration: 3)
    }
}

@MainActor final class ProtectedDownloadTests: XCTestCase {
    private struct Fixture {
        let root: URL; let defaults: UserDefaults; let suite: String; let library: LibraryStore; let book: LibraryBook
        func cleanup() { defaults.removePersistentDomain(forName: suite); try? FileManager.default.removeItem(at: root) }
    }
    private func setup() throws -> Fixture {
        let root = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString).resolvingSymlinksInPath()
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let container = try ModelContainer(for: schema, migrationPlan: LibraryMigrationPlan.self,
            configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        let library = try LibraryStore(container: container, audioRoot: root.appending(path: "Audio"))
        let book = try library.saveCatalogBook(sourceID: "audible.owned", sourceBookID: "SYNTHETIC", title: "Synthetic owned recording",
            author: "Fixture", summary: "", coverURL: nil, series: nil, narrator: nil, releaseDate: nil, durationSeconds: 3, sizeBytes: 0)
        try library.setSourceMarketplace(bookID: book.id, marketplace: "de")
        let suite = "protected-download-tests." + UUID().uuidString
        return Fixture(root: root, defaults: try XCTUnwrap(UserDefaults(suiteName: suite)), suite: suite, library: library, book: book)
    }
    private func resource(_ name: String, _ ext: String) throws -> URL {
        try XCTUnwrap(Bundle(for: Self.self).url(forResource: name, withExtension: ext))
    }
    private func input(_ downloads: DownloadStore) throws -> URL {
        let url = downloads.inbox.appending(path: UUID().uuidString + ".part")
        try FileManager.default.copyItem(at: resource("synthetic", "aaxc"), to: url)
        return url
    }
    private func descriptor(wrong: Bool = false) -> DownloadFile {
        DownloadFile(url: URL(string: "https://audio.example.org/book.aaxc?ticket=private-license-url")!, filename: "book.aaxc", title: "Protected tone",
            preparation: .aaxc(key: wrong ? Data(repeating: 0, count: 16) : Data(0..<16), iv: Data(16..<32)))
    }
    private func waitUntil(_ condition: () -> Bool, diagnostics: () -> String) async throws {
        let deadline = Date().addingTimeInterval(10)
        while !condition(), Date() < deadline { try await Task.sleep(for: .milliseconds(10)) }
        guard condition() else { XCTFail(diagnostics()); throw NSError(domain: "ProtectedQueueTimeout", code: 1) }
    }
    func testFullProtectedDownloadAttachesVerifiedM4BWithStableLibraryIdentityAndNoQueuedSecrets() async throws {
        let fixture = try setup(); defer { fixture.cleanup() }
        fixture.library.checkpoint(bookID: fixture.book.id, trackIndex: 0, position: 1.25)
        let transport = ProtectedTransferFixture()
        let downloads = DownloadStore(library: fixture.library, defaults: fixture.defaults, rootURL: fixture.root.appending(path: "Downloads"), transport: transport, observeSuspension: false)
        _ = try downloads.enqueue(bookID: fixture.book.id, title: fixture.book.title, files: [descriptor()], allowedHosts: ["audio.example.org"])
        let bytes = try String(contentsOf: downloads.root.appending(path: "jobs.json"), encoding: .utf8)
        XCTAssertFalse(bytes.contains("private-license-url")); XCTAssertFalse(bytes.contains("000102030405060708090a0b0c0d0e0f")); XCTAssertFalse(bytes.contains("preparation"))
        transport.onEvent?(.finished(try XCTUnwrap(transport.tokens.first), file: try input(downloads)))
        try await waitUntil({ downloads.jobs.first?.state == .ready }, diagnostics: { "State=\(downloads.jobs.first?.state.rawValue ?? "nil"), errors=\(downloads.jobs.compactMap(\.errorMessage))" })
        XCTAssertEqual(fixture.library.books.first?.id, fixture.book.id)
        XCTAssertEqual(fixture.book.positionSeconds, 1.25, accuracy: 0.01)
        XCTAssertTrue(fixture.library.hasAudio(fixture.book))
        XCTAssertEqual(fixture.library.urls(for: fixture.book).first?.pathExtension, "m4b")
        XCTAssertEqual(fixture.book.tracks.first?.originalFilename, "book.m4b")
    }
    func testAccountChangeDuringPreparationInvalidatesLateOutputAndKeepsExistingAudioProgress() async throws {
        let fixture = try setup(); defer { fixture.cleanup() }
        await fixture.library.importAudio([try resource("tone", "m4b")], relinkBookID: fixture.book.id)
        XCTAssertNil(fixture.library.errorMessage)
        fixture.library.checkpoint(bookID: fixture.book.id, trackIndex: 0, position: 1.25)
        let oldURLs = fixture.library.urls(for: fixture.book), originalBytes = try oldURLs.map { try Data(contentsOf: $0) }
        let transport = ProtectedTransferFixture()
        let root = fixture.root.appending(path: "Downloads")
        let scope = root.appending(path: "Inbox")
        try FileManager.default.createDirectory(at: scope, withIntermediateDirectories: true)
        let lateOutput = scope.appending(path: "late.m4b")
        try FileManager.default.copyItem(at: resource("tone", "m4b"), to: lateOutput)
        let started = expectation(description: "Preparation entered")
        let held = HeldProtectedPreparation(output: lateOutput, started: { started.fulfill() })
        let downloads = DownloadStore(library: fixture.library, defaults: fixture.defaults, rootURL: root, transport: transport, observeSuspension: false, protectedPreparer: held)
        _ = try downloads.enqueue(bookID: fixture.book.id, title: fixture.book.title, files: [descriptor()], allowedHosts: ["audio.example.org"])
        let token = try XCTUnwrap(transport.tokens.first)
        transport.onEvent?(.finished(token, file: try input(downloads)))
        await fulfillment(of: [started], timeout: 5)
        downloads.discardTransientPlans(sourceIDs: ["audible", "audible.owned"])
        XCTAssertEqual(downloads.jobs.first?.state, .paused)
        XCTAssertNotEqual(downloads.jobs.first?.generation, token.generation)
        await held.resume()
        try await waitUntil({ !FileManager.default.fileExists(atPath: lateOutput.path) }, diagnostics: { "Late private output was not discarded" })
        XCTAssertEqual(downloads.jobs.first?.state, .paused)
        XCTAssertEqual(fixture.book.positionSeconds, 1.25)
        XCTAssertEqual(fixture.library.urls(for: fixture.book), oldURLs)
        XCTAssertEqual(try oldURLs.map { try Data(contentsOf: $0) }, originalBytes)
    }
    func testWrongProtectedLicenseCannotReportReadyUsingExistingAudio() async throws {
        let fixture = try setup(); defer { fixture.cleanup() }
        await fixture.library.importAudio([try resource("tone", "m4b")], relinkBookID: fixture.book.id)
        let oldURLs = fixture.library.urls(for: fixture.book), oldBytes = try oldURLs.map { try Data(contentsOf: $0) }
        let transport = ProtectedTransferFixture()
        let downloads = DownloadStore(library: fixture.library, defaults: fixture.defaults, rootURL: fixture.root.appending(path: "Downloads"), transport: transport, observeSuspension: false)
        _ = try downloads.enqueue(bookID: fixture.book.id, title: fixture.book.title, files: [descriptor(wrong: true)], allowedHosts: ["audio.example.org"])
        transport.onEvent?(.finished(try XCTUnwrap(transport.tokens.first), file: try input(downloads)))
        try await waitUntil({ downloads.jobs.first?.state == .failed }, diagnostics: { "Incorrect protected license did not fail" })
        XCTAssertTrue(fixture.library.hasAudio(fixture.book))
        XCTAssertEqual(try oldURLs.map { try Data(contentsOf: $0) }, oldBytes)
        XCTAssertNotEqual(downloads.jobs.first?.state, .ready)
    }
}
