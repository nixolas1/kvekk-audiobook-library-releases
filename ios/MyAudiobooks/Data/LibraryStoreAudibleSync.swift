import Foundation

struct AudibleLibrarySyncEntry: Sendable {
    let asin: String
    let title: String
    let author: String
    let summary: String
    let coverURL: String?
    let series: String?
    let narrator: String?
    let durationSeconds: Double?
    var releaseDate: String? = nil
}
struct AudibleLibrarySyncResult: Equatable, Sendable {
    let added: Int
    let updated: Int
    var total: Int { added + updated }
}

extension LibraryStore {
    /// Add the complete owned-library snapshot, retaining local listening state and absent records.
    /// Ownership comes from this account's library API, never title/author similarity.
    func mergeAudibleLibrary(_ entries: [AudibleLibrarySyncEntry], marketplace: String) throws -> AudibleLibrarySyncResult {
        try Task.checkCancellation()
        let market = marketplace.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard (2...12).contains(market.utf8.count), market.utf8.allSatisfy({ (97...122).contains($0) || (48...57).contains($0) }),
              entries.count <= 20_000, entries.allSatisfy({
                  $0.asin.range(of: "^[A-Z0-9]{10}$", options: .regularExpression) != nil &&
                  !$0.title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty &&
                  ($0.durationSeconds == nil || ($0.durationSeconds!.isFinite && $0.durationSeconds! >= 0))
              }) else { throw BackupError.invalid("The Audible library snapshot is incomplete or invalid. Your saved library was kept.") }
        let aliases: Set<String> = ["audible", "audible.owned"]
        // Existing duplicate aliases are retained, never merged destructively. Pick a stable local record.
        var existing: [String: LibraryBook] = [:]
        for book in books.sorted(by: { $0.addedAt == $1.addedAt ? $0.id < $1.id : $0.addedAt < $1.addedAt }) {
            if let source = book.sourceID, aliases.contains(source), (book.sourceMarketplace == market || book.sourceMarketplace == nil), let asin = book.sourceBookID, existing[asin] == nil { existing[asin] = book }
        }
        var seen = Set<String>(), unique: [AudibleLibrarySyncEntry] = []
        for entry in entries where seen.insert(entry.asin).inserted { unique.append(entry) }
        try Task.checkCancellation()
        var added = 0, updated = 0
        for entry in unique {
            let book: LibraryBook
            if let local = existing[entry.asin] { book = local; updated += 1 }
            else {
                book = LibraryBook(title: entry.title, author: entry.author)
                book.sourceBookID = entry.asin
                context.insert(book); existing[entry.asin] = book; added += 1
            }
            book.promoteToLibrary()
            book.title = entry.title; book.author = entry.author; book.summary = entry.summary
            book.coverURL = entry.coverURL
            if let series = entry.series, !series.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { book.series = series }
            book.sourceID = "audible.owned"; book.sourceMarketplace = market
            if let narrator = entry.narrator { book.narrator = narrator }
            if let releaseDate = entry.releaseDate { book.releaseDate = releaseDate }
            let measuredDuration = book.tracks.reduce(0) { $0 + max(0, $1.duration) }
            if measuredDuration > 0 {
                if book.recordingDurationSeconds <= 0 { book.recordingDurationSeconds = measuredDuration }
            } else if let duration = entry.durationSeconds, duration > 0 { book.recordingDurationSeconds = duration }
            let measuredBytes = KnownAudioByteTotal.known(book.tracks.map(\.sizeBytes))
            if measuredBytes > 0, book.recordingSizeBytes <= 0 { book.recordingSizeBytes = measuredBytes }
        }
        do { try Task.checkCancellation(); try context.save() } catch { context.rollback(); throw error }
        try reload()
        return AudibleLibrarySyncResult(added: added, updated: updated)
    }
}

private enum KnownAudioByteTotal {
    static func known(_ values: [Int64]) -> Int64 {
        values.reduce(0) { total, next in
            let (sum, overflow) = total.addingReportingOverflow(max(0, next))
            return overflow ? Int64.max : sum
        }
    }
}
