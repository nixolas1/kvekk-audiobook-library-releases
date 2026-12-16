import Foundation
import SharedCore

struct CompanionWork: Codable, Equatable, Sendable {
    let title: String
    let author: String
    let series: String?

    init(title: String, author: String, series: String? = nil) {
        self.title = SearchRanking.shared.stripAnnotations(title: CompanionMarkup.line(title))
        self.author = CompanionMarkup.line(author, limit: 240)
        self.series = CompanionRanking.series(series ?? "") ?? CompanionRanking.titleSeries(self.title)
    }

    var source: SourceBook { CompanionRanking.source(title, author, series, id: "requested") }

    var queries: [String] {
        let seed = source, primary = seed.detailSearchTitle
        var results = [primary]
        if let alternate = DetailOfferMatchingKt.detailAbbAlternateQuery(book: seed.shared) { results.append(alternate) }
        results += SearchRanking.shared.queryVariants(query: primary)
        let name = SearchRanking.shared.seriesName(series: series)
        if !name.isEmpty { results.append("\(name) \(author)") }
        var seen = Set<String>()
        return Array(results.filter { !$0.isEmpty && seen.insert($0.lowercased()).inserted }.prefix(5))
    }
}

struct CompanionCandidate: Codable, Identifiable, Equatable, Sendable {
    var title: String
    var author: String
    var series: String?
    var year: Int?
    var language: String
    var size: Int?
    var md5: String
    var illustratedQuery: Bool
    var score = 0

    var id: String { md5 }
    var english: Bool { ["english", "en", "eng"].contains(language.lowercased()) }
    var illustrated: Bool {
        illustratedQuery || title.range(of: #"(?i)illustrat|deluxe|annotated|collector['’]?s|definitive"#, options: .regularExpression) != nil
    }

    var detail: String {
        let facts: [String?] = [language.isEmpty ? nil : language, year.map { String($0) },
            size.map { ByteCountFormatter.string(fromByteCount: Int64($0), countStyle: .file) }]
        return facts.compactMap { $0 }.joined(separator: ", ")
    }
}

enum CompanionRanking {
    static func source(_ title: String, _ author: String, _ series: String?, id: String) -> SourceBook {
        SourceBook(sourceID: "companion", bookID: id, title: title, author: author, summary: "", coverURL: nil,
                   series: series, narrator: nil, releaseDate: nil, durationSeconds: 0, sizeBytes: 0, price: nil, availability: nil, tags: [])
    }

    static func groups(_ pattern: String, in text: String) -> [String]? {
        guard let expression = try? NSRegularExpression(pattern: pattern, options: .caseInsensitive),
              let result = expression.firstMatch(in: text, range: NSRange(text.startIndex..., in: text)) else { return nil }
        return (1..<result.numberOfRanges).map { index in
            guard let range = Range(result.range(at: index), in: text) else { return "" }
            return String(text[range])
        }
    }

