import Foundation
import SwiftData

/// Exact saved-record status, independent of source title matching or recording-size metadata.
struct BookTransferPresentation {
    enum Route: Equatable { case http, torrent(String), cloud(String) }
    struct Entry {
        let bookID: String
        let recordID: PersistentIdentifier
        let createdAt: Date
        let route: Route
        let stage: String
        let progress: Double?
        let ready: Bool
        var failure: String? = nil
        var processing = false
    }
    let route: Route
    let stage: String
    let progress: Double?
    let audioMissing: Bool
    let failure: String?
    let processing: Bool
    static func nativeProgress(state: NativeTorrentState, byteProgress: Double?) -> Double? {
        guard state == .downloading, let byteProgress, byteProgress.isFinite, byteProgress > 0, byteProgress <= 1 else { return nil }
        return byteProgress
    }
    @MainActor static func play(_ book: LibraryBook, store: LibraryStore, player: PlaybackService) throws {
        guard let saved = store.books.first(where: { $0.id == book.id && $0.persistentModelID == book.persistentModelID }),
              store.hasAudio(saved) else {
            throw DownloadFailure.invalid("This recording is no longer available. Open the book to relink or download the audio again.")
        }
        let urls = store.urls(for: saved)
        if !player.matchesLocalAudio(bookID: saved.id, files: urls) {
            try player.load(bookID: saved.id, title: saved.title, urls: urls, trackIndex: saved.trackIndex,
                            positionSeconds: saved.positionSeconds, trackTitles: saved.tracks.map(\.title))
        }
        if store.libraryFinished(saved) { player.seek(trackIndex: 0, positionSeconds: 0) }
        player.play()
    }
    static func select(bookID: String, recordID: PersistentIdentifier, hasAudio: Bool, entries: [Entry]) -> Self? {
        guard !hasAudio, let entry = entries.filter({ $0.bookID == bookID && $0.recordID == recordID }).max(by: { $0.createdAt < $1.createdAt }) else { return nil }
        let fraction: Double? = entry.progress.flatMap { $0.isFinite && $0 > 0 && $0 <= 1 ? $0 : nil }
        return Self(route: entry.route, stage: entry.ready ? "Downloaded audio is missing from this device." : entry.stage, progress: entry.ready ? nil : fraction, audioMissing: entry.ready, failure: entry.failure, processing: entry.processing && !entry.ready)
    }
}

extension DownloadJob {
    /// Keep missing-file recovery visible. If another recording replaced this
    /// completed provider download, its own queue row or the saved book owns Play.
    @MainActor func isVisible(in library: LibraryStore) -> Bool {
        guard state == .ready else { return true }
        guard let saved = library.books.first(where: { $0.id == bookID && $0.persistentModelID == libraryRecordID }),
              !saved.canReceiveNewAudio else { return false }
        if acquisitionProvider == "torbox", let directory = torBoxAudioDirectory {
            return saved.audioDirectory == directory && targetRecordingIdentity == saved.sourceSeed.recordingID
        }
        guard requiresProviderRefresh else { return true }
        let sameRecording = targetRecordingIdentity.map { $0 == saved.sourceSeed.recordingID } ?? true
        return (sameRecording && library.acquisitionSourceID(for: bookID) == sourceID) || !library.hasAudio(saved)
    }

    /// Percent, bytes and ETA refer to the same file. Verification and publication
    /// have no byte-based estimate, even if the last file reached its full size.
    func progressSummary(bytesPerSecond: Int64? = nil, remainingSeconds: Int? = nil) -> String? {
        func bytes(_ value: Int64) -> String { ByteCountFormatter.string(fromByteCount: value, countStyle: .file) }
        var facts: [String] = []
        if let progress {
            facts.append(progress < 0.01 ? "<1%" : "\(Int(progress * 100))%")
        }
        if state == .downloading, streamKind == nil, receivedBytes > 0 {
            if let expectedBytes, expectedBytes >= receivedBytes {
                facts.append("\(bytes(receivedBytes)) of \(bytes(expectedBytes))")
            } else {
                facts.append("\(bytes(receivedBytes)) received")
            }
            if let bytesPerSecond, bytesPerSecond > 0 { facts.append("\(bytes(bytesPerSecond))/s") }
            if let remainingSeconds, remainingSeconds > 0, let expectedBytes, expectedBytes > receivedBytes {
                let duration = DownloadRemainingTimeEstimator.durationLabel(seconds: remainingSeconds)
                facts.append(fileCount > 1 ? "About \(duration) left in this \(streamFormat == nil ? "file" : "part")" : "About \(duration) left in this step")
            }
        } else if state != .ready, completedFiles > 0, fileCount > 1, state != .checking, state != .downloading {
            facts.append("\(completedFiles) of \(fileCount) \(streamFormat == nil ? "files" : "parts") checked")
        }
        return facts.isEmpty ? nil : facts.joined(separator: " · ")
    }
}
