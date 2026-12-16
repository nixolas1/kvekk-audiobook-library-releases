import Foundation
import SharedCore

enum LibrarySuggestionMode: String, CaseIterable, Sendable {
    case next = "Next up", list = "List", similar = "Similar", short = "Short", resume = "Resume"
    case mood = "Mood", summary = "Summary"

    var needsModel: Bool { self == .mood || self == .summary }
    var needsBook: Bool { self == .similar || self == .summary }
    static func available(modelReady: Bool) -> [Self] { allCases.filter { modelReady || !$0.needsModel } }
}

/// A value snapshot keeps SwiftData objects, file names, URLs, account data and notes out of the worker.
struct LibrarySuggestionBook: Identifiable, Sendable {
    let id: String
    let title: String
    let author: String
    let narrator: String
    let series: String
    let description: String
    let duration: Double
    let position: Double
    let track: Int
    let elapsed: Double?
    let played: Date?
    let added: Date
    let finished: Bool
    let saved: Bool
    var inProgress: Bool { track > 0 || position > 0 }
    let started: Bool

    @MainActor init(_ book: LibraryBook, for mode: LibrarySuggestionMode? = nil, companion: LibraryBook? = nil) {
        id = book.id
        title = book.title
        author = book.author
        let fields = book.portableFields
        narrator = fields["narrator"]?.string ?? ""
        // The Library may display a legacy metadata save beside its acquired copy as one row.
        // Series and reading history apply to the work. Recording facts stay with the displayed copy.
        series = book.catalogSeries ?? companion?.catalogSeries ?? ""
        let needsText = mode == nil || mode == .list || mode == .mood || mode == .summary
        description = needsText ? String((fields["description"]?.string ?? "").prefix(4_000)) : ""
        let needsLength = mode == nil || mode == .short || mode == .resume || mode == .next
        let tracks = needsLength ? book.tracks : []
        let complete = !tracks.isEmpty && tracks.allSatisfy { $0.duration.isFinite && $0.duration > 0 }
        // A partially measured set can look like a short book even when most of it is unmeasured.
        duration = complete ? tracks.reduce(0) { $0 + $1.duration } : Double(fields.integer("durationMs")) / 1_000
        position = book.positionSeconds
        track = book.trackIndex
        if !tracks.isEmpty && !complete {
            elapsed = nil
        } else if track == 0 {
            elapsed = position
        } else if tracks.indices.contains(track) {
            elapsed = tracks.prefix(track).reduce(position) { $0 + $1.duration }
        } else {
            elapsed = nil
        }
        played = book.lastPlayedAt
        added = book.addedAt
        finished = book.finished || companion?.finished == true
        started = finished || book.lastPlayedAt != nil || book.positionSeconds > 0 || book.trackIndex > 0 ||
            companion?.lastPlayedAt != nil || (companion?.positionSeconds ?? 0) > 0 || (companion?.trackIndex ?? 0) > 0
        saved = !book.isReadStatusOnly
    }
}

struct LibrarySuggestionResult: Sendable {
    struct Pick: Identifiable, Sendable {
        let id: String
        let reason: String
    }
    let title: String
    let detail: String
    let picks: [Pick]
    var usedModel = false
}

struct LibrarySuggestionEngine: Sendable {
    typealias Result = LibrarySuggestionResult
    typealias Pick = Result.Pick
    typealias Generate = @Sendable (String) async throws -> String?
    private let books: [Entry]
    private let followed: Set<Credit>
    private struct Credit: Hashable, Sendable {
        let kind: String
        let name: String
        init(_ kind: String, _ name: String) {
            self.kind = kind.lowercased()
            self.name = LibraryProjection.normalize(name)
        }
    }

    /// Work identity deduplicates picks only. A result always points back to one real recording.
    private struct Entry: Sendable {
        let book: LibrarySuggestionBook
        let work: String
        let credits: [String]
        let authors: Set<String>
        let narrators: Set<String>
        let seriesName: String
        let seriesKey: String?
        let numbered: Bool
        let number: Double?

