import Foundation
import Observation

struct GoodreadsTerminalEvent: Equatable { let id: UUID; let summary: String }

/// One visible collection request at a time; never mutates the main source search.
@MainActor @Observable final class GoodreadsCollectionsStore {
    private(set) var terminalEvent: GoodreadsTerminalEvent?
    private(set) var sourceTerminalEvent: GoodreadsTerminalEvent?
    var input = ""
    private(set) var onlyWithSources = false
    private(set) var sourceStates: [String: GoodreadsListeningSourceState] = [:]
    private(set) var sourceChecksRunning = false
    @ObservationIgnored private var sourceChecksTask: Task<Void, Never>?
    private var sourceGeneration = UUID()
    private var sourceFingerprint = ""
    private var locallyAvailable = Set<String>()
    @ObservationIgnored private var sourceChecker: (any GoodreadsListeningSourcesChecking)?
    private var sourceCache: [String: GoodreadsListeningSourceState] = [:]
    private let sourceCheckTimeout: TimeInterval
    var visibleBooks: [SourceBook] { onlyWithSources ? books.filter { sourceStates[$0.id]?.isAvailable == true } : books }
    var sourceCheckedCount: Int { books.filter { sourceStates[$0.id]?.isChecked == true }.count }
    var sourceEligibleCount: Int { books.count }
    var hasMoreSourceChecks: Bool { books.contains { sourceStates[$0.id] == nil || sourceStates[$0.id] == .unchecked } }
    var sourceCheckError: String? {
        for book in books { if case .failed(let message) = sourceStates[book.id] { return message } }
        for book in books { if case .available(_, let warning) = sourceStates[book.id], let warning { return warning } }
        return nil
    }
    private(set) var page: GoodreadsCollectionPage?
    private(set) var books: [SourceBook] = []
    private(set) var collections: [GoodreadsCollectionLink] = []
    private(set) var nextURL: URL?
    private(set) var error: String?
    private(set) var warning: String?
    private(set) var enabled = false
    private(set) var stopped = false
    private let requests = SourceRequestLifecycle()
    private let client: any GoodreadsCollectionsServing
    private let timeout: TimeInterval
    private var visited = Set<URL>()
    private var retryRequest: (url: URL?, category: String?, append: Bool)?
    var isLoading: Bool { requests.busy }
    var hasMore: Bool { nextURL != nil && !isLoading }

