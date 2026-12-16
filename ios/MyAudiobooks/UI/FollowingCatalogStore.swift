import Foundation
import Observation

struct FollowingPartialResult: Error, Sendable { let books: [SourceBook]; let warning: String }

struct FollowingAuthorShelf: Identifiable, Sendable {
    let name: String
    let books: [SourceBook]
    let id: String
    let newest: String

    init(name: String, books: [SourceBook], metadataOnly: Set<String> = [], today: String = ReleaseDay.today().text) {
        self.name = name
        self.books = books
        id = LibraryProjection.normalize(name)
        newest = books.compactMap { FollowingShelfProjection.recordingDay($0, metadataOnly: metadataOnly) }
            .filter { $0 <= today }.max() ?? ""
    }
}

@MainActor @Observable final class FollowingCatalogStore {
    private(set) var shelves: [FollowingAuthorShelf] = []
    private(set) var loading = false
    private(set) var errors: [String] = []
    private(set) var failed = Set<String>()
    private(set) var checking = Set<String>()
    private(set) var queried = Set<String>()
    private(set) var checked = 0
    private(set) var total = 0
    private(set) var hasMore = false
    private var generation = UUID()
    @ObservationIgnored private var task: Task<Void, Never>?
    private let defaults: UserDefaults
    private var limit = 12
    private var currentScope = ""

    init(defaults: UserDefaults) { self.defaults = defaults }
    func cancel() { generation = UUID(); task?.cancel(); task = nil; loading = false; checking = [] }
    func extend() { limit += 12 }

    func refresh(authors: [String], scope: String, metadataOnly: Set<String> = [], force: Bool = false,
                 retryAuthor: String? = nil, fetch: @escaping @MainActor (String) async throws -> [SourceBook]) {
        cancel()
        let token = generation
        let cacheKey = "following.catalog.v1." + Data(scope.utf8).base64EncodedString()
        let cacheData = defaults.data(forKey: cacheKey), datesData = defaults.data(forKey: cacheKey + ".dates")
        let limit = self.limit
        if scope != currentScope {
            currentScope = scope
            shelves = []; failed = []; errors = []; queried = []
        }
        if retryAuthor == nil { failed = []; errors = [] }
        else if let retryAuthor {
            failed.remove(retryAuthor)
            errors.removeAll { $0.hasPrefix(retryAuthor + ": ") }
        }
        loading = true
        checked = 0
        total = min(limit, authors.count)
        task = Task { [weak self] in
            guard let self else { return }
            let prepared = await Task.detached(priority: .userInitiated) {
                var seen = Set<String>()
                let names = authors.filter { name in
                    let key = LibraryProjection.normalize(name)
                    return !key.isEmpty && seen.insert(key).inserted
                }
                let cached = cacheData.flatMap { try? JSONDecoder().decode([String: [SourceBook]].self, from: $0) } ?? [:]
                let dates = datesData.flatMap { try? JSONDecoder().decode([String: Date].self, from: $0) } ?? [:]
                let shelves = names.map { name in
                    let books = FollowingShelfProjection.books(author: name, candidates: cached[name] ?? [], metadataOnly: metadataOnly)
                    return FollowingAuthorShelf(name: name, books: books, metadataOnly: metadataOnly)
                }
                return (names, cached, dates, shelves)
            }.value
            guard !Task.isCancelled, generation == token else { return }
            let names = prepared.0
            var resultCache = prepared.1, checkedDates = prepared.2
            shelves = prepared.3
            let selected = Array(names.prefix(limit))
            let requests = selected.filter { name in
                if let retryAuthor { return name == retryAuthor }
                return force || resultCache[name] == nil || (checkedDates[name].map { Date().timeIntervalSince($0) >= 12 * 3600 } ?? true)
            }
            total = selected.count; checked = selected.count - requests.count
            hasMore = names.count > limit
            checking = Set(requests)
            queried = Set(selected).subtracting(checking)
            guard !requests.isEmpty else { loading = false; return }
            await withTaskGroup(of: (String, [SourceBook]?, String?).self) { group in
                var next = 0
                @MainActor func add() {
                    guard next < requests.count else { return }
                    let name = requests[next]; next += 1
                    group.addTask {
                        do { return (name, try await fetch(name), nil) }
                        catch let partial as FollowingPartialResult { return (name, partial.books, partial.warning) }
                        catch is CancellationError { return (name, nil, nil) }
                        catch { return (name, nil, error.localizedDescription) }
                    }
                }
                for _ in 0..<min(2, requests.count) { add() }
                for await (name, books, error) in group {
                    guard !Task.isCancelled, self.generation == token else { group.cancelAll(); return }
                    if let books {
                        let previous = error == nil ? [] : (resultCache[name] ?? [])
                        let shelf = await Task.detached(priority: .userInitiated) {
                            var seen = Set<String>()
                            let merged = (books + previous).filter { seen.insert($0.id).inserted }
                            let matched = FollowingShelfProjection.books(author: name, candidates: merged, metadataOnly: metadataOnly)
                            return FollowingAuthorShelf(name: name, books: matched, metadataOnly: metadataOnly)
                        }.value
                        guard !Task.isCancelled, self.generation == token else { group.cancelAll(); return }
                        resultCache[name] = shelf.books
                        if let index = self.shelves.firstIndex(where: { $0.name == name }) { self.shelves[index] = shelf }
                    }
                    self.checked += 1; self.checking.remove(name); self.queried.insert(name)
                    if let error {
                        self.failed.insert(name)
                        self.errors.append(name + ": " + error)
                        checkedDates[name] = nil
                    } else if books != nil { checkedDates[name] = Date() }
                    add()
                }
            }
            guard generation == token, !Task.isCancelled else { return }
            // Persist metadata without acquisition URLs, credentials or account authority.
            let snapshot = resultCache
            let encoded = await Task.detached(priority: .utility) {
                let clean = snapshot.mapValues { books in books.compactMap { book -> SourceBook? in
                    guard let json = try? book.portableFeedbackJSON() else { return nil }
                    return SourceBook.decodePortableCatalogJSON(json)
                } }
                return try? JSONEncoder().encode(clean)
            }.value
            guard generation == token, !Task.isCancelled else { return }
            if let encoded, encoded.count <= 8 * 1024 * 1024 {
                defaults.set(encoded, forKey: cacheKey)
                if let dates = try? JSONEncoder().encode(checkedDates) { defaults.set(dates, forKey: cacheKey + ".dates") }
            }
            loading = false
        }
    }
}

