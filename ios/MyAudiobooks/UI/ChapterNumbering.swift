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
}
