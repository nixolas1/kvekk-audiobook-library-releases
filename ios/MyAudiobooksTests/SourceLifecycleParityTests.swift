import XCTest
@testable import MyAudiobooks

private actor LifecycleSourceTransport: SourceTransport {
    private var waiting: [CheckedContinuation<Data, Error>] = []
    func fetch(_ url: URL, hosts: Set<String>) async throws -> Data {
        let query = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems?.first?.value ?? "Book"
        if url.host == "slow.example.com" {
            // Deliberately ignore cancellation: deadlines must still finish the UI lifecycle.
            return try await withCheckedThrowingContinuation { waiting.append($0) }
        }
        return Data("{\"items\":[{\"id\":\"one\",\"title\":\"\(query)\",\"author\":\"Author\"}]}".utf8)
    }
    func pendingCount() -> Int { waiting.count }
    func release() {
        let continuations = waiting; waiting = []
        continuations.forEach { $0.resume(returning: Data("{\"items\":[]}".utf8)) }
    }
}
@MainActor final class SourceLifecycleParityTests: XCTestCase {
    private func package(_ host: String, id: String) throws -> SourcePackage {
        let root: [String: Any] = ["id": id, "name": id, "version": "1", "protocolVersion": 1, "execution": "declarative-json", "capabilities": ["catalog.search"], "domains": [host], "baseUrl": "https://\(host)/", "search": ["url": "https://\(host)/search?q={query}", "resultsPath": "items", "fields": ["id": "id", "title": "title", "author": "author"]]]
        return try SourcePackage(data: JSONSerialization.data(withJSONObject: root))
    }
    private func wait(_ condition: @MainActor () -> Bool) async throws {
        let limit = Date().addingTimeInterval(2)
        while !condition(), Date() < limit { try await Task.sleep(for: .milliseconds(5)) }
        XCTAssertTrue(condition())
    }
    func testHangingProviderTerminatesWithPartialResultsAndCompletedStatuses() async throws {
        let transport = LifecycleSourceTransport()
        let catalog = SourceCatalog(packages: [try package("fast.example.com", id: "org.fast"), try package("slow.example.com", id: "org.slow")], client: SourceClient(transport: transport), defaults: UserDefaults(suiteName: UUID().uuidString)!, lookupTimeout: 0.05)
        catalog.search("Book")
        try await wait { !catalog.isLoading }
        XCTAssertEqual(catalog.books.map(\.sourceID), ["org.fast"])
        XCTAssertEqual(catalog.completedSourceIDs, ["org.fast", "org.slow"])
        XCTAssertTrue(catalog.errors["org.slow"]?.contains("too long") == true)
        XCTAssertEqual(catalog.groups.count, 1)
        XCTAssertEqual(catalog.terminalSearch?.bookCount, 1)
        XCTAssertEqual(catalog.terminalSearch?.errorCount, 1)
        await transport.release(); await Task.yield()
        XCTAssertEqual(catalog.books.map(\.sourceID), ["org.fast"])
    }
    func testCancelAndNewQueryCannotPublishOldResultsOrCompletion() async throws {
        let transport = LifecycleSourceTransport()
        let catalog = SourceCatalog(packages: [try package("fast.example.com", id: "org.fast"), try package("slow.example.com", id: "org.slow")], client: SourceClient(transport: transport), defaults: UserDefaults(suiteName: UUID().uuidString)!, lookupTimeout: 0.2)
        catalog.search("old", sourceID: "org.slow"); try await Task.sleep(for: .milliseconds(15))
        catalog.search("new", sourceID: "org.fast")
        try await wait { !catalog.isLoading }
        let terminal = catalog.terminalSearch
        XCTAssertNotNil(terminal)
        await transport.release(); try await Task.sleep(for: .milliseconds(30))
        XCTAssertEqual(catalog.terminalSearch, terminal)
        XCTAssertEqual(catalog.searchedQuery, "new")
        XCTAssertEqual(catalog.books.map(\.title), ["new"])
        XCTAssertEqual(catalog.completedSourceIDs, ["org.fast"])
        XCTAssertTrue(catalog.errors.isEmpty)
        XCTAssertEqual(catalog.groups.first?.book.title, "new")
        catalog.cancel()
        XCTAssertNil(catalog.terminalSearch)
    }
    func testQueuedProvidersAlsoReachTerminalTimeoutWithinOneSearchBudget() async throws {
        let transport = LifecycleSourceTransport()
        let packages = try (0..<12).map { try package("slow.example.com", id: "org.slow.\($0)") }
        let catalog = SourceCatalog(packages: packages, client: SourceClient(transport: transport), defaults: UserDefaults(suiteName: UUID().uuidString)!, lookupTimeout: 0.03)
        catalog.search("Book")
        try await wait { !catalog.isLoading }
        XCTAssertEqual(catalog.completedSourceIDs, Set(packages.map(\.id)))
        XCTAssertEqual(catalog.errors.count, 12)
        XCTAssertTrue(catalog.books.isEmpty)
        let active = await transport.pendingCount()
        XCTAssertLessThanOrEqual(active, 8, "Uncooperative providers remain inside the global operation budget")
        await transport.release()
    }
    func testOfficialLibriVoxRemainsAvailableWithoutChangingExplicitSourceChoices() throws {
        let defaults = UserDefaults(suiteName: UUID().uuidString)!
        defaults.set(["previous.provider"], forKey: "sources.enabled.v1")
        let registry = SourceRegistry(defaults: defaults, packages: [try LibriVoxCatalog.package()])
        let catalog = SourceCatalog(defaults: defaults, registry: registry, includesNative: true)
        XCTAssertEqual(catalog.enabledIDs, ["previous.provider"])
        XCTAssertNotNil(catalog.package(LibriVoxCatalog.sourceID))
        catalog.setEnabled(LibriVoxCatalog.sourceID, true)
        XCTAssertTrue(catalog.enabledIDs.contains(LibriVoxCatalog.sourceID))
        catalog.setEnabled(LibriVoxCatalog.sourceID, false)
        let reopened = SourceCatalog(defaults: defaults, registry: registry, includesNative: true)
        XCTAssertFalse(reopened.enabledIDs.contains(LibriVoxCatalog.sourceID))
        XCTAssertTrue(reopened.enabledIDs.contains("previous.provider"))
        XCTAssertTrue(reopened.isBuiltIn(LibriVoxCatalog.sourceID))
    }
    func testNoEnabledProvidersFinishesImmediately() throws {
        let catalog = SourceCatalog(packages: [try package("fast.example.com", id: "org.fast")], defaults: UserDefaults(suiteName: UUID().uuidString)!)
        catalog.enabledIDs = []; catalog.search("Book")
        XCTAssertFalse(catalog.isLoading); XCTAssertTrue(catalog.books.isEmpty)
    }
    func testDirectLookupDeadlineAndCancellationFinishWithoutProviderCooperation() async throws {
        let transport = LifecycleSourceTransport()
        let catalog = SourceCatalog(packages: [try package("slow.example.com", id: "org.slow")], client: SourceClient(transport: transport), defaults: UserDefaults(suiteName: UUID().uuidString)!, lookupTimeout: 0.03)
        do { _ = try await catalog.searchBooks("Book", sourceID: "org.slow"); XCTFail("Expected timeout") }
        catch { XCTAssertTrue(error is SourceLookupTimeout) }
        let task = Task { try await catalog.searchBooks("Book", sourceID: "org.slow") }
        try await Task.sleep(for: .milliseconds(5)); task.cancel()
        do { _ = try await task.value; XCTFail("Expected cancellation") } catch { XCTAssertTrue(error is CancellationError) }
        await transport.release()
    }
}
