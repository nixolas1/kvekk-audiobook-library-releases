import Foundation
import SwiftData

struct DownloadFile: Sendable, Equatable {
    let url: URL
    let filename: String
    var title: String? = nil
    var expectedBytes: Int64? = nil
    var preparation: ProtectedAudioPreparation? = nil
    var chapters: [ProtectedAudioChapter] = []
    var stableIdentity: String? = nil
    var redirectPolicy: DownloadRedirectPolicy = .publicHTTPS
    var streamRole: StreamPartRole? = nil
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
    var preparationProgress: Double? = nil
    var acquisitionProvider: String? = nil
    var acquisitionRequestID: String? = nil
    var torBoxAcquisition: TorBoxAcquisitionReference? = nil
    var streamFormat: ManualStreamFormat? = nil
    var streamKind: StreamAcquisition.Kind? = nil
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
        if streamKind != nil || state == .preparing { return preparationProgress }
        guard let expectedBytes, expectedBytes > 0 else { return nil }
        return min(1, max(0, Double(receivedBytes) / Double(expectedBytes)))
    }
    var stageLabel: String {
        switch state {
        case .queued: return "Queued"
        case .resolving: return acquisitionProvider == "torbox" ? "Waiting for TorBox" : "Refreshing download links"
        case .downloading: return streamKind != nil ? "Downloading offline audio" : streamFormat == nil ? "Downloading file \(min(currentFile + 1, fileCount)) of \(fileCount)" : "Downloading stream part \(min(currentFile + 1, fileCount)) of \(fileCount)"
        case .preparing: return streamKind != nil ? "Preparing offline audio" : streamFormat == nil ? "Preparing protected audio" : "Assembling and checking audio"
        case .checking: return streamFormat == nil ? "Checking audio" : "Checking stream part"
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