    static func series(_ raw: String) -> String? {
        let clean = CompanionMarkup.line(raw, limit: 256)
        guard !clean.isEmpty else { return nil }
        guard let fields = groups(#"^(.+?)\s*(?:,\s*)?(?:\bbook\s+|\bvol(?:ume)?\.?\s+|[№#]\s*|\s+)(\d{1,6}(?:\.\d+)?)$"#, in: clean),
              let volume = Double(fields[1]) else { return clean }
        return "\(fields[0]) #\(String(format: "%g", volume))"
    }

    static func titleSeries(_ title: String) -> String? {
        guard let fields = groups(#"^(.{1,200}?)\s*,?\s+(?:Book|Volume|Vol\.?)\s+(\d{1,6})\s*[:–—-]\s*.+"#, in: title),
              let number = Int(fields[1]) else { return nil }
        return "\(fields[0]) #\(number)"
    }

    static func size(_ text: String) -> Int? {
        guard let match = groups(#"^([\d.,]{1,20})\s*(GB|MB|KB|B)$"#, in: text),
              let value = Double(match[0].replacingOccurrences(of: ",", with: ".")), value.isFinite,
              let factor = ["GB": 1e9, "MB": 1e6, "KB": 1e3, "B": 1.0][match[1].uppercased()],
              value > 0, value * factor < Double(Int.max) else { return nil }
        return Int(value * factor)
    }

    static func authorMatches(_ requested: String, _ offered: String) -> Bool {
        func names(_ author: String) -> [String] {
            let parts = author.split(separator: ",", maxSplits: 1).reversed().joined(separator: " ")
            return CompanionMatcher.words(parts)
        }
        let a = names(requested), b = names(offered)
        guard !a.isEmpty, !b.isEmpty, let last = a.last, last.count >= 2, last == b.last,
              a != ["unknown", "author"], a != ["unknown"], a != ["various", "authors"] else { return false }
        let (short, long) = a.count <= b.count ? (a, b) : (b, a)
        var start = 0
        for token in short {
            guard let found = long[start...].firstIndex(where: {
                $0 == token || (min($0.count, token.count) == 1 && $0.first == token.first)
            }) else { return false }
            start = found + 1
        }
        return true
    }

    private static func core(_ title: String) -> String {
        let plain = title.replacingOccurrences(of: #"(?i)\b(?:illustrated|deluxe|annotated|definitive|edition|collector['’]?s|scans?|scanned)\b"#,
                                               with: "", options: .regularExpression)
        return CompanionMatcher.words(plain).joined(separator: " ")
    }

    private static func spellingVariant(_ left: String, _ right: String) -> Bool {
        let a = CompanionMatcher.words(left), b = CompanionMatcher.words(right)
        guard a.count == b.count else { return false }
        let difference = zip(a, b).filter { $0.0 != $0.1 }
        guard difference.count == 1, let (first, second) = difference.first,
              min(first.count, second.count) >= 7, max(first.count, second.count) <= 80 else { return false }
        var row = Array(0...second.count)
        for (i, letter) in first.enumerated() {
            var next = [i + 1]
            for (j, other) in second.enumerated() {
                next.append(min(next[j] + 1, row[j + 1] + 1, row[j] + (letter == other ? 0 : 1)))
            }
            row = next
        }
        return (row.last ?? Int.max) <= 2
    }

    static func compatible(_ work: CompanionWork, _ candidate: CompanionCandidate) -> Bool {
        guard authorMatches(work.author, candidate.author) else { return false }
        let seed = work.source
        let explicit = titleSeries(candidate.title)
        let recorded = series(candidate.series ?? "")
        let proposed = SearchRanking.shared.seriesPosition(series: recorded) == nil ? (explicit ?? recorded) : recorded
        let requestedNumber = SearchRanking.shared.seriesPosition(series: seed.series)?.doubleValue
        let offeredNumber = SearchRanking.shared.seriesPosition(series: proposed)?.doubleValue
        let requestedName = core(SearchRanking.shared.seriesName(series: seed.series))
        let offeredName = core(SearchRanking.shared.seriesName(series: proposed))
        // Do not let a title match erase contradictory volume evidence from a row.
        if let explicit {
            let name = core(SearchRanking.shared.seriesName(series: explicit))
            let volume = SearchRanking.shared.seriesPosition(series: explicit)?.doubleValue
            if let recorded, name != core(SearchRanking.shared.seriesName(series: recorded)) { return false }
            if let offeredNumber, offeredNumber != volume { return false }
            if let requestedNumber, requestedNumber != volume { return false }
        }
        if !requestedName.isEmpty && !offeredName.isEmpty && requestedName != offeredName { return false }
        var effective = proposed
        if let requestedNumber {
            if let offeredNumber {
                guard requestedNumber == offeredNumber, requestedName == offeredName else { return false }
            } else if requestedNumber == 1, !requestedName.isEmpty,
                      offeredName == requestedName || core(String(candidate.title.prefix { $0 != ":" })) == requestedName,
                      candidate.title.range(of: #"(?i)\d|\bbooks?\b"#, options: .regularExpression) == nil {
                effective = seed.series
            } else if requestedNumber > 1 || titleSeries(seed.title) != nil || !offeredName.isEmpty {
                return false
            }
        }
        let other = source(candidate.title, candidate.author, effective, id: candidate.id)
        let left = core(seed.detailSearchTitle), right = core(other.detailSearchTitle)
        guard !left.isEmpty, !right.isEmpty else { return false }
        if left == right || seed.matchesDetailOffer(other) { return true }
        guard !requestedName.isEmpty, requestedName == offeredName,
              requestedNumber != nil, requestedNumber == offeredNumber else { return false }
        return spellingVariant(left, right)
    }

    static func rank(_ candidates: [CompanionCandidate], for work: CompanionWork) -> [CompanionCandidate] {
        var unique = [String: CompanionCandidate]()
        for var edition in candidates {
            edition.md5 = edition.md5.lowercased()
            guard edition.md5.range(of: #"^[a-f0-9]{32}$"#, options: .regularExpression) != nil,
                  (edition.size ?? 0) <= CompanionArchive.fileLimit, compatible(work, edition) else { continue }
            var score = edition.illustratedQuery ? 4 : 0
            if edition.title.range(of: #"(?i)illustrat|deluxe|annotated|collector['’]?s|definitive"#, options: .regularExpression) != nil { score += 2 }
            if let size = edition.size { score += size >= 8_000_000 ? 2 : (size >= 4_000_000 ? 1 : 0) }
            if (edition.year ?? 0) >= 2010 { score += 1 }
            if edition.english { score += 1 }
            if core(edition.title).contains(core(work.title)) { score += 2 }
            edition.score = score
            if (unique[edition.md5]?.score ?? -1) < score { unique[edition.md5] = edition }
        }
        return unique.values.sorted { a, b in
            if a.english != b.english { return a.english }
            if a.score != b.score { return a.score > b.score }
            if a.size != b.size { return (a.size ?? 0) > (b.size ?? 0) }
            if a.year != b.year { return (a.year ?? 0) > (b.year ?? 0) }
            return a.md5 < b.md5
        }
    }
}