enum FollowingShelfProjection {
    static func recordingDay(_ book: SourceBook, metadataOnly: Set<String>) -> String? {
        guard !metadataOnly.contains(book.sourceID), let raw = book.releaseDate else { return nil }
        let value = String(raw.prefix(10))
        guard raw.count == 10 || (raw.dropFirst(10).first == "T" && ISO8601DateFormatter().date(from: raw) != nil) else { return nil }
        return ReleaseDay.parse(value)?.text
    }

    static func books(author: String, candidates: [SourceBook], metadataOnly: Set<String>, today: String = ReleaseDay.today().text) -> [SourceBook] {
        let name = LibraryProjection.normalize(author)
        guard !name.isEmpty else { return [] }
        let matched = candidates.filter { !NativeSourceProviders.isHidden($0.sourceID) && LibraryPresentation.authors($0.author).contains(name) }
        let entries = matched.map { book -> (book: SourceBook, group: Int, date: String, key: String) in
            guard let day = recordingDay(book, metadataOnly: metadataOnly) else { return (book, 2, "", book.workKey) }
            return (book, day > today ? 1 : 0, day, book.workKey)
        }
        let sorted = entries.sorted { lhs, rhs in
            if lhs.group != rhs.group { return lhs.group < rhs.group }
            if lhs.date != rhs.date { return lhs.group == 0 ? lhs.date > rhs.date : lhs.date < rhs.date }
            if lhs.book.title != rhs.book.title { return lhs.book.title < rhs.book.title }
            return lhs.book.id < rhs.book.id
        }
        var seen = Set<String>()
        return sorted.filter { seen.insert($0.key).inserted }.map(\.book)
    }
}
