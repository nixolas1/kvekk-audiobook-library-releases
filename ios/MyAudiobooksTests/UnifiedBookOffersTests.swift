import SwiftData
import XCTest
import Observation
@testable import MyAudiobooks

private actor UnifiedOfferTransport: SourceTransport {
    private(set) var requests: [String] = []
    let slowHost: String?
    init(slowHost: String? = nil) { self.slowHost = slowHost }
    func fetch(_ url: URL, hosts: Set<String>) async throws -> Data {
        _ = try SourceURLPolicy.validate(url, hosts: hosts)
        let host = url.host ?? ""
        requests.append(host)
        // Deliberately ignore cancellation: generation checks must reject a late provider.
        if host == slowHost { try? await Task.sleep(for: .milliseconds(180)) }
        return Data("{\"items\":[{\"id\":\"recording\",\"title\":\"Dune\",\"author\":\"Frank Herbert\",\"narrator\":\"\(host)\",\"seconds\":123}]}".utf8)
    }
}

private final class OfferMountDefaults: UserDefaults {
    private let writeCount = OfferMountCounter()
    var writes: Int { writeCount.value }
    override func set(_ value: Any?, forKey defaultName: String) {
        writeCount.increment()
        super.set(value, forKey: defaultName)
    }
}
private final class OfferMountCounter: @unchecked Sendable {
    private let lock = NSLock()
    private var storage = 0
    func increment() { lock.lock(); storage += 1; lock.unlock() }
    var value: Int { lock.lock(); defer { lock.unlock() }; return storage }
}

