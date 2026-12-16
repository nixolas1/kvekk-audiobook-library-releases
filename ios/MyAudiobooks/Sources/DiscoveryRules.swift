import Foundation
import SharedCore

/// Rules work on returned catalog facts. An absent release date never becomes a new release.
enum DiscoveryRules {
    @MainActor static func catalogScope(_ catalog: SourceCatalog, market: String) -> String {
        let sources = catalog.enabledPackages.map { $0.id + "@" + $0.version }.joined(separator: "|")
        let libraries = catalog.selectedLibby.map(\.key).joined(separator: ",")
        return [sources, market, libraries].joined(separator: "::")
    }
    static func hiddenKeys(_ feedback: [[String: JSONValue]]) -> Set<String> {
        Set(feedback.filter { $0.text("verdict") != "liked" }.map { $0.text("workKey") })
    }
    static func releaseDate(_ raw: String?) -> Date? {
        guard let raw else { return nil }
        let formatter = DateFormatter(); formatter.locale = Locale(identifier: "en_US_POSIX"); formatter.timeZone = TimeZone(secondsFromGMT: 0); formatter.dateFormat = "yyyy-MM-dd"
        return formatter.date(from: String(raw.prefix(10)))
    }
    static func visible(_ groups: [SourceGroup], hidden: Set<String>, owned: Set<String>) -> [SourceGroup] {
        groups.filter { group in
            !group.offers.contains { $0.sourceID == "audible.owned" || hidden.contains($0.workKey) || owned.contains($0.workKey) }
        }
    }
    static func nextSeries(_ groups: [SourceGroup], series: String, author: String, after: Double) -> [SourceGroup] {
        let name = LibraryProjection.normalize(SearchRanking.shared.seriesName(series: series))
        let authors = LibraryProjection.authors(author)
        guard !authors.isEmpty, !authors.contains("unknown author") else { return [] }
        let eligible = groups.filter {
            let title = $0.book.title
            let position = LibraryProjection.position($0.book.series)
            return LibraryProjection.normalize(SearchRanking.shared.seriesName(series: $0.book.series)) == name &&
                LibraryProjection.authors($0.book.author) == authors && position > after && position.isFinite && position.rounded() == position &&
                title.range(of: #"\b(omnibus|collection|anthology|boxed|box set|stories|novella|short story)\b"#, options: [.regularExpression, .caseInsensitive]) == nil
        }
        let positions = Dictionary(grouping: eligible, by: { LibraryProjection.position($0.book.series) })
        var expected = after + 1
        var result: [SourceGroup] = []
        for position in positions.keys.sorted() {
            guard position == expected, let entries = positions[position], entries.count == 1 else { break }
            result.append(entries[0]); expected += 1
        }
        return result
    }
}
