import Foundation
import CryptoKit

/// Installation-local acquisition authority. Never include in a portable library backup.
struct TorBoxAcquisitionReference: Codable, Sendable, Equatable {
    let remote: TorBoxRemoteReference
    let selected: [TorBoxFileReference]

    func validateStructure() throws {
        guard remote.remoteID > 0, remote.infoHash.utf8.count == 40,
              remote.infoHash.utf8.allSatisfy({ (48...57).contains($0) || (97...102).contains($0) }),
              !selected.isEmpty, selected.count <= 500, Set(selected.map(\.id)).count == selected.count,
              selected.allSatisfy({ $0.id >= 0 && $0.expectedBytes > 0 && $0.expectedBytes <= 17_179_869_184 &&
                  !$0.sourcePath.isEmpty && $0.sourcePath.utf8.count <= 4096 &&
                  !$0.sourcePath.unicodeScalars.contains(where: CharacterSet.controlCharacters.contains) }) else { throw TorBoxError.malformedResponse }
    }
    func validate(status: TorBoxStatus) throws {
        try validateStructure()
        guard status.remoteID == remote.remoteID, !selected.isEmpty, selected.count <= 500,
              Set(selected.map(\.id)).count == selected.count,
              Set(status.files.map(\.id)).count == status.files.count else { throw TorBoxError.malformedResponse }
        let current = Dictionary(uniqueKeysWithValues: status.files.map { ($0.id, $0) })
        for file in selected {
            guard file.expectedBytes > 0, current[file.id] == file else { throw TorBoxError.malformedResponse }
        }
        // Explicit order belongs to the user's selected recording, not a refreshed signed URL.
        let selectedIDs = Set(selected.map(\.id))
        guard status.files.filter({ selectedIDs.contains($0.id) }) == selected else { throw TorBoxError.malformedResponse }
    }
    func stableIdentity(for file: TorBoxFileReference) throws -> String {
        // JSON encoding avoids collisions between path delimiters and ID fields.
        struct Identity: Encodable {
            let scope: UUID; let remoteID: Int64; let infoHash: String; let file: TorBoxFileReference
        }
        let encoder = JSONEncoder(); encoder.outputFormatting = [.sortedKeys]
        let bytes = try encoder.encode(Identity(scope: remote.accountScope, remoteID: remote.remoteID, infoHash: remote.infoHash, file: file))
        return SHA256.hash(data: bytes).map { String(format: "%02x", $0) }.joined()
    }
}

/// Per-task immutable policy. This is transient and deliberately has no Codable conformance.
enum DownloadRedirectPolicy: Sendable, Equatable, CustomStringConvertible, CustomDebugStringConvertible {
    case publicHTTPS
    case kobo(KoboDownloadAuthorization)
    case downpour
    case libroFM
    case torBox(TorBoxSecret)
    func validate(_ url: URL) throws {
        switch self {
        case .publicHTTPS: try DownloadURLPolicy.publicHTTPS(url)
        case .kobo(let authorization): try authorization.validate(url)
        case .downpour: try DownpourDelivery.validate(url)
        case .libroFM: try LibroDelivery.validate(url)
        case .torBox(let secret): try TorBoxLinkPolicy.validate(url, secret: secret)
        }
    }
    var description: String {
        switch self {
        case .publicHTTPS: "publicHTTPS"
        case .kobo: "kobo(redacted)"
        case .downpour: "downpour"
        case .libroFM: "libroFM"
        case .torBox: "torBox(redacted)"
        }
    }
    var debugDescription: String { description }
}
