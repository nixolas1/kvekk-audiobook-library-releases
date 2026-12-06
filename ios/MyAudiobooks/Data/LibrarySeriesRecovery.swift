import Foundation
import SharedCore

/// Display-only inference requires an explicit numbered title and the same complete author set.
/// The stored recording is never changed, and evidence is collected before filtering.
enum LibrarySeriesRecovery {
    static func resolve(_ items: [LibraryProjectionItem]) -> [LibraryProjectionItem] {
        struct Evidence {
            let authors: [String]
            let name: String
            let position: Double
            let series: String
        }
        let evidence = items.compactMap { item -> Evidence? in
            guard let series = item.series,
                  series.range(of: #"^.+?\s*(?:#|,?\s+(?:book|volume|vol\.?)\s+)\d+$"#, options: [.regularExpression, .caseInsensitive]) != nil,
                  let position = SearchRanking.shared.seriesPosition(series: series)?.doubleValue else { return nil }
            return Evidence(authors: LibraryProjection.authors(item.author),
                            name: LibraryProjection.normalize(SearchRanking.shared.seriesName(series: series)),
                            position: position, series: series)
        }
        return items.map { item in
            guard item.series?.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty != false else { return item }
            let authors = LibraryProjection.authors(item.author)
            guard !authors.isEmpty, !authors.contains("unknown author") else { return item }
            let title = LibraryProjection.normalize(item.title)
            let patterns = [#"^(?:book|volume|vol)\s+(\d+)\s+(.+)$"#, #"^(.+?)\s+(?:book|volume|vol)\s+(\d+)$"#]
            for (index, pattern) in patterns.enumerated() {
                guard let regex = try? NSRegularExpression(pattern: pattern),
                      let match = regex.firstMatch(in: title, range: NSRange(title.startIndex..., in: title)),
                      let numberRange = Range(match.range(at: index == 0 ? 1 : 2), in: title),
                      let nameRange = Range(match.range(at: index == 0 ? 2 : 1), in: title),
                      let number = Double(title[numberRange]) else { continue }
                let matches = evidence.filter { $0.authors == authors && $0.name == String(title[nameRange]) && $0.position == number }
                guard Set(matches.map { LibraryProjection.normalize($0.series) }).count == 1,
                      let series = matches.first?.series else { return item }
                var repaired = item
                repaired.series = series
                return repaired
            }
            return item
        }
    }
}
