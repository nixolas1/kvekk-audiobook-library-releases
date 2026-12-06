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
struct ExploreRatingBook: Identifiable, Sendable { let book: SourceBook; let id: String; let reason: String }
@MainActor @Observable final class ExploreDialStore {
    private(set) var feed: [ExploreRatingBook] = []
    private(set) var picks: [ExploreDialPick] = []
    private(set) var loading = false
    private(set) var warning: String?
    private(set) var hasMore = true
    private(set) var checking = 0
    private var pool: [SourceBook] = []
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
    private let defaults: UserDefaults
    private var frontier: [ExploreFeedRequest] = []
    private var pages: [ExploreFeedContinuation] = []
    private var regularIDs = Set<String>()
    private var revokedWorkKeys = Set<String>()
    private var libraryThingIDs = Set<String>()
    private var libraryThingSupport: [String: Set<String>] = [:]
    private var support: [String: Set<String>] = [:]
    init(defaults: UserDefaults) { self.defaults = defaults }
    func markViewed(_ key: String) { viewed.insert(key) }
    func cancel() { generation = UUID(); task?.cancel(); task = nil; loading = false; rankGeneration = UUID(); feedGeneration = UUID(); feedTask?.cancel() }
    func configure(catalog: SourceCatalog, saved: [SourceBook], taste: [DiscoveryTaste], context: String) {
        if scope != context {
            cancel(); scope = context; attempted = []; failed = []; frontier = []; pages = []; support = [:]; regularIDs = []; libraryThingIDs = []; libraryThingSupport = [:]; revokedWorkKeys = []; viewed = []; sessions = [:]
            pool = defaults.data(forKey: cacheKey).flatMap { try? JSONDecoder().decode([SourceBook].self, from: $0) } ?? []
            pool = pool.filter { catalog.enabledIDs.contains($0.sourceID) || $0.sourceID == "discovery.starter" }
            regularIDs = Set(pool.map(\.id))
        }
        let liked = taste.filter { $0.verdict == "liked" }.map(\.book)
        append(saved + liked, reason: "From your library and ratings")
        append(Self.starters(withCovers: catalog.enabledIDs.contains("org.openlibrary.metadata")), reason: "A real book to start with · sources not checked")
        for seed in liked + saved.prefix(12) {
            let query = seed.author.trimmingCharacters(in: .whitespacesAndNewlines)
            if !query.isEmpty {
                let id = "author:" + LibraryProjection.normalize(query)
                if !attempted.contains(id), !frontier.contains(where: { $0.id == id }) { frontier.append(ExploreFeedRequest(id: id, seed: seed, related: false)) }
            }
            let id = "related:" + seed.workKey
            if catalog.enabledIDs.contains("goodreads"), !attempted.contains(id), !frontier.contains(where: { $0.id == id }) { frontier.append(ExploreFeedRequest(id: id, seed: seed, related: true)) }
        }
        // A fresh library expands genuine known starters, without inventing audio offers.
        if frontier.isEmpty && attempted.isEmpty {
            for seed in Self.starters(withCovers: false).prefix(4) { frontier.append(ExploreFeedRequest(id: "author:" + LibraryProjection.normalize(seed.author), seed: seed, related: false)) }
        }
        if !attempted.contains("topics:0"), !frontier.contains(where: { $0.id == "topics:0" }) { frontier.append(ExploreFeedRequest(id: "topics:0", seed: Self.starters(withCovers: false)[0], related: false, topicPage: 0)) }
        hasMore = !frontier.isEmpty || !pages.isEmpty
        projectFeed(taste: taste)
    }
    private var cacheKey: String { "explore.feed.v1." + Data(scope.utf8).base64EncodedString() }
    private func append(_ books: [SourceBook], reason: String, origins: Set<String> = [], regular: Bool = true) {
        var known = Set(pool.map(\.id))
        for book in books {
            let key = book.workKey
            if regular { regularIDs.insert(book.id); revokedWorkKeys.remove(key) }
            support[key, default: []].formUnion(origins)
            if pool.count < 1500 && known.insert(book.id).inserted { pool.append(book); poolRevision += 1; reasons[key] = reason }
        }
    }
    func addTopicCandidates(_ books: [SourceBook], label: String, taste: [DiscoveryTaste]) {
        append(books, reason: "Observed source topic · " + label)
        projectFeed(taste: taste)
    }
    func clearLibraryThing(taste: [DiscoveryTaste]) {
        let removed = pool.filter { libraryThingIDs.contains($0.id) && !regularIDs.contains($0.id) }
        let regularWorks = Set(pool.filter { regularIDs.contains($0.id) }.map(\.workKey))
        let removedKeys = Set(removed.map(\.workKey)).subtracting(regularWorks)
        revokedWorkKeys.formUnion(removedKeys); viewed.subtract(removedKeys)
        feed.removeAll { removedKeys.contains($0.id) }
        pool.removeAll { libraryThingIDs.contains($0.id) && !regularIDs.contains($0.id) }
        libraryThingIDs = []; libraryThingSupport = [:]; poolRevision += 1; projectFeed(taste: taste)
    }
    func applyLibraryThing(_ contribution: LibraryThingContribution, taste: [DiscoveryTaste]) {
        libraryThingIDs = Set(contribution.books.map(\.id)); revokedWorkKeys.subtract(contribution.books.map(\.workKey)); libraryThingSupport = contribution.support
        append(contribution.books, reason: "LibraryThing recommendations", regular: false)
        if let message = contribution.warning { warning = message }
        projectFeed(taste: taste)
    }
    func projectFeed(taste: [DiscoveryTaste]) {
        feedTask?.cancel(); let token = UUID(); feedGeneration = token
        let pool = self.pool, reasons = self.reasons
        var support = self.support
        for (key, origins) in libraryThingSupport { support[key, default: []].formUnion(origins) }
        let old = feed.filter { viewed.contains($0.id) }
        feedTask = Task { [weak self] in
            let worker = Task.detached(priority: .userInitiated) { () -> [ExploreRatingBook] in
                let liked = taste.filter { $0.verdict == "liked" }.map(\.book)
                let likedKeys = Set(liked.map(\.workKey))
                let likedTags = liked.map { Set($0.tags.map(LibraryProjection.normalize)) }
                let likedAuthors = liked.map { Set(LibraryPresentation.authors($0.author)) }
                let rated = Set(taste.filter { ["liked", "disliked"].contains($0.verdict) }.map { $0.book.workKey })
                var preferred: [String: (book: SourceBook, order: Int)] = [:]
                for (index, book) in pool.enumerated() {
                    let key = book.workKey
                    if let prior = preferred[key] {
                        if prior.book.sourceID == "discovery.starter", book.sourceID != "discovery.starter" { preferred[key] = (book, prior.order) }
                    } else { preferred[key] = (book, index) }
                }
                let ranked = preferred.map { key, value -> (String, SourceBook, Int, Int) in
                    let tags = Set(value.book.tags.map(LibraryProjection.normalize)), authors = Set(LibraryPresentation.authors(value.book.author))
                    let count = (support[key] ?? []).intersection(likedKeys).count
                    let score = count * 20 + likedTags.filter { !$0.isDisjoint(with: tags) }.count * 5 + likedAuthors.filter { !$0.isDisjoint(with: authors) }.count * 2
                    return (key, value.book, score, value.order)
                }.sorted { $0.2 != $1.2 ? $0.2 > $1.2 : $0.3 < $1.3 }
                var seen = Set(old.map(\.id))
                return old + ranked.compactMap { key, book, _, _ in
                    guard !rated.contains(key), seen.insert(key).inserted else { return nil }
                    let count = (support[key] ?? []).intersection(likedKeys).count
                    return ExploreRatingBook(book: book, id: key, reason: count > 1 ? "Supported by \(count) books you liked" : reasons[key] ?? "From enabled catalogs")
                }
            }
            let result = await withTaskCancellationHandler { await worker.value } onCancel: { worker.cancel() }
            guard let self, !Task.isCancelled, feedGeneration == token else { return }
            feed = result; feedRevision += 1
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
                    let id = response.request.id, seed = response.request.seed, books = Array(response.books.prefix(600)), partial = response.partial
                    guard !Task.isCancelled, generation == token else { group.cancelAll(); return }
                    checking += 1
                    let reason = id.hasPrefix("topics:") ? "From enabled source topics" : id.hasPrefix("related:") ? "Goodreads readers also enjoyed · " + seed.title : "From catalogs for " + seed.author
                    let first = ExploreFeedContinuation(books: books, reason: reason, offset: 0, origins: id.hasPrefix("topics:") ? [] : [seed.workKey]).next()
                    append(first.page, reason: reason, origins: id.hasPrefix("topics:") ? [] : [seed.workKey])
                    if let next = first.continuation { pages.append(next) }
                    if let next = response.next, !attempted.contains(next.id), !frontier.contains(where: { $0.id == next.id }) { frontier.append(next) }
                    if partial { failed.insert(id); warning = "Some sources couldn’t be checked. Saved results remain available."; if let request = requests.first(where: { $0.id == id }) { frontier.append(request) } }
                    add()
                }
            }
            guard generation == token, !Task.isCancelled else { return }
            loading = false; hasMore = !frontier.isEmpty || !pages.isEmpty
            projectFeed(taste: taste)
            let clean: [SourceBook] = pool.filter { regularIDs.contains($0.id) }.compactMap { book in (try? book.portableFeedbackJSON()).flatMap(SourceBook.decodePortableCatalogJSON) }
            if let data = try? JSONEncoder().encode(clean), data.count < 8 * 1024 * 1024 { defaults.set(data, forKey: cacheKey) }
        }
    }
    func rerank(saved: [SourceBook], follows: [LibraryFollow], taste: [DiscoveryTaste], interested: [SourceBook], distance: ExploreDistance, freshGenre: String?, language: DiscoveryLanguageFilter, reveal: Bool, limit: Int, community: SeriesPicksEngine? = nil, tiers: [String: Int] = [:]) async {
        let token = UUID(); rankGeneration = token
        let candidates = pool
        let result = await Task.detached { ExploreDialRanking.rank(candidates: candidates, saved: saved, follows: follows, taste: taste, interested: interested, distance: distance, freshGenre: freshGenre, community: community, tiers: tiers) }.value
        guard !Task.isCancelled, rankGeneration == token else { return }
        let key = scope + distance.rawValue + (freshGenre ?? "")
        var session = sessions[key] ?? ExploreDialSession()
        let hidden = Set(result.filter { !reveal && !language.accepts($0.book) }.map(\.id)).union(revokedWorkKeys)
        let excluded = Set(saved.map(\.workKey) + interested.map(\.workKey) + taste.filter { $0.verdict != "liked" }.map { $0.book.workKey })
        picks = session.visible(ranked: result, excluded: excluded, limit: limit, hidden: hidden)
        sessions[key] = session
    }
    static func starters(withCovers: Bool) -> [SourceBook] {
        let values = [("Pride and Prejudice", "Jane Austen", "9780141439518"), ("Frankenstein", "Mary Shelley", "9780141439471"), ("Dune", "Frank Herbert", "9780441172719"), ("A Wizard of Earthsea", "Ursula K. Le Guin", "9780547773742"), ("Murder on the Orient Express", "Agatha Christie", "9780062693662"), ("The Hobbit", "J. R. R. Tolkien", "9780547928227"), ("The Left Hand of Darkness", "Ursula K. Le Guin", "9780441478125"), ("The Time Machine", "H. G. Wells", "9780141439976")]
        return values.map { value in SourceBook(sourceID: "discovery.starter", bookID: value.2, title: value.0, author: value.1, summary: "", coverURL: withCovers ? "https://covers.openlibrary.org/b/isbn/" + value.2 + "-M.jpg?default=false" : nil, series: nil, narrator: nil, releaseDate: nil, durationSeconds: 0, sizeBytes: 0, price: nil, availability: nil, tags: []) }
    }
}
