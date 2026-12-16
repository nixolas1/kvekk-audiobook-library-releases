import Foundation
import SwiftData

struct DownloadFile: Sendable, Equatable, CustomStringConvertible, CustomDebugStringConvertible {
    let url: URL
    let filename: String
    var title: String? = nil
    var expectedBytes: Int64? = nil
    var preparation: ProtectedAudioPreparation? = nil
    var chapters: [ProtectedAudioChapter] = []
    var stableIdentity: String? = nil
    var redirectPolicy: DownloadRedirectPolicy = .publicHTTPS
    var streamRole: StreamPartRole? = nil
    var description: String { "DownloadFile(\(redirectPolicy), redacted)" }
    var debugDescription: String { description }

    /// Queue-wide policies are convenient for a single link. A multipart Kobo
    /// download can instead carry separate authorizations bound to each origin.
    static func authorized(_ files: [Self], sourceID: String?, policy: DownloadRedirectPolicy? = nil) throws -> [Self] {
        let provider: String? = sourceID.flatMap { NativeSourceProviders.ids.contains($0) ? $0 : nil }
        if provider == nil, policy == nil, files.allSatisfy({ $0.redirectPolicy.nativeSourceID == nil }) { return files }
        return try files.map { file in
            var file = file
            if let policy {
                guard file.redirectPolicy == .publicHTTPS || file.redirectPolicy == policy else {
                    throw DownloadFailure.invalid("This recording has conflicting download permissions. Request fresh links.")
                }
                file.redirectPolicy = policy
            }
            guard file.redirectPolicy.nativeSourceID == provider else {
                throw DownloadFailure.invalid("The download link does not match this source. Request fresh links.")
            }
            return file
        }
    }
}
struct DownloadPlan: Sendable {
    let files: [DownloadFile]
    let allowedHosts: Set<String>
    var streamFormat: ManualStreamFormat? = nil
    var stream: StreamAcquisition? = nil
    init(files: [DownloadFile] = [], allowedHosts: Set<String>, stream: StreamAcquisition? = nil, streamFormat: ManualStreamFormat? = nil) {
        self.files = files; self.allowedHosts = allowedHosts; self.stream = stream; self.streamFormat = streamFormat
    }
}
enum DownloadState: String, Codable, Sendable {
    case queued, resolving, downloading, preparing, checking, saving, paused, failed, cancelled, ready
    var isActive: Bool { [.resolving, .downloading, .preparing, .checking, .saving].contains(self) }
}
struct DownloadDescriptor: Codable, Equatable, Sendable {
    let filename: String
    let title: String
    let expectedBytes: Int64?
    var identity: String? = nil
    var protectionKind: String? = nil
    var streamRole: StreamPartRole? = nil
    var transferredBytes: Int64? = nil
    var stagedName: String?
    var completedBytes: Int64?
}
struct DownloadJob: Identifiable, Codable, Sendable {
    let id: String
    let bookID: String
    let libraryRecordID: PersistentIdentifier
    let sourceID: String
    let sourceBookID: String
    let title: String
    let createdAt: Date
    var generation: String
    var state: DownloadState
    var descriptors: [DownloadDescriptor]
    var currentFile: Int
    var receivedBytes: Int64
    var expectedBytes: Int64?
    var errorMessage: String?
    var acquisitionBook: SourceBook? = nil
    var targetRecordingIdentity: String? = nil
    var torBoxAudioDirectory: String? = nil
    var preparationProgress: Double? = nil
    var acquisitionProvider: String? = nil
    var acquisitionRequestID: String? = nil
    var torBoxAcquisition: TorBoxAcquisitionReference? = nil
    var streamFormat: ManualStreamFormat? = nil
    var streamKind: StreamAcquisition.Kind? = nil
    static func requiresProviderRefresh(sourceID: String, acquisitionProvider: String?) -> Bool {
        acquisitionProvider == nil && NativeSourceProviders.ids.contains(sourceID)
    }
    var requiresProviderRefresh: Bool {
        Self.requiresProviderRefresh(sourceID: sourceID, acquisitionProvider: acquisitionProvider)
    }
    var invalidProviderReference: String? {
        guard requiresProviderRefresh, acquisitionBook == nil || streamKind != nil else { return nil }
        return "Remove this transfer and choose a recording from the source again."
    }
    /// Both new and restored jobs can publish the recording to the library.
    /// Keep its public product page, never a delivery link or sample.
    mutating func sanitizeProviderReference(excluding files: [DownloadFile] = []) {
        guard requiresProviderRefresh, var offer = acquisitionBook else { return }
        if let source = offer.sourceURL, source != offer.audioURL, source != offer.sampleURL,
           let url = URL(string: source, encodingInvalidCharacters: false), url.query == nil,
           (try? DownloadURLPolicy.publicHTTPS(url)) != nil, !files.contains(where: { $0.url == url }) {
            offer.sourceURL = source
        } else {
            offer.sourceURL = nil
        }
        offer.audioURL = nil
        offer.sampleURL = nil
        acquisitionBook = offer
    }
    var providerName: String? {
        if acquisitionProvider == "torbox" { return "TorBox" }
        guard acquisitionProvider == nil else { return nil }
        switch sourceID {
        case "librofm": return "Libro.fm"
        case "kobo": return "Kobo"
        case "downpour": return "Downpour"
        default: return nil
        }
    }
    var completedFiles: Int { descriptors.filter { $0.stagedName != nil }.count }
    var fileCount: Int { descriptors.count }
    var downloadedBytes: Int64 { Self.safeByteTotal(descriptors.compactMap { $0.transferredBytes ?? $0.completedBytes } + [receivedBytes]) }
    static func safeByteTotal(_ counts: [Int64]) -> Int64 {
        counts.reduce(0) { total, value in
            let (sum, overflow) = total.addingReportingOverflow(max(0, value))
            return overflow ? Int64.max : sum
        }
    }
    var progress: Double? {
        guard state == .downloading || state == .preparing else { return nil }
        if streamKind != nil || state == .preparing {
            guard let fraction = preparationProgress, fraction.isFinite, fraction > 0, fraction <= 1 else { return nil }
            return fraction
        }
        guard receivedBytes > 0, let expectedBytes, expectedBytes >= receivedBytes else { return nil }
        return Double(receivedBytes) / Double(expectedBytes)
    }
    var stageLabel: String {
        let unit = streamFormat == nil ? "file" : "stream part"
        let part = fileCount > 1 ? "\(unit) \(min(currentFile + 1, fileCount)) of \(fileCount)" : "audio"
        switch state {
        case .queued: return "Queued"
        case .resolving: return acquisitionProvider == "torbox" ? "Waiting for TorBox" : "Refreshing download links…"
        case .downloading:
            if streamKind != nil { return progress == nil ? "Starting offline download…" : "Downloading offline audio" }
            if receivedBytes == 0 { return fileCount > 1 ? "Starting \(part)…" : "Starting download…" }
            return "Downloading \(part)"
        case .preparing:
            if streamKind != nil { return "Preparing offline audio" }
            if streamFormat != nil { return "Joining and checking stream parts" }
            return fileCount > 1 ? "Preparing \(part)" : "Preparing protected audio"
        case .checking: return "Checking \(part)"
        case .saving: return "Saving to library"
        case .paused: return "Paused"
        case .failed: return "Download needs attention"
        case .cancelled: return "Cancelled"
        case .ready: return "Ready to play"
        }
    }
}
struct DownloadToken: Codable, Equatable, Sendable {
    let jobID: String
    let generation: String
    let fileIndex: Int
    var description: String { "\(jobID)|\(generation)|\(fileIndex)" }
    init(jobID: String, generation: String, fileIndex: Int) {
        self.jobID = jobID; self.generation = generation; self.fileIndex = fileIndex
    }
    init?(_ description: String?) {
        guard let parts = description?.split(separator: "|"), parts.count == 3,
              UUID(uuidString: String(parts[0])) != nil, UUID(uuidString: String(parts[1])) != nil,
              let index = Int(parts[2]), index >= 0 else { return nil }
        jobID = String(parts[0]); generation = String(parts[1]); fileIndex = index
    }
}
enum DownloadFailure: LocalizedError {
    case invalid(String)
    var errorDescription: String? { if case .invalid(let value) = self { return value }; return nil }
}
