import Foundation
import SwiftData

struct NativeTorrentFile: Codable, Equatable, Sendable {
    let index: Int
    let path: String
    let bytes: Int64
    var isAudio: Bool {
        ["mp3", "m4a", "m4b", "aac", "wav", "flac", "aiff", "aif", "caf", "opus", "ogg", "oga"].contains(URL(fileURLWithPath: path).pathExtension.lowercased())
    }
}
struct NativeTorrentMetadata: Codable, Equatable, Sendable {
    let name: String
    let infoHash: String
    let files: [NativeTorrentFile]
    let torrentData: Data
    var peerHints: [String] = []
    var totalBytes: Int64 { files.reduce(0) { total, file in let (sum, overflow) = total.addingReportingOverflow(max(0, file.bytes)); return overflow ? Int64.max : sum } }
}
struct NativeTorrentProgress: Sendable {
    let totalBytes: Int64
    let selectedBytes: Int64
    let selectedCompletedBytes: Int64
    let downloadedBytes: Int64
    let verifiedComplete: Bool
    var checkingSavedPieces: Bool = false
    var wantedDoneBytes: Int64? = nil
    var wantedTotalBytes: Int64? = nil
}
extension NativeTorrentProgress {
    /// Network wanted bytes include partial pieces and boundary bytes, never a claim
    /// that those bytes have passed the selected-file verification gate.
    var systemProgress: (completed: Int64, total: Int64) {
        if let total = wantedTotalBytes, total > 0, let done = wantedDoneBytes {
            return (min(total, max(0, done)), total)
        }
        let total = max(1, selectedBytes)
        return (min(total, max(0, selectedCompletedBytes)), total)
    }
}
/// Real byte-scale network work plus reserved validation/attachment milestones.
/// Avoid reducing a multi-GB transfer to only 8,000 observable increments.
struct NativeTorrentWorkBudget: Sendable {
    let network: Int64
    let total: Int64
    init(selectedBytes: Int64) {
        network = min(Int64.max / 2, max(1, selectedBytes))
        total = network + max(1, network / 4)
    }
    func networkCompleted(done: Int64, total wanted: Int64) -> Int64 {
        guard wanted > 0 else { return 0 }
        if wanted == network { return min(network, max(0, done)) }
        return min(network, max(0, Int64(Double(min(wanted, max(0, done))) / Double(wanted) * Double(network))))
    }
    func phaseCompleted(_ tenThousandths: Int64) -> Int64 {
        min(total, max(0, Int64(Double(min(10000, max(0, tenThousandths))) / 10000 * Double(total))))
    }
}

protocol NativeTorrentEngineProtocol: Sendable {
    func fetchMetadata(magnet: String, directory: URL, timeoutSeconds: Int) async throws -> NativeTorrentMetadata
    func download(metadata: NativeTorrentMetadata, magnet: String, infoHash: String, directory: URL, resumeURL: URL, selected: Set<Int>, generation: UUID,
                  onProgress: @escaping @Sendable (NativeTorrentProgress) -> Void) async throws -> [NativeTorrentFile]
    /// Stop networking/file writes and atomically checkpoint resume state + peer hints before returning.
    func cancel() async
}
enum NativeTorrentError: Error, LocalizedError {
    case invalidMagnet, invalidMetadata, unsafePath, unavailable, metadataTimeout, cancelled, failed, storage, staleBook
    case conflictingDestination, audioAlreadyAttached
    var errorDescription: String? {
        switch self {
        case .invalidMagnet: "Choose a magnet with a valid BitTorrent info hash."
        case .invalidMetadata: "The torrent metadata or selected files changed. Your library was kept."
        case .unsafePath: "This torrent contains unsafe file paths. No audio was attached."
        case .unavailable: "The native torrent engine is unavailable in this build."
        case .metadataTimeout: "Torrent information did not arrive within 90 seconds. Retry when peers are available."
        case .cancelled: "The torrent was paused. Completed pieces have been kept."
        case .failed: "The torrent could not finish. Existing library audio was kept."
        case .storage: "The torrent record could not be saved. Existing files were kept."
        case .staleBook: "This library record was removed or changed. The torrent cannot attach audio."
        case .conflictingDestination: "This torrent already has a transfer for another book or recording. Review it in Torrent Downloads."
        case .audioAlreadyAttached: "This book already has audio or file references. Check its files before downloading again."
        }
    }
}
enum NativeTorrentState: String, Codable, Sendable {
    case metadata, choosing, queued, downloading, checking, saving, paused, failed, cancelled, ready
    var isActive: Bool { [.metadata, .downloading, .checking, .saving].contains(self) }
}
enum NativeTorrentPauseReason: String, Codable, Sendable {
    case manual, waitingForBackground, backgroundUnavailable, backgroundTaskEnded, network, storage, interrupted
    var message: String {
        switch self {
        case .waitingForBackground: "Waiting for iOS to allow background continuation. Saved pieces are kept. You can pause or cancel this request."
        case .manual: "Paused by you. Resume to check saved pieces and continue."
        case .backgroundUnavailable: "Paused because background continuation was unavailable. Keep the app open and resume to continue."
        case .backgroundTaskEnded: "Background continuation ended or was cancelled. Resume to check saved pieces and continue."
        case .network: "Paused because this network is not allowed. Resume on an allowed network."
        case .storage: "Paused because storage could not be prepared. Check free space and resume."
        case .interrupted: "Interrupted when the app closed. Resume to check saved pieces and continue."
        }
    }
}
struct NativeTorrentJob: Codable, Identifiable, Sendable {
    let id: String
    let bookID: String
    let libraryRecordID: PersistentIdentifier
    let title: String
    let createdAt: Date
    let magnet: String // Installation-local only; never diagnostics, task descriptions, or portable backups.
    let infoHash: String
    var generation: UUID
    var state: NativeTorrentState
    var metadata: NativeTorrentMetadata?
    var acquisitionBook: SourceBook? = nil
    // Optional for transfers admitted by previous app versions.
    var targetRecordingID: String? = nil
    var savedAudioDirectory: String? = nil
    var selectedIndices: Set<Int> = []
    var totalBytes: Int64 = 0
    var selectedBytes: Int64 = 0
    var selectedCompletedBytes: Int64 = 0
    var downloadedBytes: Int64 = 0
    var errorMessage: String?
    var pauseReason: NativeTorrentPauseReason? = nil
    var verifiedPayloadComplete: Bool? = nil
    var progress: Double? { selectedBytes > 0 ? min(1, max(0, Double(selectedCompletedBytes) / Double(selectedBytes))) : nil }
}