@MainActor final class UnifiedBookOffersTests: XCTestCase {
    private func book(source: String = "goodreads", id: String = "saved", title: String = "Dune", author: String = "Frank Herbert", series: String? = nil) -> SourceBook {
        SourceBook(sourceID: source, bookID: id, title: title, author: author, summary: "", coverURL: nil,
                   series: series, narrator: nil, releaseDate: nil, durationSeconds: 0, sizeBytes: 0,
                   price: nil, availability: nil, tags: [])
    }
    private func package(_ id: String) throws -> SourcePackage {
        let host = id + ".example.org"
        let raw: [String: Any] = ["id": id, "name": id, "version": "1", "protocolVersion": 1,
            "execution": "declarative-json", "capabilities": ["catalog.search"], "domains": [host],
            "baseUrl": "https://\(host)/", "search": ["url": "https://\(host)/search?q={query}",
            "resultsPath": "items", "fields": ["id": "id", "title": "title", "author": "author", "narrator": "narrator", "durationSeconds": "seconds"]]]
        return try SourcePackage(data: JSONSerialization.data(withJSONObject: raw))
    }
    private func wait(_ condition: () -> Bool, file: StaticString = #filePath, line: UInt = #line) async throws {
        let deadline = Date().addingTimeInterval(3)
        while !condition() && Date() < deadline { try await Task.sleep(for: .milliseconds(10)) }
        XCTAssertTrue(condition(), "Offer lookup did not settle", file: file, line: line)
    }
    func testRepeatedDetailMountsAndSessionsAreReadOnlyAndOpeningSettles() async throws {
        let suite = "offer-mount." + UUID().uuidString
        let defaults = OfferMountDefaults(suiteName: suite)!
        defer { defaults.removePersistentDomain(forName: suite) }
        let transport = UnifiedOfferTransport()
        let catalog = SourceCatalog(packages: try [package("first")], client: SourceClient(transport: transport), defaults: defaults)
        catalog.search("Dune")
        try await wait { !catalog.isLoading && !catalog.groups.isEmpty }
        let groups = catalog.groups
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let container = try ModelContainer(for: schema, migrationPlan: LibraryMigrationPlan.self,
            configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        let root = URL.temporaryDirectory.appending(path: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let store = try LibraryStore(container: container, audioRoot: root)
        let writes = defaults.writes
        let invalidations = OfferMountCounter()
        withObservationTracking {
            _ = catalog.enabledIDs
            _ = catalog.books
            for _ in 0..<50 {
                _ = SourceOffersView(seed: groups[0].book, seedOffers: groups[0].offers, catalog: catalog, store: store)
                _ = BookOfferSession(seed: groups[0].book, catalog: catalog)
            }
        } onChange: { invalidations.increment() }
        await Task.yield(); await Task.yield()
        XCTAssertEqual(defaults.writes, writes, "Opening/recreating detail views must never write shared settings")
        XCTAssertEqual(invalidations.value, 0, "Detail construction must not invalidate its parent result observation")
        let opened = BookOfferSession(seed: groups[0].book, catalog: catalog, seedOffers: groups[0].offers)
        opened.start()
        try await wait { !opened.isLoading && !opened.offers.isEmpty }
        XCTAssertEqual(catalog.searchedQuery, "Dune")
        XCTAssertEqual(catalog.groups.map(\.id), groups.map(\.id))
        XCTAssertEqual(defaults.writes, writes)
        opened.cancel()
    }
    func testMetadataOriginAutomaticallyLooksUpEveryEnabledSourceWithoutMutatingGlobalSearch() async throws {
        let suite = "unified-offers." + UUID().uuidString, defaults = UserDefaults(suiteName: suite)!
        defer { defaults.removePersistentDomain(forName: suite) }
        let transport = UnifiedOfferTransport()
        let catalog = SourceCatalog(packages: try [package("first"), package("second"), package("disabled")],
                                    client: SourceClient(transport: transport), defaults: defaults)
        catalog.setEnabled("disabled", false)
        let session = BookOfferSession(seed: book(), catalog: catalog)
        session.start()
        try await wait { !session.isLoading && session.offers.count >= 2 }
        let requested = await transport.requests
        XCTAssertEqual(Set(requested), ["first.example.org", "second.example.org"])
        XCTAssertEqual(Set(session.offers.filter { $0.sourceID != "goodreads" }.map(\.sourceID)), ["first", "second"])
        XCTAssertEqual(Set(session.offers.compactMap(\.narrator)), ["first.example.org", "second.example.org"])
        XCTAssertTrue(catalog.books.isEmpty, "Opening details must preserve the parent search")
        XCTAssertEqual(catalog.searchedQuery, "")
        session.cancel()
    }
    func testDisablingProviderDuringLookupCannotRestoreItsLateOffers() async throws {
        let suite = "unified-stale." + UUID().uuidString, defaults = UserDefaults(suiteName: suite)!
        defer { defaults.removePersistentDomain(forName: suite) }
        let transport = UnifiedOfferTransport(slowHost: "slow.example.org")
        let catalog = SourceCatalog(packages: try [package("fast"), package("slow")], client: SourceClient(transport: transport), defaults: defaults)
        let session = BookOfferSession(seed: book(), catalog: catalog)
        session.start()
        try await wait { session.offers.contains { $0.sourceID == "fast" } }
        catalog.setEnabled("slow", false)
        session.refresh()
        try await wait { !session.isLoading }
        try await Task.sleep(for: .milliseconds(250))
        XCTAssertFalse(session.offers.contains { $0.sourceID == "slow" })
        XCTAssertTrue(session.offers.contains { $0.sourceID == "fast" })
        session.cancel()
    }
    func testMatchingRejectsDifferentAuthorsVolumesAndBundles() {
        let seed = book(series: "Dune #1")
        XCTAssertTrue(seed.matchesDetailOffer(book(source: "audiobookbay", title: "Dune (Unabridged)", series: "Dune #1")))
        XCTAssertFalse(seed.matchesDetailOffer(book(source: "other", author: "Another Author")))
        XCTAssertFalse(seed.matchesDetailOffer(book(source: "other", series: "Dune #2")))
        XCTAssertFalse(seed.matchesDetailOffer(book(source: "other", title: "Dune Books 1-6 Complete Collection")))
        XCTAssertFalse(seed.matchesDetailOffer(book(source: "other", author: "Unknown author")))
    }
    func testExplicitCrossSourceTargetPreservesSavedIdentityProgressAndFactsAndRejectsDeletion() throws {
        let schema = Schema(versionedSchema: LibrarySchema.self)
        let container = try ModelContainer(for: schema, migrationPlan: LibraryMigrationPlan.self,
            configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        let root = URL.temporaryDirectory.appending(path: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let store = try LibraryStore(container: container, audioRoot: root)
        let saved = try store.saveCatalogBook(sourceID: "goodreads", sourceBookID: "metadata", title: "Dune", author: "Frank Herbert",
            summary: "Saved description", coverURL: nil, series: "Dune #1", narrator: "Saved narrator", releaseDate: nil, durationSeconds: 500, sizeBytes: 77)
        saved.positionSeconds = 42
        let offer = book(source: "librivox", id: "audio", series: "Dune #1")
        let target = try store.acquisitionTarget(for: offer, targetBookID: saved.id)
        XCTAssertEqual(target.id, saved.id); XCTAssertEqual(store.books.count, 1)
        XCTAssertEqual(target.sourceID, "goodreads"); XCTAssertEqual(target.sourceBookID, "metadata")
        XCTAssertEqual(target.narrator, "Saved narrator"); XCTAssertEqual(target.positionSeconds, 42)
        XCTAssertEqual(target.summary, "Saved description")
        XCTAssertThrowsError(try store.acquisitionTarget(for: book(title: "Dune Messiah"), targetBookID: saved.id))
        let id = saved.id
        try store.remove(saved, deleteAudio: false)
        XCTAssertThrowsError(try store.acquisitionTarget(for: offer, targetBookID: id))
        XCTAssertTrue(store.books.isEmpty, "A removed target must not be recreated by resolution")
    }
}
