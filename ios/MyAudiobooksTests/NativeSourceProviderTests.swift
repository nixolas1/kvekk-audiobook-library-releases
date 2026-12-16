import SwiftUI
import XCTest
@testable import MyAudiobooks

private struct EmptyNativeProviderSecrets: AccountSecretStore {
    func read(account: String) throws -> Data? {
        XCTAssertFalse(account.contains("hoopla"))
        return nil
    }
    func write(_ data: Data, account: String) throws { XCTFail("Opening Sources must not write credentials.") }
    func remove(account: String) throws { XCTFail("Opening Sources must not remove credentials.") }
}

@MainActor private final class NativeCatalogFixture: NativeSourceProvider {
    let id: String
    let name: String
    let summary = "Synthetic catalog"
    let hosts: Set<String> = ["books.example.org"]
    var searches: [String] = []
    var responseID: String?
    var detailID: String?
    var hold = false
    var continuation: CheckedContinuation<Void, Never>?
    var foregrounds = 0

    init(_ id: String) { self.id = id; self.name = id }

    func recording(_ title: String = "Dune") -> SourceBook {
        SourceBook(sourceID: responseID ?? id, bookID: "recording", title: title, author: "Frank Herbert",
            summary: "", coverURL: nil, series: nil, narrator: id + " narrator", releaseDate: nil,
            durationSeconds: 0, sizeBytes: 0, price: nil, availability: nil, tags: [])
    }

    func search(_ query: String) async throws -> [SourceBook] {
        searches.append(query)
        if hold { await withCheckedContinuation { continuation = $0 } }
        return [recording(query)]
    }

    func details(_ book: SourceBook) async throws -> SourceBook {
        guard let detailID else { return book }
        return SourceBook(sourceID: id, bookID: detailID, title: book.title, author: book.author,
            summary: "", coverURL: nil, series: nil, narrator: nil, releaseDate: nil,
            durationSeconds: 0, sizeBytes: 0, price: nil, availability: nil, tags: [])
    }

    func accountView(catalog: SourceCatalog, store: LibraryStore) -> AnyView { AnyView(EmptyView()) }
    func offerView(book: SourceBook, targetBookID: String?, catalog: SourceCatalog, store: LibraryStore) -> AnyView { AnyView(EmptyView()) }
    func sceneBecameActive() { foregrounds += 1 }
}

@MainActor final class NativeSourceProviderTests: XCTestCase {
    private func isolated() -> UserDefaults {
        let name = "source-accounts-" + UUID().uuidString
        let defaults = UserDefaults(suiteName: name)!
        addTeardownBlock { defaults.removePersistentDomain(forName: name) }
        return defaults
    }

    private func wait(_ condition: @MainActor () -> Bool) async throws {
        let limit = ContinuousClock.now.advanced(by: .seconds(3))
        while !condition() && ContinuousClock.now < limit { try await Task.sleep(for: .milliseconds(5)) }
        XCTAssertTrue(condition())
    }

