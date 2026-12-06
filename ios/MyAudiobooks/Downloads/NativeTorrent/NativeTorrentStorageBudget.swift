import Foundation

struct NativeTorrentCapacitySnapshot: Sendable {
    let stagingAvailable: Int64?
    let audioAvailable: Int64?
    let sameVolume: Bool?
}
enum NativeTorrentStorageError: LocalizedError {
    case unknown, insufficient, invalid
    var errorDescription: String? {
        switch self {
        case .unknown: "Free storage could not be checked. Keep the files selected and try again."
        case .insufficient: "Estimated storage needed for torrent staging and the library copy exceeds free space. Free storage or choose fewer files, then retry."
        case .invalid: "The selected files are too large to estimate safely. Choose fewer files."
        }
    }
}
enum NativeTorrentStorageBudget {
    static let reserve: Int64 = 128 * 1024 * 1024
    static func required(selectedBytes: Int64, attachmentOnly: Bool = false, sameVolume: Bool) throws -> (staging: Int64, audio: Int64) {
        guard selectedBytes > 0 else { throw NativeTorrentStorageError.invalid }
        func add(_ a: Int64, _ b: Int64) throws -> Int64 {
            let (result, overflow) = a.addingReportingOverflow(b)
            guard !overflow else { throw NativeTorrentStorageError.invalid }; return result
        }
        // Conservative zero partial credit: counters/lengths cannot prove allocated reusable blocks.
        let remaining = attachmentOnly ? 0 : selectedBytes
        if sameVolume { return (try add(try add(remaining, selectedBytes), reserve), 0) }
        return (attachmentOnly ? 0 : try add(remaining, reserve), try add(selectedBytes, reserve))
    }
    static func validate(selectedBytes: Int64, attachmentOnly: Bool = false, snapshot: NativeTorrentCapacitySnapshot) throws {
        guard let same = snapshot.sameVolume, let staging = snapshot.stagingAvailable,
              let audio = snapshot.audioAvailable, staging >= 0, audio >= 0 else { throw NativeTorrentStorageError.unknown }
        let required = try required(selectedBytes: selectedBytes, attachmentOnly: attachmentOnly, sameVolume: same)
        guard (same ? min(staging, audio) : staging) >= required.staging, same || audio >= required.audio else { throw NativeTorrentStorageError.insufficient }
    }
}
protocol NativeTorrentStorageChecking: Sendable {
    func check(selectedBytes: Int64, stagingRoot: URL, audioRoot: URL, attachmentOnly: Bool) async throws
}
struct NativeTorrentStorageChecker: NativeTorrentStorageChecking {
    func check(selectedBytes: Int64, stagingRoot: URL, audioRoot: URL, attachmentOnly: Bool) async throws {
        try await Task.detached(priority: .utility) {
            do {
                let keys: Set<URLResourceKey> = [.volumeIdentifierKey, .volumeAvailableCapacityForImportantUsageKey]
                let staging = try stagingRoot.resourceValues(forKeys: keys), audio = try audioRoot.resourceValues(forKeys: keys)
                let same: Bool?
                if let a = staging.volumeIdentifier as? NSObject, let b = audio.volumeIdentifier as? NSObject { same = a.isEqual(b) } else { same = nil }
                try NativeTorrentStorageBudget.validate(selectedBytes: selectedBytes, attachmentOnly: attachmentOnly,
                    snapshot: NativeTorrentCapacitySnapshot(stagingAvailable: staging.volumeAvailableCapacityForImportantUsage,
                        audioAvailable: audio.volumeAvailableCapacityForImportantUsage, sameVolume: same))
            } catch let error as NativeTorrentStorageError { throw error }
            catch { throw NativeTorrentStorageError.unknown }
        }.value
    }
}
