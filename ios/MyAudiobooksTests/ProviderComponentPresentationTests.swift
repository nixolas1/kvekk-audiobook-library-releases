import SwiftUI
import UIKit
import SwiftData
import XCTest
import Vision
@testable import MyAudiobooks

private final class ComponentSecrets: AccountSecretStore, @unchecked Sendable {
    private let lock = NSLock(); private var values: [String: Data] = [:]
    func read(account: String) throws -> Data? { lock.withLock { values[account] } }
    func write(_ data: Data, account: String) throws { lock.withLock { values[account] = data } }
    func remove(account: String) throws { _ = lock.withLock { values.removeValue(forKey: account) } }
}
private struct ComponentLibbyTransport: LibbyTransport {
    func send(_ request: URLRequest, allowedHosts: Set<String>) async throws -> (Data, Int) {
        guard request.url?.path == "/chip/sync" else { throw LibbyError.unavailable }
        let root: [String: Any] = ["cards": [["cardId": "fixture-card", "advantageKey": "fixture-library", "library": ["name": "Fixture Public Library"]]],
            "loans": [["id": "123", "cardId": "fixture-card", "title": "Original Loan Fixture", "firstCreatorName": "Fixture Author", "type": "audiobook", "expireDate": "2027-01-01T12:00:00Z"]]]
        return (try JSONSerialization.data(withJSONObject: root), 200)
    }
}
private struct ComponentABSTransport: AudiobookshelfTransport {
    func send(_ request: URLRequest, policy: AudiobookshelfURLPolicy, maximumBytes: Int) async throws -> (Data, Int) {
        let row: [String: Any]
        switch request.url?.lastPathComponent {
        case "me": row = ["id": "fixture-reader", "username": "Fixture Reader", "permissions": ["download": true, "upload": true]]
        case "libraries": row = ["libraries": [["id": "fixture-library", "name": "Fixture Audiobooks", "mediaType": "book", "folders": [["id": "folder", "path": "/fixture-books"]]]]]
        case "items": row = ["total": 1, "results": [["id": "fixture-item", "libraryId": "fixture-library", "media": ["metadata": ["title": "Original Server Fixture", "authorName": "Fixture Author"], "duration": 120.0, "tracks": []]]]]
        default: throw AudiobookshelfError.missingItem
        }
        return (try JSONSerialization.data(withJSONObject: row), 200)
    }
}
@MainActor final class ProviderComponentPresentationTests: XCTestCase {
    private func library(_ root: URL) throws -> LibraryStore {
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let container = try ModelContainer(for: schema, configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        return try LibraryStore(container: container, audioRoot: root.appending(path: "Audio"))
    }
    private func capture<V: View>(_ view: V, name: String, expectedText: [String]) async throws {
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first(where: { $0.activationState == .foregroundActive }), "Provider component capture needs the app's active foreground scene")
        let previousKeyWindow = scene.windows.first(where: \.isKeyWindow)
        let window = UIWindow(windowScene: scene)
        window.frame = CGRect(x: 0, y: 0, width: 402, height: 874)
        let controller = UIHostingController(rootView: NavigationStack { view }.preferredColorScheme(.light))
        window.rootViewController = controller; window.makeKeyAndVisible()
        defer { window.isHidden = true; window.rootViewController = nil; previousKeyWindow?.makeKeyAndVisible() }
        controller.view.frame = window.bounds; controller.view.layoutIfNeeded()
        try await Task.sleep(for: .milliseconds(350))
        controller.view.layoutIfNeeded()
        XCTAssertEqual(controller.view.bounds.width, 402)
        XCTAssertGreaterThan(controller.view.bounds.height, 800)
        let image = UIGraphicsImageRenderer(bounds: window.bounds).image { _ in window.drawHierarchy(in: window.bounds, afterScreenUpdates: true) }
        let request = VNRecognizeTextRequest(); request.recognitionLevel = .accurate
        try VNImageRequestHandler(cgImage: try XCTUnwrap(image.cgImage)).perform([request])
        let visible = (request.results ?? []).compactMap { $0.topCandidates(1).first?.string }.joined(separator: " ").lowercased()
        for text in expectedText { XCTAssertTrue(visible.contains(text.lowercased()), "Expected visible production-view text: \(text). Actual OCR: \(visible)") }
        let attachment = XCTAttachment(image: image); attachment.name = name; attachment.lifetime = .keepAlways; add(attachment)
        if let directory = ProcessInfo.processInfo.environment["KVEKK_PROVIDER_COMPONENT_CAPTURES"], directory.hasPrefix("/") {
            let root = URL(fileURLWithPath: directory, isDirectory: true)
            try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
            try XCTUnwrap(image.pngData()).write(to: root.appending(path: name + ".png"))
        }
    }
    func testConnectedLibbyLoanAndRetainedPausedJobComponent() async throws {
        let root = URL.temporaryDirectory.appending(path: UUID().uuidString); defer { try? FileManager.default.removeItem(at: root) }
        let library = try library(root), secrets = ComponentSecrets(), defaults = UserDefaults(suiteName: UUID().uuidString)!
        try secrets.write(try JSONEncoder().encode(LibbyDeviceIdentity(identity: "fixture-only", chip: "fixture-chip")), account: "libby.device.v1")
        let account = LibbyAccountService(client: LibbyClient(transport: ComponentLibbyTransport()), secrets: secrets)
        await account.refresh(); let loan = try XCTUnwrap(account.loans.first)
        let book = try library.createLocalBook(title: loan.title)
        let jobsRoot = root.appending(path: "LibbyJobs"); try FileManager.default.createDirectory(at: jobsRoot, withIntermediateDirectories: true)
        var job = LibbyDownloadJob(id: UUID(), loanID: loan.id, bookID: book.id, title: loan.title, generation: UUID(), state: .paused)
        job.completedParts = 1; job.totalParts = 3; job.receivedBytes = 2_000_000; job.error = "Paused. Saved parts are kept."
        try JSONEncoder().encode([job]).write(to: jobsRoot.appending(path: "jobs.json"))
        let downloads = LibbyDownloadCoordinator(account: account, library: library, root: jobsRoot)
        XCTAssertTrue(account.isConnected); XCTAssertEqual(account.loans.first?.title, "Original Loan Fixture")
        XCTAssertEqual(downloads.jobs.first?.state, .paused); XCTAssertEqual(downloads.jobs.first?.completedParts, 1)
        try await capture(LibbyAccountView().environment(account).environment(library).environment(PlaybackService(defaults: defaults)).environment(\.libbyDownloads, downloads), name: "component-libby-connected-loan-job", expectedText: ["Libby connected", "Original Loan Fixture"])
    }
    func testConnectedAudiobookshelfBrowseAndPausedJobComponent() async throws {
        let root = URL.temporaryDirectory.appending(path: UUID().uuidString); defer { try? FileManager.default.removeItem(at: root) }
        let library = try library(root), defaults = UserDefaults(suiteName: UUID().uuidString)!
        let service = AudiobookshelfService(library: library, secrets: ComponentSecrets(), root: root.appending(path: "ABS"), transport: ComponentABSTransport())
        await service.connect(endpoint: "https://fixture.example/abs/", username: "", password: "", apiKey: "fixture-only")
        try service.selectLibrary("fixture-library"); await service.browse(query: "")
        let connection = try XCTUnwrap(service.connection), item = try XCTUnwrap(service.books.first), book = try service.importItem(item)
        let jobsRoot = root.appending(path: "ServerJobs"); try FileManager.default.createDirectory(at: jobsRoot, withIntermediateDirectories: true)
        var job = AudiobookshelfDownloadJob(id: UUID(), connectionID: connection.id, userID: connection.userID, itemID: item.id, bookID: book.id, title: item.title, revision: item.mediaRevision, generation: UUID(), state: .paused)
        job.received = 1_000_000; job.completedTracks = 1; job.error = "Paused. Local audio was kept."
        try JSONEncoder().encode([job]).write(to: jobsRoot.appending(path: "jobs.json"))
        let downloads = AudiobookshelfDownloads(service: service, library: library, root: jobsRoot)
        XCTAssertEqual(service.books.first?.title, "Original Server Fixture"); XCTAssertEqual(downloads.jobs.first?.state, .paused)
        try await capture(AudiobookshelfAccountView().environment(library).environment(PlaybackService(defaults: defaults)).environment(\.audiobookshelf, service).environment(\.audiobookshelfDownloads, downloads), name: "component-abs-connected-browse-job", expectedText: ["Fixture Reader", "Fixture Audiobooks", "Original Server Fixture"])
    }
    func testConfiguredLibraryThingConnectionComponent() async throws {
        let root = URL.temporaryDirectory.appending(path: UUID().uuidString); defer { try? FileManager.default.removeItem(at: root) }
        let service = LibraryThingService(defaults: UserDefaults(suiteName: UUID().uuidString)!, secretStore: ComponentSecrets(), root: root)
        try service.saveKey("fixture-personal-key")
        XCTAssertTrue(service.configured); XCTAssertTrue(service.enabled)
        try await capture(LibraryThingConnectionView().environment(service), name: "component-librarything-configured", expectedText: ["Use LibraryThing Recommendations", "Disconnect"])
    }
}
