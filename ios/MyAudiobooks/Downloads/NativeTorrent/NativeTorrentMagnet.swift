import Foundation

enum NativeTorrentMagnet {
    static func infoHash(_ magnet: String) throws -> String {
        guard magnet.utf8.count <= 65_536, !magnet.unicodeScalars.contains(where: CharacterSet.controlCharacters.contains),
              let parts = URLComponents(string: magnet), parts.scheme?.lowercased() == "magnet",
              let xt = parts.queryItems?.first(where: { $0.name == "xt" && ($0.value?.lowercased().hasPrefix("urn:btih:") ?? false) })?.value else { throw NativeTorrentError.invalidMagnet }
        let hash = String(xt.dropFirst(9)).lowercased()
        if hash.utf8.count == 40, hash.utf8.allSatisfy({ (48...57).contains($0) || (97...102).contains($0) }) { return hash }
        guard hash.utf8.count == 32 else { throw NativeTorrentError.invalidMagnet }
        let alphabet = Array("abcdefghijklmnopqrstuvwxyz234567".utf8)
        var buffer: UInt32 = 0, bits = 0, bytes = Data()
        for character in hash.utf8 {
            guard let value = alphabet.firstIndex(of: character) else { throw NativeTorrentError.invalidMagnet }
            buffer = (buffer << 5) | UInt32(value); bits += 5
            if bits >= 8 { bits -= 8; bytes.append(UInt8((buffer >> bits) & 255)); buffer &= (1 << bits) - 1 }
        }
        return bytes.map { String(format: "%02x", $0) }.joined()
    }
}
