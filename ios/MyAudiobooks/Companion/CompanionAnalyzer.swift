import CoreGraphics
import Foundation
import ImageIO
import SwiftSoup

enum CompanionRaster {
    struct Size: Equatable {
        let width: Int
        let height: Int
    }

    // Reject XML/SVG, PDF and other active or document formats before invoking a decoder.
    private static func source(_ data: Data) -> CGImageSource? {
        let known = data.starts(with: [0xff, 0xd8, 0xff]) || data.starts(with: [137, 80, 78, 71, 13, 10, 26, 10]) ||
            data.starts(with: "GIF8".utf8) || (data.starts(with: "RIFF".utf8) && data.dropFirst(8).starts(with: "WEBP".utf8))
        guard known else { return nil }
        return CGImageSourceCreateWithData(data as CFData, [kCGImageSourceShouldCache: false] as CFDictionary)
    }

    private static func size(_ source: CGImageSource) -> Size? {
        guard let metadata = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any],
              let w = metadata[kCGImagePropertyPixelWidth] as? Int, let h = metadata[kCGImagePropertyPixelHeight] as? Int,
              (1...32768).contains(w), (1...32768).contains(h), w * h <= 100_000_000 else { return nil }
        let swap = (5...8).contains(metadata[kCGImagePropertyOrientation] as? Int ?? 1)
        return Size(width: swap ? h : w, height: swap ? w : h)
    }

    static func dimensions(_ data: Data) -> Size? {
        guard let source = source(data) else { return nil }
        return size(source)
    }

    static func decode(_ data: Data, maximum: Int) -> CGImage? {
        guard let source = source(data), size(source) != nil else { return nil }
        let options: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true, kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceShouldCacheImmediately: true, kCGImageSourceThumbnailMaxPixelSize: min(4096, max(1, maximum))
        ]
        return CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary)
    }
}

enum CompanionAnalyzer {
    private struct Item {
        let path: String
        let type: String
        let properties: [Substring]
    }

    private struct Link {
        let path: String
        let fragment: String?
        let title: String
        let level: Int
    }

