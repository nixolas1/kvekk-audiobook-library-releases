import Foundation

struct TorBoxSecret: Sendable, Equatable, CustomStringConvertible, CustomDebugStringConvertible {
    let value: String
    init(_ value: String) throws {
        guard (8...256).contains(value.utf8.count), value.utf8.allSatisfy({ (33...126).contains($0) }) else { throw TorBoxError.invalidInput }
        self.value = value
    }
    var description: String { "TorBoxSecret(redacted)" }
    var debugDescription: String { description }
}

enum TorBoxError: Error, LocalizedError, Equatable {
    case queuedLocally
    case invalidInput, authentication, notSignedIn, staleAccount, malformedResponse, unsafeAddress, network, queued, limited, storage
    case throttled(Int)
    var errorDescription: String? {
        switch self {
        case .queuedLocally: "The download is already queued. Open Downloads to continue."
        case .invalidInput: "Check the TorBox API key or magnet link."
        case .authentication: "TorBox rejected this API key."
        case .notSignedIn: "Add your TorBox API key first."
        case .staleAccount: "The TorBox account changed. Select the transfer again."
        case .malformedResponse: "TorBox returned an unsupported response."
        case .unsafeAddress: "TorBox returned an unsafe download address."
        case .network: "TorBox could not be reached. Check your transfers before retrying a new magnet."
        case .queued: "TorBox queued this transfer. Check your TorBox dashboard before adding it again."
        case .limited: "Your TorBox account cannot start this transfer now."
        case .storage: "The TorBox API key could not be saved securely."
        case .throttled(let seconds): "TorBox requested a pause. Try again in \(seconds) seconds."
        }
    }
}

struct TorBoxRemoteReference: Codable, Sendable, Equatable {
    let accountScope: UUID
    let remoteID: Int64
    let infoHash: String
}
struct TorBoxFileReference: Codable, Sendable, Equatable {
    let id: Int64
    let sourcePath: String
    let expectedBytes: Int64
}
struct TorBoxStatus: Sendable, Equatable {
    let remoteID: Int64
    let name: String
    let files: [TorBoxFileReference]
    let ready: Bool
    let downloadedBytes: Int64
    let totalBytes: Int64
}
struct TorBoxDownloadLink: Sendable, CustomStringConvertible, CustomDebugStringConvertible {
    let url: URL
    let secret: TorBoxSecret
    var description: String { "TorBoxDownloadLink(redacted)" }
    var debugDescription: String { description }
}
protocol TorBoxServing: Sendable {
    func verify(secret: TorBoxSecret) async throws
    func create(magnet: String, secret: TorBoxSecret) async throws -> Int64
    func status(remoteID: Int64, secret: TorBoxSecret) async throws -> TorBoxStatus
    func download(remoteID: Int64, fileID: Int64, secret: TorBoxSecret) async throws -> TorBoxDownloadLink
}