        init(_ book: LibrarySuggestionBook) {
            self.book = book
            work = CatalogRules().workKey(sourceID: "library", bookID: book.id, title: book.title, author: book.author)
            credits = LibraryPresentation.authorCredits(book.author).filter {
                !["", "unknown", "unknown author"].contains(LibraryProjection.normalize($0))
            }
            authors = Set(credits.map(LibraryProjection.normalize))
            let voices = book.narrator.replacingOccurrences(of: #"(?i)\s*(?:\((?:narrator|narrated by)\)|[-–—:]\s*narrator)\s*(?=[,;]|$)"#,
                                                            with: "", options: .regularExpression)
            narrators = Set(LibraryProjection.authors(voices)).subtracting(["unknown", "unknown narrator"])
            let label = book.series.trimmingCharacters(in: .whitespacesAndNewlines)
                .replacingOccurrences(of: #"(?i),?\s+(?:book|vol\.?|volume)\s+(\d+(?:\.\d+)?.*)$"#,
                                      with: " #$1", options: .regularExpression)
                .replacingOccurrences(of: #"\s*#\s*"#, with: " #", options: .regularExpression)
            seriesName = SearchRanking.shared.seriesName(series: label)
            seriesKey = LibraryProjection.seriesKey(series: label, author: book.author, id: book.id)
            numbered = label.contains("#")
            let suffix = label.components(separatedBy: "#").last ?? ""
            if numbered, suffix.range(of: #"^\d+(?:\.\d+)?$"#, options: .regularExpression) != nil,
               let n = Double(suffix), n.isFinite, n > 0 { number = n }
            else { number = nil }
        }

        var mainVolume: Double? {
            SeriesOverviewProjection.isExtra(book.title, position: number) ? nil : number
        }
        static func recent(_ a: Self, _ b: Self) -> Bool {
            let left = a.book.played ?? .distantPast, right = b.book.played ?? .distantPast
            if left != right { return left > right }
            if a.book.added != b.book.added { return a.book.added > b.book.added }
            return a.book.id < b.book.id
        }
        func pick(_ reason: String) -> Pick { Pick(id: book.id, reason: reason) }
    }

    init(books: [LibrarySuggestionBook], follows: [LibraryFollow] = []) {
        var seen = Set<String>()
        self.books = books.filter { seen.insert($0.id).inserted }.map(Entry.init).sorted(by: Entry.recent)
        followed = Set(follows.map { Credit($0.kind, $0.name) }.filter { !$0.name.isEmpty })
    }

    func suggest(_ mode: LibrarySuggestionMode, query: String = "", seedID: String? = nil,
                 generate: Generate? = nil) async throws -> Result {
        try Task.checkCancellation()
        let saved = books.filter(\.book.saved)
        let seed = saved.first { $0.book.id == seedID }
        switch mode {
        case .next: return next()
        case .short:
            let completed = Set(books.filter(\.book.finished).map(\.work))
            let matches = saved.filter {
                $0.book.duration > 0 && $0.book.duration < 7_200 && !completed.contains($0.work)
            }.sorted {
                if $0.book.duration != $1.book.duration { return $0.book.duration < $1.book.duration }
                return $0.book.title < $1.book.title
            }
            return shelf("Short listens", matches, empty: "No unfinished books with a known length under two hours.") {
                Self.length($0.book.duration)
            }
        case .resume:
            return shelf("Pick up where you stopped", saved.filter { !$0.book.finished && $0.book.inProgress },
                         empty: "No books in progress.") { entry in
                let book = entry.book
                if let elapsed = book.elapsed, elapsed >= 0, book.duration > elapsed, book.duration.isFinite {
                    return "\(Self.length(book.duration - elapsed)) left"
                }
                if book.track > 0 { return book.track == Int.max ? "In progress" : "Track \(book.track + 1)" }
                return "\(Self.length(book.position)) in"
            }
        case .similar, .summary:
            guard let seed else { return Result(title: mode.rawValue, detail: "Choose a book from your library.", picks: []) }
            if mode == .similar { return similar(to: seed, in: saved) }
            return try await LibrarySuggestionModel.summary(of: seed.book, generate: generate)
        case .list, .mood:
            let text = LibrarySuggestionModel.clean(query, limit: 60)
            let works = distinct(saved)
            if mode == .list && query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                return automaticList(works)
            }
            let terms = Self.terms(text)
            guard !terms.isEmpty else {
                return Result(title: mode.rawValue, detail: "Try a descriptive word like space or mystery.", picks: [])
            }
            let scored = works.map { ($0, Self.match($0.book, terms: terms)) }.sorted {
                $0.1.score == $1.1.score ? Entry.recent($0.0, $1.0) : $0.1.score > $1.1.score
            }
            let hits = scored.filter { $0.1.score > 0 }
            if mode == .mood, let generate {
                let candidates = moodCandidates(hits.map(\.0), others: scored.filter { $0.1.score == 0 }.map(\.0))
                if let result = try await LibrarySuggestionModel.mood(text, candidates: candidates.map(\.book),
                                                                      generate: generate) { return result }
            }
            let detail = hits.isEmpty ? "No keyword matches for “\(text)”." : "Books that mention “\(text)”."
            return Result(title: text.prefix(1).uppercased() + text.dropFirst(),
                          detail: (mode == .mood ? "Mood matching was unavailable. " : "") + detail,
                          picks: hits.prefix(8).map { $0.0.pick($0.1.reason) })
        }
    }

