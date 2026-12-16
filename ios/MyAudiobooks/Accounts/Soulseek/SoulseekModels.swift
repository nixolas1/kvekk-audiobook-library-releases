import CryptoKit
import Foundation

enum SoulseekError: LocalizedError, Equatable {
    case invalidUsername, invalidPassword, signedOut, disabled, rejected, unavailable
    case malformed, busy, disconnected, timedOut, denied, changed, expired
    case existingTransfer, differentAccount
    case unsafeFile, invalidAudio, alreadySaved, missingTarget, storage, ledger

    var errorDescription: String? {
        switch self {
        case .invalidUsername: "Enter a Soulseek username of 1–30 printable ASCII characters."
        case .invalidPassword: "Check your Soulseek password."
        case .signedOut: "Sign in to Soulseek in Sources to continue."
        case .disabled: "Enable Soulseek in Sources to continue."
        case .rejected: "Soulseek rejected the sign-in. Check your username and password."
        case .unavailable: "Soulseek is unavailable. Try again later."
        case .malformed: "The peer sent an invalid response. Try another recording."
        case .busy: "Another Soulseek request is in progress. Try again shortly."
        case .existingTransfer: "This book already has a transfer. Resume or remove it in Downloads before choosing another recording."
        case .differentAccount: "Sign in with the Soulseek account that started this download, then resume."
        case .disconnected: "The connection closed. Check your network or try another peer."
        case .timedOut: "The peer didn’t respond in time. Try again or choose another peer."
        case .denied: "The peer declined this file. Try another recording."
        case .changed: "The peer’s file changed. Search again for this recording."
        case .expired: "This recording is no longer available. Search Soulseek again."
        case .unsafeFile: "This download contains an unsafe file. Choose another recording."
        case .invalidAudio: "A file could not be verified as playable audio. Try another recording."
        case .alreadySaved: "This book already has audio. Its files were kept."
        case .missingTarget: "The saved book changed or was removed. Open the book and try again."
        case .storage: "Check available storage for the download and its library copy, then try again."
        case .ledger: "Soulseek downloads could not be saved or restored. Existing files were kept."
        }
    }
}

struct SoulseekCredentials: Codable, Sendable, CustomStringConvertible, CustomDebugStringConvertible {
    let username: String
    let password: String

    var description: String { "SoulseekCredentials(redacted)" }
    var debugDescription: String { description }
    var accountID: String { SoulseekIdentity.hash(username.lowercased()) }

    func validate() throws {
        guard SoulseekIdentity.validUser(username) else { throw SoulseekError.invalidUsername }
        guard (1...4096).contains(password.utf8.count), !password.utf8.contains(0) else {
            throw SoulseekError.invalidPassword
        }
    }
}

enum SoulseekIdentity {
    static func validUser(_ username: String) -> Bool {
        (1...30).contains(username.utf8.count) && username.first != " " && username.last != " " &&
            username.utf8.allSatisfy { (32...126).contains($0) }
    }
    static func hash(_ string: String) -> String {
        SHA256.hash(data: Data(string.utf8)).prefix(16).map { String(format: "%02x", $0) }.joined()
    }
}

struct SoulseekFile: Codable, Sendable, Equatable {
    static let extensions: Set<String> = ["mp3", "m4a", "m4b", "flac", "ogg", "oga", "opus", "aac", "wav"]
    static let maxBytes: Int64 = 16 * 1024 * 1024 * 1024
    let path: String
    let size: Int64
    var bitrate: Int? = nil
    var seconds: Int? = nil

    var normalized: String { path.replacingOccurrences(of: "\\", with: "/") }
    var filename: String { normalized.components(separatedBy: "/").last ?? "" }
    var ext: String { (filename as NSString).pathExtension.lowercased() }
    var stem: String { (filename as NSString).deletingPathExtension }

