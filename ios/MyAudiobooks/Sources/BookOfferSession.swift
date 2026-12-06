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
        BookOfferProjectionRequest(seed: seed, seeds: seedOffers, results: catalog.books,
            sources: catalog.enabledPackages.map(BookOfferSource.init), errors: catalog.errors,
            loading: catalog.isLoading, completedSourceIDs: catalog.completedSourceIDs, ownedAudibleIDs: ownedAudibleIDs, marketplace: marketplace)
    }
    var offers: [SourceBook] {
        var seen = Set<String>()
        return ([seed] + seedOffers + catalog.books).filter {
            (catalog.enabledIDs.contains($0.sourceID) && catalog.package($0.sourceID) != nil || $0.id == seed.id) &&
                seed.matchesDetailOffer($0) && seen.insert($0.id).inserted
        }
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