    private func distinct(_ entries: [Entry]) -> [Entry] {
        var seen = Set<String>()
        return entries.filter { seen.insert($0.work).inserted }
    }

    private func shelf(_ title: String, _ matches: [Entry], empty: String, reason: (Entry) -> String) -> Result {
        let works = distinct(matches)
        let detail = works.count > 12 ? "Showing 12 of \(works.count)." : ""
        return Result(title: title, detail: works.isEmpty ? empty : detail, picks: works.prefix(12).map { $0.pick(reason($0)) })
    }

    private func next() -> Result {
        let editions = Dictionary(grouping: books, by: \.work)
        let started = Set(books.filter(\.book.started).map(\.work))
        let finished = Set(books.filter(\.book.finished).map(\.work))
        // A second recording without metadata must never bypass a numbered edition's reading order.
        let works = editions.values.compactMap { rows -> Entry? in
            let positions = Set(rows.compactMap(\.number))
            guard positions.count <= 1 else { return nil }
            return rows.max { a, b in
                func priority(_ item: Entry) -> Int {
                    (item.numbered ? 4 : item.seriesKey == nil ? 0 : 2) + (item.book.saved ? 1 : 0)
                }
                return priority(a) < priority(b)
            }
        }
        var candidates: [Entry] = []
        for (series, entries) in Dictionary(grouping: works, by: \.seriesKey) {
            if series == nil || !entries.contains(where: \.numbered) {
                candidates += entries.filter { !started.contains($0.work) && !$0.numbered && $0.book.saved }
                continue
            }
            // Require one unambiguous work at every position, starting at one. Never jump over a gap,
            // a started book, or an earlier unfinished volume, even if a later volume is marked read.
            let main = entries.filter { $0.mainVolume != nil && !$0.authors.isEmpty }
            let volumes = Dictionary(grouping: main, by: \.mainVolume)
            let lastFinished = main.filter { finished.contains($0.work) }.compactMap(\.mainVolume).max() ?? 0
            var expected = 1.0
            while let rows = volumes[expected], rows.count == 1, let entry = rows.first {
                if finished.contains(entry.work) { expected += 1; continue }
                if expected > lastFinished && entry.book.saved && !started.contains(entry.work) { candidates.append(entry) }
                break
            }
        }
        let ranked = candidates.map { entry -> (entry: Entry, score: Int, reason: String) in
            let author = entry.authors.contains { followed.contains(Credit("author", $0)) }
            let series = followed.contains(Credit("series", entry.seriesName))
            let narrator = entry.narrators.contains { followed.contains(Credit("narrator", $0)) }
            let score = (author ? 5 : 0) + (series ? 4 : 0) + (narrator ? 2 : 0)
            let reason: String
            if let position = entry.mainVolume, position > 1 {
                reason = "Next in \(entry.seriesName) · Book \(position.formatted())"
            } else if author { reason = "Author you follow" }
            else if series { reason = "Series you follow" }
            else if narrator { reason = "Narrator you follow" }
            else if entry.mainVolume == 1 { reason = "Start \(entry.seriesName)" }
            else if entry.book.duration > 0 { reason = "Unstarted · \(Self.length(entry.book.duration))" }
            else { reason = "Unstarted" }
            return (entry, score, reason)
        }.sorted { $0.score == $1.score ? Entry.recent($0.entry, $1.entry) : $0.score > $1.score }
        var seen = Set<String>()
        let picks = ranked.filter { seen.insert($0.entry.seriesKey ?? $0.entry.work).inserted }
            .prefix(6).map { $0.entry.pick($0.reason) }
        return Result(title: "Recommended next", detail: picks.isEmpty ? "No new books ready to start." : "", picks: picks)
    }

    private func similar(to seed: Entry, in saved: [Entry]) -> Result {
        let others = saved.filter { $0.work != seed.work }
        let volumes = others.filter { seed.seriesKey != nil && $0.seriesKey == seed.seriesKey }.sorted { a, b in
            if a.number != b.number { return (a.number ?? .infinity) < (b.number ?? .infinity) }
            return a.book.title < b.book.title
        }
        let related = others.compactMap { entry -> (entry: Entry, score: Int, reason: String)? in
            guard seed.seriesKey == nil || entry.seriesKey != seed.seriesKey else { return nil }
            let author = !seed.authors.isDisjoint(with: entry.authors)
            let narrator = !seed.narrators.isDisjoint(with: entry.narrators)
            guard author || narrator else { return nil }
            let reason = author && narrator ? "Same author and narrator" : author ? "Same author" : "Same narrator"
            return (entry, (author ? 5 : 0) + (narrator ? 2 : 0), reason)
        }.sorted { $0.score == $1.score ? $0.entry.book.title < $1.entry.book.title : $0.score > $1.score }
        let reasons = Dictionary(uniqueKeysWithValues: related.map { ($0.entry.book.id, $0.reason) })
        return shelf("Similar to \(seed.book.title)", volumes + related.map(\.entry),
                     empty: "No other books share its author, series or narrator.") { entry in
            if let reason = reasons[entry.book.id] { return reason }
            return entry.seriesName + (entry.number.map { " · Book \($0.formatted())" } ?? "")
        }
    }

