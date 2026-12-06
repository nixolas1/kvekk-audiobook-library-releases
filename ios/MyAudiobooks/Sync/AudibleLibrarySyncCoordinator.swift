import Foundation

/// Called only with a fully paginated, current-account snapshot. It never starts audio acquisition.
@MainActor struct AudibleLibrarySyncCoordinator {
    let store: LibraryStore
    @discardableResult
    func apply(_ snapshot: AudibleLibrarySnapshot) throws -> AudibleLibrarySyncResult {
        try Task.checkCancellation()
        return try store.mergeAudibleLibrary(snapshot.items.map {
            AudibleLibrarySyncEntry(asin: $0.id, title: $0.title, author: $0.author, summary: $0.summary,
                coverURL: $0.coverURL?.absoluteString, series: $0.series, narrator: $0.narrator, durationSeconds: $0.durationSeconds, releaseDate: $0.releaseDate)
        }, marketplace: snapshot.market.id)
    }
}
