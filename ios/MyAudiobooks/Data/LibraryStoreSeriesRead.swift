import Foundation

extension LibraryStore {
    /// Only completion flags change on existing works. Missing works are metadata-only records.
    func markSeriesBooksRead(_ selected: [SourceBook]) throws {
        guard selected.allSatisfy({ !$0.sourceID.isEmpty && !$0.bookID.isEmpty && !$0.title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }) else {
            throw BackupError.invalid("Selected books need a source, book ID and title.")
        }
        var known = Dictionary(grouping: books, by: { $0.sourceSeed.workKey })
        for source in selected {
            let existing = (known[source.workKey] ?? []).filter {
                let saved = $0.sourceSeed
                let savedSeries = LibraryPresentation.seriesKey(saved), selectedSeries = LibraryPresentation.seriesKey(source)
                return (savedSeries.isEmpty || selectedSeries.isEmpty || savedSeries == selectedSeries)
                    && source.matchesDetailOffer(saved)
            }
            if !existing.isEmpty {
                for book in existing { try protectRatingRecord(book, completion: true); book.finished = true }
            } else {
                let book = LibraryBook(title: source.title, author: source.author)
                book.sourceID = source.sourceID; book.sourceBookID = source.bookID
                book.summary = source.summary; book.coverURL = source.coverURL; book.series = source.series
                // These facts belong to this exact source recording, never to a different edition.
                book.narrator = source.narrator; book.releaseDate = source.releaseDate
                book.recordingDurationSeconds = source.durationSeconds; book.recordingSizeBytes = source.sizeBytes
                book.sourceMarketplace = source.recordingMarketplace
                book.finished = true
                context.insert(book); known[source.workKey, default: []].append(book)
            }
        }
        do { try context.save() } catch { context.rollback(); throw error }
        try reload(); didPersistState()
    }
}
