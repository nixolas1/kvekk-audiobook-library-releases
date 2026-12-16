import Foundation
import SharedCore

struct RelatedBookProjectionRequest: Equatable, Sendable {
    let seed: SourceBook
    let candidates: [SourceBook]
    let hidden: Set<String>
}

/// Normalize each candidate once, then project both sections from the same ordered snapshot.
/// Never invoke this from a SwiftUI body: catalog rules cross into Kotlin and allocate regex state.
struct RelatedBookProjection: Sendable {
    let next: [SourceBook]
    let similar: [SourceBook]

    static func make(_ request: RelatedBookProjectionRequest,
                     workKey: (SourceBook) -> String = { $0.workKey }) throws -> Self {
        let seedKey = workKey(request.seed)
        let seedSeries = LibraryPresentation.seriesKey(request.seed)
        let seedAuthors = Set(LibraryPresentation.authors(request.seed.author)).subtracting(["unknown author"])
        let nextPosition = (SearchRanking.shared.seriesPosition(series: request.seed.series)?.doubleValue ?? 0) + 1
        var seen = Set<String>()
        var rows: [(book: SourceBook, key: String, isNext: Bool, related: Bool)] = []
        rows.reserveCapacity(request.candidates.count)
        for book in request.candidates where !NativeSourceProviders.isHidden(book.sourceID) {
            try Task.checkCancellation()
            let key = workKey(book)
            guard key != seedKey, !request.hidden.contains(key), seen.insert(key).inserted else { continue }
            let series = LibraryPresentation.seriesKey(book)
            let sameSeries = !seedSeries.isEmpty && series == seedSeries
            let isNext = request.seed.series != nil && sameSeries && SearchRanking.shared.seriesPosition(series: book.series)?.doubleValue == nextPosition
            let related = sameSeries || !seedAuthors.isDisjoint(with: LibraryPresentation.authors(book.author))
            rows.append((book, key, isNext, related))
        }
        let nextRows = rows.filter { $0.isNext }
        let chosenNext = nextRows.count == 1 ? nextRows : []
        let nextKeys = Set(chosenNext.map { $0.key })
        return Self(next: chosenNext.map { $0.book }, similar: Array(rows.lazy.filter { $0.related && !nextKeys.contains($0.key) }.prefix(8).map { $0.book }))
    }
}
