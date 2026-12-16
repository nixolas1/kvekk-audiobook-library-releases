import Foundation
import CryptoKit

struct AudiobookshelfCredentials: Codable, Sendable, Equatable {
    let accessToken: String
    let refreshToken: String?
    let userID: String
    var apiKey: Bool = false
}
struct AudiobookshelfUser: Sendable {
    let id: String
    let username: String
    let canDownload: Bool
    let canUpload: Bool
    static func parse(_ row: [String: Any]) throws -> Self {
        guard let id = row["id"] as? String, !id.isEmpty else { throw AudiobookshelfError.invalidResponse }
        let permissions = row["permissions"] as? [String: Any] ?? [:]
        return Self(id: id, username: row["username"] as? String ?? "", canDownload: permissions["download"] as? Bool == true, canUpload: permissions["upload"] as? Bool == true)
    }
}
struct AudiobookshelfConnection: Codable, Sendable, Equatable, Identifiable {
    let id: UUID
    let endpoint: URL
    let userID: String
    var username: String
    var libraryID: String?
    var canDownload: Bool
    var canUpload: Bool
}
struct AudiobookshelfLibrary: Sendable, Equatable, Identifiable {
    let id: String
    let name: String
    let folders: [AudiobookshelfFolder]
}
struct AudiobookshelfFolder: Sendable, Equatable, Identifiable { let id: String; let name: String }
struct AudiobookshelfTrack: Codable, Sendable, Equatable {
    let index: Int
    let title: String
    let reference: String
    let duration: Double
    let offset: Double
    let inode: String?
    var mimeType: String? = nil
}
struct AudiobookshelfItem: Sendable, Equatable, Identifiable {
    let id: String
    let libraryID: String
    let title: String
    let author: String
    let narrator: String
    let summary: String
    let series: String?
    let duration: Double
    let bytes: Int64
    let tracks: [AudiobookshelfTrack]
    var folderID: String? = nil
    var mediaRevision: String {
        let encoder = JSONEncoder(); encoder.outputFormatting = .sortedKeys
        let data = (try? encoder.encode(tracks)) ?? Data()
        return SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined()
    }
}
struct AudiobookshelfPage: Sendable { let books: [AudiobookshelfItem]; let total: Int; let page: Int; let limit: Int }
struct AudiobookshelfRemoteProgress: Codable, Sendable, Equatable {
    let position: Double
    let duration: Double
    let finished: Bool
    let updatedAt: Int64?
}
struct AudiobookshelfMapping: Codable, Sendable, Identifiable {
    let id: UUID
    let connectionID: UUID
    let userID: String
    let libraryID: String
    let itemID: String
    let bookID: String
    var revision: String
    var tracks: [AudiobookshelfTrack]
    var baseline: AudiobookshelfRemoteProgress?
    var addedAt: Date?
    var unavailable: Bool?
}

/// A library selection is part of the permission boundary. Switching away and back must
/// also invalidate work that was already in flight.
struct AudiobookshelfScope: Equatable, Sendable {
    let generation: UUID
    let removalGeneration: UUID
    let connectionID: UUID
    let userID: String
    let libraryID: String

    func owns(_ mapping: AudiobookshelfMapping) -> Bool {
        mapping.connectionID == connectionID && mapping.userID == userID && mapping.libraryID == libraryID
    }

    func owns(_ receipt: AudiobookshelfUploadReceipt) -> Bool {
        receipt.connectionID == connectionID && receipt.userID == userID && receipt.libraryID == libraryID
    }
}
enum AudiobookshelfError: Error, LocalizedError {
    case unsafeURL, invalidResponse, notConnected, staleAccount, permission, missingItem, busy, conflict, uncertainWrite, http(Int)
    var errorDescription: String? {
        switch self {
        case .unsafeURL: "Use an HTTPS Audiobookshelf server. Media must stay inside its approved server path."
        case .invalidResponse: "The server returned information this version could not read."
        case .notConnected: "Connect Audiobookshelf first."
        case .staleAccount: "The server or account changed. Refresh before trying again."
        case .permission: "This account does not have permission for this action."
        case .missingItem: "This server item is no longer available."
        case .busy: "Another Audiobookshelf operation is running."
        case .conflict: "Listening progress changed on both the phone and server. Choose which position to keep."
        case .uncertainWrite: "The server response was lost. Check the server before retrying this action."
        case .http(let code): "Audiobookshelf could not complete the request (\(code))."
        }
    }
}
struct AudiobookshelfURLPolicy: Sendable {
    let endpoint: URL
    init(_ value: String) throws {
        guard var parts = URLComponents(string: value.trimmingCharacters(in: .whitespacesAndNewlines)),
              parts.scheme == "https", parts.host != nil, parts.user == nil, parts.password == nil, parts.query == nil, parts.fragment == nil else { throw AudiobookshelfError.unsafeURL }
        parts.path = parts.path.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        parts.path = parts.path.isEmpty ? "/" : "/" + parts.path + "/"
        guard let url = parts.url else { throw AudiobookshelfError.unsafeURL }; endpoint = url
    }
    func check(_ url: URL) throws -> URL {
        guard url.scheme == endpoint.scheme, url.host == endpoint.host, url.port == endpoint.port,
              url.user == nil, url.password == nil, url.fragment == nil,
              (endpoint.path == "/" || url.standardized.path == endpoint.path.trimmingCharacters(in: CharacterSet(charactersIn: "/")).withLeadingSlash || url.standardized.path.hasPrefix(endpoint.path.trimmingCharacters(in: CharacterSet(charactersIn: "/")).withLeadingSlash + "/")),
              !url.pathComponents.contains(".."), url.query?.lowercased().contains("token=") != true else { throw AudiobookshelfError.unsafeURL }
        return url
    }
    func url(_ components: String...) throws -> URL {
        var result = endpoint
        for component in components { guard !component.isEmpty, component != ".", component != "..", !component.contains("/") else { throw AudiobookshelfError.unsafeURL }; result.append(path: component) }
        return try check(result)
    }
    func resolve(_ reference: String) throws -> URL {
        let candidate: URL?
        if reference.hasPrefix("/") { candidate = URL(string: reference, relativeTo: endpoint)?.absoluteURL }
        else { candidate = URL(string: reference, relativeTo: endpoint)?.absoluteURL }
        guard let candidate else { throw AudiobookshelfError.unsafeURL }; return try check(candidate)
    }
}

private extension String { var withLeadingSlash: String { "/" + self } }
