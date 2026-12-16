import Foundation

/// Per-book display preference. Chapter identity, boundaries, and playback order stay unchanged.
struct ChapterNumbering: Equatable {
    var introCount: Int = 0
    func bounded(count: Int) -> Self { Self(introCount: min(max(0, introCount), max(0, count - 1))) }
    func title(original: String, index: Int, count: Int) -> String {
        let intros = bounded(count: count).introCount
        guard intros > 0 else { return original }
        return index < intros ? "Intro \(index + 1)" : "Chapter \(index - intros + 1)"
    }
    func gutter(index: Int, count: Int) -> String {
        let intros = bounded(count: count).introCount
        return intros > 0 && index < intros ? "—" : "\(index - intros + 1)"
    }

    /// Compute once when the chapter map changes, never on each progress tick.
    /// A repeated filename stem is removable. A unique title or subtitle is not.
    static func readableTitles(_ titles: [String]) -> [String] {
        struct Match {
            let stem: String
            let label: String
            let number: Int
        }
        func match(_ title: String) -> Match? {
            let raw = title.trimmingCharacters(in: .whitespacesAndNewlines)
            if let groups = raw.wholeMatch(of: #/(?i)(.+?)[\s_–—:-]+(part|chapter|book|volume|act|section)[\s_-]*([0-9]+)(?:~[0-9]+)?/#),
               let number = Int(groups.3) {
                return Match(stem: groups.1.trimmingCharacters(in: .whitespaces).lowercased(),
                             label: String(groups.2).capitalized, number: number)
            }
            if raw.wholeMatch(of: #/[0-9]+/#) != nil, let number = Int(raw) {
                return Match(stem: "", label: "", number: number)
            }
            guard let groups = raw.wholeMatch(of: #/(.+?)(?:\s*[-–—_:]\s*|\s+)([0-9]+)/#),
                  let number = Int(groups.2) else { return nil }
            let stem = groups.1.trimmingCharacters(in: .whitespaces).lowercased()
            guard stem.wholeMatch(of: #/(?:chapter|part|book|volume|act|section)\s*[0-9]*/#) == nil else { return nil }
            return Match(stem: stem, label: "", number: number)
        }
        let matches = titles.map(match)
        var partCounts: [String: Int] = [:], chapterCounts: [String: Int] = [:]
        for case let item? in matches {
            if item.label.isEmpty { chapterCounts[item.stem, default: 0] += 1 }
            else { partCounts[item.stem, default: 0] += 1 }
        }
        var occurrences: [String: Int] = [:]
        return zip(titles, matches).map { original, match in
            var title = original
            var disambiguate = false
            if let match {
                if match.label.isEmpty {
                    if match.stem.isEmpty || chapterCounts[match.stem, default: 0] > 1 {
                        title = "Chapter \(match.number)"
                    }
                } else if partCounts[match.stem, default: 0] > 1 {
                    title = "\(match.label) \(match.number)"
                    disambiguate = true
                }
            }
            occurrences[title, default: 0] += 1
            let count = occurrences[title, default: 1]
            return disambiguate && count > 1 ? "\(title) (\(count))" : title
        }
    }
}
