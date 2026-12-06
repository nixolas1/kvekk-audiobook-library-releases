import Foundation

/// Official download domains verified against TorBox support article 12667085 (2026-10-23).
/// Public-name validation follows the existing app boundary; it does not claim DNS pinning.
enum TorBoxLinkPolicy {
    static let downloadDomains: Set<String> = ["torbox.app", "tb-cdn.cx", "tb-cdn.io", "tb-cdn.pw", "tb-cdn.sh", "tb-cdn.st", "tb-cdn.to", "tb-cdn.earth"]
    static func validate(_ url: URL, secret: TorBoxSecret) throws {
        do { try DownloadURLPolicy.publicHTTPS(url) } catch { throw TorBoxError.unsafeAddress }
        guard let host = url.host?.lowercased(), !host.contains(secret.value.lowercased()) else { throw TorBoxError.unsafeAddress }
        let raw = url.absoluteString
        var decoded = raw
        // Detect nested escaping conservatively rather than forwarding an ambiguously encoded key.
        for _ in 0..<4 {
            guard let next = decoded.removingPercentEncoding, next != decoded else { break }
            decoded = next
        }
        if raw.contains(secret.value) || decoded.contains(secret.value) {
            guard downloadDomains.contains(where: { host == $0 || host.hasSuffix("." + $0) }) else { throw TorBoxError.unsafeAddress }
        }
    }
}
