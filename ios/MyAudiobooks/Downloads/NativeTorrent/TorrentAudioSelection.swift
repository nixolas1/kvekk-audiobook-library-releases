import Foundation

/// Only nonempty supported audio is selectable; metadata changes discard stale indices.
enum TorrentAudioSelection {
    static func eligible(_ files: [NativeTorrentFile]) -> Set<Int> {
        Set(files.filter { $0.isAudio && $0.bytes > 0 }.map(\.index))
    }
    static func sanitized(_ selection: Set<Int>, files: [NativeTorrentFile]) -> Set<Int> {
        selection.intersection(eligible(files))
    }
}
