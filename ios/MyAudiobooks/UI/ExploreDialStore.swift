import Foundation
import Observation

struct ExploreFeedContinuation: Sendable {
    let books: [SourceBook]
    let reason: String
    let offset: Int
    var origins = Set<String>()
    func next(pageSize: Int = 18) -> (page: [SourceBook], continuation: ExploreFeedContinuation?) {
        let end = min(books.count, offset + pageSize)
        guard offset < end else { return ([], nil) }
        return (Array(books[offset..<end]), end < books.count ? ExploreFeedContinuation(books: books, reason: reason, offset: end, origins: origins) : nil)
    }
}
struct ExploreFeedRequest: Sendable {
    let id: String
    let seed: SourceBook
    let related: Bool
    var topicPage: Int? = nil
}
struct ExploreFeedResponse: Sendable {
    let request: ExploreFeedRequest
    let books: [SourceBook]
    let partial: Bool
    var next: ExploreFeedRequest? = nil
}
struct ExploreRatingBook: Identifiable, Sendable {
    let book: SourceBook
    let id: String
    let reason: String
    var inLibrary = false
}
@MainActor @Observable final class ExploreDialStore {
    private(set) var feed: [ExploreRatingBook] = []
    private(set) var picks: [ExploreDialPick] = []
    private(set) var loading = false
    private(set) var ranking = false
    private(set) var ranked = false
    private(set) var hiddenByLanguage = 0
    private(set) var remaining = 0
    private(set) var hiddenRatings = 0
    private(set) var warning: String?
    private(set) var hasMore = true
    private(set) var checking = 0
    private var pool: [SourceBook] = []
    private var memberBooks: [SourceBook] = []
    private var currentTaste: [DiscoveryTaste] = []
    private var trustedTopics: [String: Set<String>] = [:]
    private var ratingLanguage = DiscoveryLanguageFilter()
    private var revealRatings = false
    private(set) var poolRevision = 0
    private var reasons: [String: String] = [:]
    private var attempted = Set<String>()
    private var failed = Set<String>()
    private var generation = UUID()
    private var rankGeneration = UUID()
    private var feedGeneration = UUID()
    private(set) var feedRevision = 0
    @ObservationIgnored private var feedTask: Task<Void, Never>?
    @ObservationIgnored private var task: Task<Void, Never>?
    private var scope = ""
    private var viewed = Set<String>()
    private var sessions: [String: ExploreDialSession] = [:]
    private var activeSession = ""
    private var recentRead: (event: UUID, session: String, limit: Int, removed: [(Int, ExploreDialPick)])?
    private var pending: [ExploreFeedRequest] = []
    let privateMode: Bool
    private let defaults: UserDefaults
    private var frontier: [ExploreFeedRequest] = []
    private var pages: [ExploreFeedContinuation] = []
    private var regularIDs = Set<String>()
    private var libraryThingIDs = Set<String>()
    private var libraryThingSupport: [String: Set<String>] = [:]
    private var support: [String: Set<String>] = [:]
    init(defaults: UserDefaults, privateMode: Bool = false) {
        self.defaults = defaults
        self.privateMode = privateMode
    }
    var knownBooks: [SourceBook] { pool }
    func markViewed(_ key: String) { viewed.insert(key) }
    func cancel() {
        generation = UUID(); task?.cancel(); task = nil; loading = false
        rankGeneration = UUID(); ranking = false; feedGeneration = UUID(); feedTask?.cancel()
        frontier.insert(contentsOf: pending, at: 0)
        pending = []
        hasMore = !frontier.isEmpty || !pages.isEmpty
    }
    func configure(catalog: SourceCatalog, saved: [SourceBook], taste: [DiscoveryTaste], context: String,
                   language: DiscoveryLanguageFilter = .init(), reveal: Bool = false) {
        memberBooks = saved
        currentTaste = taste
        ratingLanguage = language
        revealRatings = reveal
        if scope != context {
            cancel(); scope = context; attempted = []; failed = []; frontier = []; pages = []; support = [:]; regularIDs = []; libraryThingIDs = []; libraryThingSupport = [:]; viewed = []; sessions = [:]
            picks = []; feed = []; ranked = false; warning = nil; reasons = [:]; trustedTopics = [:]
            recentRead = nil; remaining = 0; hiddenByLanguage = 0; hiddenRatings = 0
            pool = privateMode ? [] : (defaults.data(forKey: cacheKey).flatMap { try? JSONDecoder().decode([SourceBook].self, from: $0) } ?? [])
            pool = pool.filter { catalog.enabledIDs.contains($0.sourceID) || $0.sourceID == "discovery.starter" }
            regularIDs = Set(pool.map(\.id))
            poolRevision += 1
        }
        let saved = privateMode ? [] : saved
        let liked = taste.filter { $0.verdict == "liked" }.map(\.book)
        append(saved + liked, reason: "From your library and ratings")
        let starters = Self.starters(withCovers: catalog.enabledIDs.contains("org.openlibrary.metadata"))
        append(privateMode ? starters.shuffled() : starters, reason: "A real book to start with · sources not checked")
        for seed in liked + saved.prefix(12) {
            let query = seed.author.trimmingCharacters(in: .whitespacesAndNewlines)
            if !query.isEmpty {
                let id = "author:" + LibraryProjection.normalize(query)
                if !attempted.contains(id), !frontier.contains(where: { $0.id == id }) { frontier.append(ExploreFeedRequest(id: id, seed: seed, related: false)) }
            }
            let id = "related:" + seed.workKey
            if !privateMode, catalog.enabledIDs.contains("goodreads"), !attempted.contains(id), !frontier.contains(where: { $0.id == id }) { frontier.append(ExploreFeedRequest(id: id, seed: seed, related: true)) }
        }
        // A fresh library expands genuine known starters, without inventing audio offers.
        if frontier.isEmpty && attempted.isEmpty {
            for seed in (privateMode ? starters.shuffled() : starters).prefix(4) { frontier.append(ExploreFeedRequest(id: "author:" + LibraryProjection.normalize(seed.author), seed: seed, related: false)) }
        }
        if !attempted.contains("topics:0"), !frontier.contains(where: { $0.id == "topics:0" }) { frontier.append(ExploreFeedRequest(id: "topics:0", seed: Self.starters(withCovers: false)[0], related: false, topicPage: 0)) }
        hasMore = !frontier.isEmpty || !pages.isEmpty
        projectFeed(taste: taste)
    }
    private var cacheKey: String { "explore.feed.v1." + Data(scope.utf8).base64EncodedString() }
    private func append(_ books: [SourceBook], reason: String, origins: Set<String> = [], regular: Bool = true) {
        var known = Set(pool.map(\.id))
        let oldCount = pool.count
        for book in books where !NativeSourceProviders.isHidden(book.sourceID) {
            if regular { regularIDs.insert(book.id) }
            if !origins.isEmpty { support[book.id, default: []].formUnion(origins) }
            if pool.count < 3500 && known.insert(book.id).inserted { pool.append(book); reasons[book.id] = reason }
        }
        if pool.count != oldCount { poolRevision += 1 }
    }
    func addTopicCandidates(_ books: [SourceBook], label: String, taste: [DiscoveryTaste]) {
        trustedTopics[label, default: []].formUnion(books.map(\.id))
        append(books, reason: "Observed source topic · " + label)
        poolRevision += 1
        projectFeed(taste: taste)
    }
    func clearLibraryThing(taste: [DiscoveryTaste]) {
        guard !privateMode, !libraryThingIDs.isEmpty else { return }
        let removed = pool.filter { libraryThingIDs.contains($0.id) && !regularIDs.contains($0.id) }
        let regularWorks = Set(pool.filter { regularIDs.contains($0.id) }.map(\.workKey))
        let removedKeys = Set(removed.map(\.workKey)).subtracting(regularWorks)
        viewed.subtract(removedKeys)
        feed.removeAll { removedKeys.contains($0.id) }
        pool.removeAll { libraryThingIDs.contains($0.id) && !regularIDs.contains($0.id) }
        libraryThingIDs = []; libraryThingSupport = [:]; poolRevision += 1; projectFeed(taste: taste)
    }
    func applyLibraryThing(_ contribution: LibraryThingContribution, taste: [DiscoveryTaste]) {
        guard !privateMode else { return }
        libraryThingIDs = Set(contribution.books.map(\.id)); libraryThingSupport = contribution.support
        append(contribution.books, reason: "LibraryThing recommendations", regular: false)
        if let message = contribution.warning { warning = message }
        projectFeed(taste: taste)
    }
    func projectFeed(taste: [DiscoveryTaste]) {
        feedTask?.cancel()
        let token = UUID()
        feedGeneration = token
        let pool = self.pool, reasons = self.reasons, members = memberBooks
        let support = self.support, libraryThing = libraryThingSupport
        let language = ratingLanguage, reveal = revealRatings
        let old = feed.filter { viewed.contains($0.id) }
        feedTask = Task { [weak self] in
            let worker = Task.detached(priority: .userInitiated) { () -> ([ExploreRatingBook], Int) in
                let ownership = DiscoveryOwnership(members)
                let liked = taste.filter { $0.verdict == "liked" }.map(\.book)
                let likedKeys = Set(liked.map(\.workKey))
                let likedTags = liked.map { Set($0.tags.map(LibraryProjection.normalize)) }
                let likedAuthors = liked.map { Set(LibraryPresentation.authors($0.author)) }
                let rated = Set(taste.filter { ["liked", "disliked"].contains($0.verdict) }.map { $0.book.workKey })
                var preferred: [String: (book: SourceBook, order: Int)] = [:]
                var hidden = Set<String>()
                for (index, book) in pool.enumerated() {
                    guard !Task.isCancelled else { return ([], 0) }
                    let key = book.workKey
                    if !language.accepts(book) {
                        hidden.insert(key)
                        if !reveal { continue }
                    }
                    if let prior = preferred[key] {
                        if prior.book.sourceID == "discovery.starter", book.sourceID != "discovery.starter" { preferred[key] = (book, prior.order) }
                    } else { preferred[key] = (book, index) }
                }
                var result: [ExploreRatingBook] = []
                var seen = Set<String>()
                for previous in old {
                    guard let book = preferred[previous.id]?.book else { continue }
                    seen.insert(previous.id)
                    result.append(ExploreRatingBook(book: book, id: previous.id, reason: previous.reason, inLibrary: ownership.contains(book)))
                }
                let ranked = preferred.compactMap { key, value -> (ExploreRatingBook, Int, Int)? in
                    guard !Task.isCancelled, !rated.contains(key), !seen.contains(key) else { return nil }
                    let book = value.book
                    let tags = Set(book.tags.map(LibraryProjection.normalize)), authors = Set(LibraryPresentation.authors(book.author))
                    let origins = (support[book.id] ?? []).union(libraryThing[key] ?? [])
                    let count = origins.intersection(likedKeys).count
                    let score = count * 20 + likedTags.filter { !$0.isDisjoint(with: tags) }.count * 5 + likedAuthors.filter { !$0.isDisjoint(with: authors) }.count * 2
                    let reason = count > 1 ? "Supported by \(count) books you liked" : reasons[book.id] ?? "From enabled catalogs"
                    return (ExploreRatingBook(book: book, id: key, reason: reason, inLibrary: ownership.contains(book)), score, value.order)
                }.sorted { $0.1 != $1.1 ? $0.1 > $1.1 : $0.2 < $1.2 }
                result += ranked.map(\.0)
                let visibleKeys = Set(result.filter { language.accepts($0.book) }.map(\.id))
                return (result, hidden.subtracting(visibleKeys).subtracting(rated).count)
            }
            let result = await withTaskCancellationHandler { await worker.value } onCancel: { worker.cancel() }
            guard let self, !Task.isCancelled, feedGeneration == token else { return }
            feed = result.0
            hiddenRatings = result.1
            feedRevision += 1
        }
    }
    func loadMore(catalog: SourceCatalog, taste: [DiscoveryTaste], force: Bool = false) {
        guard !loading else { return }
        if !pages.isEmpty && !force {
            let current = pages.removeFirst(), batch = current.next()
            append(batch.page, reason: current.reason, origins: current.origins)
            if let next = batch.continuation { pages.append(next) }
            projectFeed(taste: taste); hasMore = !pages.isEmpty || !frontier.isEmpty; return
        }
        if force { for id in failed { attempted.remove(id) }; failed = [] }
        let requests = Array(frontier.prefix(6)); frontier.removeFirst(requests.count)
        guard !requests.isEmpty else { hasMore = false; return }
        let token = generation, packages = catalog.enabledPackages, market = AudibleMarket.all.first(where: { $0.id == catalog.topicMarketID }) ?? AudibleMarket.all[0]
        pending = requests
        let privateMode = self.privateMode
        loading = true; checking = 0; warning = nil
        task = Task { [weak self] in
            guard let self else { return }
            await withTaskGroup(of: ExploreFeedResponse.self) { group in
                var index = 0
                @MainActor func add() {
                    guard index < requests.count else { return }; let request = requests[index]; index += 1
                    self.attempted.insert(request.id)
                    group.addTask {
                        do {
                            if let page = request.topicPage {
                                var lanes: [[SourceTopicReference]] = [], partial = false
                                for package in packages {
                                    do { lanes.append(try await catalog.topicReferences(sourceID: package.id, market: market)) }
                                    catch is CancellationError { throw CancellationError() }
                                    catch { partial = true }
                                }
                                var topics: [SourceTopicReference] = []
                                while lanes.contains(where: { !$0.isEmpty }) { for index in lanes.indices where !lanes[index].isEmpty { topics.append(lanes[index].removeFirst()) } }
                                let refs = Array(topics.dropFirst(page * 3).prefix(3))
                                var books: [SourceBook] = []
                                for ref in refs { do { books += try await catalog.topicBooks(ref, market: market) } catch is CancellationError { throw CancellationError() } catch { partial = true } }
                                let next = topics.count > page * 3 + 3 ? ExploreFeedRequest(id: "topics:\(page + 1)", seed: request.seed, related: false, topicPage: page + 1) : nil
                                return ExploreFeedResponse(request: request, books: books, partial: partial, next: next)
                            }
                            if request.related {
                                let related = try await DiscoveryGoodreads.shared.load(seed: request.seed, matches: [], force: force)
                                return ExploreFeedResponse(request: request, books: related.books, partial: related.warning != nil)
                            }
                            var books: [SourceBook] = [], errors = false
                            for package in packages {
                                try Task.checkCancellation()
                                do { books += try await catalog.searchBooks(request.seed.author, sourceID: package.id) }
                                catch is CancellationError { throw CancellationError() }
                                catch { errors = true }
                            }
                            return ExploreFeedResponse(request: request, books: books, partial: errors)
                        } catch { return ExploreFeedResponse(request: request, books: [], partial: true) }
                    }
                }
                for _ in 0..<min(2, requests.count) { add() }
                for await response in group {
                    let id = response.request.id, seed = response.request.seed, partial = response.partial
                    let books = Array((privateMode ? response.books.shuffled() : response.books).prefix(600))
                    guard !Task.isCancelled, self.generation == token else { group.cancelAll(); return }
                    self.pending.removeAll { $0.id == id }
                    self.checking += 1
                    let reason = id.hasPrefix("topics:") ? "From enabled source topics" : id.hasPrefix("related:") ? "Goodreads readers also enjoyed · " + seed.title : "From catalogs for " + seed.author
                    let first = ExploreFeedContinuation(books: books, reason: reason, offset: 0, origins: id.hasPrefix("topics:") ? [] : [seed.workKey]).next()
                    self.append(first.page, reason: reason, origins: id.hasPrefix("topics:") ? [] : [seed.workKey])
                    if let next = first.continuation { self.pages.append(next) }
                    if let next = response.next, !self.attempted.contains(next.id),
                       !self.frontier.contains(where: { $0.id == next.id }) { self.frontier.append(next) }
                    if partial {
                        self.failed.insert(id)
                        self.warning = "Some sources couldn’t be checked. Saved results remain available."
                        if let request = requests.first(where: { $0.id == id }) { self.frontier.append(request) }
                    }
                    add()
                }
            }
            guard generation == token, !Task.isCancelled else { return }
            loading = false; hasMore = !frontier.isEmpty || !pages.isEmpty
            projectFeed(taste: currentTaste)
            guard !privateMode else { return }
            let snapshot = pool, ids = regularIDs
            let data = await Task.detached(priority: .utility) {
                let clean = snapshot.filter { ids.contains($0.id) }.compactMap { book in
                    (try? book.portableFeedbackJSON()).flatMap(SourceBook.decodePortableCatalogJSON)
                }
                return try? JSONEncoder().encode(clean)
            }.value
            if generation == token, !Task.isCancelled, let data, data.count < 8 * 1024 * 1024 { defaults.set(data, forKey: cacheKey) }
        }
    }
    func remove(_ keys: Set<String>, after read: RatingUndo? = nil) {
        rankGeneration = UUID()
        ranking = false
        if let read {
            let removed = picks.enumerated().compactMap { index, pick in keys.contains(pick.id) ? (index, pick) : nil }
            recentRead = (read.event, activeSession, picks.count, removed)
        }
        picks.removeAll { keys.contains($0.id) }
    }

