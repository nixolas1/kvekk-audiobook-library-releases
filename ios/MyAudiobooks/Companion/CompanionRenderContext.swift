import CryptoKit
import CoreGraphics
import Foundation
import ImageIO
import UniformTypeIdentifiers

/// Only application-generated URLs can reach the scheme handler. Publisher hrefs must
/// name an indexed spine document. A filename or path never crosses the WebKit boundary.
struct CompanionRenderContext: Sendable {
    static let scheme = "kvekk-epub"
    static let origin = "kvekk-epub://reader"
    let index: CompanionIndex
    let document: Int
    private let pictures: [Int: CompanionIndex.Illustration]
    private let paths: [String: Int]

    init(index: CompanionIndex, document: Int) {
        self.index = index
        self.document = document
        var pictures = [Int: CompanionIndex.Illustration]()
        for picture in index.images where picture.document == document { pictures[picture.ordinal] = picture }
        self.pictures = pictures
        var paths = [String: Int]()
        for (i, doc) in index.documents.enumerated() { paths[doc.path.lowercased()] = i }
        self.paths = paths
    }

    static func escape(_ value: String) -> String {
        value.replacingOccurrences(of: "&", with: "&amp;").replacingOccurrences(of: "<", with: "&lt;")
            .replacingOccurrences(of: ">", with: "&gt;").replacingOccurrences(of: "\"", with: "&quot;")
            .replacingOccurrences(of: "'", with: "&#39;")
    }

    static func anchor(_ value: String) -> String {
        "ref-" + SHA256.hash(data: Data(value.utf8)).map { String(format: "%02x", $0) }.joined()
    }

    static func location(for navigation: CompanionNavigation, in index: CompanionIndex) -> URL? {
        guard index.chapters.indices.contains(navigation.chapter) else { return nil }
        let target = index.chapters[navigation.chapter]
        var components = URLComponents(string: "\(origin)/page/\(target.document)")
        components?.queryItems = [URLQueryItem(name: "go", value: String(navigation.sequence))]
        if let ordinal = navigation.pictureOrdinal { components?.fragment = "picture-\(ordinal)" }
        else if let fragment = navigation.fragment ?? target.fragment { components?.fragment = anchor(fragment) }
        return components?.url
    }

    func link(_ value: String) -> String? {
        guard !value.isEmpty, index.documents.indices.contains(document),
              let path = CompanionPath.resolve(value, from: index.documents[document].path),
              let target = paths[path.lowercased()] else { return nil }
        var url = URLComponents(string: "\(Self.origin)/link/\(target)")
        url?.fragment = CompanionPath.fragment(value)
        return url?.string.map(Self.escape)
    }

    func image(ordinal: Int) -> String {
        guard let picture = pictures[ordinal] else { return "" }
        let url = "\(Self.origin)/asset/\(picture.id)"
        let size = "width=\"\(picture.width)\" height=\"\(picture.height)\""
        let element = "<img id=\"picture-\(ordinal)\" alt=\"\(Self.escape(picture.alt))\" src=\"\(url)\" \(size)>"
        if picture.kind == .decoration { return element }
        return "<a class=\"picture\" href=\"\(Self.origin)/open/\(picture.id)\">\(element)</a>"
    }

