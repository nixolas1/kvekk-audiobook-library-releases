import Foundation
import SwiftData
import XCTest
@testable import MyAudiobooks

private final class CoordinatorLibbySecrets: AccountSecretStore, @unchecked Sendable {
    private let lock = NSLock()
    private var data: Data?
    init() throws { data = try JSONEncoder().encode(LibbyDeviceIdentity(identity: "fixture-account", chip: "fixture-chip")) }
    func read(account: String) throws -> Data? { lock.withLock { data } }
    func write(_ value: Data, account: String) throws { lock.withLock { data = value } }
    func remove(account: String) throws { lock.withLock { data = nil } }
}
private actor CoordinatorLibbyTransport: LibbyTransport {
    var held: CheckedContinuation<(Data, Int), Never>?
    var authorizationStarted = false
    func send(_ request: URLRequest, allowedHosts: Set<String>) async throws -> (Data, Int) {
        if request.url?.path == "/chip/sync" {
            let root: [String: Any] = ["cards": [["cardId": "card"]], "loans": [["id": "123", "cardId": "card", "title": "Original", "type": "audiobook"]]]
            return (try JSONSerialization.data(withJSONObject: root), 200)
        }
        authorizationStarted = true
        return await withCheckedContinuation { held = $0 }
    }
    func release() throws {
        let root: [String: Any] = ["urls": ["web": "https://123.listen.libbyapp.com/book"], "message": "fixture=passport"]
        held?.resume(returning: (try JSONSerialization.data(withJSONObject: root), 200)); held = nil
    }
}
@MainActor final class LibbyCoordinatorTests: XCTestCase {
    func testCorruptTransferLedgerIsPreservedAndNewAdmissionCannotOverwriteIt() throws {
        let root = URL.temporaryDirectory.appending(path: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        let ledger = root.appending(path: "jobs.json"), original = Data("{unreadable transfer record".utf8)
        try original.write(to: ledger)
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let container = try ModelContainer(for: schema, configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        let library = try LibraryStore(container: container, audioRoot: root.appending(path: "Audio"))
        let book = try library.createLocalBook(title: "Original")
        let account = LibbyAccountService(secrets: try CoordinatorLibbySecrets())
        let coordinator = LibbyDownloadCoordinator(account: account, library: library, root: root)
        XCTAssertNotNil(coordinator.recoveryError)
        let loan = LibbyLoan(titleID: "123", cardID: "card", title: "Original", author: "Author", coverURL: nil,
            libraryKey: nil, websiteID: nil, dueAt: nil, libraryName: nil)
        XCTAssertThrowsError(try coordinator.start(loan: loan, bookID: book.id))
        coordinator.resume(id: UUID(), loan: loan)
        XCTAssertEqual(try Data(contentsOf: ledger), original)
        XCTAssertTrue(book.tracks.isEmpty)
    }
    func testCancelledOrDisconnectedAuthorizationCannotLaunchPlayerOrAttachAfterLateResponse() async throws {
        for disconnect in [false, true] {
            let root = URL.temporaryDirectory.appending(path: UUID().uuidString)
            defer { try? FileManager.default.removeItem(at: root) }
            let schema = Schema(versionedSchema: LibrarySchema.self)
            let container = try ModelContainer(for: schema, configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
            let library = try LibraryStore(container: container, audioRoot: root.appending(path: "Audio"))
            let book = try library.createLocalBook(title: "Original")
            let transport = CoordinatorLibbyTransport(), client = LibbyClient(transport: transport)
            let account = LibbyAccountService(client: client, secrets: try CoordinatorLibbySecrets())
            await account.refresh(); let loan = try XCTUnwrap(account.loans.first)
            var resolverCalls = 0
            let jobs = LibbyDownloadCoordinator(account: account, library: library, root: root.appending(path: "Jobs"), client: client,
                resolvePlayer: { _ in resolverCalls += 1; throw LibbyError.unavailable })
            let id = try jobs.start(loan: loan, bookID: book.id)
            for _ in 0..<100 { if await transport.authorizationStarted { break }; await Task.yield() }
            let started = await transport.authorizationStarted; XCTAssertTrue(started)
            XCTAssertEqual(jobs.jobs.first?.state, .authorizing)
            if disconnect { try account.disconnect(); jobs.accountChanged() } else { jobs.pause(id: id, cancel: true) }
            try await transport.release()
            try await Task.sleep(for: .milliseconds(50))
            XCTAssertEqual(resolverCalls, 0)
            XCTAssertEqual(jobs.jobs.first?.state, disconnect ? .paused : .cancelled)
            XCTAssertTrue(book.tracks.isEmpty)
            XCTAssertEqual(try JSONDecoder().decode([LibbyDownloadJob].self, from: Data(contentsOf: root.appending(path: "Jobs/jobs.json"))).first?.state, disconnect ? .paused : .cancelled)
        }
    }
}
