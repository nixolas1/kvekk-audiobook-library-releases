import Foundation

struct ForYouEvidenceShelves: Sendable {
    let title: String?
    let causal: [SourceBook]
    let newAudible: [SourceBook]
    static func make(candidates: [SourceBook], saved: [ReleaseEvidence.Saved], finished: [SourceBook], follows: [LibraryFollow], taste: [DiscoveryTaste], market: AudibleMarket, today: ReleaseDay = .today(), hidden: Set<String> = []) -> Self {
        let negative = Set(taste.filter { $0.verdict != "liked" }.map { $0.book.workKey })
        let excluded = hidden.union(negative)
        let ownership = DiscoveryOwnership(saved.map(\.book))
        let eligible = candidates.filter { !excluded.contains($0.workKey) && !ownership.excludesRecommendation($0) }
        let liked = taste.first { $0.verdict == "liked" }?.book
        let anchor = liked ?? finished.first { !negative.contains($0.workKey) }
        let causal = anchor.map { seed in DiscoveryRanking.rank(candidates: eligible, seeds: [], owned: [], follows: [], taste: [], relatedTo: seed).prefix(6).map(\.book) } ?? []
        let calendar = ReleaseDay.localCalendar
        let cutoff = today.date(calendar: calendar).flatMap { calendar.date(byAdding: .month, value: -2, to: $0) }.map { ReleaseDay.today($0, calendar: calendar) } ?? today
        let listenedAuthors = Set(saved.filter(\.listened).flatMap { LibraryPresentation.authors($0.book.author) })
        let observed = Set(ReleaseEvidence.observations(candidates: candidates, saved: saved, follows: follows, market: market).map { $0.book.id })
        let knownSeries = Set(saved.map { LibraryPresentation.seriesKey($0.book) }).subtracting([""])
        var seen = Set<String>()
        let recent = eligible.filter { book in
            guard ReleaseEvidence.hasRecordingEvidence(book, market: market), let date = ReleaseDay.parse(book.releaseDate), date >= cutoff, date <= today else { return false }
            return observed.contains(book.id) || knownSeries.contains(LibraryPresentation.seriesKey(book)) || !Set(LibraryPresentation.authors(book.author)).isDisjoint(with: listenedAuthors)
        }.sorted { ($0.releaseDate ?? "") > ($1.releaseDate ?? "") }.filter { seen.insert($0.workKey).inserted }
        return Self(title: causal.isEmpty ? nil : anchor.map { "Because You " + (liked != nil ? "Liked " : "Finished ") + $0.title }, causal: causal, newAudible: Array(recent.prefix(6)))
    }
}
