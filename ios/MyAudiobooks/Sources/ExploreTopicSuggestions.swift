import Foundation
import SharedCore

struct ExploreTopicSuggestion: Identifiable, Sendable {
    let label: String
    let refs: [SourceTopicReference]
    let personalCount: Int
    let relatedCount: Int
    let providerCount: Int?
    var id: String { LibraryProjection.normalize(label) }
    var section: String { personalCount > 0 ? "Your Tags" : relatedCount > 0 ? "Related Tags" : "Browse More" }
}
enum ExploreTopicSuggestions {
    static func make(taxonomy: [SourceTopicReference], saved: [SourceBook], follows: [LibraryFollow], metadata: [SourceBook]) -> [ExploreTopicSuggestion] {
        let local = Set(saved.map(\.workKey))
        let works = Dictionary(grouping: metadata, by: \.workKey).values.map { offers in (book: offers[0], tags: Set(offers.flatMap(\.tags).map(LibraryProjection.normalize).filter { !$0.isEmpty })) }
        let personal = works.filter { row in local.contains(row.book.workKey) || follows.contains { follow in ReleaseEvidence.matches(row.book, follow: follow) } }
        func counts(_ rows: [(book: SourceBook, tags: Set<String>)]) -> [String: Int] { rows.reduce(into: [:]) { result, row in for tag in row.tags { result[tag, default: 0] += 1 } } }
        let tagCounts = counts(personal), seedTags = Set(tagCounts.keys)
        let related = counts(works.filter { !$0.tags.isDisjoint(with: seedTags) }).filter { !seedTags.contains($0.key) }
        return Dictionary(grouping: taxonomy, by: { LibraryProjection.normalize($0.label) }).map { key, refs in
            let targets = Dictionary(grouping: refs, by: \.sourceID).values.compactMap { $0.first(where: { $0.kind == "tag" }) ?? $0.first }.sorted { $0.id < $1.id }
            return ExploreTopicSuggestion(label: targets.first?.label ?? key, refs: targets, personalCount: tagCounts[key] ?? 0, relatedCount: related[key] ?? 0, providerCount: refs.compactMap(\.count).max())
        }.sorted {
            if ($0.personalCount > 0) != ($1.personalCount > 0) { return $0.personalCount > 0 }
            if $0.personalCount != $1.personalCount { return $0.personalCount > $1.personalCount }
            if $0.relatedCount != $1.relatedCount { return $0.relatedCount > $1.relatedCount }
            if $0.providerCount != $1.providerCount { return ($0.providerCount ?? -1) > ($1.providerCount ?? -1) }
            return $0.id < $1.id
        }.prefix(80).map { $0 }
    }
}