    func testHiddenSourceDoesNotRegisterOrReturnFromStaleSettingsAndMarketplace() async throws {
        let defaults = isolated()
        let production = NativeSourceProviders.make(defaults: defaults, secrets: EmptyNativeProviderSecrets())
        XCTAssertEqual(Set(production.map(\.id)), ["downpour", "librofm", "kobo", "soulseek"])
        XCTAssertFalse(SourceOrder.standard.contains("hoopla"))
        XCTAssertTrue(SourcePackage.reservedNativeIDs.contains("hoopla"))

        let data = Data(#"{"id":"hoopla","name":"Hoopla","version":"1"}"#.utf8)
        defaults.set(["hoopla": data], forKey: "sources.installed.v1")
        defaults.set(["hoopla", "kobo"], forKey: "sources.enabled.v1")
        defaults.set(["hoopla", "kobo"], forKey: SourceOrder.key)
        defaults.set(["https://www.hoopladigital.com/"], forKey: "sources.catalogs.v1")
        let hidden = NativeCatalogFixture("hoopla"), visible = NativeCatalogFixture("kobo")
        let catalog = SourceCatalog(defaults: defaults, nativeProviders: [hidden, visible])
        await catalog.registry.ready()
        XCTAssertNil(catalog.package(hidden.id))
        XCTAssertNil(catalog.provider(hidden.id))
        XCTAssertThrowsError(try catalog.remove(hidden.id))
        XCTAssertFalse(catalog.registry.initialSourceIDs.contains(hidden.id))
        XCTAssertEqual(catalog.sourceOrder.preferred, ["kobo"])
        XCTAssertTrue(catalog.savedCatalogURLs.isEmpty)
        catalog.setEnabled(hidden.id, true)
        catalog.enabledIDs.insert(hidden.id)
        catalog.sceneBecameActive()
        XCTAssertEqual(catalog.enabledIDs, ["kobo"])
        XCTAssertNil(catalog.makeSession().provider(hidden.id))
        catalog.search("Dune", sourceID: hidden.id)
        XCTAssertNil(catalog.searchSourceID)
        XCTAssertTrue(visible.searches.isEmpty)
        catalog.search("Dune")
        try await wait { !catalog.isLoading }
        XCTAssertEqual(catalog.books.map(\.sourceID), [visible.id])
        XCTAssertTrue(hidden.searches.isEmpty)
        XCTAssertEqual(hidden.foregrounds, 0)
        XCTAssertEqual(defaults.dictionary(forKey: "sources.installed.v1")?["hoopla"] as? Data, data)
        XCTAssertThrowsError(try catalog.registry.preview(data))
        XCTAssertThrowsError(try SourceMarketplace.catalogURL("https://patron-api-gateway.hoopladigital.com/catalog"))
        let catalogURL = try XCTUnwrap(URL(string: "https://example.org/catalog.json"))
        let listings = Data(#"{"catalogVersion":1,"plugins":[{"id":"hoopla","name":"Hoopla"},{"id":"other","name":"Other","version":"1","package":"other.json","sha256":"\#(String(repeating: "0", count: 64))"}]}"#.utf8)
        XCTAssertEqual(try SourceMarketplace.parse(listings, baseURL: catalogURL).map(\.id), ["other"])
        XCTAssertNil(BookArtworkLoader.address("https://marvel-b1-cdn.bc0a.com/path/cover.hoopladigital.com/x.jpeg"))
    }

    func testHiddenRecordingCannotBecomeAnOfferOrRecommendationFromASavedSeed() throws {
        let hidden = NativeCatalogFixture("hoopla"), visible = NativeCatalogFixture("kobo")
        let old = hidden.recording(), current = visible.recording()
        let stale = SourcePackage(provider: hidden), active = SourcePackage(provider: visible)
        let catalog = SourceCatalog(packages: [stale], defaults: isolated(), nativeProviders: [hidden, visible])
        XCTAssertEqual(catalog.packages.map(\.id), [visible.id])
        let session = BookOfferSession(seed: old, catalog: catalog, seedOffers: [old, current])
        XCTAssertEqual(session.offers.map(\.sourceID), [visible.id])
        let projection = try BookOfferProjection.make(.init(seed: old, seeds: [old], results: [old, current],
            sources: [stale, active].map(BookOfferSource.init), errors: [:], loading: false,
            completedSourceIDs: [], ownedAudibleIDs: [], marketplace: nil))
        XCTAssertEqual(projection.statuses.map(\.id), [visible.id])
        XCTAssertEqual(projection.offers.map(\.sourceID), [visible.id])
        XCTAssertEqual(RecordingComparison.groups([old, current], selections: [:]).map(\.id), [visible.id])
        XCTAssertTrue(SourceCatalogProjection.make(books: [old], query: old.title, metadata: []).isEmpty)
        XCTAssertTrue(DiscoveryOwnership([]).excludesRecommendation(old))
        XCTAssertTrue(FollowingShelfProjection.books(author: old.author, candidates: [old], metadataOnly: []).isEmpty)
    }

    func testNativeRegistrationNeverOverridesAnExplicitChoiceOrIntroducesPeerSearch() throws {
        let defaults = isolated()
        defaults.set(["previous.source"], forKey: "sources.enabled.v1")
        let providers = [NativeCatalogFixture("soulseek"), NativeCatalogFixture("librofm")]
        let catalog = SourceCatalog(packages: [], defaults: defaults, nativeProviders: providers)
        XCTAssertEqual(catalog.enabledIDs, ["previous.source"])
        XCTAssertTrue(catalog.enabledPackages.isEmpty)
        XCTAssertTrue(catalog.isBuiltIn("librofm"))
        XCTAssertThrowsError(try catalog.remove("librofm"))
        catalog.setEnabled("librofm", true)
        catalog.sceneBecameActive()
        XCTAssertEqual(providers[0].foregrounds, 0)
        XCTAssertEqual(providers[1].foregrounds, 1)
        let child = catalog.makeSession()
        XCTAssertTrue(child.provider("librofm") === providers[1])
        XCTAssertEqual(child.enabledIDs, ["previous.source", "librofm"])
        XCTAssertFalse(try XCTUnwrap(child.package("librofm")).canDownload,
                       "Native account access requires checking an actual recording.")
    }

    func testDuplicateRegistrationAndStalePeerPreferenceCannotBypassSelection() async throws {
        let defaults = isolated(), first = NativeCatalogFixture("soulseek")
        defaults.set(["soulseek"], forKey: "sources.enabled.v1")
        let catalog = SourceCatalog(packages: [], defaults: defaults, nativeProviders: [
            first, NativeCatalogFixture("soulseek"), NativeCatalogFixture("unregistered")
        ])
        XCTAssertEqual(catalog.packages.map(\.id), ["soulseek"])
        XCTAssertTrue(catalog.provider(first.id) === first)
        XCTAssertTrue(catalog.enabledIDs.isEmpty)
        catalog.search("Dune", sourceID: first.id)
        try await wait { catalog.terminalSearch != nil }
        XCTAssertTrue(first.searches.isEmpty)
        do {
            _ = try await catalog.details(first.recording())
            XCTFail("Disabled peer search cannot request details.")
        } catch { XCTAssertEqual(error as? SourceError, .unknownSource) }
        do {
            _ = try await catalog.resolve(first.recording())
            XCTFail("Disabled peer search cannot request acquisition.")
        } catch { XCTAssertEqual(error as? SourceError, .unknownSource) }
    }

    func testManualSearchStaysOutsideDiscoveryAndAutomaticOffersButCanBeOpenedExplicitly() async throws {
        let defaults = isolated(), peer = NativeCatalogFixture("soulseek"), store = NativeCatalogFixture("kobo")
        let catalog = SourceCatalog(packages: [], defaults: defaults, nativeProviders: [peer, store])
        XCTAssertEqual(catalog.enabledIDs, ["kobo"])
        catalog.acceptTerms("audiobookbay")
        catalog.setEnabled(peer.id, true)
        XCTAssertTrue(catalog.needsTerms(peer.id))
        XCTAssertFalse(catalog.enabledIDs.contains(peer.id))
        catalog.acceptTerms(peer.id)
        catalog.setEnabled(peer.id, true)
        XCTAssertEqual(catalog.searchPackages.map(\.id), ["soulseek", "kobo"])
        XCTAssertEqual(catalog.enabledPackages.map(\.id), ["kobo"])
        catalog.search("Dune")
        try await wait { !catalog.isLoading }
        XCTAssertEqual(catalog.books.map(\.sourceID), ["kobo"])
        let auto = BookOfferSession(seed: store.recording(), catalog: catalog)
        auto.start()
        try await wait { !auto.isLoading }
        XCTAssertTrue(peer.searches.isEmpty)
        XCTAssertEqual(auto.projectionRequest(ownedAudibleIDs: [], marketplace: nil).sources.map(\.id), ["kobo"])
        catalog.search("Dune", sourceID: peer.id)
        try await wait { !catalog.isLoading }
        let book = try XCTUnwrap(catalog.books.first)
        XCTAssertEqual(book.sourceID, "soulseek")
        let opened = BookOfferSession(seed: book, catalog: catalog)
        opened.start()
        try await wait { !opened.isLoading }
        let projection = try BookOfferProjection.make(opened.projectionRequest(ownedAudibleIDs: [], marketplace: nil))
        XCTAssertEqual(projection.offers.map(\.sourceID), ["soulseek", "kobo"])
        XCTAssertEqual(peer.searches, ["Dune"])
        catalog.setEnabled(peer.id, false)
        try await wait { !opened.catalog.enabledIDs.contains(peer.id) }
        XCTAssertFalse(opened.offers.contains(where: { $0.sourceID == peer.id }))
        XCTAssertFalse(catalog.makeSession().needsTerms(peer.id))
    }

    func testPeerSearchNeverReplaysOnToggleMarketOrRegistryChanges() async throws {
        let defaults = isolated(), peer = NativeCatalogFixture("soulseek"), store = NativeCatalogFixture("kobo")
        let catalog = SourceCatalog(packages: [], defaults: defaults, nativeProviders: [peer, store])
        catalog.acceptTerms(peer.id)
        catalog.setEnabled(peer.id, true)
        peer.hold = true
        catalog.search("first", sourceID: peer.id)
        try await wait { peer.continuation != nil }
        catalog.setEnabled(peer.id, false)
        catalog.setEnabled(peer.id, true)
        peer.hold = false
        peer.continuation?.resume()
        peer.continuation = nil
        XCTAssertTrue(catalog.searchedQuery.isEmpty)
        XCTAssertFalse(catalog.isLoading)

        catalog.search("second", sourceID: peer.id)
        try await wait { !catalog.isLoading }
        XCTAssertEqual(catalog.books.map(\.title), ["second"])
        defaults.set("uk", forKey: "audible.market.v1")
        NotificationCenter.default.post(name: UserDefaults.didChangeNotification, object: defaults)
        try await wait { catalog.topicMarketID == "uk" && catalog.searchedQuery.isEmpty }
        XCTAssertTrue(catalog.books.isEmpty)

        catalog.search("third", sourceID: peer.id)
        try await wait { !catalog.isLoading }
        NotificationCenter.default.post(name: SourceRegistry.changed, object: catalog.registry)
        try await wait { catalog.searchedQuery.isEmpty }
        XCTAssertTrue(catalog.books.isEmpty)
        XCTAssertFalse(catalog.isLoading)
        XCTAssertEqual(peer.searches, ["first", "second", "third"])
        XCTAssertTrue(store.searches.isEmpty)
    }

    func testAllSourceRouteResetsPickerAndPartialSearchCanResumeWithoutPeerReplay() async throws {
        let fast = NativeCatalogFixture("kobo"), slow = NativeCatalogFixture("downpour"), peer = NativeCatalogFixture("soulseek")
        let catalog = SourceCatalog(packages: [], defaults: isolated(), nativeProviders: [fast, slow, peer])
        catalog.acceptTerms(peer.id)
        catalog.setEnabled(peer.id, true)
        catalog.chooseSearchSource(fast.id)
        XCTAssertFalse(catalog.isLoading)
        XCTAssertTrue(catalog.searchedQuery.isEmpty)
        XCTAssertTrue(fast.searches.isEmpty)
        catalog.search("First", sourceID: catalog.searchSourceID)
        try await wait { catalog.terminalSearch != nil }
        XCTAssertEqual(catalog.searchSourceID, fast.id)
        let discovery = catalog.makeSession()
        XCTAssertNil(discovery.searchSourceID)
        XCTAssertTrue(discovery.searchedQuery.isEmpty)
        slow.hold = true
        catalog.search("Dune")
        try await wait { slow.continuation != nil && !catalog.groups.isEmpty }
        XCTAssertNil(catalog.searchSourceID)
        catalog.cancel()
        XCTAssertTrue(catalog.interruptedSearch)
        slow.hold = false
        slow.continuation?.resume()
        slow.continuation = nil
        catalog.resumeInterruptedSearch("Dune")
        try await wait { catalog.terminalSearch != nil }
        XCTAssertFalse(catalog.interruptedSearch)
        XCTAssertEqual(catalog.completedSourceIDs, [fast.id, slow.id])
        XCTAssertEqual(fast.searches, ["First", "Dune", "Dune"])
        XCTAssertEqual(slow.searches, ["Dune", "Dune"])
        catalog.chooseSearchSource(peer.id)
        XCTAssertTrue(peer.searches.isEmpty)
        XCTAssertTrue(catalog.searchedQuery.isEmpty)
        peer.hold = true
        catalog.search("Private", sourceID: peer.id)
        try await wait { peer.continuation != nil }
        catalog.cancel()
        peer.hold = false
        peer.continuation?.resume()
        peer.continuation = nil
        catalog.resumeInterruptedSearch("Private")
        XCTAssertFalse(catalog.isLoading)
        XCTAssertTrue(catalog.interruptedSearch)
        catalog.chooseSearchSource(nil)
        XCTAssertNil(catalog.searchSourceID)
        XCTAssertTrue(catalog.searchedQuery.isEmpty)
        XCTAssertFalse(catalog.isLoading)
        XCTAssertEqual(peer.searches, ["Private"])
        XCTAssertFalse(fast.searches.contains("Private"))
    }

    func testPickerRepeatsOnlyTheUnchangedSubmittedCatalogSearch() async throws {
        let one = NativeCatalogFixture("kobo"), two = NativeCatalogFixture("downpour"), peer = NativeCatalogFixture("soulseek")
        let catalog = SourceCatalog(packages: [], defaults: isolated(), nativeProviders: [one, two, peer])
        catalog.acceptTerms(peer.id)
        catalog.setEnabled(peer.id, true)
        one.hold = true
        catalog.search("Dune", sourceID: one.id)
        try await wait { one.continuation != nil }
        catalog.chooseSearchSource(two.id, resubmitting: "Dune")
        one.hold = false
        one.continuation?.resume()
        one.continuation = nil
        try await wait { catalog.terminalSearch != nil }
        XCTAssertEqual(catalog.completedSourceIDs, [two.id])
        XCTAssertEqual(catalog.books.map(\.sourceID), [two.id])
        catalog.chooseSearchSource(nil, resubmitting: "Dune")
        try await wait { catalog.terminalSearch != nil }
        XCTAssertEqual(catalog.completedSourceIDs, [one.id, two.id])
        catalog.chooseSearchSource(one.id, resubmitting: "Dune")
        try await wait { catalog.terminalSearch != nil }
        XCTAssertEqual(catalog.completedSourceIDs, [one.id])
        XCTAssertEqual(one.searches, ["Dune", "Dune", "Dune"])
        XCTAssertEqual(two.searches, ["Dune", "Dune"])

        catalog.chooseSearchSource(two.id, resubmitting: "Dune draft")
        XCTAssertTrue(catalog.searchedQuery.isEmpty)
        XCTAssertFalse(catalog.isLoading)
        catalog.browse("Classics", sourceID: one.id)
        try await wait { catalog.terminalSearch != nil }
        catalog.chooseSearchSource(nil, resubmitting: "Classics")
        XCTAssertTrue(catalog.searchedQuery.isEmpty)
        catalog.search("Book", sourceID: one.id)
        try await wait { catalog.terminalSearch != nil }
        catalog.chooseSearchSource(two.id) // Focus on appearance, no picker event.
        XCTAssertTrue(catalog.searchedQuery.isEmpty)
        XCTAssertEqual(two.searches, ["Dune", "Dune"])
        catalog.search("Public", sourceID: two.id)
        try await wait { catalog.terminalSearch != nil }
        catalog.chooseSearchSource(peer.id, resubmitting: "Public")
        XCTAssertTrue(catalog.searchedQuery.isEmpty)
        XCTAssertTrue(peer.searches.isEmpty)
        catalog.search("Private", sourceID: peer.id)
        try await wait { catalog.terminalSearch != nil }
        catalog.chooseSearchSource(nil, resubmitting: "Private")
        XCTAssertTrue(catalog.searchedQuery.isEmpty)
        XCTAssertFalse(catalog.isLoading)
        XCTAssertEqual(peer.searches, ["Private"])
        XCTAssertFalse(one.searches.contains("Private") || two.searches.contains("Private"))
    }

    func testScopedRequestRejectsAStaleResponseAfterAnOffOnCycle() async throws {
        let source = NativeCatalogFixture("downpour")
        source.hold = true
        let catalog = SourceCatalog(packages: [], defaults: isolated(), nativeProviders: [source])
        let pending = Task { try await catalog.searchBooks("Dune", sourceID: source.id) }
        try await wait { source.continuation != nil }
        catalog.setEnabled(source.id, false)
        catalog.setEnabled(source.id, true)
        source.continuation?.resume()
        source.continuation = nil
        do {
            _ = try await pending.value
            XCTFail("Stale data crossed the disabled boundary.")
        } catch { XCTAssertEqual(error as? SourceError, .unknownSource) }
    }

    func testWrongProviderAndDifferentRecordingAreRejected() async throws {
        let source = NativeCatalogFixture("downpour")
        let catalog = SourceCatalog(packages: [], defaults: isolated(), nativeProviders: [source])
        let original = source.recording()
        source.responseID = "kobo"
        catalog.search("Dune")
        try await wait { !catalog.isLoading }
        XCTAssertTrue(catalog.books.isEmpty)
        XCTAssertNotNil(catalog.errors[source.id])
        source.detailID = "other"
        do {
            _ = try await catalog.details(original)
            XCTFail("A detail response replaced the original recording identity.")
        } catch { XCTAssertEqual(error as? SourceError, .unknownSource) }
    }

    func testNonNativeAddOnsKeepTheOriginalHostLimit() throws {
        let hosts = (0..<9).map { "source\($0).example.org" }
        let raw: [String: Any] = [
            "id": "independent.catalog", "name": "Independent", "version": "1", "protocolVersion": 1,
            "execution": "declarative-json", "capabilities": ["catalog.search"], "domains": hosts,
            "baseUrl": "https://source0.example.org/",
            "search": ["url": "https://source0.example.org/?q={query}", "fields": ["id": "id", "title": "title"]]
        ]
        XCTAssertThrowsError(try SourcePackage(data: JSONSerialization.data(withJSONObject: raw)))
    }

    func testOrderPropagationAndResetReprojectOffersWithoutRepeatingNetworkSearch() async throws {
        let defaults = isolated(), kobo = NativeCatalogFixture("kobo"), downpour = NativeCatalogFixture("downpour")
        let providers = [kobo, downpour, NativeCatalogFixture("librofm")]
        let catalog = SourceCatalog(packages: [], defaults: defaults, nativeProviders: providers)
        catalog.setEnabled("librofm", false)
        let session = BookOfferSession(seed: kobo.recording(), catalog: catalog)
        session.start()
        try await wait { !session.isLoading }
        let before = catalog.enabledIDs
        XCTAssertEqual(catalog.packages.map(\.id), ["downpour", "kobo", "librofm"])
        catalog.moveSources(visible: catalog.packages.map(\.id), from: IndexSet(integer: 1), to: 0)
        try await wait { session.catalog.sourceOrder == catalog.sourceOrder }
        let request = session.projectionRequest(ownedAudibleIDs: [], marketplace: nil)
        let projection = try BookOfferProjection.make(request)
        XCTAssertEqual(request.sources.map(\.id), ["kobo", "downpour"])
        XCTAssertEqual(projection.offers.map(\.narrator), ["kobo narrator", "downpour narrator"])
        XCTAssertEqual(catalog.makeSession().enabledPackages.map(\.id), ["kobo", "downpour"])
        XCTAssertEqual(catalog.enabledIDs, before)
        let reopened = SourceCatalog(packages: [], defaults: defaults, nativeProviders: providers)
        XCTAssertEqual(reopened.searchPackages.map(\.id), ["kobo", "downpour"])
        reopened.resetSourceOrder()
        try await wait { session.catalog.sourceOrder.preferred.isEmpty }
        XCTAssertEqual(reopened.searchPackages.map(\.id), ["downpour", "kobo"])
        XCTAssertEqual(session.offers.map(\.sourceID), ["downpour", "kobo"])
        XCTAssertEqual(kobo.searches.count, 1)
        XCTAssertEqual(downpour.searches.count, 1)
        XCTAssertEqual(reopened.enabledIDs, before)
    }
}
