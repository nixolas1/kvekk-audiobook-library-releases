import Foundation

extension LibraryBook {
    /// A restored backup or a verified deletion leaves track metadata with empty filenames.
    /// A missing file on disk is not proof of deletion. Older records retaining a filename or
    /// directory stay protected until an explicit relink or a verified deletion.
    var canReceiveNewAudio: Bool {
        guard audioDirectory == nil, let references = try? decodedAudioReferences() else { return false }
        return references.allSatisfy { $0.filename.isEmpty }
    }

    /// The general tracks accessor treats unreadable metadata as an empty array for display.
    /// A writer must distinguish that fallback from a recording that genuinely has no files.
    func decodedAudioReferences() throws -> [AudioTrack] {
        guard let tracks = try? JSONDecoder().decode([AudioTrack].self, from: tracksData),
              tracks.allSatisfy({ $0.duration.isFinite && $0.duration >= 0 && $0.sizeBytes >= 0 }) else {
            throw LibraryError.unsafePath
        }
        return tracks
    }

    /// A prior edition on this provider must be reacquired by recording ID and marketplace.
    /// A separate metadata source can still target a matching provider offer.
    func matchesRedownload(_ offer: SourceBook) -> Bool {
        guard canReceiveNewAudio, !tracks.isEmpty else { return true }
        let saved = sourceSeed
        if saved.sourceID == offer.sourceID || (saved.isAudibleRecording && offer.isAudibleRecording) {
            guard saved.recordingID == offer.recordingID else { return false }
        }
        if let isbn = saved.isbn, let offeredISBN = offer.isbn, isbn != offeredISBN { return false }
        return saved.matchesDetailOffer(offer)
    }
}

/// Precompute offsets once, including for recordings with many bookmarks. Stop at an unknown
/// duration instead of guessing the starting time of a later track.
struct RedownloadTimeline {
    private let previousStarts: [Double]
    private let ends: [Double]

    init(previous: [AudioTrack], next: [AudioTrack]) {
        var starts: [Double] = [], elapsed = 0.0
        for track in previous {
            starts.append(elapsed)
            guard track.duration.isFinite, track.duration > 0 else { break }
            elapsed += track.duration
        }
        previousStarts = starts
        elapsed = 0
        ends = next.map { elapsed += $0.duration; return elapsed }
    }

    func map(_ location: PlaybackLocation) -> PlaybackLocation? {
        guard previousStarts.indices.contains(location.trackIndex), !ends.isEmpty,
              location.positionSeconds >= 0 else { return nil }
        let elapsed = previousStarts[location.trackIndex] + location.positionSeconds
        guard elapsed.isFinite else { return nil }
        var low = 0, high = ends.count - 1
        while low < high {
            let mid = (low + high) / 2
            if elapsed < ends[mid] { high = mid } else { low = mid + 1 }
        }
        let start = low > 0 ? ends[low - 1] : 0
        return PlaybackLocation(trackIndex: low, positionSeconds: min(ends[low], elapsed) - start,
                                chapterTitle: location.chapterTitle)
    }
}
