import Foundation
import Observation

/// Detail-local lookup; never changes the listener's main search query or source filter.
@MainActor @Observable final class BookOfferSession {
    let seed: SourceBook
    let catalog: SourceCatalog
    private let seedOffers: [SourceBook]
    private var started = false

    init(seed: SourceBook, catalog: SourceCatalog, seedOffers: [SourceBook] = []) {
        self.seed = seed
        self.catalog = catalog.makeSession()
        self.seedOffers = seedOffers
    }
    func projectionRequest(ownedAudibleIDs: Set<String>, marketplace: String?) -> BookOfferProjectionRequest {
        // A recording opened from an explicit peer search is an offer in its
        // own right. Auto-comparison never sends another query to those peers.
        let manual = NativeSourceProviders.explicitSearchOnly.intersection([seed.sourceID])
        let sources = catalog.searchPackages.filter {
            !NativeSourceProviders.explicitSearchOnly.contains($0.id) || manual.contains($0.id)
        }
        return BookOfferProjectionRequest(seed: seed, seeds: seedOffers, results: catalog.books,
            sources: sources.map(BookOfferSource.init), errors: catalog.errors,
            loading: catalog.isLoading, completedSourceIDs: catalog.completedSourceIDs.union(manual),
            ownedAudibleIDs: ownedAudibleIDs, marketplace: marketplace, sourceOrder: catalog.sourceOrder)
    }
    var offers: [SourceBook] {
        var seen = Set<String>()
        let matches = ([seed] + seedOffers + catalog.books).filter {
            catalog.enabledIDs.contains($0.sourceID) && catalog.package($0.sourceID) != nil &&
                (!NativeSourceProviders.explicitSearchOnly.contains($0.sourceID) || seed.sourceID == $0.sourceID) &&
                seed.matchesDetailOffer($0) && seen.insert($0.id).inserted
        }
        return catalog.sourceOrder.sorted(matches, id: { $0.sourceID }, metadata: { catalog.package($0.sourceID)?.metadataOnly == true })
    }
    var nonmatches: [SourceBook] { catalog.books.filter { !seed.matchesDetailOffer($0) } }
    var errors: [String: String] { catalog.errors }
    var isLoading: Bool { catalog.isLoading }
    func start() {
        guard !started else { return }
        started = true
        refresh()
    }
    func refresh() { catalog.search(seed.detailSearchTitle) }
    func cancel() { catalog.cancel(); started = false }
}
