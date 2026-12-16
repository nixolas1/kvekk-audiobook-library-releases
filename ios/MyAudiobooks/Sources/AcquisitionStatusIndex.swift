import Foundation

enum ExistingAcquisitionRoute: Sendable, Equatable {
    case listen(bookID: String)
    case download(jobID: String, bookID: String)
    case torrent(jobID: String, bookID: String)
}

/// Immutable routing snapshot. File validation and shared work normalization happen outside view bodies.
struct AcquisitionStatusIndex: Sendable {
    struct Entry: Sendable {
        let book: SourceBook
        let route: ExistingAcquisitionRoute
    }
    private var routesByTarget: [String: [String: ExistingAcquisitionRoute]] = [:]
    private var works: [String: [String: ExistingAcquisitionRoute]] = [:]
    private static func target(_ route: ExistingAcquisitionRoute) -> String {
        switch route {
        case .listen(let id), .download(_, let id), .torrent(_, let id): return id
        }
    }
    init(entries: [Entry] = []) {
        for entry in entries {
            let key = Self.identity(entry.book)
            let destination = Self.target(entry.route)
            if routesByTarget[key]?[destination] == nil { routesByTarget[key, default: [:]][destination] = entry.route }
            let work = entry.book.workKey
            if !entry.book.author.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                let target = Self.target(entry.route)
                if works[work]?[target] == nil { works[work, default: [:]][target] = entry.route }
            }
        }
    }
    static func identity(_ book: SourceBook) -> String {
        let source = book.isAudibleRecording ? "audible" : book.sourceID
        return source + "\u{1f}" + book.bookID + "\u{1f}" + (book.isAudibleRecording ? book.recordingMarketplace ?? "unknown" : "")
    }
    func route(for book: SourceBook, metadataOnly: Bool = false, targetBookID: String? = nil) -> ExistingAcquisitionRoute? {
        let identity = Self.identity(book)
        if let targetBookID { return routesByTarget[identity]?[targetBookID] }
        if let matches = routesByTarget[identity] { return matches.count == 1 ? matches.values.first : nil }
        guard metadataOnly, !book.author.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
              let candidates = works[book.workKey], candidates.count == 1 else { return nil }
        return candidates.values.first
    }
    @MainActor static func revisionKey(library: LibraryStore, downloads: DownloadStore, torrents: NativeTorrentStore) -> String {
        let books = library.books.map { book in
            [book.id, String(describing: book.persistentModelID), book.sourceID ?? "", book.sourceBookID ?? "",
             book.sourceMarketplace ?? "", book.audioDirectory ?? "", library.acquisitionSourceID(for: book.id) ?? "", String(book.tracksData.hashValue)].joined(separator: "~")
        }.joined(separator: ",")
        let http = downloads.jobs.map { [$0.id, $0.state.rawValue, $0.generation].joined(separator: "~") }.joined(separator: ",")
        let native = torrents.jobs.map { [$0.id, $0.state.rawValue, $0.generation.uuidString].joined(separator: "~") }.joined(separator: ",")
        return [books, http, native].joined(separator: ":")
    }
    @MainActor static func snapshot(library: LibraryStore, downloads: DownloadStore, torrents: NativeTorrentStore) async -> Self {
        let records = library.books.map { (SourceBook(libraryBook: $0), $0.id, $0.persistentModelID, library.urls(for: $0), $0.tracks.count) }
        let valid = Dictionary(uniqueKeysWithValues: records.map { ($0.1, $0.2) })
        let http = downloads.jobs.filter {
            $0.state != .cancelled && valid[$0.bookID] == $0.libraryRecordID && $0.isVisible(in: library)
        }
        let native = torrents.jobs.filter { torrents.isCurrentTransfer($0) }
        return await Task.detached {
            var entries: [Entry] = []
            var playableIDs = Set<String>()
            for (book, id, _, files, count) in records {
                let playable = count > 0 && files.count == count && files.allSatisfy {
                    guard let values = try? $0.resourceValues(forKeys: [.isRegularFileKey, .fileSizeKey]) else { return false }
                    return values.isRegularFile == true && (values.fileSize ?? 0) > 0
                }
                if playable { playableIDs.insert(id); entries.append(Entry(book: book, route: .listen(bookID: id))) }
            }
            for job in http {
                let book = job.acquisitionBook ?? records.first(where: { $0.1 == job.bookID })?.0
                if let book { entries.append(Entry(book: book, route: job.state == .ready && playableIDs.contains(job.bookID) ? .listen(bookID: job.bookID) : .download(jobID: job.id, bookID: job.bookID))) }
            }
            for job in native {
                let book = job.acquisitionBook ?? records.first(where: { $0.1 == job.bookID })?.0
                if let book { entries.append(Entry(book: book, route: job.state == .ready && playableIDs.contains(job.bookID) ? .listen(bookID: job.bookID) : .torrent(jobID: job.id, bookID: job.bookID))) }
            }
            return Self(entries: entries)
        }.value
    }
}