    // A peer path is an opaque wire reference. Never append it to a local URL.
    var valid: Bool {
        guard (1...Self.maxBytes).contains(size), (1...1024).contains(path.utf16.count),
              path.rangeOfCharacter(from: .controlCharacters) == nil,
              !path.unicodeScalars.contains(where: { (0x202A...0x202E).contains($0.value) || (0x2066...0x2069).contains($0.value) }),
              normalized.components(separatedBy: "/").allSatisfy({
                  !$0.isEmpty && $0 != "." && $0 != ".." && $0.utf16.count <= 255
              }),
              !filename.hasPrefix("."), !stem.isEmpty, Self.extensions.contains(ext) else { return false }
        return (bitrate.map { (1...65_535).contains($0) } ?? true) &&
            (seconds.map { (1...31_536_000).contains($0) } ?? true)
    }
}

struct SoulseekResponse: Sendable, Equatable {
    let username: String
    let files: [SoulseekFile]
    let hasSlot: Bool
    let speed: UInt32
    let queue: UInt32
}

struct SoulseekOffer: Identifiable, Codable, Equatable, Sendable {
    let username: String
    let folder: String
    let title: String
    let author: String
    let hasSlot: Bool
    let speed: UInt32
    let queue: UInt32
    let files: [SoulseekFile]
    // A later search can legitimately return the same recording. Keep those
    // selections distinct so an old sheet cannot reuse a new search's consent.
    var searchID: UUID?

    // Include the actual file list so a new search cannot silently substitute
    // different files behind a recording that is still visible on another sheet.
    var id: String {
        let paths = files.map { "\($0.path)\n\($0.size)" }.joined(separator: "\n")
        return SoulseekIdentity.hash("\(username.lowercased())\n\(folder)\n\(paths)")
    }
    var valid: Bool {
        guard SoulseekIdentity.validUser(username), !title.isEmpty,
              [title, author, folder].allSatisfy({ $0.utf16.count <= 1024 && $0.rangeOfCharacter(from: .controlCharacters) == nil }),
              (1...1000).contains(files.count), files.allSatisfy({ $0.valid && SoulseekGrouping.folder($0) == folder }),
              Set(files.map(\.normalized)).count == files.count else { return false }
        return files.reduce(0) { $0 + $1.path.utf8.count } <= 65_536
    }
    var bytes: Int64 { files.reduce(0) { $0 + $1.size } }
    var seconds: Int {
        guard files.allSatisfy({ $0.seconds != nil }) else { return 0 }
        return files.reduce(0) { $0 + ($1.seconds ?? 0) }
    }
    var format: String { Set(files.map { $0.ext.uppercased() }).sorted().joined(separator: ", ") }
    var bitrateLabel: String? {
        let rates = files.compactMap(\.bitrate)
        guard let low = rates.min(), let high = rates.max() else { return nil }
        let label = low == high ? "\(low) kbps" : "\(low)–\(high) kbps"
        return rates.count == files.count ? label : "\(label) reported"
    }
    var availability: String {
        if hasSlot { return "Slot available" }
        return queue > 0 ? "\(queue) in queue" : "Queued"
    }
    private var encoding: String {
        var parts = [format]
        if let bitrateLabel { parts.append(bitrateLabel) }
        if (folder + " " + (files.first?.stem ?? "")).range(of: #"(?i)\babridged\b"#, options: .regularExpression) != nil {
            parts.append("Abridged")
        }
        return parts.joined(separator: " · ")
    }
    var facts: String {
        var parts = [encoding, ByteCountFormatter.string(fromByteCount: bytes, countStyle: .file)]
        if seconds > 0 {
            parts.append(Duration.seconds(seconds).formatted(.units(allowed: [.hours, .minutes], width: .abbreviated)))
        }
        return parts.joined(separator: " · ")
    }
    var book: SourceBook {
        SourceBook(sourceID: "soulseek", bookID: id, title: title, author: author,
                   summary: "", coverURL: nil, series: nil, narrator: nil, releaseDate: nil,
                   durationSeconds: Double(seconds), sizeBytes: bytes, price: nil,
                   availability: "\(encoding) · \(availability)", tags: [])
    }
}
