import Foundation
import SwiftData

extension LibroProvider {
    /// Reuse a specific saved record or an exact Libro.fm recording. A work-level
    /// title match can select a destination, never an account entitlement.
    private func target(for book: SourceBook, requested: String?, store: LibraryStore) throws -> LibraryBook? {
        let target: LibraryBook?
        if let requested {
            guard let selected = store.books.first(where: { $0.id == requested }) else { throw LibroError.unavailableTarget }
            target = selected
        } else if let exact = store.books.first(where: { $0.sourceID == id && $0.sourceBookID == book.bookID }) {
            target = exact
        } else {
            let matches = store.books.lazy.filter {
                $0.sourceID != self.id && $0.canReceiveNewAudio && $0.matchesRedownload(book) && $0.sourceSeed.matchesDetailOffer(book)
            }.prefix(2)
            target = matches.count == 1 ? matches.first : nil
        }
        guard let target else { return nil }
        guard target.sourceID != id || target.sourceBookID == book.bookID,
              target.sourceSeed.matchesDetailOffer(book), target.matchesRedownload(book) else { throw LibroError.recording }
        guard target.canReceiveNewAudio else { throw LibroError.existingAudio }
        return target
    }

    @discardableResult
    func enqueue(_ book: SourceBook, targetBookID: String?) async throws -> String {
        try LibroRecording.requireIdentity(book)
        guard let store = libraryStore, let downloads else { throw LibroError.unavailableTarget }
        let epoch = store.removalGeneration
        let accountRevision = revision
        let selected = try target(for: book, requested: targetBookID, store: store)
        let selectedID = selected?.id, recordID = selected?.persistentModelID
        let recordingID = selected?.sourceSeed.recordingID
        let (owned, plan) = try await freshPlan(for: book)
        try Task.checkCancellation()
        guard revision == accountRevision else { throw LibroError.changed }
        guard libraryStore === store, self.downloads === downloads, store.removalGeneration == epoch else {
            throw LibroError.unavailableTarget
        }
        let saved: LibraryBook
        if let current = try target(for: owned, requested: selectedID, store: store) {
            guard recordID == nil || (recordID == current.persistentModelID && recordingID == current.sourceSeed.recordingID)
            else { throw LibroError.unavailableTarget }
            saved = current
        } else {
            guard selectedID == nil else { throw LibroError.unavailableTarget }
            saved = try store.saveCatalogBook(sourceID: id, sourceBookID: owned.bookID, title: owned.title,
                author: owned.author, summary: owned.summary, coverURL: owned.coverURL, series: owned.series,
                narrator: owned.narrator, releaseDate: owned.releaseDate, durationSeconds: owned.durationSeconds,
                sizeBytes: owned.sizeBytes)
            try store.setSourceFacts(bookID: saved.id, from: owned)
        }
        // Only the freshly parsed library row is durable. Never persist the caller's
        // URLs or the expiring delivery URL as metadata for the saved destination.
        return try downloads.enqueue(bookID: saved.id, title: saved.title, files: plan.files,
            allowedHosts: plan.allowedHosts, acquisitionBook: owned, redirectPolicy: .libroFM)
    }

    func refreshDownload(_ job: DownloadJob) async throws -> DownloadPlan? {
        guard job.sourceID == id else { return nil }
        do {
            guard let book = job.acquisitionBook, book.sourceID == id, book.bookID == job.sourceBookID,
                  book.audioURL == nil, job.descriptors.count == 1,
                  job.descriptors.first?.filename == book.bookID + ".m4b", let store = libraryStore else {
                throw LibroError.recording
            }
            try LibroRecording.requireIdentity(book)
            let epoch = store.removalGeneration
            let accountRevision = revision
            guard let selected = try target(for: book, requested: job.bookID, store: store),
                  selected.persistentModelID == job.libraryRecordID,
                  job.targetRecordingIdentity.map({ $0 == selected.sourceSeed.recordingID }) ?? true else {
                throw LibroError.unavailableTarget
            }
            let targetIdentity = selected.sourceSeed.recordingID
            let (owned, plan) = try await freshPlan(for: book)
            try Task.checkCancellation()
            guard revision == accountRevision else { throw LibroError.changed }
            guard libraryStore === store, store.removalGeneration == epoch,
                  let current = try target(for: owned, requested: job.bookID, store: store),
                  current.persistentModelID == job.libraryRecordID, current.sourceSeed.recordingID == targetIdentity else {
                throw LibroError.unavailableTarget
            }
            return plan
        } catch let failure as LibroError {
            throw DownloadFailure.invalid(failure.localizedDescription)
        }
    }
}
