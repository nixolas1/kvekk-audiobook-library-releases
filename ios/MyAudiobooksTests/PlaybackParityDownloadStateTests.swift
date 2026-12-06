import Foundation
import SwiftData
import XCTest
@testable import MyAudiobooks

private final class ParityIdleTransport: DownloadTransferring, @unchecked Sendable {
    var onEvent: (@Sendable (DownloadTransferEvent) -> Void)?
    func start(url: URL, token: DownloadToken, resumeData: Data?, policy: DownloadRedirectPolicy) -> Int { 1 }
    func cancel(id: Int) { }
    func invalidate() { }
}
private actor ParityStreamGate: OfflineStreamPreparingService {
    var started = false
    var released = false
    var callback: (@Sendable (Double) -> Void)?
    func prepare(acquisition: StreamAcquisition, allowedHosts: Set<String>, workspace: URL, unmeteredOnly: Bool,
                 cancelled: @escaping @Sendable () -> Bool, progress: @escaping @Sendable (Double) -> Void) async throws -> URL {
        started = true; callback = progress; progress(0.25)
        while !released { try await Task.sleep(for: .milliseconds(10)) }
        try Task.checkCancellation()
        try FileManager.default.createDirectory(at: workspace, withIntermediateDirectories: true)
        let fixture = try XCTUnwrap(Bundle(for: PlaybackParityDownloadStateTests.self).url(forResource: "chapters", withExtension: "m4b"))
        let output = workspace.appending(path: UUID().uuidString + ".m4b")
        try FileManager.default.copyItem(at: fixture, to: output)
        return output
    }
    func release() { released = true }
    func hasStarted() -> Bool { started }
    func lateProgress() { callback?(0.5) }
}
private actor ParityValidationGate {
    var started = false
    var released = false
    func validate(_ input: URL) async throws -> Int64 {
        started = true
        while !released { try await Task.sleep(for: .milliseconds(10)) }
        return try await DownloadAudioValidator.shared.validate(input, expectedBytes: nil)
    }
    func release() { released = true }
    func hasStarted() -> Bool { started }
}

@MainActor final class PlaybackParityDownloadStateTests: XCTestCase {
    private func wait(_ condition: () async -> Bool) async throws {
        let end = Date().addingTimeInterval(5)
        while Date() < end {
            if await condition() { return }
            try await Task.sleep(for: .milliseconds(10))
        }
        XCTFail("The controlled download state did not advance")
        throw CancellationError()
    }
    private func library(_ root: URL) throws -> LibraryStore {
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let database = try ModelContainer(for: schema, migrationPlan: LibraryMigrationPlan.self,
            configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        return try LibraryStore(container: database, audioRoot: root.appending(path: "Audio"))
    }
    private func book(_ library: LibraryStore, _ id: String) throws -> LibraryBook {
        try library.saveCatalogBook(sourceID: "fixture", sourceBookID: id, title: id, author: "Original author",
            summary: "", coverURL: nil, series: nil, narrator: nil, releaseDate: nil, durationSeconds: 0, sizeBytes: 0)
    }
    func testRemovingAnotherJobDuringAwaitedValidationDoesNotChangeAttachmentAndLateProgressCannotRegressReady() async throws {
        let root = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString).resolvingSymlinksInPath()
        defer { try? FileManager.default.removeItem(at: root) }
        let library = try library(root), target = try book(library, "target"), other = try book(library, "other")
        let stream = ParityStreamGate(), validation = ParityValidationGate()
        let store = DownloadStore(library: library, defaults: UserDefaults(suiteName: UUID().uuidString)!, rootURL: root.appending(path: "Downloads"),
            transport: ParityIdleTransport(), observeSuspension: false, streamPreparer: stream,
            streamValidator: { try await validation.validate($0) })
        let id = try store.enqueueStream(bookID: target.id, title: target.title,
            acquisition: StreamAcquisition(kind: .hls, manifestURL: URL(string: "https://audio.example.org/book.m3u8")!), allowedHosts: ["audio.example.org"])
        try await wait { await stream.hasStarted() }
        let otherID = try store.enqueue(bookID: other.id, title: other.title,
            files: [DownloadFile(url: URL(string: "https://audio.example.org/other.mp3")!, filename: "other.mp3")], allowedHosts: ["audio.example.org"])
        await stream.release()
        try await wait { await validation.hasStarted() }
        try store.delete(id: otherID)
        await validation.release()
        try await wait { store.jobs.first(where: { $0.id == id })?.state == .ready }
        XCTAssertTrue(library.hasAudio(target))
        XCTAssertFalse(library.hasAudio(other))
        await stream.lateProgress()
        try await Task.sleep(for: .milliseconds(50))
        XCTAssertEqual(store.jobs.first(where: { $0.id == id })?.state, .ready)
        XCTAssertEqual(store.jobs.first(where: { $0.id == id })?.bookID, target.id)
    }
    func testDeletingActiveStreamCancelsGenerationWithoutRecreatingLibraryAudio() async throws {
        let root = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString).resolvingSymlinksInPath()
        defer { try? FileManager.default.removeItem(at: root) }
        let library = try library(root), target = try book(library, "target")
        let stream = ParityStreamGate()
        let store = DownloadStore(library: library, defaults: UserDefaults(suiteName: UUID().uuidString)!, rootURL: root.appending(path: "Downloads"),
            transport: ParityIdleTransport(), observeSuspension: false, streamPreparer: stream)
        let id = try store.enqueueStream(bookID: target.id, title: target.title,
            acquisition: StreamAcquisition(kind: .dash, manifestURL: URL(string: "https://audio.example.org/book.mpd")!), allowedHosts: ["audio.example.org"])
        try await wait { await stream.hasStarted() }
        try store.delete(id: id)
        await stream.release(); await stream.lateProgress()
        try await Task.sleep(for: .milliseconds(100))
        XCTAssertTrue(store.jobs.isEmpty)
        XCTAssertFalse(library.hasAudio(target))
        XCTAssertEqual(library.books.count, 1)
    }
}
