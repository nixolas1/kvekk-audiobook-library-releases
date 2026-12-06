import XCTest
@testable import MyAudiobooks

private actor AvailabilityPageClient: GoodreadsCollectionsServing {
    let books: [SourceBook]
    init(_ books: [SourceBook]) { self.books = books }
    func searchCategory(_ query: String) async throws -> GoodreadsCollectionPage { try await load(URL(string: "https://www.goodreads.com/list/show/1.Test")!) }
    func load(_ url: URL) async throws -> GoodreadsCollectionPage { .init(title: "Test", url: url, books: books, collections: [], nextURL: nil, warning: nil) }
}
private actor AvailabilityFixtureChecker: GoodreadsListeningSourcesChecking {
    enum Mode: Sendable, Equatable { case available, none, partial, failure, held }
    let mode: Mode
    private var held: [CheckedContinuation<Void, Never>] = []
    private(set) var calls = 0
    private(set) var active = 0
    private(set) var maximumActive = 0
    init(_ mode: Mode) { self.mode = mode }
    func release() { let waiting = held; held = []; waiting.forEach { $0.resume() } }
    func check(_ book: SourceBook) async throws -> GoodreadsListeningSourcesResult {
        calls += 1; active += 1; maximumActive = max(maximumActive, active)
        defer { active -= 1 }
        if mode == .held { await withCheckedContinuation { held.append($0) } }
        else { try await Task.sleep(for: .milliseconds(10)) }
        switch mode {
        case .none: return .init(offers: [], warning: nil)
        case .partial: return .init(offers: [], warning: "Some providers timed out.")
        case .failure: throw SourceError.invalid("Fixture source unavailable")
        case .held, .available: return .init(offers: [book], warning: nil)
        }
    }
}
private actor AvailabilityProviderTransport: SourceTransport {
    private(set) var requestedHosts = Set<String>()
    func fetch(_ url: URL, hosts: Set<String>) async throws -> Data {
        requestedHosts.insert(url.host ?? "")
        if url.host == "provider4.example.com" {
            return Data(#"{"items":[{"id":"recording","title":"Exact Book","author":"Exact Author","audio":"https://provider4.example.com/audio.mp3"}]}"#.utf8)
        }
        return Data(#"{"items":[]}"#.utf8)
    }
}
@MainActor final class GoodreadsListeningSourcesTests: XCTestCase {
    private func book(_ id: String) -> SourceBook {
        SourceBook(sourceID: "goodreads", bookID: id, title: "Exact Book", author: "Exact Author", summary: "", coverURL: nil, series: nil, narrator: nil, releaseDate: nil, durationSeconds: 0, sizeBytes: 0, price: nil, availability: nil, tags: [])
    }
    private func wait(_ condition: @MainActor () -> Bool) async throws {
        let deadline = ContinuousClock.now.advanced(by: .seconds(3))
        while !condition(), ContinuousClock.now < deadline { try await Task.sleep(for: .milliseconds(5)) }
        XCTAssertTrue(condition())
    }
    private func store(count: Int = 25, timeout: TimeInterval = 1) async throws -> GoodreadsCollectionsStore {
        let store = GoodreadsCollectionsStore(client: AvailabilityPageClient((1...count).map { book(String($0)) }), sourceCheckTimeout: timeout)
        store.setEnabled(true); store.input = "tag"; store.submit()
        try await wait { !store.isLoading }
        return store
    }
    func testFilterChecksOnlyTenBooksWithAtMostTwoConcurrentAndLeavesUncheckedDistinct() async throws {
        let store = try await store(), checker = AvailabilityFixtureChecker(.available)
        store.configureSourceChecks(checker: checker, fingerprint: "enabled-A")
        store.setOnlyWithSources(true)
        try await wait { !store.sourceChecksRunning }
        XCTAssertEqual(store.visibleBooks.count, 10)
        XCTAssertEqual(store.sourceCheckedCount, 10)
        XCTAssertEqual(store.sourceEligibleCount, 25)
        XCTAssertTrue(store.hasMoreSourceChecks)
        let calls = await checker.calls, maximum = await checker.maximumActive
        XCTAssertEqual(calls, 10); XCTAssertLessThanOrEqual(maximum, 2)
        XCTAssertNil(store.sourceStates[book("11").id])
        store.checkNextSourceBatch(); try await wait { !store.sourceChecksRunning }
        XCTAssertEqual(store.visibleBooks.count, 20)
    }
    func testLocalAudioOrExistingTransferQualifiesWithoutProviderCheckAndCacheSurvivesDetailDismissal() async throws {
        let store = try await store(count: 2), checker = AvailabilityFixtureChecker(.available)
        store.configureSourceChecks(checker: checker, fingerprint: "A", locallyAvailableBookIDs: [book("1").id])
        store.setOnlyWithSources(true); try await wait { !store.sourceChecksRunning }
        store.cancel(); store.setOnlyWithSources(false); store.setOnlyWithSources(true)
        try await wait { !store.sourceChecksRunning }
        let calls = await checker.calls
        XCTAssertEqual(calls, 1); XCTAssertEqual(store.visibleBooks.count, 2)
        XCTAssertEqual(store.knownOffers(for: book("2")).count, 1)
    }
    func testPartialAndFailedChecksCannotBecomeConfirmedNoMatch() async throws {
        for mode in [AvailabilityFixtureChecker.Mode.partial, .failure] {
            let store = try await store(count: 1), checker = AvailabilityFixtureChecker(mode)
            store.configureSourceChecks(checker: checker, fingerprint: "A"); store.setOnlyWithSources(true)
            try await wait { !store.sourceChecksRunning }
            if case .failed = store.sourceStates[book("1").id] {} else { XCTFail("Partial lookup must remain a failure") }
            XCTAssertNotNil(store.sourceCheckError); XCTAssertTrue(store.visibleBooks.isEmpty)
        }
    }
    func testFilterOffAndSourcePreferenceChangeRejectNoncooperativeOldCompletion() async throws {
        let store = try await store(count: 1), old = AvailabilityFixtureChecker(.held), latest = AvailabilityFixtureChecker(.none)
        store.configureSourceChecks(checker: old, fingerprint: "old"); store.setOnlyWithSources(true)
        for _ in 0..<100 { if await old.calls > 0 { break }; try await Task.sleep(for: .milliseconds(5)) }
        store.setOnlyWithSources(false)
        store.configureSourceChecks(checker: latest, fingerprint: "new")
        store.setOnlyWithSources(true)
        await old.release()
        try await wait { !store.sourceChecksRunning }
        XCTAssertEqual(store.sourceStates[book("1").id], .noMatch)
        XCTAssertTrue(store.visibleBooks.isEmpty)
    }
    func testTimeoutReturnsFailureAndCancelDoesNotPublishLateAvailability() async throws {
        let store = try await store(count: 1, timeout: 0.03), checker = AvailabilityFixtureChecker(.held)
        store.configureSourceChecks(checker: checker, fingerprint: "A"); store.setOnlyWithSources(true)
        try await wait { !store.sourceChecksRunning }
        if case .failed = store.sourceStates[book("1").id] {} else { XCTFail("Timed out lookup cannot mean none") }
        await checker.release(); try await Task.sleep(for: .milliseconds(20))
        XCTAssertTrue(store.visibleBooks.isEmpty)
        store.retrySourceChecks()
        for _ in 0..<100 { if await checker.calls > 1 { break }; try await Task.sleep(for: .milliseconds(5)) }
        store.cancel()
        await checker.release(); try await Task.sleep(for: .milliseconds(20))
        XCTAssertFalse(store.sourceChecksRunning)
        XCTAssertEqual(store.sourceStates[book("1").id], .unchecked)
    }
    private func providerPackages(externalLast: Bool = false) throws -> [SourcePackage] {
        try (0..<5).map { index -> SourcePackage in
            let host = "provider\(index).example.com"
            var raw: [String: Any] = ["id": "provider\(index)", "name": "Provider \(index)", "version": "1", "protocolVersion": 1, "execution": "declarative-json", "capabilities": ["catalog.search"], "domains": [host], "baseUrl": "https://\(host)/", "search": ["url": "https://\(host)/search?q={query}", "resultsPath": "items", "fields": ["id": "id", "title": "title", "author": "author", "audioUrl": "audio"]]]
            if externalLast && index == 4 {
                raw["capabilities"] = ["catalog.search", "acquisition.resolve"]
                raw["acquisition"] = ["type": "external", "externalUrl": "https://\(host)/book/{id}", "label": "Open Provider"]
            }
            return try SourcePackage(data: JSONSerialization.data(withJSONObject: raw))
        }
    }
    func testExternalOnlyResolvedOfferDoesNotQualifyDespiteDownloadCapability() async throws {
        let transport = AvailabilityProviderTransport()
        let packages = try providerPackages(externalLast: true)
        XCTAssertTrue(packages[4].canDownload, "Mapped locator alone must not establish acquisition availability")
        let catalog = SourceCatalog(packages: packages, client: SourceClient(transport: transport), defaults: UserDefaults(suiteName: UUID().uuidString)!)
        let result = try await GoodreadsListeningSourcesChecker(catalog: catalog).check(book("1"))
        XCTAssertTrue(result.offers.isEmpty); XCTAssertNil(result.warning)
    }
    func testProductionCheckerDoesNotTruncateFifthEnabledProviderOrOverwriteGlobalQuery() async throws {
        let transport = AvailabilityProviderTransport()
        let packages = try providerPackages()
        let defaults = UserDefaults(suiteName: UUID().uuidString)!
        let catalog = SourceCatalog(packages: packages, client: SourceClient(transport: transport), defaults: defaults)
        catalog.search("keep this global query", sourceID: "provider0")
        try await wait { !catalog.isLoading }
        let result = try await GoodreadsListeningSourcesChecker(catalog: catalog).check(book("1"))
        XCTAssertEqual(result.offers.map(\.sourceID), ["provider4"])
        XCTAssertEqual(catalog.searchedQuery, "keep this global query")
        let hosts = await transport.requestedHosts
        XCTAssertEqual(hosts.count, 5)
        XCTAssertEqual(GoodreadsListeningSourcesChecker.eligibleSources(catalog: catalog).count, 5)
    }
}
