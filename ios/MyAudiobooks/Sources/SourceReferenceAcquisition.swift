import Foundation
import CryptoKit

/// Resolve mapped locators without changing the declarative package contract.
enum SourceReferenceAcquisition {
    static func resolve(_ book: SourceBook, hosts: Set<String>, transport: any SourceTransport) async throws -> SourceAcquisition {
        guard let raw = book.audioURL, let url = URL(string: raw) else { return .unavailable("This source provides metadata only.") }
        let kind = (book.audioKind == nil || book.audioKind == "auto") ? (url.scheme == "magnet" || url.pathExtension == "torrent" ? "torrent" : url.pathExtension == "m3u8" ? "hls" : url.pathExtension == "mpd" ? "dash" : "http") : book.audioKind!
        if url.scheme == "magnet" {
            guard kind == "torrent" else { throw SourceError.invalid("Invalid torrent reference.") }
            let hash = try NativeTorrentMagnet.infoHash(raw)
            return .torrent(try torrent(hash: hash, trackers: URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems?.filter { $0.name == "tr" }.compactMap(\.value) ?? []))
        }
        _ = try SourceURLPolicy.validate(url, hosts: hosts)
        switch kind {
        case "http": return .files([SourceFile(url: url, title: book.title, expectedBytes: book.sizeBytes > 0 ? book.sizeBytes : nil)])
        case "hls": return .stream(StreamAcquisition(kind: .hls, manifestURL: url))
        case "dash": return .stream(StreamAcquisition(kind: .dash, manifestURL: url))
        case "torrent":
            let data = try await transport.fetch(url, hosts: hosts)
            let metadata = try TorrentReferenceMetadata.parse(data)
            return .torrent(try torrent(hash: metadata.hash, trackers: metadata.trackers))
        default: return .unavailable("This audio transport is not supported.")
        }
    }
    private static func torrent(hash: String, trackers: [String]) throws -> TorrentAcquisition {
        let accepted = Array(trackers.compactMap(URL.init(string:)).filter {
            ["https", "http", "udp"].contains($0.scheme?.lowercased() ?? "") && SourceURLPolicy.validateHost($0.host ?? "") && $0.user == nil && $0.password == nil && $0.fragment == nil && $0.absoluteString.count <= 200
        }.prefix(12))
        var parts = URLComponents(); parts.scheme = "magnet"
        parts.queryItems = [URLQueryItem(name: "xt", value: "urn:btih:" + hash)] + accepted.map { URLQueryItem(name: "tr", value: $0.absoluteString) }
        guard let magnet = parts.url else { throw SourceError.invalid("Invalid torrent reference.") }
        return TorrentAcquisition(magnet: magnet, infoHash: hash, trackers: accepted)
    }
}

/// Hash the exact encoded info dictionary, never a reconstructed representation.
enum TorrentReferenceMetadata {
    static func parse(_ data: Data) throws -> (hash: String, trackers: [String]) {
        guard !data.isEmpty, data.count <= 4 * 1024 * 1024 else { throw SourceError.tooLarge }
        let bytes = Array(data); var cursor = 0; var nodes = 0
        func string() throws -> String {
            let start = cursor
            while cursor < bytes.count, bytes[cursor] >= 48, bytes[cursor] <= 57 { cursor += 1 }
            guard cursor > start, cursor < bytes.count, bytes[cursor] == 58,
                  let length = Int(String(decoding: bytes[start..<cursor], as: UTF8.self)), length >= 0 else { throw NativeTorrentError.invalidMetadata }
            cursor += 1
            guard length <= bytes.count - cursor else { throw NativeTorrentError.invalidMetadata }
            let result = String(decoding: bytes[cursor..<cursor+length], as: UTF8.self); cursor += length; return result
        }
        func skip(_ depth: Int) throws {
            nodes += 1
            guard depth < 32, nodes < 100000, cursor < bytes.count else { throw NativeTorrentError.invalidMetadata }
            let type = bytes[cursor]
            if type >= 48 && type <= 57 { _ = try string(); return }
            if type == 105 {
                cursor += 1; let start = cursor
                while cursor < bytes.count, bytes[cursor] != 101 { cursor += 1 }
                guard cursor < bytes.count, cursor > start, Int64(String(decoding: bytes[start..<cursor], as: UTF8.self)) != nil else { throw NativeTorrentError.invalidMetadata }
                cursor += 1; return
            }
            guard type == 100 || type == 108 else { throw NativeTorrentError.invalidMetadata }
            cursor += 1
            while cursor < bytes.count, bytes[cursor] != 101 {
                if type == 100 { _ = try string() }
                try skip(depth + 1)
            }
            guard cursor < bytes.count else { throw NativeTorrentError.invalidMetadata }; cursor += 1
        }
        func readTrackers(_ depth: Int) throws -> [String] {
            guard depth < 4, cursor < bytes.count else { throw NativeTorrentError.invalidMetadata }
            if bytes[cursor] != 108 { return [try string()] }
            cursor += 1; var values: [String] = []
            while cursor < bytes.count, bytes[cursor] != 101 {
                let tier = try readTrackers(depth + 1)
                guard values.count + tier.count <= 128 else { throw NativeTorrentError.invalidMetadata }
                values += tier
            }
            guard cursor < bytes.count else { throw NativeTorrentError.invalidMetadata }; cursor += 1
            return values
        }
        guard bytes[0] == 100 else { throw NativeTorrentError.invalidMetadata }; cursor = 1
        var info: Range<Int>?; var trackers: [String] = []
        while cursor < bytes.count, bytes[cursor] != 101 {
            let key = try string(); let start = cursor
            if key == "announce" { trackers.append(try string()) }
            else if key == "announce-list" { trackers += try readTrackers(0) }
            else {
                try skip(0)
                if key == "info" {
                    guard info == nil, bytes[start] == 100 else { throw NativeTorrentError.invalidMetadata }; info = start..<cursor
                }
            }
        }
        guard cursor == bytes.count - 1, bytes[cursor] == 101, let info else { throw NativeTorrentError.invalidMetadata }
        return (Insecure.SHA1.hash(data: Data(bytes[info])).map { String(format: "%02x", $0) }.joined(), trackers)
    }
}