    private func automaticList(_ works: [Entry]) -> Result {
        var groups: [Credit: [Entry]] = [:]
        var labels: [Credit: String] = [:]
        for entry in works {
            for author in entry.credits {
                let key = Credit("author", author)
                groups[key, default: []].append(entry)
                labels[key] = author
            }
            if let series = entry.seriesKey, !entry.authors.isEmpty {
                let key = Credit("series", series)
                groups[key, default: []].append(entry)
                labels[key] = entry.seriesName
            }
        }
        func isFollowed(_ key: Credit) -> Bool { followed.contains(Credit(key.kind, labels[key] ?? "")) }
        let focus = groups.keys.filter { (groups[$0]?.count ?? 0) >= 2 }.sorted { a, b in
            if isFollowed(a) != isFollowed(b) { return isFollowed(a) }
            let counts = (groups[a]?.count ?? 0, groups[b]?.count ?? 0)
            if counts.0 != counts.1 { return counts.0 > counts.1 }
            return (a.name, a.kind) < (b.name, b.kind)
        }.first
        let label = LibrarySuggestionModel.clean(focus.flatMap { labels[$0] } ?? "", limit: 60)
        let name = label.isEmpty ? "Library picks" : label
        let matches = focus.flatMap { groups[$0] } ?? works
        let reason = focus.map {
            if isFollowed($0) { return $0.kind == "series" ? "Series you follow" : "Author you follow" }
            return $0.kind == "series" ? "In \(name)" : "By \(name)"
        } ?? "Recent in your library"
        return Result(title: name, detail: matches.isEmpty ? "Add a book to your library first." : "",
                      picks: matches.prefix(8).map { $0.pick(reason) })
    }

    private func moodCandidates(_ hits: [Entry], others: [Entry]) -> [Entry] {
        var candidates = Array(hits.prefix(12))
        if candidates.count == 12 { return candidates }
        var buckets: [String: [Entry]] = [:]
        var keys: [String] = []
        for entry in others {
            let key = entry.authors.sorted().first ?? entry.work
            if buckets[key] == nil { keys.append(key) }
            buckets[key, default: []].append(entry)
        }
        for round in 0..<12 {
            let before = candidates.count
            for key in keys {
                if candidates.count == 12 { return candidates }
                if let bucket = buckets[key], round < bucket.count { candidates.append(bucket[round]) }
            }
            if before == candidates.count { break }
        }
        return candidates
    }

    private static func length(_ seconds: Double) -> String {
        if seconds > 0 && seconds < 60 { return "Under 1 min" }
        return durationLabel(seconds)
    }

    private static let ignored = Set("the and for with some something like want need feel feeling book books listen listens audiobook audiobooks about that this very really".split(separator: " ").map(String.init))
    private static let suffixes: Set<String> = ["s", "es", "ed", "d", "ing", "y", "ly", "er", "est", "ness", "ful"]
    private static func terms(_ query: String) -> [String] {
        var seen = Set<String>()
        return Array(LibraryProjection.normalize(query).split(separator: " ").map(String.init)
            .filter { $0.count >= 3 && !ignored.contains($0) && seen.insert($0).inserted }.prefix(8))
    }

    private static func match(_ book: LibrarySuggestionBook, terms: [String]) -> (score: Int, reason: String) {
        let fields = [(book.title, 3, "title"), (book.series, 3, "series"), (book.author, 2, "author"),
                      (book.narrator, 1, "narrator"), (book.description, 1, "description")]
        var score = 0
        var reason = ""
        for (value, weight, label) in fields where !value.isEmpty {
            let words = value.folding(options: [.diacriticInsensitive, .caseInsensitive], locale: .current)
                .split { !$0.isLetter && !$0.isNumber }.map(String.init)
            for term in terms where words.contains(where: { word in
                word == term || (word.hasPrefix(term) && suffixes.contains(String(word.dropFirst(term.count)))) ||
                    (word.count >= 3 && term.hasPrefix(word) && suffixes.contains(String(term.dropFirst(word.count))))
            }) {
                score += weight
                if reason.isEmpty { reason = "“\(term)” in the \(label)" }
            }
        }
        return (score, reason)
    }
}
