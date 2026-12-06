import Foundation

/// User-supplied URLs can contain private tokens. Only this installation's Keychain
/// stores them; the download ledger and portable book metadata retain no locator.
struct DirectDownloadAcquisition: Codable, Sendable {
    let locator: URL
    let title: String
    func plan() throws -> DownloadPlan {
        try DownloadURLPolicy.publicHTTPS(locator)
        guard let host = locator.host?.lowercased(), !title.isEmpty, title.count <= 1000 else { throw DownloadFailure.invalid("This saved audio link is invalid. Add the link again.") }
        let ext = locator.pathExtension.lowercased()
        if ext == "m3u8" || ext == "mpd" {
            return DownloadPlan(allowedHosts: [host], stream: StreamAcquisition(kind: ext == "m3u8" ? .hls : .dash, manifestURL: locator))
        }
        guard ext != "torrent" else { throw DownloadFailure.invalid("Open this torrent from its torrent download record.") }
        let filename = locator.lastPathComponent.isEmpty ? "audio" : locator.lastPathComponent
        return DownloadPlan(files: [DownloadFile(url: locator, filename: filename, title: title)], allowedHosts: [host])
    }
}
