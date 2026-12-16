import Foundation
import Observation

@MainActor @Observable final class PersonalDiscoveryStore {
    struct TerminalEvent: Equatable { let id: UUID; let summary: String }
    private(set) var terminalEvent: TerminalEvent?
    private(set) var candidates: [SourceBook] = []
    private(set) var loading = false
    private(set) var hasMore = false
    private(set) var errors: [String] = []
    private var generation = UUID()
    private var task: Task<Void, Never>?
    private var queries: [DiscoveryQuery] = []
    private var loadedScope: String?
    private var activeScope = ""
    private var nextQuery = 0
    private var activeCatalog: SourceCatalog?
    private enum Request: Sendable {
        case releases(String), search(String, String), browse(String, String)
        var label: String { switch self { case .releases(let author): return author; case .search(_, let source), .browse(_, let source): return source } }
    }
    func refresh(catalog: SourceCatalog, authors: [String], series: [String], topics: [String] = [], force: Bool = true) {
        let scope = [DiscoveryRules.catalogScope(catalog, market: catalog.topicMarketID),
                     authors.joined(separator: "|"), series.joined(separator: "|"), topics.joined(separator: "|")]
            .joined(separator: "::")
        if !force && (loadedScope == scope || (loading && activeScope == scope)) { return }
        cancel()
        activeCatalog = catalog
        if activeScope != scope || force { candidates = [] }
        activeScope = scope
        loadedScope = nil
        errors = []; nextQuery = 0
        queries = Array(DiscoveryQueryPlanner.queries(authors: authors, series: series, topics: topics).prefix(24))
        let authorSeeds = Array(Set(authors.flatMap(LibraryPresentation.authors))).sorted().prefix(4)
        let releaseRequests = catalog.enabledIDs.contains(AudibleCatalog.sourceID) && catalog.package(AudibleCatalog.sourceID) != nil ? authorSeeds.map { Request.releases($0) } : []
        run(releaseRequests + pageRequests(catalog), catalog: catalog)
    }
    func loadMore() {
        guard !loading, hasMore, let catalog = activeCatalog else { return }
        run(pageRequests(catalog), catalog: catalog)
    }
    private func pageRequests(_ catalog: SourceCatalog) -> [Request] {
        let end = min(nextQuery + 4, queries.count)
        let selected = queries[nextQuery..<end]; nextQuery = end; hasMore = end < queries.count
        return selected.flatMap { query in catalog.enabledPackages.map { package in
            query.kind == .topic ? Request.browse(query.value, package.id) : Request.search(query.value, package.id)
        } }
    }
    private func run(_ requests: [Request], catalog: SourceCatalog) {
        let token = generation; let operation = UUID(); loading = true
        task = Task {
            await withTaskGroup(of: ([SourceBook], String?).self) { group in
                var index = 0
                func enqueue() {
                    guard index < requests.count else { return }
                    let request = requests[index]; index += 1
                    group.addTask {
                        do {
                            switch request {
                            case .releases(let author): return (try await catalog.newAudioByAuthor(author), nil)
                            case .search(let query, let source): return (try await catalog.searchBooks(query, sourceID: source), nil)
                            case .browse(let topic, let source): return (try await catalog.browseBooks(topic, sourceID: source), nil)
                            }
                        } catch is CancellationError { return ([], nil) }
                        catch { return ([], request.label + ": " + error.localizedDescription) }
                    }
                }
                for _ in 0..<min(4, requests.count) { enqueue() }
                for await (books, error) in group {
                    guard !Task.isCancelled, token == generation else { group.cancelAll(); return }
                    candidates = unique(candidates + books)
                    if let error, !errors.contains(error) { errors.append(error) }
                    enqueue()
                }
            }
            guard token == generation, !Task.isCancelled else { return }; loading = false
            loadedScope = activeScope
            terminalEvent = TerminalEvent(id: operation, summary: "Suggestions updated. \(candidates.count) books found." + (errors.isEmpty ? "" : " Some sources couldn’t be checked."))
        }
    }
    func cancel() { generation = UUID(); task?.cancel(); task = nil; loading = false }
    private func unique(_ books: [SourceBook]) -> [SourceBook] { var seen = Set<String>(); return books.filter { seen.insert($0.id).inserted } }
}
