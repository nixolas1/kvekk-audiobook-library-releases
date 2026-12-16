import Foundation
import SharedCore

/// A lookup for suggestions and membership badges only. Never changes recording or library identity.
struct DiscoveryOwnership: Sendable {
    private struct Recording: Hashable, Sendable {
        let provider: String
        let id: String

        init(_ book: SourceBook) {
            provider = book.isAudibleRecording ? "audible" :
                (book.sourceID.hasSuffix(".owned") ? String(book.sourceID.dropLast(6)) : book.sourceID)
            id = book.bookID
        }
    }

    private let recordings: Set<Recording>
    private let byAuthor: [String: [SourceBook]]

    init(_ books: [SourceBook]) {
        recordings = Set(books.filter { !$0.bookID.isEmpty }.map(Recording.init))
        var index: [String: [SourceBook]] = [:]
        for book in books {
            let names = Self.authors(book)
            let normalized = Self.comparisonBook(book, names: names)
            for name in names { index[name, default: []].append(normalized) }
        }
        byAuthor = index
    }

    private static func authors(_ book: SourceBook) -> [String] {
        LibraryPresentation.authors(book.author).filter { !$0.isEmpty && $0 != "unknown author" }
    }

    private static func comparisonBook(_ book: SourceBook, names: [String]) -> SourceBook {
        // Strip contributor roles on both sides before invoking shared-core detail matching.
        SourceBook(sourceID: book.sourceID, bookID: book.bookID, title: book.title,
                   author: names.joined(separator: ", "), summary: "", coverURL: nil, series: book.series,
                   narrator: nil, releaseDate: nil, durationSeconds: 0, sizeBytes: 0, price: nil,
                   availability: nil, tags: [])
    }

    func contains(_ book: SourceBook) -> Bool {
        if !book.bookID.isEmpty, recordings.contains(Recording(book)) { return true }
        guard !byAuthor.isEmpty else { return false }
        let names = Self.authors(book)
        guard names.contains(where: { byAuthor[$0] != nil }) else { return false }
        let candidate = Self.comparisonBook(book, names: names)
        let position = SearchRanking.shared.seriesPosition(series: book.series)?.doubleValue
        var checked = Set<String>()
        for name in names {
            for saved in byAuthor[name] ?? [] where checked.insert(saved.id).inserted {
                if let position, let other = SearchRanking.shared.seriesPosition(series: saved.series)?.doubleValue,
                   position != other { continue }
                if saved.matchesDetailOffer(candidate) { return true }
            }
        }
        return false
    }

    func excludesRecommendation(_ book: SourceBook) -> Bool {
        NativeSourceProviders.isHidden(book.sourceID) || book.sourceID == "audible.owned" || contains(book)
    }
}

/// Device-local dismissals never participate in taste scoring or finished-book provenance.
struct RecommendationArchive: RawRepresentable, Equatable, Sendable {
    static let storageKey = "discovery.recommendationArchive.v1"
    private(set) var keys: Set<String> = []

    init() {}
    init?(rawValue: String) {
        guard let keys = try? JSONDecoder().decode(Set<String>.self, from: Data(rawValue.utf8)) else { return nil }
        self.keys = keys
    }
    var rawValue: String {
        (try? String(decoding: JSONEncoder().encode(keys.sorted()), as: UTF8.self)) ?? "[]"
    }
    mutating func archive(_ book: SourceBook) { keys.insert(book.workKey) }
    mutating func restore(_ book: SourceBook) { keys.remove(book.workKey) }
}

extension LibraryStore {
    func dislikeRecommendation(_ book: SourceBook) throws {
        try setFeedback(workKey: book.workKey, bookJSON: book.portableFeedbackJSON(), verdict: "not-for-me")
    }
}
