import Foundation
import SharedCore

struct SourceBook: Identifiable, Hashable, Codable, Sendable {
    let sourceID: String
    let bookID: String
    let title: String
    let author: String
    let summary: String
    let coverURL: String?
    let series: String?
    let narrator: String?
    let releaseDate: String?
    let durationSeconds: Double
    let sizeBytes: Int64
    let price: String?
    let availability: String?
    let tags: [String]
    var audibleRating: Double? = nil
    var audibleRatingCount: Int? = nil
    var audioURL: String? = nil
    var audioKind: String? = nil
    var sourceMarketplace: String? = nil
    var sourceURL: String? = nil
    var language: String? = nil
    var uploadDate: String? = nil
    var seeders: Int? = nil
    var isbn: String? = nil
    var goodreadsRating: Double? = nil
    var goodreadsRatingCount: Int? = nil
    var goodreadsURL: String? = nil
    var audibleURL: String? = nil
    /// A provider's excerpt is never an acquisition URL or local playback authority.
    var sampleURL: String? = nil
    var id: String { sourceID + ":" + bookID }
    var recordingID: String { AcquisitionStatusIndex.identity(self) }
    var workKey: String { CatalogRules().workKey(sourceID: sourceID, bookID: bookID, title: title, author: author) }
    var shared: CatalogBook {
        CatalogBook(sourceId: sourceID, id: bookID, title: title, author: author, description: summary,
                    coverUrl: coverURL, series: series, audioUrl: audioURL, audioKind: audioKind, tags: tags,
                    durationMs: Int64(max(0, min(durationSeconds.isFinite ? durationSeconds * 1000 : 0, 9e15))), sizeBytes: sizeBytes,
                    releaseDate: releaseDate, narrator: narrator, availabilityLabel: availability, priceLabel: price,
                    goodreadsRating: goodreadsRating.map { KotlinDouble(double: $0) }, goodreadsRatingCount: goodreadsRatingCount.map { KotlinInt(int: Int32(clamping: $0)) }, goodreadsUrl: goodreadsURL,
                    audibleRating: audibleRating.map { KotlinDouble(double: $0) }, audibleRatingCount: audibleRatingCount.map { KotlinInt(int: Int32(clamping: $0)) }, audibleUrl: audibleURL,
                    sourceUrl: sourceURL, language: language, uploadDate: uploadDate, seeders: seeders.map { KotlinInt(int: Int32(clamping: $0)) }, isbn: isbn,
                    preview: nil, booksellerRecommendations: [], abbEvidence: nil, libbyAvailability: nil)
    }
}


extension SourceBook {
    init(libraryBook book: LibraryBook) {
        self.init(library: book)
        self.sourceMarketplace = book.sourceMarketplace
        self.isbn = book.portableFields["isbn"]?.string.flatMap(LibraryThingProtocol.isbn)
    }
    var isAudibleRecording: Bool { ["audible", "audible.catalog", "audible.owned"].contains(sourceID) }
    var recordingMarketplace: String? {
        guard isAudibleRecording else { return sourceMarketplace }
        if let known = AudibleMarket.all.first(where: { $0.id == sourceMarketplace }) { return known.id }
        if let host = sourceURL.flatMap(URL.init(string:))?.host?.lowercased() {
            return AudibleMarket.all.first { host == "www.audible." + $0.domain || host == "audible." + $0.domain }?.id
        }
        return nil
    }
    var detailSearchTitle: String { CatalogRules().detailSearchTitle(book: shared) }
    func matchesDetailOffer(_ candidate: SourceBook) -> Bool {
        if id == candidate.id {
            return !isAudibleRecording || recordingMarketplace == candidate.recordingMarketplace
        }
        let rules = CatalogRules()
        guard rules.sameDetailWork(seed: shared, candidate: candidate.shared) || ExplicitVolumeOfferMatching.matches(seed: self, candidate: candidate) else { return false }
        let a = SearchRanking.shared.seriesPosition(series: series)?.doubleValue
        let b = SearchRanking.shared.seriesPosition(series: candidate.series)?.doubleValue
        return a == nil || b == nil || a == b
    }
}

struct SourceGroup: Identifiable, Sendable {
    let id: String
    let offers: [SourceBook]
    var book: SourceBook { offers[0] }
    var coverURL: String? { offers.compactMap(\.coverURL).first }
    var summary: String { offers.map(\.summary).max(by: { $0.count < $1.count }) ?? "" }
}

struct SourceFile: Equatable, Sendable {
    let url: URL
    let title: String
    let expectedBytes: Int64?
}

enum SourceAcquisition: Equatable, Sendable {
    case files([SourceFile])
    case torrent(TorrentAcquisition)
    case stream(StreamAcquisition)
    case external(URL, label: String)
    case unavailable(String)
}

struct TorrentAcquisition: Equatable, Sendable {
    let magnet: URL
    let infoHash: String
    let trackers: [URL]
}

enum SourceFixturePolicy {
    #if DEBUG
    static let isolatedSources: Bool = {
        let args = ProcessInfo.processInfo.arguments
        guard args.contains("-source-fixtures"), let index = args.firstIndex(of: "-qa-library"),
              args.indices.contains(index + 1), UUID(uuidString: args[index + 1]) != nil else { return false }
        return true
    }()
    #endif
    static var localTorrentAllowed: Bool {
        #if DEBUG
        let args = ProcessInfo.processInfo.arguments
        guard args.contains("-torrent-fixture"), let index = args.firstIndex(of: "-qa-library"),
              args.indices.contains(index + 1), UUID(uuidString: args[index + 1]) != nil else { return false }
        return true
        #else
        return false
        #endif
    }
}

enum SourceError: LocalizedError, Equatable {
    case invalid(String), response(Int), tooLarge, noResults, unknownSource
    var errorDescription: String? {
        switch self {
        case .invalid(let message): return message
        case .response(let code): return "The source returned HTTP \(code). Try again later."
        case .tooLarge: return "The source response exceeded the supported size."
        case .noResults: return "No usable audiobook records were returned."
        case .unknownSource: return "This source is not available."
        }
    }
}