    static func analyze(_ archive: CompanionArchive) throws -> CompanionIndex {
        var remaining = 48 * 1024 * 1024
        func read(_ path: String) throws -> Data {
            let data = try archive.read(path, limit: min(remaining, CompanionArchive.documentLimit))
            remaining -= data.count
            return data
        }

        guard let containerPath = archive.canonical("META-INF/container.xml") else { throw CompanionError.invalidBook }
        let container = try CompanionXML.parse(read(containerPath))
        guard container.name == "container", let rootfile = container.first("rootfiles")?.first("rootfile"),
              let root = CompanionPath.resolve(rootfile["full-path"], from: ""), let opf = archive.canonical(root)
        else { throw CompanionError.invalidBook }
        let package = try CompanionXML.parse(read(opf))
        guard package.name == "package", package.all("manifest").count == 1, package.all("spine").count == 1,
              let manifest = package.first("manifest"), let spine = package.first("spine") else { throw CompanionError.invalidBook }
        let items = manifest.all("item"), references = spine.all("itemref")
        guard items.count <= 4096, references.count <= 1024 else { throw CompanionError.tooLarge }
        var byID = [String: Item](), nav: Item?, ncx: Item?, cover: String?
        for item in items {
            guard let path = CompanionPath.resolve(item["href"], from: opf), let actual = archive.canonical(path) else { continue }
            let id = item["id"]
            guard !id.isEmpty, byID[id] == nil else { throw CompanionError.invalidBook }
            let value = Item(path: actual, type: item["media-type"].lowercased(),
                             properties: item["properties"].split(whereSeparator: \.isWhitespace))
            byID[id] = value
            if value.properties.contains("nav") { nav = value }
            if value.properties.contains("cover-image") { cover = actual }
            if value.type == "application/x-dtbncx+xml" { ncx = value }
        }
        let metadata = package.first("metadata")
        if cover == nil, let meta = metadata?.all("meta").first(where: { $0["name"] == "cover" }) {
            cover = byID[meta["content"]]?.path
        }
        var paths = [String](), seen = Set<String>()
        for reference in references where reference["linear"].lowercased() != "no" {
            guard let item = byID[reference["idref"]] else { throw CompanionError.invalidBook }
            guard item.type == "application/xhtml+xml" || item.type == "text/html" else { continue }
            guard seen.insert(item.path).inserted else { throw CompanionError.invalidBook }
            paths.append(item.path)
        }
        guard !paths.isEmpty else { throw CompanionError.invalidBook }
        var links = [Link]()
        func addLink(_ href: String, _ title: String, _ level: Int, from source: String) throws {
            guard links.count < 2048 else { throw CompanionError.tooLarge }
            guard let path = CompanionPath.resolve(href, from: source), let actual = archive.canonical(path),
                  seen.contains(actual) else { return }
            let label = CompanionMarkup.line(title)
            if !label.isEmpty { links.append(Link(path: actual, fragment: CompanionPath.fragment(href), title: label, level: level)) }
        }
        if let nav {
            let document = try CompanionMarkup.html(read(nav.path))
            let navigations = try document.select("nav")
            for node in navigations {
                let types = try node.attr("epub:type").split(whereSeparator: \.isWhitespace)
                let role = try node.attr("role")
                guard types.contains("toc") || role == "doc-toc" else { continue }
                let anchors = try node.select("li > a[href]")
                guard anchors.size() <= 2048 else { throw CompanionError.tooLarge }
                for anchor in anchors {
                    let level = max(0, anchor.parents().filter { $0.tagName() == "ol" }.count - 1)
                    try addLink(anchor.attr("href"), anchor.text(), level, from: nav.path)
                }
                break
            }
        }
        if links.isEmpty, let toc = byID[spine["toc"]] ?? ncx {
            let document = try CompanionXML.parse(read(toc.path))
            func visit(_ parent: CompanionXML.Element, level: Int) throws {
                for point in parent.all("navpoint") {
                    if let content = point.first("content"), let label = point.first("navlabel")?.first("text") {
                        try addLink(content["src"], label.text, level, from: toc.path)
                    }
                    try visit(point, level: level + 1)
                }
            }
            if let map = document.first("navmap") { try visit(map, level: 0) }
        }
        let byPath = Dictionary(grouping: links, by: \.path)
        var documents = [CompanionIndex.Document](), chapters = [CompanionIndex.Chapter]()
        var images = [CompanionIndex.Illustration](), dimensions = [String: CompanionRaster.Size]()
        var invalidImages = Set<String>(), imageCount = 0, metadataBytes = 0
        var imageBytes = 384 * 1024 * 1024
        func imageSize(_ path: String) throws -> CompanionRaster.Size? {
            if let known = dimensions[path] { return known }
            guard !invalidImages.contains(path) else { return nil }
            let data = try archive.read(path, limit: min(imageBytes, CompanionArchive.imageLimit))
            imageBytes -= data.count
            guard let size = CompanionRaster.dimensions(data) else { invalidImages.insert(path); return nil }
            dimensions[path] = size
            return size
        }
        for (doc, path) in paths.enumerated() {
            try Task.checkCancellation()
            let page = try autoreleasepool { try CompanionPage(CompanionMarkup.html(read(path))) }
            let firstChapter = chapters.count
            var starts = [(position: Int, chapter: Int)](), fragments = Set<String>()
            for link in byPath[path] ?? [] where fragments.insert(link.fragment ?? "").inserted {
                if let fragment = link.fragment {
                    if let offset = page.anchors[fragment] { starts.append((offset, chapters.count)) }
                } else { starts.append((0, chapters.count)) }
                chapters.append(.init(id: chapters.count, document: doc, fragment: link.fragment, title: link.title, level: link.level))
                metadataBytes += link.title.utf8.count + (link.fragment?.utf8.count ?? 0)
            }
            if chapters.count == firstChapter {
                chapters.append(.init(id: firstChapter, document: doc, fragment: nil,
                                      title: page.title.isEmpty ? "Section \(doc + 1)" : page.title, level: 0))
            }
            let before = images.count
            imageCount += page.pictures.count
            guard imageCount <= 4096 else { throw CompanionError.tooLarge }
            for (ordinal, picture) in page.pictures.enumerated() {
                try Task.checkCancellation()
                guard !picture.reference.isEmpty, let resolved = CompanionPath.resolve(picture.reference, from: path),
                      let actual = archive.canonical(resolved), let size = try autoreleasepool(invoking: { try imageSize(actual) })
                else { continue }
                let kind: CompanionIndex.Illustration.Kind
                if actual == cover { kind = .cover }
                else if picture.marked || max(size.width, size.height) >= 300 { kind = .illustration }
                else { kind = .decoration }
                let chapter = starts.last { $0.position <= picture.position }?.chapter ?? firstChapter
                images.append(.init(id: images.count, document: doc, ordinal: ordinal, chapter: chapter, path: actual,
                                    kind: kind, width: size.width, height: size.height, alt: picture.alt, caption: picture.caption))
                metadataBytes += picture.alt.utf8.count + picture.caption.utf8.count + actual.utf8.count
            }
            guard page.wordCount > 0 || images.count > before else { throw CompanionError.invalidBook }
            metadataBytes += path.utf8.count + page.title.utf8.count
            guard metadataBytes <= 2 * 1024 * 1024 else { throw CompanionError.tooLarge }
            documents.append(.init(path: path, title: page.title, wordCount: page.wordCount, section: .body))
        }

        let chapterDocs = chapters.filter { CompanionMatcher.looksLikeChapter($0.title) }.map(\.document)
        if let first = chapterDocs.first, let last = chapterDocs.last {
            for i in documents.indices {
                if i < first { documents[i].section = .front }
                if i > last { documents[i].section = .end }
            }
        } else {
            for i in documents.indices {
                let heading = CompanionMatcher.words(documents[i].title).first
                if let heading, ["cover", "frontispiece", "copyright", "dedication", "contents", "foreword"].contains(heading) {
                    documents[i].section = .front
                } else if let heading, ["appendix", "acknowledgments", "acknowledgements", "glossary", "index"].contains(heading) {
                    documents[i].section = .end
                }
            }
        }
        return CompanionIndex(title: CompanionMarkup.line(metadata?.first("title")?.text ?? ""),
                              author: CompanionMarkup.line(metadata?.first("creator")?.text ?? ""),
                              documents: documents, chapters: chapters, images: images)
    }
}
