#if DEBUG
import UIKit
import zlib

/// Original, generated reading material for isolated UI runs and native parser tests.
/// No sample or fixture entry point is compiled into the release app.
enum CompanionSample {
    static var available: Bool {
        let arguments = ProcessInfo.processInfo.arguments
        guard CompanionAccess.localOnly, let flag = arguments.firstIndex(of: "-qa-library"),
              arguments.indices.contains(flag + 1) else { return false }
        return UUID(uuidString: arguments[flag + 1]) != nil
    }

    @MainActor static func make() throws -> URL {
        let url = URL.temporaryDirectory.appending(path: "companion-\(UUID().uuidString).epub")
        let entries = entries(art: chart(), ncx: false)
        try archive(entries).write(to: url, options: .atomic)
        return url
    }

    @MainActor static func chart() -> Data {
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = true
        return UIGraphicsImageRenderer(size: CGSize(width: 720, height: 440), format: format).pngData { context in
            let drawing = context.cgContext
            drawing.setFillColor(UIColor(red: 0.055, green: 0.14, blue: 0.24, alpha: 1).cgColor)
            drawing.fill(CGRect(x: 0, y: 0, width: 720, height: 440))
            let points = [CGPoint(x: 80, y: 310), CGPoint(x: 201, y: 126), CGPoint(x: 282, y: 220),
                          CGPoint(x: 390, y: 196), CGPoint(x: 520, y: 272), CGPoint(x: 646, y: 80)]
            drawing.setStrokeColor(UIColor(red: 0.4, green: 0.8, blue: 0.92, alpha: 1).cgColor)
            drawing.setLineWidth(3)
            drawing.addLines(between: points)
            drawing.strokePath()
            drawing.setFillColor(UIColor.white.cgColor)
            for i in 0..<93 {
                drawing.fillEllipse(in: CGRect(x: CGFloat((i * 179) % 719), y: CGFloat((i * i * 37) % 439), width: 2, height: 2))
            }
            for point in points { drawing.fillEllipse(in: CGRect(x: point.x - 8, y: point.y - 8, width: 16, height: 16)) }
        }
    }

    static func entries(art: Data?, ncx: Bool) -> [(String, Data)] {
        let navItem = ncx
            ? #"<item id="toc" href="navigation.ncx" media-type="application/x-dtbncx+xml"/>"#
            : #"<item id="toc" href="nav.xhtml" properties="nav" media-type="application/xhtml+xml"/>"#
        let links = [("front.xhtml", "Frontispiece"), ("story.xhtml#one", "Chapter I. Departure"),
                     ("story.xhtml#two", "Chapter II. The crossing"), ("end.xhtml", "Afterword")]
        let navigation = links.enumerated().map { i, link in
            ncx ? "<navPoint id=\"n\(i)\"><navLabel><text>\(link.1)</text></navLabel><content src=\"\(link.0)\"/></navPoint>"
                : "<li><a href=\"\(link.0)\">\(link.1)</a></li>"
        }.joined()
        func picture(_ label: String) -> String {
            guard art != nil else { return "" }
            return "<figure><img src=\"art/chart.png\" alt=\"Star chart\"/><figcaption>\(label)</figcaption></figure>"
        }
        let package = """
        <package xmlns:dc="http://purl.org/dc/elements/1.1/"><metadata><dc:title>Night Passage</dc:title>
        <dc:creator>Kvekk</dc:creator></metadata><manifest>\(navItem)
        <item id="front" href="front.xhtml" media-type="application/xhtml+xml"/>
        <item id="story" href="story.xhtml" media-type="application/xhtml+xml"/>
        <item id="end" href="end.xhtml" media-type="application/xhtml+xml"/>
        <item id="chart" href="art/chart.png" media-type="image/png"/>
        </manifest><spine toc="toc"><itemref idref="front"/><itemref idref="story"/><itemref idref="end"/></spine></package>
        """
        let story = """
        <html><body><h1 id="one">Chapter I. Departure</h1>
        <p>At dusk the tide lifted our skiff off the mud. We folded the paper chart twice and slid it under the compass.</p>
        \(picture("The harbor at dusk"))
        <p>Behind us the last windows of the town went dark. Over the inlet, six stars traced a crooked line from west to east.</p>
        <p>“Keep the middle pair above the mast,” I said. The oars dipped in unison. Small rings of light followed us into the narrows.</p>
        <h1 id="two">Chapter II. The crossing</h1>
        <p>Halfway across, the shore disappeared. Only the chart and the stars held their places.</p>
        \(picture("The same stars at midnight"))
        <p>We waited until the wind came round again. The mast creaked, the bow turned, and the islands came slowly back into view.</p>
        <p>From the beach someone lifted a lantern twice. We answered with our own and let the current carry us home.</p>
        <p><a href="end.xhtml">Read the afterword</a></p></body></html>
        """
        var files: [(String, Data)] = [
            ("mimetype", Data("application/epub+zip".utf8)),
            ("META-INF/container.xml", Data(#"<container><rootfiles><rootfile full-path="Book/book.opf"/></rootfiles></container>"#.utf8)),
            ("Book/book.opf", Data(package.utf8)),
            ("Book/front.xhtml", Data("<html><body><h1>Night Passage</h1>\(picture("The navigator’s chart"))</body></html>".utf8)),
            ("Book/story.xhtml", Data(story.utf8)),
            ("Book/end.xhtml", Data("<html><body><h1>Afterword</h1><p>The chart is folded away until our next crossing.</p>\(picture("The chart at journey’s end"))</body></html>".utf8))
        ]
        if ncx { files.append(("Book/navigation.ncx", Data("<ncx><navMap>\(navigation)</navMap></ncx>".utf8))) }
        else { files.append(("Book/nav.xhtml", Data("<html><body><nav epub:type=\"toc\"><ol>\(navigation)</ol></nav></body></html>".utf8))) }
        if let art { files.append(("Book/art/chart.png", art)) }
        return files
    }

    /// Minimal deterministic ZIP writer for generated fixtures only.
    static func archive(_ files: [(String, Data)]) -> Data {
        func field(_ number: Int, _ width: Int = 2) -> Data {
            Data((0..<width).map { UInt8(truncatingIfNeeded: number >> ($0 * 8)) })
        }
        var output = Data(), directory = Data()
        for (name, body) in files {
            let nameBytes = Data(name.utf8)
            let checksum = body.withUnsafeBytes { crc32(0, $0.bindMemory(to: UInt8.self).baseAddress, uInt($0.count)) }
            let offset = output.count
            var common = field(20) + field(0x800) + field(0) + field(0, 4)
            common += field(Int(checksum), 4) + field(body.count, 4) + field(body.count, 4)
            common += field(nameBytes.count) + field(0)
            output += field(0x04034b50, 4) + common + nameBytes + body
            directory += field(0x02014b50, 4) + field(20) + common
            directory += Data(repeating: 0, count: 10) + field(offset, 4) + nameBytes
        }
        let start = output.count
        output += directory
        output += field(0x06054b50, 4) + field(0, 4) + field(files.count) + field(files.count)
        output += field(directory.count, 4) + field(start, 4) + field(0)
        return output
    }
}
#endif
