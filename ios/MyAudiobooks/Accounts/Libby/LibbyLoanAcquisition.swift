import CryptoKit
import Foundation
import SwiftData

/// Captured before a title check. A delayed response must not re-create a removed book,
/// switch the selected recording, or replace audio that arrived while consent was open.
@MainActor struct LibbyLoanDestination {
    private let epoch: UUID
    private let targetID: String?
    private let object: PersistentIdentifier?
    private let sourceID: String?
    private let recordingID: String?
    private let market: String?
    private let title: String?
    private let author: String?
    private let directory: String?
    private let tracks: Data?

    init(store: LibraryStore, targetBookID: String?, reference: LibbyTitleReference? = nil, loan: LibbyLoan? = nil) {
        epoch = store.removalGeneration
        let target: LibraryBook?
        if let targetBookID {
            target = store.books.first { $0.id == targetBookID }
        } else if let loan, let exact = store.books.first(where: { $0.sourceID == "libby" && $0.sourceBookID == loan.id }) {
            target = exact
        } else if let reference {
            target = store.books.first { $0.sourceID == "no.deichman.libby" && $0.sourceBookID == reference.id }
        } else { target = nil }
        targetID = targetBookID ?? target?.id
        object = target?.persistentModelID
        sourceID = target?.sourceID
        recordingID = target?.sourceBookID
        market = target?.sourceMarketplace
        title = target?.title
        author = target?.author
        directory = target?.audioDirectory
        tracks = target?.tracksData
    }

    func isCurrent(in store: LibraryStore) -> Bool {
        guard store.removalGeneration == epoch else { return false }
        guard let targetID else { return true }
        guard let book = store.books.first(where: { $0.id == targetID }) else { return false }
        return book.persistentModelID == object && book.sourceID == sourceID && book.sourceBookID == recordingID &&
            book.sourceMarketplace == market && book.title == title && book.author == author &&
            book.audioDirectory == directory && book.tracksData == tracks
    }

    func canReceiveNewAudio(in store: LibraryStore, option: LibbyLendingOption? = nil) -> Bool {
        guard isCurrent(in: store) else { return false }
        if let option {
            let loanID = option.cardID + ":" + option.reference.titleID
            if sourceID == "libby", recordingID != loanID { return false }
            if sourceID == "no.deichman.libby", recordingID != option.reference.id { return false }
            if targetID == nil, let existing = store.books.first(where: { $0.sourceID == "libby" && $0.sourceBookID == loanID }) {
                return existing.canReceiveNewAudio
            }
        }
        guard let targetID else { return true }
        return store.books.first { $0.id == targetID }?.canReceiveNewAudio == true
    }

    func enqueue(loan: LibbyLoan, store: LibraryStore, account: LibbyAccountService,
                 downloads: LibbyDownloadCoordinator?) throws {
        guard isCurrent(in: store), let downloads else { throw LibbyError.staleOperation }
        _ = try account.authorizedIdentity(for: loan, generation: account.accountGeneration)
        if let job = downloads.jobs.first(where: {
            $0.loanID == loan.id && $0.state != .cancelled && $0.state != .ready && downloads.matchingLoan(for: $0) == loan
        }) {
            guard targetID == nil || job.bookID == targetID else { throw LibbyError.staleOperation }
            if job.canRetry { downloads.resume(id: job.id, loan: loan) }
            return
        }
        let target: LibraryBook
        if let targetID {
            guard let selected = store.books.first(where: { $0.id == targetID }),
                  LibbyLoanAcquisition.accepts(book: selected, loan: loan) else { throw LibbyError.staleOperation }
            guard selected.canReceiveNewAudio else { throw LibbyTransferError.changedAudio }
            try store.saveExistingRecording(selected)
            target = selected
        } else {
            let exact = store.books.first { $0.sourceID == "libby" && $0.sourceBookID == loan.id }
            if let exact {
                guard LibbyLoanAcquisition.accepts(book: exact, loan: loan) else { throw LibbyError.staleOperation }
                guard exact.canReceiveNewAudio else { throw LibbyTransferError.changedAudio }
            }
            target = try store.saveCatalogBook(sourceID: "libby", sourceBookID: loan.id, title: loan.title,
                author: loan.author, summary: "", coverURL: loan.coverURL?.absoluteString, series: nil,
                narrator: nil, releaseDate: nil, durationSeconds: 0, sizeBytes: 0, marketplace: loan.libraryKey)
        }
        try downloads.start(loan: loan, bookID: target.id)
    }
}

