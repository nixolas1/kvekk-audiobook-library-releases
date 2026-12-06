import Foundation

enum GoodreadsCollectionKind: String, Sendable { case category, list }
struct GoodreadsCollectionLink: Identifiable, Sendable, Equatable {
    let id: String
    let title: String
    let url: URL
    let kind: GoodreadsCollectionKind
    let bookCount: Int?
}
struct GoodreadsCollectionPage: Sendable {
    let title: String
    let url: URL
    let books: [SourceBook]
    let collections: [GoodreadsCollectionLink]
    let nextURL: URL?
    let warning: String?
}
protocol GoodreadsCollectionsServing: Sendable {
    func searchCategory(_ query: String) async throws -> GoodreadsCollectionPage
    func load(_ url: URL) async throws -> GoodreadsCollectionPage
}

enum GoodreadsCollectionsError: LocalizedError {
    case invalidURL, invalidCategory, blocked, notFound, layout, tooLarge
    var errorDescription: String? {
        switch self {
        case .invalidURL: "Use a public Goodreads category or list URL."
        case .invalidCategory: "Search a list tag such as fantasy or space opera, or paste a Goodreads list URL."
        case .blocked: "Goodreads blocked this request or requires verification. Try again later or open Goodreads in Safari."
        case .notFound: "This Goodreads category or list was not found. Check its name or link."
        case .layout: "Goodreads returned an unrecognized collection page. Try again later or open Goodreads in Safari."
        case .tooLarge: "This Goodreads page is too large to load safely."
        }
    }
}

struct GoodreadsListeningSourcesResult: Sendable {
    let offers: [SourceBook]
    let warning: String?
}
protocol GoodreadsListeningSourcesChecking: Sendable {
    func check(_ book: SourceBook) async throws -> GoodreadsListeningSourcesResult
}
enum GoodreadsListeningSourceState: Sendable, Equatable {
    case unchecked, checking
    case available(offers: [SourceBook], warning: String?)
    case noMatch
    case failed(String)
    var isAvailable: Bool { if case .available = self { return true }; return false }
    var isChecked: Bool {
        switch self { case .available, .noMatch, .failed: true; case .unchecked, .checking: false }
    }
}
