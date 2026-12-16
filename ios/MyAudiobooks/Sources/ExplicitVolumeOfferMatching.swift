import Foundation
import SharedCore

/// ABB sometimes omits series metadata while putting a single numbered series prefix in its title.
/// This supplements detail comparison only; recording facts and catalog/library identity stay intact.
enum ExplicitVolumeOfferMatching {
    private static let prefix = try! NSRegularExpression(pattern: #"^(.{1,200}?)\s*,?\s+(?:book|volume|vol\.?)\s+([1-9][0-9]{0,3})\s*[:–—-]\s*(.{1,512})$"#, options: [.caseInsensitive])
    private static let disallowed = try! NSRegularExpression(pattern: #"\b(?:omnibus|collections?|bundles?|boxsets?|boxed\s+sets?|complete\s+(?:series|saga)|trilogy|duology|antholog(?:y|ies)|episodes?|seasons?|parts?|chapters?|books\s*\d|volumes\s*\d)\b|\d\s*[-–&]\s*\d"#, options: [.caseInsensitive])
    private static func normalized(_ value: String) -> String {
        value.replacingOccurrences(of: "’", with: "").replacingOccurrences(of: "'", with: "")
            .folding(options: [.caseInsensitive, .diacriticInsensitive], locale: Locale(identifier: "en_US_POSIX"))
            .components(separatedBy: CharacterSet.alphanumerics.inverted).filter { !$0.isEmpty }.joined(separator: " ")
    }
    static func matches(seed: SourceBook, candidate: SourceBook) -> Bool {
        guard candidate.sourceID == "audiobookbay", seed.title.utf16.count <= 1024, candidate.title.utf16.count <= 1024, !normalized(seed.title).isEmpty,
              disallowed.firstMatch(in: seed.title, range: NSRange(seed.title.startIndex..., in: seed.title)) == nil,
              disallowed.firstMatch(in: candidate.title, range: NSRange(candidate.title.startIndex..., in: candidate.title)) == nil,
              let match = prefix.firstMatch(in: candidate.title, range: NSRange(candidate.title.startIndex..., in: candidate.title)),
              let seriesRange = Range(match.range(at: 1), in: candidate.title),
              let numberRange = Range(match.range(at: 2), in: candidate.title),
              let coreRange = Range(match.range(at: 3), in: candidate.title),
              let volume = Double(candidate.title[numberRange]),
              normalized(String(candidate.title[coreRange])) == normalized(seed.title) else { return false }
        let authors = Set(LibraryPresentation.authors(seed.author))
        let unknown = Set(["unknown", "unknown author", "unknownauthor", "various", "various authors", "variousauthors", "anonymous"])
        guard !authors.isEmpty, authors.isDisjoint(with: unknown), authors == Set(LibraryPresentation.authors(candidate.author)) else { return false }
        let prefixSeries = normalized(String(candidate.title[seriesRange]).trimmingCharacters(in: CharacterSet(charactersIn: ", ")))
        guard !prefixSeries.isEmpty else { return false }
        for series in [seed.series, candidate.series].compactMap({ $0 }) {
            let name = normalized(SearchRanking.shared.seriesName(series: series))
            if !name.isEmpty && name != prefixSeries { return false }
            if let known = SearchRanking.shared.seriesPosition(series: series)?.doubleValue, known != volume { return false }
        }
        return true
    }
}

extension ExplicitVolumeOfferMatching {
    /// One automatic ABB-only recovery query. Keep the ordinary results and apply
    /// the same author, work and volume checks to every additional candidate.
    static func alternateQuery(for seed: SourceBook, checked: Bool, offers: [SourceBook]) -> String? {
        guard checked, !offers.contains(where: { $0.sourceID == "audiobookbay" && seed.matchesDetailOffer($0) }) else { return nil }
        return DetailOfferMatchingKt.detailAbbAlternateQuery(book: seed.shared)
    }
}

extension BookOfferProjectionRequest {
    func addingABB(_ additional: [SourceBook]) -> Self {
        guard !additional.isEmpty, sources.contains(where: { $0.id == "audiobookbay" }) else { return self }
        // Suppress identical rows only. A corrected hit for the same ID must
        // still reach the projection's author and volume checks.
        var seen = Set(results.filter { $0.sourceID == "audiobookbay" })
        let extra = additional.filter { $0.sourceID == "audiobookbay" && seen.insert($0).inserted }
        return Self(seed: seed, seeds: seeds, results: results + extra, sources: sources, errors: errors, loading: loading,
                    completedSourceIDs: completedSourceIDs, ownedAudibleIDs: ownedAudibleIDs, marketplace: marketplace, sourceOrder: sourceOrder)
    }
}