    func restore(_ undo: RatingUndo) {
        guard let recentRead, recentRead.event == undo.event, recentRead.session == activeSession else { return }
        rankGeneration = UUID()
        ranking = false
        let limit = max(picks.count, recentRead.limit)
        for (index, pick) in recentRead.removed where !picks.contains(where: { $0.id == pick.id }) {
            picks.insert(pick, at: min(index, picks.count))
        }
        picks = Array(picks.prefix(limit))
        self.recentRead = nil
    }

    func rerank(saved: [SourceBook], follows: [LibraryFollow], taste: [DiscoveryTaste], interested: [SourceBook],
                distance: ExploreDistance, freshGenre: String?, language: DiscoveryLanguageFilter, reveal: Bool,
                limit: Int, community: SeriesPicksEngine? = nil, tiers: [String: Int] = [:],
                archived: Set<String> = []) async {
        let token = UUID()
        rankGeneration = token
        let key = scope + "|" + (freshGenre.map { "genre:" + $0 } ?? distance.rawValue)
        if activeSession != key {
            picks = []
            activeSession = key
            remaining = 0
            hiddenByLanguage = 0
            ranked = false
        }
        ranking = true
        defer { if rankGeneration == token { ranking = false } }
        let candidates = pool
        let trusted = freshGenre.flatMap { trustedTopics[$0] } ?? []
        let privateMode = self.privateMode
        let previous = sessions[key] ?? ExploreDialSession()
        let worker = Task.detached(priority: .userInitiated) {
            let ranked = ExploreDialRanking.rank(candidates: candidates, saved: saved, follows: follows,
                                                 taste: taste, interested: interested, distance: distance,
                                                 freshGenre: freshGenre, community: community, tiers: tiers,
                                                 trustedGenreIDs: trusted, archived: archived, privateMode: privateMode)
            let hidden = Set(ranked.lazy.filter { !language.accepts($0.book) }.map(\.id))
            var session = previous
            let visible = session.visible(ranked: ranked, excluded: [], limit: limit,
                                          hidden: reveal ? [] : hidden, reconcile: true)
            let available = ranked.count - (reveal ? 0 : hidden.count)
            return (session, visible, hidden.count, max(0, available - visible.count))
        }
        let result = await withTaskCancellationHandler { await worker.value } onCancel: { worker.cancel() }
        guard !Task.isCancelled, rankGeneration == token else { return }
        sessions[key] = result.0
        picks = result.1
        hiddenByLanguage = result.2
        remaining = result.3
        ranked = true
    }
    static func starters(withCovers: Bool) -> [SourceBook] {
        let values = [("Pride and Prejudice", "Jane Austen", "9780141439518"), ("Frankenstein", "Mary Shelley", "9780141439471"), ("Dune", "Frank Herbert", "9780441172719"), ("A Wizard of Earthsea", "Ursula K. Le Guin", "9780547773742"), ("Murder on the Orient Express", "Agatha Christie", "9780062693662"), ("The Hobbit", "J. R. R. Tolkien", "9780547928227"), ("The Left Hand of Darkness", "Ursula K. Le Guin", "9780441478125"), ("The Time Machine", "H. G. Wells", "9780141439976")]
        return values.map { value in SourceBook(sourceID: "discovery.starter", bookID: value.2, title: value.0, author: value.1, summary: "", coverURL: withCovers ? "https://covers.openlibrary.org/b/isbn/" + value.2 + "-M.jpg?default=false" : nil, series: nil, narrator: nil, releaseDate: nil, durationSeconds: 0, sizeBytes: 0, price: nil, availability: nil, tags: []) }
    }
}