    init(client: any GoodreadsCollectionsServing = GoodreadsCollectionsClient(), timeout: TimeInterval = 20, sourceCheckTimeout: TimeInterval = 20) {
        self.client = client
        self.timeout = timeout
        self.sourceCheckTimeout = min(20, max(0.001, sourceCheckTimeout))
    }
    func setEnabled(_ value: Bool) {
        guard value != enabled else { return }
        enabled = value
        if !value { cancel() } else if onlyWithSources { checkNextSourceBatch() }
    }
    func cancel() { stopped = requests.busy; requests.cancel(); cancelSourceChecks() }
    func submit() {
        requests.cancel(); cancelSourceChecks(); stopped = false; error = nil; retryRequest = nil
        let value = input.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !value.isEmpty else { error = "Search a Goodreads list tag or paste a public list URL."; return }
        if value.contains("://") || value.lowercased().hasPrefix("www.goodreads.com/") || value.lowercased().hasPrefix("goodreads.com/") {
            guard let url = URL(string: value.contains("://") ? value : "https://" + value) else { error = "Enter a public Goodreads category or list URL."; return }
            open(url)
        } else {
            guard value.count <= 160 else { error = "Use a shorter list tag."; return }
            begin(url: nil, category: value, append: false)
        }
    }
    func open(_ url: URL) { begin(url: url, category: nil, append: false) }
    func retry() {
        guard let request = retryRequest else { submit(); return }
        begin(url: request.url, category: request.category, append: request.append)
    }
    func loadMore() {
        guard let nextURL, !isLoading else { return }
        guard !visited.contains(nextURL) else { self.nextURL = nil; warning = "Goodreads repeated a page. Only the entries shown have been loaded."; return }
        begin(url: nextURL, category: nil, append: true)
    }
    private func begin(url: URL?, category: String?, append: Bool) {
        guard enabled else { return }
        if !append {
            requests.cancel(); cancelSourceChecks(); page = nil; books = []; sourceStates = [:]; collections = []; nextURL = nil; visited = []
        }
        error = nil; warning = nil; stopped = false
        retryRequest = (url, category, append)
        let terminalID = UUID()
        let client = client, timeout = timeout
        requests.start(operation: {
            try await SourceOperationDeadline.run(seconds: timeout) {
                if let url { return try await client.load(url) }
                return try await client.searchCategory(category ?? "")
            }
        }) { [weak self] result in
            guard let self, enabled else { return }
            do {
                accept(try result.get(), append: append)
                terminalEvent = GoodreadsTerminalEvent(id: terminalID, summary: "Goodreads loaded. \(collections.count) lists and \(books.count) books available.")
            }
            catch is CancellationError { }
            catch {
                self.error = error.localizedDescription
                terminalEvent = GoodreadsTerminalEvent(id: terminalID, summary: "Goodreads couldn’t be loaded. Try again.")
            }
        }
    }
    private func accept(_ incoming: GoodreadsCollectionPage, append: Bool) {
        if append && visited.contains(incoming.url) {
            nextURL = nil; warning = "Goodreads repeated a page. Only the entries shown have been loaded."; return
        }
        let previousBooks = Set(books.map(\.id)), previousLists = Set(collections.map(\.id))
        var seenBooks = previousBooks, seenLists = previousLists
        let freshBooks = incoming.books.filter { seenBooks.insert($0.id).inserted }
        let freshLists = incoming.collections.filter { seenLists.insert($0.id).inserted }
        if !append { page = incoming }
        books.append(contentsOf: freshBooks.prefix(max(0, 2000 - books.count)))
        collections.append(contentsOf: freshLists.prefix(max(0, 1000 - collections.count)))
        visited.insert(incoming.url)
        warning = incoming.warning
        nextURL = incoming.nextURL
        if append && freshBooks.isEmpty && freshLists.isEmpty {
            nextURL = nil; warning = "No additional entries were returned. Only the entries shown have been loaded."
        } else if visited.count >= 20 || books.count >= 2000 || collections.count >= 1000 {
            nextURL = nil; warning = "This view reached its loading limit. Open the collection on Goodreads for more."
        } else if let nextURL, visited.contains(nextURL) {
            self.nextURL = nil; warning = "Goodreads repeated a page. Only the entries shown have been loaded."
        }
        restoreSourceStates()
        if onlyWithSources { checkNextSourceBatch() }
    }
    func configureSourceChecks(checker: any GoodreadsListeningSourcesChecking, fingerprint: String, locallyAvailableBookIDs: Set<String> = []) {
        guard sourceChecker == nil || sourceFingerprint != fingerprint || locallyAvailable != locallyAvailableBookIDs else { return }
        cancelSourceChecks()
        sourceChecker = checker; sourceFingerprint = fingerprint; locallyAvailable = locallyAvailableBookIDs
        sourceStates = [:]; restoreSourceStates()
        if onlyWithSources { checkNextSourceBatch() }
    }
    func setOnlyWithSources(_ value: Bool) {
        guard value != onlyWithSources else { return }
        onlyWithSources = value
        if value { restoreSourceStates(); checkNextSourceBatch() } else { cancelSourceChecks() }
    }
    func knownOffers(for book: SourceBook) -> [SourceBook] {
        if case .available(let offers, _) = sourceStates[book.id] { return offers }
        return []
    }
    func cancelSourceChecks() {
        sourceGeneration = UUID(); sourceChecksTask?.cancel(); sourceChecksTask = nil; sourceChecksRunning = false
        for (id, state) in sourceStates where state == .checking { sourceStates[id] = .unchecked }
    }
    func retrySourceChecks() {
        cancelSourceChecks()
        for (id, state) in sourceStates { if case .failed = state { sourceStates[id] = .unchecked } }
        checkNextSourceBatch()
    }
    private func cacheKey(_ book: SourceBook) -> String { sourceFingerprint + ":" + book.id }
    private func restoreSourceStates() {
        for book in books {
            if locallyAvailable.contains(book.id) { sourceStates[book.id] = .available(offers: [], warning: nil) }
            else if sourceStates[book.id] == nil, let cached = sourceCache[cacheKey(book)] { sourceStates[book.id] = cached }
        }
    }
    func checkNextSourceBatch() {
        guard enabled, onlyWithSources, !sourceChecksRunning, let checker = sourceChecker else { return }
        let selected = Array(books.filter { sourceStates[$0.id] == nil || sourceStates[$0.id] == .unchecked }.prefix(10))
        guard !selected.isEmpty else { return }
        let token = UUID(); sourceGeneration = token; sourceChecksRunning = true
        let fingerprint = sourceFingerprint, timeout = sourceCheckTimeout
        for book in selected { sourceStates[book.id] = .checking }
        sourceChecksTask = Task { [weak self] in
            await withTaskGroup(of: (SourceBook, GoodreadsListeningSourceState).self) { group in
                var next = 0
                func addNext() {
                    guard next < selected.count else { return }
                    let book = selected[next]; next += 1
                    group.addTask {
                        do {
                            let result = try await SourceOperationDeadline.run(seconds: timeout) { try await checker.check(book) }
                            try Task.checkCancellation()
                            if result.offers.isEmpty {
                                return (book, result.warning.map { .failed($0) } ?? .noMatch)
                            }
                            return (book, .available(offers: result.offers, warning: result.warning))
                        } catch is CancellationError { return (book, .unchecked) }
                        catch { return (book, .failed(error.localizedDescription)) }
                    }
                }
                for _ in 0..<min(2, selected.count) { addNext() }
                for await (book, state) in group {
                    guard let self, self.sourceGeneration == token, self.sourceFingerprint == fingerprint,
                          self.onlyWithSources, self.enabled, !Task.isCancelled else { group.cancelAll(); return }
                    self.sourceStates[book.id] = state
                    switch state {
                    case .available, .noMatch:
                        if self.sourceCache.count >= 500 { self.sourceCache.removeAll() }
                        self.sourceCache[self.cacheKey(book)] = state
                    case .unchecked, .checking, .failed: break
                    }
                    addNext()
                }
            }
            guard let self, sourceGeneration == token else { return }
            sourceChecksRunning = false; sourceChecksTask = nil
            sourceTerminalEvent = GoodreadsTerminalEvent(id: token, summary: "Source checks finished. \(sourceCheckedCount) of \(sourceEligibleCount) books checked. " + (sourceCheckError == nil ? "" : "Some sources couldn’t be checked."))
        }
    }
    deinit { sourceChecksTask?.cancel() }

}
