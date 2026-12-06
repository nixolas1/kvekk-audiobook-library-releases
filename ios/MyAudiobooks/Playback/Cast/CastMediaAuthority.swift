import Foundation
import Darwin

struct CastAuthorizedMedia: Sendable {
    let url: URL
    let bytes: Int64
    let inode: UInt64
    let modified: Int64
    let mime: String
    init(url: URL) throws {
        guard url.isFileURL, url.standardizedFileURL.path == url.resolvingSymlinksInPath().standardizedFileURL.path else { throw CastMediaError.unsupported }
        var info = stat()
        guard lstat(url.path, &info) == 0, (info.st_mode & S_IFMT) == S_IFREG, info.st_size > 0 else { throw CastMediaError.unsupported }
        let types = ["mp3":"audio/mpeg", "m4a":"audio/mp4", "m4b":"audio/mp4", "aac":"audio/aac", "wav":"audio/wav", "flac":"audio/flac", "opus":"audio/ogg", "png":"image/png", "jpg":"image/jpeg", "jpeg":"image/jpeg"]
        guard let mime = types[url.pathExtension.lowercased()] else { throw CastMediaError.unsupported }
        self.url = url; bytes = info.st_size; inode = info.st_ino; modified = Int64(info.st_mtimespec.tv_sec) * 1_000_000_000 + Int64(info.st_mtimespec.tv_nsec); self.mime = mime
    }
    func isCurrent() -> Bool {
        guard let current = try? Self(url: url) else { return false }
        return current.bytes == bytes && current.inode == inode && current.modified == modified
    }
}
enum CastMediaError: LocalizedError {
    case unsupported, noWiFi, unavailable
    var errorDescription: String? {
        switch self {
        case .unsupported: "Cast requires complete, unprotected audio saved on this device. Provider streams and protected packages stay on the phone."
        case .noWiFi: "Connect this phone and your Cast device to the same Wi-Fi network."
        case .unavailable: "The local Cast connection couldn’t start. Check Local Network access in Settings and try again."
        }
    }
}
struct CastHTTPReply: Sendable {
    let status: Int
    let headers: [String: String]
    let offset: Int64
    let count: Int64
    let head: Bool
}
enum CastHTTPRequest {
    static func reply(_ request: String, expectedPath: String, media: CastAuthorizedMedia?) -> CastHTTPReply {
        func failure(_ status: Int) -> CastHTTPReply {
            var headers=["Content-Length":"0", "Connection":"close"]
            if status==416,let media { headers["Content-Range"]="bytes */\(media.bytes)" }
            return .init(status:status,headers:headers,offset:0,count:0,head:true)
        }
        guard request.utf8.count <= 16384, request.hasSuffix("\r\n\r\n") else { return failure(400) }
        let lines = request.components(separatedBy:"\r\n"), first = lines[0].split(separator:" ")
        guard first.count == 3, ["GET","HEAD"].contains(String(first[0])), first[2] == "HTTP/1.1" || first[2] == "HTTP/1.0" else { return failure(405) }
        guard String(first[1]) == expectedPath, !expectedPath.contains("%"), let media, media.isCurrent() else { return failure(404) }
        var fields: [String:String] = [:]
        for line in lines.dropFirst() where !line.isEmpty {
            guard let colon = line.firstIndex(of:":") else { return failure(400) }
            let key = line[..<colon].lowercased(), value = line[line.index(after:colon)...].trimmingCharacters(in:.whitespaces)
            guard fields[key] == nil else { return failure(400) }; fields[key] = value
        }
        var start: Int64 = 0, end = media.bytes - 1, status = 200
        if let range = fields["range"] {
            guard range.hasPrefix("bytes="), !range.contains(",") else { return failure(416) }
            let pair = range.dropFirst(6).split(separator:"-",omittingEmptySubsequences:false)
            guard pair.count == 2 else { return failure(416) }
            if pair[0].isEmpty {
                guard let suffix=Int64(pair[1]), suffix>0 else { return failure(416) }
                start=max(0,media.bytes-suffix)
            } else {
                guard let value=Int64(pair[0]),value>=0,value<media.bytes else { return failure(416) };start=value
                if !pair[1].isEmpty { guard let last=Int64(pair[1]),last>=start else { return failure(416) };end=min(end,last) }
            }
            status=206
        }
        var headers=["Content-Length":"\(end-start+1)","Content-Type":media.mime,"Accept-Ranges":"bytes","Connection":"close","Cache-Control":"no-store"]
        if status==206 { headers["Content-Range"]="bytes \(start)-\(end)/\(media.bytes)" }
        return .init(status:status,headers:headers,offset:start,count:end-start+1,head:first[0]=="HEAD")
    }
}
