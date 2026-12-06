import Foundation

// The mutation keeps the distinction between app-owned audio and library membership explicit.
enum BookMutation: String, Identifiable {
    case finished, unread, deleteAudio, removeLibrary
    var id: String { rawValue }
    var destructive: Bool { self == .deleteAudio || self == .removeLibrary }
    var label: String {
        switch self { case .finished: return "Mark finished"; case .unread: return "Mark unread"; case .deleteAudio: return "Delete downloaded audio"; case .removeLibrary: return "Remove from library" }
    }
}
struct BookBatchActionError: LocalizedError {
    let completed: Int
    let remaining: Int
    let reason: String
    var errorDescription: String? { "Completed \(completed) book\(completed == 1 ? "" : "s"); \(remaining) remaining. " + reason }
}
@MainActor enum BookActionCoordinator {
    static func seriesMembers(of book: LibraryBook, in books: [LibraryBook]) -> [LibraryBook] {
        let key = LibraryPresentation.seriesKey(book)
        guard !key.isEmpty else { return [book] }
        return books.filter { LibraryPresentation.seriesKey($0) == key }
    }
    @discardableResult
    static func perform(_ action: BookMutation, bookIDs: [String], library: LibraryStore, player: PlaybackService,
                        downloads: DownloadStore, torrents: NativeTorrentStore, cloud: TorBoxTransferStore) throws -> Int {
        var seen = Set<String>(); let ids = bookIDs.filter { seen.insert($0).inserted }
        // Invalidate every pending producer before any deletion can begin.
        if action.destructive {
            for id in ids {
                downloads.cancelForBook(id); torrents.cancelForBook(id)
                for draft in cloud.drafts where draft.bookID == id { cloud.cancel(id: draft.id) }
            }
            if let playing = player.currentBookID, ids.contains(playing) { player.checkpointProgress(); player.stop() }
        } else if action == .finished, let playing = player.currentBookID, ids.contains(playing) { player.pause() }
        var completed = 0
        for id in ids {
            do {
                guard let book = library.books.first(where: { $0.id == id }) else { throw LibraryError.missingBook }
                switch action {
                case .finished, .unread:
                    book.finished = action == .finished
                    do { try library.context.save() } catch { library.context.rollback(); throw error }
                case .deleteAudio: try library.remove(book, deleteAudio: true)
                case .removeLibrary: try library.remove(book, deleteAudio: false)
                }
                completed += 1
            } catch { throw BookBatchActionError(completed: completed, remaining: ids.count - completed, reason: error.localizedDescription) }
        }
        return completed
    }
}