    func html(archive: CompanionArchive) throws -> Data {
        guard index.documents.indices.contains(document) else { throw CompanionError.unsafe }
        let source = try archive.read(index.documents[document].path)
        let page = try CompanionPage(CompanionMarkup.html(source), rendering: self)
        let output = """
        <!doctype html><html><head><meta charset="utf-8">
        <meta http-equiv="Content-Security-Policy" content="default-src 'none'; img-src kvekk-epub:; style-src 'unsafe-inline'; script-src 'none'; connect-src 'none'; frame-src 'none'; object-src 'none'; base-uri 'none'; form-action 'none'">
        <meta name="viewport" content="width=device-width, initial-scale=1">
        <style>
        :root { color-scheme: light dark; font: -apple-system-body; -webkit-text-size-adjust: 100%; }
        body { margin: auto; padding: 16px 24px 48px; max-width: 65ch; color: CanvasText; background: Canvas;
               line-height: 1.58; overflow-wrap: anywhere; }
        h1,h2,h3 { line-height: 1.22; text-wrap: balance; } h1 { font-size: 1.6em; } h2 { font-size: 1.35em; }
        figure { margin: 1.4em 0; } figcaption { text-align: center; font-size: .9em; margin-top: .5em; }
        img { max-width: 100%; height: auto; scroll-margin-top: 16px; vertical-align: middle; }
        a.picture { display: block; text-align: center; margin: 1em auto; }
        [id^="ref-"] { display: inline-block; vertical-align: top; height: 0; scroll-margin-top: 16px; }
        blockquote { margin-inline: 1.4em; } pre { white-space: pre-wrap; }
        table { display: block; overflow-x: auto; max-width: 100%; }
        </style></head><body>\(page.body)</body></html>
        """
        return Data(output.utf8)
    }

    enum Route: Equatable {
        case page(Int), asset(Int), open(Int), link(Int, String?)
    }

    static func route(_ url: URL, in index: CompanionIndex) -> Route? {
        guard let components = URLComponents(url: url, resolvingAgainstBaseURL: false),
              components.scheme == scheme, components.host == "reader", components.port == nil,
              components.user == nil, components.password == nil, url.absoluteString.utf8.count <= 4096 else { return nil }
        let parts = components.percentEncodedPath.split(separator: "/", omittingEmptySubsequences: false)
        guard parts.count == 3, parts[0].isEmpty, let position = Int(parts[2]), String(position) == parts[2] else { return nil }
        switch parts[1] {
        case "page" where index.documents.indices.contains(position): return .page(position)
        case "asset" where index.images.indices.contains(position): return .asset(position)
        case "open" where index.images.indices.contains(position) && index.images[position].kind != .decoration: return .open(position)
        case "link" where index.documents.indices.contains(position): return .link(position, components.fragment)
        default: return nil
        }
    }
}

/// Serializing decoding also limits peak memory when a grid first becomes visible.
actor CompanionResources {
    private let volume: CompanionVolume
    private let thumbnails = NSCache<NSString, CGImage>()

    init(volume: CompanionVolume) {
        self.volume = volume
        thumbnails.totalCostLimit = 12 * 1024 * 1024
    }

    func image(_ picture: CompanionIndex.Illustration, maximum: Int) throws -> CGImage {
        try Task.checkCancellation()
        let key = "\(picture.path)#\(maximum)" as NSString
        if let cached = thumbnails.object(forKey: key) { return cached }
        let bytes = try volume.archive.read(picture.path, limit: CompanionArchive.imageLimit)
        guard let decoded = CompanionRaster.decode(bytes, maximum: maximum) else { throw CompanionError.invalidBook }
        try Task.checkCancellation()
        if maximum <= 512 { thumbnails.setObject(decoded, forKey: key, cost: decoded.bytesPerRow * decoded.height) }
        return decoded
    }

    func response(for url: URL) throws -> (data: Data, mime: String) {
        try Task.checkCancellation()
        switch CompanionRenderContext.route(url, in: volume.index) {
        case .page(let doc):
            let context = CompanionRenderContext(index: volume.index, document: doc)
            return (try context.html(archive: volume.archive), "text/html")
        case .asset(let id):
            // Serve only freshly encoded pixels. No SVG, publisher metadata or other
            // untrusted payload is sent to WebKit even if the manifest lies about its type.
            let picture = try image(volume.index.images[id], maximum: 1800)
            let bytes = NSMutableData()
            guard let encoder = CGImageDestinationCreateWithData(bytes as CFMutableData, UTType.png.identifier as CFString, 1, nil)
            else { throw CompanionError.invalidBook }
            CGImageDestinationAddImage(encoder, picture, nil)
            guard CGImageDestinationFinalize(encoder) else { throw CompanionError.invalidBook }
            return (bytes as Data, "image/png")
        default: throw CompanionError.unsafe
        }
    }
}