@MainActor enum LibbyLoanAcquisition {
    /// Matching a work permits an explicitly chosen destination. It does not prove that its audio is this loan.
    static func accepts(book: LibraryBook, loan: LibbyLoan) -> Bool {
        if book.sourceID == "libby" {
            guard book.sourceBookID == loan.id else { return false }
            if let key = book.sourceMarketplace { return key == loan.libraryKey || loan.libraryKeys.contains(key) }
            return true
        }
        if book.sourceID == "no.deichman.libby" {
            guard let reference = LibbyTitleReference(SourceBook(libraryBook: book), allowLegacy: true) else { return false }
            return loan.matches(reference)
        }
        if book.sourceID == nil {
            return LibbyDownloadLoan.normalizedTitle(book.title) == LibbyDownloadLoan.normalizedTitle(loan.title)
        }
        let recording = SourceBook(sourceID: "libby", bookID: loan.id, title: loan.title, author: loan.author,
            summary: "", coverURL: loan.coverURL?.absoluteString, series: nil, narrator: nil, releaseDate: nil,
            durationSeconds: 0, sizeBytes: 0, price: nil, availability: nil, tags: [])
        return SourceBook(libraryBook: book).matchesDetailOffer(recording)
    }

    static func offlineBook(for loan: LibbyLoan, in store: LibraryStore) -> LibraryBook? {
        store.books.first { book in
            let fields = book.portableFields
            if let uri = fields["acquisitionUri"]?.string {
                guard uri == "libby:" + loan.id else { return false }
                if let receipt = fields["acquisitionId"]?.string, receipt.hasPrefix("libby-v1:") {
                    var keys = loan.libraryKeys
                    keys.insert(loan.libraryKey ?? "")
                    guard keys.contains(where: { receipt == receiptID(loan, book: book, key: $0) }) else { return false }
                } else if !accepts(book: book, loan: loan) { return false }
            } else {
                // iOS v1 saved the exact card:title pair as the recording ID, with no queue dependency.
                guard fields["sourceId"]?.string == "libby", accepts(book: book, loan: loan),
                      store.acquisitionSourceID(for: book.id).map({ ["libby", "no.deichman.libby"].contains($0) }) != false else { return false }
            }
            return store.hasAudio(book)
        }
    }

    static func receiptID(_ loan: LibbyLoan, book: LibraryBook, key: String) -> String {
        let fields = [book.id, book.audioDirectory ?? book.id, loan.id, key, loan.websiteID ?? "", loan.reserveID ?? ""]
        let digest = SHA256.hash(data: Data(fields.joined(separator: "\u{0}").utf8))
        return "libby-v1:" + digest.map { String(format: "%02x", $0) }.joined()
    }
}

extension LibraryStore {
    /// Called only after a verified attachment. These local acquisition fields are stripped from portable backups.
    func recordLibbyAudio(loan: LibbyLoan, bookID: String) throws {
        guard let book = books.first(where: { $0.id == bookID }), hasAudio(book),
              LibbyLoanAcquisition.accepts(book: book, loan: loan) else { throw LibbyError.staleOperation }
        var fields = book.portableFields
        fields["acquisitionUri"] = .string("libby:" + loan.id)
        fields["acquisitionKind"] = .string("libby")
        fields["acquisitionId"] = .string(LibbyLoanAcquisition.receiptID(loan, book: book, key: loan.libraryKey ?? ""))
        book.portableFields = fields
        do { try context.save(); didPersistState() }
        catch { context.rollback(); throw error }
    }
}
