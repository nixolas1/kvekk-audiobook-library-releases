import Foundation
import Observation

/// Kept only by the fresh-start destination. Ending or restarting that destination drops all votes.
struct ExplorePrivateRatings {
    private(set) var votes: [String: DiscoveryTaste] = [:]
    private(set) var archived = Set<String>()
    private(set) var lastChange: (key: String, prior: DiscoveryTaste?)?
    var taste: [DiscoveryTaste] { votes.keys.sorted().compactMap { votes[$0] } }

    mutating func rate(_ book: SourceBook, verdict: String) {
        let key = book.workKey
        lastChange = (key, votes[key])
        votes[key] = votes[key]?.verdict == verdict ? nil : DiscoveryTaste(book: book, verdict: verdict)
    }
    mutating func dismiss(_ book: SourceBook, dislike: Bool) {
        if dislike { votes[book.workKey] = DiscoveryTaste(book: book, verdict: "not-for-me") }
        else { archived.insert(book.workKey) }
    }
    mutating func undo() {
        guard let lastChange else { return }
        votes[lastChange.key] = lastChange.prior
        self.lastChange = nil
    }
}

@MainActor @Observable final class ExploreDialState {
    let id = UUID()
    var activeScreen: UUID?
    let feed: ExploreDialStore
    let community: SeriesPicksStore
    let ratings: DiscoveryRatingActions
    let privateMode: Bool
    var privateRatings = ExplorePrivateRatings()
    var distance: ExploreDistance
    var genre: String?
    var reveal = false
    var limit = 6
    var ratingLimit = 18
    var ratingNotice = false
    var snapshot = 0
    var privateRevision = 0
    private(set) var saved: [SourceBook] = []
    private(set) var follows: [LibraryFollow] = []
    private(set) var taste: [DiscoveryTaste] = []
    private(set) var interested: [SourceBook] = []
    private(set) var verdicts: [String: String] = [:]
    private let defaults: UserDefaults

    init(library: LibraryStore, defaults: UserDefaults, privateMode: Bool = false) {
        self.defaults = defaults
        self.privateMode = privateMode
        feed = ExploreDialStore(defaults: defaults, privateMode: privateMode)
        community = SeriesPicksStore(defaults: defaults, cacheURL: library.audioRoot.deletingLastPathComponent().appending(path: "series-picks-v0.1.6.json"))
        ratings = DiscoveryRatingActions(library: library)
        distance = privateMode ? .close :
            (ExploreDistance(rawValue: defaults.string(forKey: "explore.distance.v1") ?? "") ?? (library.books.isEmpty ? .close : .stepOut))
    }

    func synchronize(library: LibraryStore, catalog: SourceCatalog, context: String, language: DiscoveryLanguageFilter) async {
        let records = privateMode ? [] : library.discoveryFeedback
        let worker = Task.detached(priority: .userInitiated) { DiscoveryTaste.decode(records) }
        let decoded = await withTaskCancellationHandler { await worker.value } onCancel: { worker.cancel() }
        guard !Task.isCancelled else { return }
        saved = library.books.map(\.sourceSeed)
        follows = privateMode ? [] : library.follows
        interested = privateMode ? [] : library.interestedBooks
        taste = privateMode ? privateRatings.taste : decoded
        verdicts = Dictionary(records.compactMap { row -> (String, String)? in
            let value = row.text("verdict")
            return ["liked", "disliked"].contains(value) ? (row.text("workKey"), value) : nil
        }, uniquingKeysWith: { _, last in last })
        feed.configure(catalog: catalog, saved: saved, taste: taste, context: context, language: language, reveal: reveal)
        snapshot += 1
        if feed.feed.count <= 8 && feed.warning == nil && feed.hasMore { feed.loadMore(catalog: catalog, taste: taste) }
    }

    func changeDistance(_ value: ExploreDistance) {
        distance = value
        limit = 6
        if !privateMode { defaults.set(value.rawValue, forKey: "explore.distance.v1") }
    }

    func verdict(_ key: String) -> String? {
        if privateMode { return privateRatings.votes[key]?.verdict }
        if let override = ratings.overrides[key] { return override.verdict }
        return verdicts[key]
    }
    func rate(_ book: SourceBook, verdict: String) {
        feed.markViewed(book.workKey)
        if privateMode {
            privateRatings.rate(book, verdict: verdict)
            privateRevision += 1
        } else { ratings.rate(book, verdict: verdict) }
        ratingNotice = true
    }
    func undoRating() {
        if privateMode {
            privateRatings.undo()
            privateRevision += 1
        } else { ratings.undoLast() }
        ratingNotice = false
    }
}
