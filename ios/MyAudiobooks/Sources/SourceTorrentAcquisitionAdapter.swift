import Foundation

@MainActor enum SourceTorrentAcquisitionAdapter {
    static func start(acquisition: TorrentAcquisition, book: SourceBook, store: LibraryStore, torrents: NativeTorrentStore, targetBookID: String? = nil, allowLocalTorrentFixture: Bool = false) async throws -> String {
        let hash = try NativeTorrentMagnet.infoHash(acquisition.magnet.absoluteString)
        guard hash == acquisition.infoHash.lowercased(), !book.sourceID.isEmpty, !book.bookID.isEmpty,
              !book.title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
              book.durationSeconds.isFinite, book.durationSeconds >= 0, book.sizeBytes >= 0,
              acquisition.trackers.count <= 12 else { throw SourceError.invalid("The source returned an inconsistent torrent recording.") }
        var trackers: [String] = [], seen = Set<String>()
        for tracker in acquisition.trackers {
            var localFixture = false
            #if DEBUG
            localFixture = allowLocalTorrentFixture && tracker.scheme == "http" && tracker.host == "127.0.0.1" && tracker.path == "/announce" && tracker.query == nil
            #endif
            guard let scheme = tracker.scheme?.lowercased(), ["http", "https", "udp"].contains(scheme),
                  let host = tracker.host?.lowercased(), (SourceURLPolicy.validateHost(host) || localFixture), tracker.user == nil, tracker.password == nil,
                  tracker.fragment == nil, tracker.port.map({ (1...65535).contains($0) }) ?? true,
                  tracker.absoluteString.utf8.count <= 200,
                  !tracker.absoluteString.unicodeScalars.contains(where: CharacterSet.whitespacesAndNewlines.union(.controlCharacters).contains) else {
                throw SourceError.invalid("The source returned an unsafe torrent tracker.")
            }
            if seen.insert(tracker.absoluteString).inserted { trackers.append(tracker.absoluteString) }
        }
        // Source acquisition never forwards raw magnet extras (web seeds, xs/as, peer hints).
        // The separate manual-magnet entry point keeps its existing user-directed behavior.
        var parts = URLComponents(); parts.scheme = "magnet"
        parts.queryItems = [URLQueryItem(name: "xt", value: "urn:btih:" + hash)] + trackers.map { URLQueryItem(name: "tr", value: $0) }
        parts.percentEncodedQuery = parts.percentEncodedQuery?.replacingOccurrences(of: "+", with: "%2B")
        guard let magnet = parts.url else { throw SourceError.invalid("The source torrent could not be represented safely.") }
        try Task.checkCancellation()
        if let targetBookID, !store.books.contains(where: { $0.id == targetBookID }) { throw LibraryError.missingBook }
        if let existing = torrents.existingJob(infoHash: hash) { return existing.id }
        let saved = try store.acquisitionTarget(for: book, targetBookID: targetBookID)
        if saved.sourceID == book.sourceID, saved.sourceBookID == book.bookID { try store.setSourceFacts(bookID: saved.id, from: book) }
        let jobID = try await torrents.start(bookID: saved.id, title: saved.title, magnet: magnet.absoluteString, awaitMetadata: false, acquisitionBook: book)
        do {
            try Task.checkCancellation()
            // Admission may suspend; never hand a job to a deleted/replaced destination.
            guard store.books.contains(where: { $0.id == saved.id && $0.persistentModelID == saved.persistentModelID }) else { throw LibraryError.missingBook }
        } catch {
            torrents.cancel(id: jobID)
            throw error
        }
        return jobID
    }
}
