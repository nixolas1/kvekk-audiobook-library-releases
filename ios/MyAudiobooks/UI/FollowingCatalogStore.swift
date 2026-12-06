import Foundation
import Observation

struct FollowingPartialResult: Error, Sendable { let books: [SourceBook]; let warning: String }

struct FollowingAuthorShelf: Identifiable, Sendable {
    let name: String
    var books: [SourceBook]
    var metadataOnly = Set<String>()
    var id: String { LibraryProjection.normalize(name) }
    var newest: String { books.filter { !metadataOnly.contains($0.sourceID) }.compactMap(\.releaseDate).filter { $0 <= String(ISO8601DateFormatter().string(from: Date()).prefix(10)) }.max() ?? "" }
}
@MainActor @Observable final class FollowingCatalogStore {
    private(set) var shelves: [FollowingAuthorShelf] = []
    private(set) var loading = false
    private(set) var errors: [String] = []
    private(set) var checked = 0
    private(set) var total = 0
    private(set) var hasMore = false
    private var generation = UUID()
    @ObservationIgnored private var task: Task<Void, Never>?
    private let defaults: UserDefaults
    private var limit = 12
    init(defaults: UserDefaults) { self.defaults = defaults }
    func cancel() { generation = UUID(); task?.cancel(); task = nil; loading = false }
    func extend() { limit += 12 }
    func refresh(authors: [String], scope: String, metadataOnly: Set<String> = [], force: Bool = false,
                 fetch: @escaping @MainActor (String) async throws -> [SourceBook]) {
        cancel(); let token = generation
        let names = authors.reduce(into: [String]()) { result, name in if !result.contains(where: { LibraryProjection.normalize($0) == LibraryProjection.normalize(name) }) { result.append(name) } }
        let cacheKey = "following.catalog.v1." + Data(scope.utf8).base64EncodedString()
        let cached = defaults.data(forKey: cacheKey).flatMap { try? JSONDecoder().decode([String: [SourceBook]].self, from: $0) } ?? [:]
        shelves = names.map { FollowingAuthorShelf(name: $0, books: cached[$0] ?? [], metadataOnly: metadataOnly) }
        var checkedDates = defaults.data(forKey: cacheKey + ".dates").flatMap { try? JSONDecoder().decode([String: Date].self, from: $0) } ?? [:]
        let selected = Array(names.prefix(limit))
        let requests = selected.filter { name in
            force || cached[name] == nil || (checkedDates[name].map { Date().timeIntervalSince($0) >= 12 * 3600 } ?? true)
        }
        total = selected.count; checked = selected.count - requests.count
        hasMore = names.count > limit; errors = []; loading = !requests.isEmpty
        guard !requests.isEmpty else { return }
        task = Task { [weak self] in
            guard let self else { return }
            var resultCache = cached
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
                    guard !Task.isCancelled, generation == token else { group.cancelAll(); return }
                    checked += 1
                    if let books {
                        let matched = await Task.detached { FollowingShelfProjection.books(author: name, candidates: books, metadataOnly: metadataOnly) }.value
                        guard !Task.isCancelled, generation == token else { group.cancelAll(); return }
                        if !matched.isEmpty || resultCache[name] == nil { resultCache[name] = matched }
                        if let index = shelves.firstIndex(where: { $0.name == name }) { shelves[index].books = resultCache[name] ?? [] }
                    }
                    if let error { errors.append(name + ": " + error) }
                    else if books != nil { checkedDates[name] = Date() }
                    add()
                }
            }
            guard generation == token, !Task.isCancelled else { return }
            loading = false
            // Never cache acquisition locators or credentials from source offers.
            let clean: [String: [SourceBook]] = resultCache.mapValues { books in books.compactMap { book -> SourceBook? in
                guard let json = try? book.portableFeedbackJSON() else { return nil }
                return SourceBook.decodePortableCatalogJSON(json)
            } }
            if let data = try? JSONEncoder().encode(clean), data.count <= 8 * 1024 * 1024 { defaults.set(data, forKey: cacheKey); if let dates = try? JSONEncoder().encode(checkedDates) { defaults.set(dates, forKey: cacheKey + ".dates") } }
        }
    }
}

struct FollowingShelfProjection {
    static func books(author: String, candidates: [SourceBook], metadataOnly: Set<String>, today: String = String(ISO8601DateFormatter().string(from: Date()).prefix(10))) -> [SourceBook] {
        let name = LibraryProjection.normalize(author)
        let matched = candidates.filter { LibraryPresentation.authors($0.author).contains(name) }
        func rank(_ book: SourceBook) -> (Int, String) {
            guard !metadataOnly.contains(book.sourceID), let date = book.releaseDate, date.count >= 10 else { return (2, "") }
            let day = String(date.prefix(10))
            return (day > today ? 1 : 0, day)
        }
        func earlier(_ a: SourceBook, _ b: SourceBook) -> Bool {
            let lhs = rank(a), rhs = rank(b)
            if lhs.0 != rhs.0 { return lhs.0 < rhs.0 }
            if lhs.1 != rhs.1 { return lhs.0 == 0 ? lhs.1 > rhs.1 : lhs.1 < rhs.1 }
            if a.title != b.title { return a.title < b.title }
            return a.id < b.id
        }
        return Dictionary(grouping: matched, by: \.workKey).values.compactMap { $0.sorted(by: earlier).first }.sorted(by: earlier)
    }
}
