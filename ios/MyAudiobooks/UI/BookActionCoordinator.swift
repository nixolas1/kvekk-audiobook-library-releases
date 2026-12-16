import Foundation

// The mutation keeps the distinction between app-owned audio and library membership explicit.
enum BookMutation: String, Identifiable {
    case finished, unread, deleteAudio, removeLibrary
    var id: String { rawValue }
    var destructive: Bool { self == .deleteAudio || self == .removeLibrary }
    var label: String {
        switch self { case .finished: return "Mark finished"; case .unread: return "Mark as not finished"; case .deleteAudio: return "Delete downloaded audio"; case .removeLibrary: return "Remove from library" }
    }
}
struct BookBatchActionError: LocalizedError {
    let completed: Int
    let remaining: Int
    let reason: String
    var errorDescription: String? { "Completed \(completed) book\(completed == 1 ? "" : "s"); \(remaining) remaining. " + reason }
}
/// A confirmation sheet can outlive a sync or restore. Validate the exact reviewed
/// rows and their companion relationships before stopping playback or transfers.
@MainActor struct BookActionReview {
    let action: BookMutation
    let ids: [String]
    private let reviewed: [String: LibraryBook]
    private let aliases: [String: String]

    init(_ action: BookMutation, books: [LibraryBook], library: LibraryStore) throws {
        let live = Set(library.books.map { ObjectIdentifier($0) })
        guard !books.isEmpty, books.allSatisfy({ live.contains(ObjectIdentifier($0)) }) else {
            throw LibraryError.missingBook
        }
        let selected = books.map(\.id)
        let associated: [String] = action == .deleteAudio ? [] : selected.compactMap { library.listAliases[$0] }
        let all = Set(selected + associated)
        var included = Set<String>()
        self.action = action
        ids = (action == .removeLibrary ? selected + associated : selected).filter { included.insert($0).inserted }
        reviewed = Dictionary(uniqueKeysWithValues: library.books.filter { all.contains($0.id) }.map { ($0.id, $0) })
        aliases = library.listAliases.filter { all.contains($0.key) }
    }

    func validate(in library: LibraryStore) throws {
        let live = Dictionary(uniqueKeysWithValues: library.books.map { ($0.id, $0) })
        guard reviewed.allSatisfy({ id, book in live[id] === book && library.listAliases[id] == aliases[id] }) else {
            throw LibraryError.missingBook
        }
    }
}

@MainActor enum BookActionCoordinator {
    static func seriesMembers(of book: LibraryBook, in books: [LibraryBook]) -> [LibraryBook] {
        let key = LibraryPresentation.seriesKey(book)
        guard !key.isEmpty else { return [book] }
        return books.filter { LibraryPresentation.seriesKey($0) == key }
    }
    static func toggleFinished(_ book: LibraryBook, library: LibraryStore, player: PlaybackService,
                               progress: AudiobookshelfProgressOutbox?) throws {
        try library.requireCurrent(book)
        try setFinished(book, !library.libraryFinished(book), library: library, player: player, progress: progress)
    }
    static func setFinished(_ book: LibraryBook, _ finish: Bool, library: LibraryStore, player: PlaybackService,
                            progress: AudiobookshelfProgressOutbox?) throws {
        try library.requireCurrent(book)
        guard library.libraryFinished(book) != finish else { return }
        let affected = [book, library.libraryCompanions[book.id]].compactMap { $0 }.filter { $0.finished != finish }
        if finish, let current = player.currentBookID, current == book.id || current == library.listAliases[book.id] {
            player.pause()
        }
        try library.setLibraryFinished(book, finish)
        // Record only committed changes. A later member of a series can still fail.
        for row in affected {
            progress?.record(bookID: row.id, trackIndex: row.trackIndex, positionSeconds: row.positionSeconds,
                             confirmedSeconds: 0, finished: row.finished)
        }
    }

    @discardableResult
    static func perform(_ action: BookMutation, bookIDs: [String], library: LibraryStore, player: PlaybackService,
                        downloads: DownloadStore, torrents: NativeTorrentStore, cloud: TorBoxTransferStore,
                        catalog: SourceCatalog? = nil, progress: AudiobookshelfProgressOutbox? = nil) throws -> Int {
        var seen = Set<String>()
        // Removing the library item also removes its single retained alias. Deleting
        // audio is narrower and must leave all other records and transfers alone.
        let requested = action == .removeLibrary ? bookIDs + bookIDs.compactMap { library.listAliases[$0] } : bookIDs
        let ids = requested.filter { seen.insert($0).inserted }
        // Invalidate every pending producer before any deletion can begin.
        if action.destructive {
            for id in ids {
                (catalog?.provider("soulseek") as? SoulseekProvider)?.cancelForBook(id)
                downloads.cancelForBook(id); torrents.cancelForBook(id)
                for draft in cloud.drafts where draft.bookID == id { cloud.cancel(id: draft.id) }
            }
            if let playing = player.currentBookID, ids.contains(playing) { player.checkpointProgress(); player.stop() }
        }
        var completed = 0
        for id in ids {
            do {
                guard let book = library.books.first(where: { $0.id == id }) else { throw LibraryError.missingBook }
                switch action {
                case .finished, .unread:
                    try setFinished(book, action == .finished, library: library, player: player, progress: progress)
                case .deleteAudio: try library.remove(book, deleteAudio: true)
                case .removeLibrary: try library.remove(book, deleteAudio: false)
                }
                completed += 1
            } catch { throw BookBatchActionError(completed: completed, remaining: ids.count - completed, reason: error.localizedDescription) }
        }
        return completed
    }
}
