import Foundation
import UIKit

/// Presentation only. PlaybackService and the library keep their original source positions.
struct CarPlayChapterClock {
    let chapter: PlaybackChapter
    let elapsed: Double

    init?(chapter: PlaybackChapter, track: Int, seconds: Double, trackDuration: Double) {
        guard track >= 0, chapter.trackIndex == track, seconds.isFinite, trackDuration.isFinite,
              chapter.startSeconds.isFinite, chapter.endSeconds.isFinite, chapter.startSeconds >= 0,
              chapter.endSeconds > chapter.startSeconds, chapter.endSeconds <= trackDuration else { return nil }
        self.chapter = chapter
        elapsed = min(chapter.durationSeconds, max(0, seconds - chapter.startSeconds))
    }

    func trackPosition(for elapsed: Double) -> Double? {
        guard elapsed.isFinite else { return nil }
        return chapter.startSeconds + min(chapter.durationSeconds, max(0, elapsed))
    }
}

/// Hold the actual chapter boundaries shown to the driver. An index alone can refer to
/// another book, or to a temporary file-level chapter while metadata is loading.
struct CarPlayChapterTarget {
    let book: CarPlayBook
    let index: Int
    let chapter: PlaybackChapter
}

@MainActor final class CarPlayLibrary {
    let store: LibraryStore
    let player: PlaybackService
    let covers: UserCoverStore?
    private let probe = CarPlayAudioProbe()

    init(store: LibraryStore, player: PlaybackService, covers: UserCoverStore?) {
        self.store = store
        self.player = player
        self.covers = covers
    }

    func catalog() async -> CarPlayCatalog {
        let candidates = store.books.compactMap { CarPlayBook($0, store: store) }
        return await probe.catalog(candidates)
    }

    func savedCover(for book: CarPlayBook) async -> UIImage? {
        if let local = await covers?.image(bookID: book.id) { return local }
        guard !Task.isCancelled, let url = book.artwork else { return nil }
        return await BookArtworkLoader.shared.cachedImage(for: url)?.image
    }

    func isCurrent(_ book: CarPlayBook) -> Bool {
        !player.isCasting && player.matchesLocalAudio(bookID: book.id, files: book.files)
    }

    func prepare(_ row: CarPlayBook) throws {
        guard !player.isCasting, let book = row.resolve(in: store) else { throw LibraryError.staleAttachment }
        // Tapping an already playing row must never rewind to its last disk checkpoint.
        if !isCurrent(row) {
            let finished = store.libraryFinished(book)
            let position = finished || !book.positionSeconds.isFinite ? 0 : book.positionSeconds
            try player.load(bookID: book.id, title: book.title, urls: row.files,
                            trackIndex: finished ? 0 : book.trackIndex, positionSeconds: position,
                            trackTitles: row.tracks.map(\.title))
        }
        let coverKey = covers?.coverURL(bookID: row.id)?.lastPathComponent ?? row.artwork?.absoluteString
        player.updateNowPlayingMetadata(bookID: row.id, author: row.author, coverURL: nil,
            localCoverID: coverKey, loadLocalCover: { [weak self] in await self?.savedCover(for: row) })
    }

    /// A nil offset is an explicit chapter selection. Scrubbing is valid only for the
    /// currently presented chapter and never changes whether the player is paused.
    func seek(_ target: CarPlayChapterTarget, elapsed: Double? = nil) -> Bool {
        let chapter = target.chapter
        guard isCurrent(target.book), !player.chapterLoading, target.book.resolve(in: store) != nil,
              player.chapters.indices.contains(target.index), player.chapters[target.index] == chapter,
              player.trackDurations.indices.contains(chapter.trackIndex),
              let clock = CarPlayChapterClock(chapter: chapter, track: chapter.trackIndex,
                  seconds: chapter.startSeconds, trackDuration: player.trackDurations[chapter.trackIndex]) else { return false }
        if let elapsed {
            guard player.currentChapterIndex == target.index, let seconds = clock.trackPosition(for: elapsed) else { return false }
            player.seek(trackIndex: chapter.trackIndex, positionSeconds: seconds)
        } else {
            player.selectChapter(target.index)
        }
        return player.currentTrackIndex == chapter.trackIndex && player.errorMessage == nil
    }
}
