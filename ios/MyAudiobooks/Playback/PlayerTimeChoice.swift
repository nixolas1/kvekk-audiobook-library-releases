import Foundation

/// Raw values match Android's portable PlayerTime contract.
enum PlayerTimeChoice: String, Codable, CaseIterable, Identifiable, Sendable {
    case chapterElapsed = "CHAPTER_ELAPSED", chapterRemaining = "CHAPTER_REMAINING", chapterDuration = "CHAPTER_DURATION"
    case bookElapsed = "BOOK_ELAPSED", bookRemaining = "BOOK_REMAINING", bookDuration = "BOOK_DURATION", hidden = "HIDDEN"
    var id: String { rawValue }
    var label: String {
        switch self {
        case .chapterElapsed: return "Chapter elapsed"
        case .chapterRemaining: return "Chapter remaining"
        case .chapterDuration: return "Chapter duration"
        case .bookElapsed: return "Book elapsed"
        case .bookRemaining: return "Book remaining"
        case .bookDuration: return "Book duration"
        case .hidden: return "Nothing"
        }
    }
    func text(chapterElapsed: Double, chapterDuration: Double?, bookElapsed: Double?, bookDuration: Double?, speed: Double, listeningTime: Bool) -> String {
        func known(_ value: Double?) -> Double? { value.flatMap { $0.isFinite && $0 >= 0 ? $0 : nil } }
        func clock(_ value: Double?) -> String { known(value).map(clockLabel) ?? "--:--" }
        func remaining(_ duration: Double?, _ elapsed: Double?) -> Double? {
            guard let duration = known(duration), let elapsed = known(elapsed) else { return nil }
            let rate = listeningTime && speed.isFinite && speed > 0 ? speed : 1
            return max(0, duration - elapsed) / rate
        }
        switch self {
        case .chapterElapsed: return clock(max(0, chapterElapsed))
        case .chapterRemaining: return remaining(chapterDuration, chapterElapsed).map { "−" + clockLabel($0) } ?? "--:--"
        case .chapterDuration: return clock(chapterDuration)
        case .bookElapsed: return clock(bookElapsed)
        case .bookRemaining: return remaining(bookDuration, bookElapsed).map { clockLabel($0) + " left" } ?? "--:--"
        case .bookDuration: return clock(bookDuration)
        case .hidden: return ""
        }
    }
}
