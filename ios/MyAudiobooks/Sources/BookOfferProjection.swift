import Foundation

struct BookOfferSource: Identifiable, Equatable, Sendable {
    let id: String
    let name: String
    let metadataOnly: Bool
    let canDownload: Bool
    init(_ package: SourcePackage) { id = package.id; name = package.name; metadataOnly = package.metadataOnly; canDownload = package.canDownload }
}
struct BookOfferProjectionRequest: Equatable, Sendable {
    let seed: SourceBook
    let seeds: [SourceBook]
    let results: [SourceBook]
    let sources: [BookOfferSource]
    let errors: [String: String]
    let loading: Bool
    let completedSourceIDs: Set<String>
    let ownedAudibleIDs: Set<String>
    let marketplace: String?
    var sourceOrder: SourceOrder? = nil
}
struct BookOfferSourceStatus: Identifiable, Sendable {
    let source: BookOfferSource
    let matches: Int
    let results: [SourceBook]
    let error: String?
    let loading: Bool
    var id: String { source.id }
    var message: String {
        if let error { return "Could not check: " + error }
        if loading { return matches > 0 ? "Checking source; \(matches) matching result\(matches == 1 ? "" : "s") available…" : "Checking source…" }
        if matches > 0 { return source.metadataOnly ? "Book metadata only; no audiobook download" : "\(matches) matching recording\(matches == 1 ? "" : "s")" }
        if !results.isEmpty { return "Results found, but none matched this title and author." }
        return loading ? "Checking source…" : "No matching title found."
    }
}
struct BookOfferProjection: Sendable {
    var offers: [SourceBook] = []
    var statuses: [BookOfferSourceStatus] = []
    static func make(_ request: BookOfferProjectionRequest) throws -> Self {
        let activeSources = request.sources.filter { !NativeSourceProviders.isHidden($0.id) }
        let sources = Dictionary(activeSources.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        var seen = Set<String>(), matched: [SourceBook] = []
        for book in [request.seed] + request.seeds + request.results {
            try Task.checkCancellation()
            guard sources[book.sourceID] != nil, request.seed.matchesDetailOffer(book),
                  seen.insert(book.recordingID).inserted else { continue }
            matched.append(book)
        }
        func priority(_ book: SourceBook) -> Int {
            if ["audible", "audible.catalog", "audible.owned"].contains(book.sourceID) {
                return request.marketplace != nil && request.ownedAudibleIDs.contains(book.bookID) && book.recordingMarketplace == request.marketplace ? 0 : 2
            }
            if sources[book.sourceID]?.metadataOnly == true { return 4 }
            return sources[book.sourceID]?.canDownload == true ? 1 : 3
        }
        let byAccess = matched.enumerated().sorted { a, b in
            let ap = priority(a.element), bp = priority(b.element)
            return ap == bp ? a.offset < b.offset : ap < bp
        }.map(\.element)
        // Access ranks editions within each provider. The primary owned
        // recording is promoted separately by the detail screen.
        let ordered = request.sourceOrder?.sorted(byAccess, id: { $0.sourceID },
            metadata: { sources[$0.sourceID]?.metadataOnly == true }) ?? byAccess
        let grouped = Dictionary(grouping: request.results, by: \.sourceID)
        let matches = Dictionary(grouping: matched, by: \.sourceID)
        return Self(offers: ordered, statuses: activeSources.map { source in
            BookOfferSourceStatus(source: source, matches: matches[source.id]?.count ?? 0,
                                  results: grouped[source.id] ?? [], error: request.errors[source.id], loading: request.loading && !request.completedSourceIDs.contains(source.id))
        })
    }
}
