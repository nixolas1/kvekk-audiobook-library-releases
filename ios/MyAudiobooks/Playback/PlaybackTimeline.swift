import AVFoundation
import Foundation

struct PlaybackChapter: Identifiable, Equatable, Sendable {
    var id: String { "\(trackIndex):\(startSeconds)" }
    var title: String
    var trackIndex: Int
    var startSeconds: Double
    var endSeconds: Double
    var durationSeconds: Double { max(0, endSeconds - startSeconds) }
}

enum PlaybackTimeline {
    static func remaining(position: Double?, duration: Double?, rate: Double, adjustForRate: Bool) -> Double? {
        guard let position, let duration, position.isFinite, duration.isFinite, duration > 0 else { return nil }
        let divisor = adjustForRate && rate.isFinite && rate > 0 ? rate : 1
        return max(0, duration - max(0, position)) / divisor
    }

    static func cleanTitle(_ title: String) -> String {
        String(title.components(separatedBy: .whitespacesAndNewlines.union(.controlCharacters))
            .filter { !$0.isEmpty }.joined(separator: " ").prefix(200))
    }

    static func chapters(track: Int, filename: String, duration: Double,
                         raw: [(String, Double)]) -> [PlaybackChapter] {
        guard duration.isFinite, duration > 0 else { return [] }
        let sorted = raw.filter { $0.1.isFinite && $0.1 < duration }
            .map { (cleanTitle($0.0), max(0, $0.1)) }.sorted { $0.1 < $1.1 }
        var unique: [(String, Double)] = []
        for entry in sorted.prefix(5000) {
            if let last = unique.last, abs(last.1 - entry.1) < 0.001 {
                if last.0.isEmpty && !entry.0.isEmpty { unique[unique.count - 1] = entry }
            } else { unique.append(entry) }
        }
        if unique.isEmpty { unique = [(cleanTitle(filename), 0)] }
        return unique.enumerated().map { index, entry in
            PlaybackChapter(title: entry.0.isEmpty ? "Chapter \(index + 1)" : entry.0,
                trackIndex: track, startSeconds: index == 0 ? 0 : entry.1,
                endSeconds: index + 1 < unique.count ? unique[index + 1].1 : duration )
        }
    }

    static func absolute(track: Int, seconds: Double, durations: [Double]) -> Double? {
        guard durations.indices.contains(track), durations.allSatisfy({ $0.isFinite && $0 > 0 }), seconds.isFinite else { return nil }
        return durations.prefix(track).reduce(0, +) + min(max(0, seconds), durations[track])
    }

    static func location(absolute: Double, durations: [Double]) -> (track: Int, seconds: Double)? {
        guard !durations.isEmpty, absolute.isFinite, durations.allSatisfy({ $0.isFinite && $0 > 0 }) else { return nil }
        var remaining = max(0, absolute)
        for (index, duration) in durations.enumerated() {
            if remaining < duration || index == durations.count - 1 {
                return (index, min(remaining, duration))
            }
            remaining -= duration
        }
        return nil
    }

    static func chapterIndex(chapters: [PlaybackChapter], track: Int, seconds: Double) -> Int? {
        chapters.indices.last { chapters[$0].trackIndex == track && chapters[$0].startSeconds <= seconds + 0.001 }
            ?? chapters.indices.first { chapters[$0].trackIndex == track }
    }

    static func rewindSeconds(pauseSeconds: Double, enabled: Bool, maximum: Int, maxPauseMinutes: Int = 60) -> Double {
        guard enabled, maximum > 0, pauseSeconds.isFinite, pauseSeconds >= 10 else { return 0 }
        let cap = Double(min(maximum, 60))
        let threshold = Double(PlaybackPreferences.snappedPauseMinutes(maxPauseMinutes) * 60)
        let fraction = min(pauseSeconds, threshold) / threshold
        return min(cap, max(1, (cap * log(1 + 24 * fraction) / log(25)).rounded()))
    }

    static func fadeGain(remaining: Double, fadeSeconds: Int) -> Float {
        guard fadeSeconds > 0 else { return 1 }
        return Float(min(1, max(0, remaining / Double(fadeSeconds))))
    }
}

enum ChapterLoader {
    static func load(url: URL, track: Int, duration: Double, fallbackTitle: String? = nil,
                     preferredLanguages: [String] = Locale.preferredLanguages) async -> [PlaybackChapter] {
        let asset = AVURLAsset(url: url)
        var raw: [(String, Double)] = []
        var groups = (try? await asset.loadChapterMetadataGroups(bestMatchingPreferredLanguages: preferredLanguages)) ?? []
        if groups.isEmpty, let locales = try? await asset.load(.availableChapterLocales) {
            // QuickTime text chapters can declare 'und'. Use the asset's actual locale;
            // preferred-language lookup is allowed to return no matching groups.
            for locale in locales.prefix(16) where !Task.isCancelled {
                groups = (try? await asset.loadChapterMetadataGroups(withTitleLocale: locale, containingItemsWithCommonKeys: [])) ?? []
                if !groups.isEmpty { break }
            }
        }
        if !Task.isCancelled {
            for group in groups.prefix(5000) {
                let item = AVMetadataItem.metadataItems(from: group.items, filteredByIdentifier: .commonIdentifierTitle).first
                var title = ""
                if let item, let value = try? await item.load(.stringValue) { title = value }
                raw.append((title, group.timeRange.start.seconds))
            }
        }
        return PlaybackTimeline.chapters(track: track, filename: fallbackTitle ?? url.deletingPathExtension().lastPathComponent,
                                         duration: duration, raw: raw)
    }
}

struct PlayerEntranceState {
    private var selectedBookID: String?
    mutating func consume(bookID: String?) -> Bool {
        guard let bookID, bookID != selectedBookID else { return false }
        selectedBookID = bookID
        return true
    }
}
