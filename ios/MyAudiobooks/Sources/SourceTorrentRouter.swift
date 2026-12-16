import Foundation

struct SourceTorrentRequest: Identifiable, Hashable {
    let id = UUID()
    let acquisition: TorrentAcquisition
    let book: SourceBook
    let targetBookID: String?
    let allowLocalTorrentFixture: Bool
    let validate: @MainActor () throws -> Void

    static func == (lhs: Self, rhs: Self) -> Bool { lhs.id == rhs.id }
    func hash(into hasher: inout Hasher) { hasher.combine(id) }
}

extension SourceBook {
    /// A transfer needs the recording identity, never a separate media URL,
    /// sample, provider session or cover locator from search.
    var torrentRecording: SourceBook {
        SourceBook(sourceID: sourceID, bookID: bookID, title: title, author: author, summary: "",
            coverURL: nil, series: series, narrator: narrator, releaseDate: releaseDate,
            durationSeconds: durationSeconds, sizeBytes: sizeBytes, price: nil, availability: nil,
            tags: tags, sourceMarketplace: recordingMarketplace, language: language,
            uploadDate: uploadDate, seeders: seeders, isbn: isbn)
    }
}

extension LibraryBook {
    func matchesTorrentOffer(_ offer: SourceBook) -> Bool {
        let seed = sourceSeed
        if seed.sourceID == offer.sourceID || (seed.isAudibleRecording && offer.isAudibleRecording) {
            guard seed.recordingID == offer.recordingID else { return false }
        }
        return seed.matchesDetailOffer(offer) && matchesRedownload(offer)
    }
}

enum SourceTorrentRoute: Equatable {
    case chooseProvider, native(String), torBox(String), downloads
}

@MainActor enum SourceTorrentRouter {
    static func start(_ request: SourceTorrentRequest, library: LibraryStore, downloads: DownloadStore,
                      torrents: NativeTorrentStore, cloud: TorBoxTransferStore, account: TorBoxAccountService) async throws -> SourceTorrentRoute {
        try Task.checkCancellation()
        try request.validate()
        let book = request.book
        let (hash, magnet) = try SourceTorrentAcquisitionAdapter.normalizedMagnet(acquisition: request.acquisition,
            book: book, allowLocalTorrentFixture: request.allowLocalTorrentFixture)
        let targetID = request.targetBookID ?? library.books.first(where: { $0.sourceSeed.recordingID == book.recordingID })?.id
        if let targetID, !library.books.contains(where: { $0.id == targetID }) { throw LibraryError.missingBook }

        // Check all ledgers before offering a choice or creating a library entry.
        // A preference change must never move an existing transfer to another provider.
        if let existing = try torrents.reusableJob(infoHash: hash, targetBookID: targetID, acquisitionBook: book) {
            return .native(existing.id)
        }
        if let job = downloads.jobs.first(where: {
            $0.state != .cancelled && $0.torBoxAcquisition?.remote.infoHash == hash && $0.isVisible(in: library)
        }) {
            guard let saved = library.books.first(where: { $0.id == job.bookID && $0.persistentModelID == job.libraryRecordID }),
                  targetID == nil || job.bookID == targetID, job.acquisitionBook?.recordingID == book.recordingID,
                  job.targetRecordingIdentity == saved.sourceSeed.recordingID, saved.matchesTorrentOffer(book) else {
                throw NativeTorrentError.conflictingDestination
            }
            return .downloads
        }
        if let existing = try cloud.reusableDraft(infoHash: hash, targetBookID: targetID, acquisitionBook: book) {
            return .torBox(existing.id)
        }
        var choice = account.torrentProvider
        #if DEBUG
        // Local-only QA trackers must never reach a cloud account.
        if request.allowLocalTorrentFixture && request.acquisition.trackers.contains(where: { $0.host == "127.0.0.1" }) {
            choice = .native
        }
        #endif
        guard let choice, choice == .native || account.isSignedIn else { return .chooseProvider }
        try downloads.networkPolicy.requireTransferAllowed()
        if choice == .native {
            let prior = Set(torrents.jobs.map(\.id))
            let id = try await SourceTorrentAcquisitionAdapter.start(acquisition: request.acquisition, book: book, store: library,
                torrents: torrents, targetBookID: request.targetBookID, allowLocalTorrentFixture: request.allowLocalTorrentFixture)
            do {
                try Task.checkCancellation()
                try request.validate()
                return .native(id)
            } catch {
                if !prior.contains(id), let job = torrents.jobs.first(where: { $0.id == id }),
                   job.acquisitionBook?.recordingID == book.recordingID, job.state != .ready, job.state != .cancelled {
                    torrents.cancel(id: id)
                }
                throw error
            }
        }
        guard let accountScope = account.accountScope else { throw TorBoxError.notSignedIn }
        let saved = try library.acquisitionTarget(for: book, targetBookID: request.targetBookID)
        let prior = Set(cloud.drafts.map(\.id))
        let id = try await cloud.start(bookID: saved.id, title: saved.title, magnet: magnet, acquisitionBook: book, waitForFiles: false)
        do {
            try Task.checkCancellation()
            try request.validate()
            guard accountScope == account.accountScope else { throw TorBoxError.staleAccount }
            return .torBox(id)
        } catch {
            if !prior.contains(id), let draft = cloud.drafts.first(where: { $0.id == id }),
               draft.acquisitionBook?.recordingID == book.recordingID, draft.state != .queued, draft.state != .cancelled {
                cloud.cancel(id: id)
            }
            throw error
        }
    }
}
