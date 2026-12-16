import Foundation

extension LibraryStore {
    /// Only completion flags change on existing works. Missing works are metadata-only records.
    func markSeriesBooksRead(_ selected: [SourceBook]) throws {
        _ = try markSeriesReadWithUndo(selected)
    }

    static func readStatusBook(_ source: SourceBook) -> LibraryBook {
        let book = LibraryBook(title: source.title, author: source.author)
        book.sourceID = source.sourceID
        book.sourceBookID = source.bookID
        book.summary = source.summary
        book.coverURL = source.coverURL
        book.series = source.series
        book.narrator = source.narrator
        book.releaseDate = source.releaseDate
        book.recordingDurationSeconds = source.durationSeconds
        book.recordingSizeBytes = source.sizeBytes
        book.sourceMarketplace = source.recordingMarketplace
        book.addedAt = LibraryBook.readStatusDate
        book.finished = true
        return book
    }
}
