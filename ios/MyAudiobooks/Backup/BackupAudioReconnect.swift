import Foundation
import AVFoundation

struct BackupReconnectTrack: Equatable, Sendable { let name: String; let bytes: Int64; let duration: Double }
struct BackupReconnectCandidate: Identifiable, Sendable {
    let id: String
    let title: String
    let recordIdentity: String
    let expected: [AudioTrack]
    let files: [URL]
    let fileStamps: [URL: AudioDeletionStamp]
}
enum BackupAudioReconnect {
    /// A full ordered signature, never a title-only or partial-recording match.
    static func uniqueMatches(expected: [[BackupReconnectTrack]], groups: [[BackupReconnectTrack]]) -> [Int: Int] {
        var proposed: [Int: Int] = [:]
        for (index, tracks) in expected.enumerated() where !tracks.isEmpty && tracks.allSatisfy({ $0.bytes > 0 }) {
            let matches = groups.indices.filter { group in
                let files = groups[group]
                guard files.count == tracks.count, Set(files.map(\.name)).count == files.count else { return false }
                return tracks.allSatisfy { track in
                    files.filter { $0.name == track.name && $0.bytes == track.bytes &&
                        (track.duration <= 0 || ($0.duration > 0 && abs($0.duration - track.duration) <= 0.02)) }.count == 1
                }
            }
            if matches.count == 1 { proposed[index] = matches[0] }
        }
        return proposed.filter { pair in proposed.values.filter { $0 == pair.value }.count == 1 }
    }
    @MainActor static func review(root: URL, library: LibraryStore) async throws -> [BackupReconnectCandidate] {
        let missing = library.books.filter { !$0.tracks.isEmpty && $0.tracks.allSatisfy { $0.filename.isEmpty } }
        let snapshots = missing.map { ($0.id, $0.title, $0.tracks, String(describing: $0.persistentModelID)) }
        let result = try await FolderScanner().scan(root: root, excluding: library.audioRoot)
        let groups = result.groups.map { group in group.files.map { root.appending(path: $0.relativePath) } }
        let worker = Task.detached(priority: .userInitiated) {
            let stamps = try Dictionary(uniqueKeysWithValues: groups.flatMap { $0 }.map { ($0, try AudioFileDeletion.stamp($0)) })
            let signatures = try groups.map { files in try files.map { url in
                try Task.checkCancellation()
                let file = try AVAudioFile(forReading: url)
                return BackupReconnectTrack(name: url.lastPathComponent, bytes: Int64(try url.resourceValues(forKeys: [.fileSizeKey]).fileSize ?? 0), duration: Double(file.length) / file.processingFormat.sampleRate)
            } }
            guard try stamps.allSatisfy({ try AudioFileDeletion.stamp($0.key) == $0.value }) else { throw LibraryError.staleAttachment }
            return (signatures, stamps)
        }
        let checked = try await withTaskCancellationHandler { try await worker.value } onCancel: { worker.cancel() }
        try Task.checkCancellation()
        let signatures = checked.0
        let matches = uniqueMatches(expected: snapshots.map { $0.2.map { BackupReconnectTrack(name: $0.originalFilename ?? $0.title, bytes: $0.sizeBytes, duration: $0.duration) } }, groups: signatures)
        return matches.sorted { $0.key < $1.key }.map { index, group in
            let value = snapshots[index]
            let ordered = value.2.compactMap { track in groups[group].first { $0.lastPathComponent == (track.originalFilename ?? track.title) } }
            return BackupReconnectCandidate(id: value.0, title: value.1, recordIdentity: value.3, expected: value.2, files: ordered, fileStamps: Dictionary(uniqueKeysWithValues: ordered.map { ($0, checked.1[$0]!) }))
        }
    }
    @MainActor static func reconnect(_ candidate: BackupReconnectCandidate, library: LibraryStore) async throws {
        guard let book = library.books.first(where: { $0.id == candidate.id }), book.tracks == candidate.expected, String(describing: book.persistentModelID) == candidate.recordIdentity, candidate.fileStamps.allSatisfy({ (try? AudioFileDeletion.stamp($0.key)) == $0.value }) else { throw LibraryError.staleAttachment }
        let record = book.persistentModelID
        try await library.attachDownloadedAudio(zip(candidate.files, candidate.expected).map { url, track in
            DownloadedAudioFile(url: url, title: track.title, filename: track.originalFilename ?? track.title)
        }, to: book.id, stillCurrent: {
            !Task.isCancelled && candidate.fileStamps.allSatisfy { (try? AudioFileDeletion.stamp($0.key)) == $0.value } && library.books.contains { $0.id == candidate.id && $0.persistentModelID == record && $0.tracks == candidate.expected }
        })
    }
}
