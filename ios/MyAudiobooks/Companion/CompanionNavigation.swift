import Foundation

struct CompanionIndex: Codable, Sendable {
    enum Section: String, Codable, CaseIterable, Sendable {
        case front = "Front matter", body = "Chapters", end = "End matter"
    }
    struct Document: Codable, Sendable {
        let path: String
        let title: String
        let wordCount: Int
        var section: Section
    }
    struct Chapter: Codable, Identifiable, Sendable {
        let id: Int
        let document: Int
        let fragment: String?
        let title: String
        let level: Int
    }
    struct Illustration: Codable, Identifiable, Sendable, Equatable {
        enum Kind: String, Codable, Sendable { case cover, illustration, decoration }
        let id: Int
        let document: Int
        let ordinal: Int
        let chapter: Int
        let path: String
        let kind: Kind
        let width: Int
        let height: Int
        let alt: String
        let caption: String

        var description: String {
            if !caption.isEmpty { return caption }
            if !alt.isEmpty { return alt }
            return kind == .cover ? "Cover" : "Illustration"
        }
    }

    let title: String
    let author: String
    let documents: [Document]
    let chapters: [Chapter]
    let images: [Illustration]

    var gallery: [Illustration] { images.filter { $0.kind != .decoration } }
    var hasInteriorArt: Bool { images.contains { $0.kind == .illustration && documents[$0.document].section == .body } }

    func nearby(_ chapter: Int) -> [Illustration] {
        let sorted = gallery.sorted { a, b in
            let left = abs(a.chapter - chapter), right = abs(b.chapter - chapter)
            return left == right ? a.id < b.id : left < right
        }
        return Array(sorted.prefix(12))
    }

    /// Always address an occurrence, not an asset. A map may appear at several story locations.
    func occurrence(document: Int, ordinal: Int) -> Illustration? {
        images.first { $0.document == document && $0.ordinal == ordinal }
    }

    func chapter(document: Int, fragment: String?) -> Int? {
        chapters.first { $0.document == document && $0.fragment == fragment }?.id ??
            chapters.first { $0.document == document }?.id
    }
}

struct CompanionAudioLocation: Equatable, Sendable {
    let title: String
    let index: Int
    let count: Int
    var approximateFraction: Double? = nil
}

struct CompanionChapterMatch: Equatable, Sendable {
    let chapter: Int
    let approximate: Bool
}

enum CompanionMatcher {
    private static let numbers = ["zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten",
                                   "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen",
                                   "nineteen", "twenty"]
    private static let values: [String: Int] = ["i": 1, "v": 5, "x": 10, "l": 50, "c": 100, "d": 500, "m": 1000]
    private static let stop: Set<String> = ["the", "a", "an", "of", "and", "to", "in", "on"]

    static func words(_ text: String) -> [String] {
        text.folding(options: [.caseInsensitive, .diacriticInsensitive], locale: Locale(identifier: "en_US_POSIX"))
            .split { !$0.isLetter && !$0.isNumber }.map(String.init)
    }

    private static func number(_ token: String) -> Int? {
        if let value = Int(token) { return value }
        if let value = numbers.firstIndex(of: token) { return value }
        guard !token.isEmpty, token.utf8.count <= 15,
              token.range(of: #"^m{0,3}(cm|cd|d?c{0,3})(xc|xl|l?x{0,3})(ix|iv|v?i{0,3})$"#,
                          options: .regularExpression) != nil else { return nil }
        var value = 0, previous = 0
        for character in token.reversed() {
            guard let n = values[String(character)] else { return nil }
            value += n < previous ? -n : n
            previous = n
        }
        return value
    }

    static func looksLikeChapter(_ title: String) -> Bool {
        guard let first = words(title).first else { return false }
        return ["chapter", "part", "book", "prologue", "epilogue", "interlude"].contains(first) || number(first) != nil
    }

    private static func tokens(_ title: String) -> [String] {
        var parts = words(String(title.prefix(512)))
        if parts.count >= 2, ["chapter", "part", "book"].contains(parts[0]), number(parts[1]) != nil {
            parts.removeFirst()
        }
        if let first = parts.first, let n = number(first) { parts[0] = String(n) }
        return parts
    }

    static func score(_ audio: String, _ label: String) -> Double { score(tokens(audio), tokens(label)) }

    private static func score(_ a: [String], _ b: [String]) -> Double {
        guard !a.isEmpty, !b.isEmpty else { return 0 }
        if a == b { return 1 }
        if let left = Int(a[0]), let right = Int(b[0]), left != right { return 0 }
        let l = Set(a).subtracting(stop), r = Set(b).subtracting(stop)
        guard !l.isEmpty, !r.isEmpty else { return 0 }
        let overlap = Double(l.intersection(r).count) / Double(l.union(r).count)
        return overlap * 0.7 + (l.isSubset(of: r) || r.isSubset(of: l) ? 0.3 : 0)
    }

    static func match(_ audio: CompanionAudioLocation, in book: CompanionIndex) -> CompanionChapterMatch {
        let main = book.chapters.filter { book.documents[$0.document].section == .body }
        let choices = main.isEmpty ? book.chapters : main
        guard !choices.isEmpty else { return CompanionChapterMatch(chapter: 0, approximate: true) }
        var fraction = (Double(audio.index) + 0.5) / Double(max(1, audio.count))
        if let value = audio.approximateFraction, value.isFinite { fraction = value }
        let expected = choices[min(choices.count - 1, Int(min(1, max(0, fraction)) * Double(choices.count)))].id
        let normalized = tokens(audio.title)
        var best = expected, bestScore = 0.0
        for chapter in book.chapters {
            let candidate = score(normalized, tokens(chapter.title))
            if candidate > bestScore || (candidate == bestScore && abs(chapter.id - expected) < abs(best - expected)) {
                best = chapter.id
                bestScore = candidate
            }
        }
        return bestScore >= 0.45 ? CompanionChapterMatch(chapter: best, approximate: false)
                                 : CompanionChapterMatch(chapter: expected, approximate: true)
    }
}

/// A new jump is distinct even if it targets the chapter already on screen. Merely
/// presenting or paging the illustration viewer makes no jump, preserving scroll position.
struct CompanionNavigation: Equatable {
    private(set) var chapter: Int
    private(set) var pictureOrdinal: Int?
    private(set) var fragment: String?
    private(set) var sequence = 0
    private(set) var following = true

    init(chapter: Int) { self.chapter = chapter }

    mutating func go(_ target: Int, in index: CompanionIndex, picture: Int? = nil, fragment: String? = nil) {
        guard index.chapters.indices.contains(target) else { return }
        chapter = target
        pictureOrdinal = picture
        self.fragment = fragment
        sequence &+= 1
    }

    mutating func show(_ picture: CompanionIndex.Illustration, in index: CompanionIndex) {
        go(picture.chapter, in: index, picture: picture.ordinal)
    }

    mutating func setFollowing(_ value: Bool, listening: Int?, in index: CompanionIndex) {
        following = value
        if value, let listening { go(listening, in: index) }
    }

    mutating func audioChanged(_ listening: Int?, in index: CompanionIndex) {
        if following, let listening, listening != chapter { go(listening, in: index) }
    }
}
