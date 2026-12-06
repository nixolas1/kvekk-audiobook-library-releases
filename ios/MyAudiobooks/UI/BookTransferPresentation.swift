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
        guard ![.checking, .saving, .ready].contains(state) else { return nil }
        return byteProgress
    }
    static func select(bookID: String, recordID: PersistentIdentifier, hasAudio: Bool, entries: [Entry]) -> Self? {
        guard !hasAudio, let entry = entries.filter({ $0.bookID == bookID && $0.recordID == recordID }).max(by: { $0.createdAt < $1.createdAt }) else { return nil }
        return Self(route: entry.route, stage: entry.ready ? "Downloaded audio is missing from this device." : entry.stage, progress: entry.ready ? nil : entry.progress, audioMissing: entry.ready, failure: entry.failure, processing: entry.processing && !entry.ready)
    }
}
