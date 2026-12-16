import Foundation
import SwiftSoup

/// XML is for the package, container and NCX only. Ordinary EPUB 2 DOCTYPEs are
/// allowed, but a DTD subset, entity definition or non-UTF-8 declaration is not.
final class CompanionXML: NSObject, XMLParserDelegate {
    final class Element {
        let name: String
        let attributes: [String: String]
        var children: [Element] = []
        var text = ""

        init(_ name: String, _ attributes: [String: String]) {
            self.name = String(name.split(separator: ":").last ?? "").lowercased()
            self.attributes = attributes
        }

        subscript(_ attribute: String) -> String { attributes[attribute] ?? "" }
        func first(_ name: String) -> Element? { children.first { $0.name == name } }
        func all(_ name: String) -> [Element] { children.filter { $0.name == name } }
    }

    private var stack: [Element] = []
    private var root: Element?
    private var elements = 0
    private var failed = false

    static func parse(_ data: Data) throws -> Element {
        let source = try CompanionMarkup.source(data)
        let parser = XMLParser(data: Data(source.utf8))
        let delegate = CompanionXML()
        parser.delegate = delegate
        parser.shouldResolveExternalEntities = false
        parser.externalEntityResolvingPolicy = .never
        guard parser.parse(), parser.parserError == nil, !delegate.failed, delegate.stack.isEmpty,
              let root = delegate.root else { throw CompanionError.invalidBook }
        return root
    }

    func parser(_ parser: XMLParser, didStartElement elementName: String, namespaceURI: String?,
                qualifiedName qName: String?, attributes attributeDict: [String: String] = [:]) {
        elements += 1
        guard !Task.isCancelled, elements <= 30_000, stack.count < 64, attributeDict.count <= 64,
              attributeDict.values.allSatisfy({ $0.utf8.count <= 4096 }) else {
            failed = true
            parser.abortParsing()
            return
        }
        let element = Element(elementName, attributeDict)
        if let parent = stack.last { parent.children.append(element) } else { root = element }
        stack.append(element)
    }

    func parser(_ parser: XMLParser, didEndElement elementName: String, namespaceURI: String?, qualifiedName qName: String?) {
        _ = stack.popLast()
    }

    func parser(_ parser: XMLParser, foundCharacters string: String) {
        guard let current = stack.last, current.text.utf8.count < 4096 else { return }
        current.text += string.prefix(2048)
    }

    func parser(_ parser: XMLParser, foundCDATA CDATABlock: Data) {
        self.parser(parser, foundCharacters: String(decoding: CDATABlock, as: UTF8.self))
    }
}

enum CompanionMarkup {
    static func source(_ data: Data) throws -> String {
        guard data.count <= CompanionArchive.documentLimit,
              data.lazy.filter({ $0 == 60 }).prefix(60_001).count <= 60_000 else { throw CompanionError.tooLarge }
        guard var source = String(data: data, encoding: .utf8), !source.contains("\0"),
              source.range(of: "<!ENTITY", options: .caseInsensitive) == nil else { throw CompanionError.unsafe }
        // Remove inert public/system identifiers before parsing. An internal subset cannot match.
        source = source.replacingOccurrences(of: #"(?i)<!DOCTYPE\s+[^<>\[]*>"#, with: "", options: .regularExpression)
        guard source.range(of: "<!DOCTYPE", options: .caseInsensitive) == nil else { throw CompanionError.unsafe }
        if source.first == "\u{feff}" { source.removeFirst() }
        if source.hasPrefix("<?xml"), let end = source.range(of: "?>") { source.removeSubrange(..<end.upperBound) }
        return source
    }

    // SwiftSoup handles EPUB 2 HTML entities and non-self-closing void elements. No HTML
    // from this parser, including publisher CSS, is ever sent directly to the web view.
    static func html(_ data: Data) throws -> Document {
        let source = try self.source(data)
        let document = try SwiftSoup.parseHTML(source)
        // Check navigation and hidden subtrees too, before running any selectors.
        var stack: [(Node, Int)] = [(document, 0)]
        var count = 0
        while let (node, depth) = stack.popLast() {
            count += 1
            guard count <= 100_000, depth <= 96 else { throw CompanionError.tooLarge }
            if count.isMultiple(of: 256) { try Task.checkCancellation() }
            for child in node.getChildNodes() { stack.append((child, depth + 1)) }
        }
        return document
    }

    static func line(_ text: String, limit: Int = 512) -> String {
        String(text.prefix(limit)).split(whereSeparator: \.isWhitespace).joined(separator: " ")
    }
}

struct CompanionPage {
    struct Picture {
        let reference: String
        let alt: String
        let caption: String
        let marked: Bool
        let position: Int
    }

    private static let omitted: Set<String> = [
        "head", "script", "style", "template", "noscript", "iframe", "frame", "frameset", "object", "embed",
        "applet", "audio", "video", "canvas", "form", "input", "button", "select", "textarea", "meta", "link", "base",
        "foreignobject", "math"
    ]
    private static let tags: Set<String> = [
        "section", "article", "aside", "div", "header", "footer", "main", "nav", "h1", "h2", "h3", "h4", "h5", "h6",
        "p", "em", "strong", "small", "b", "i", "s", "sup", "sub", "span", "q", "blockquote", "pre", "code", "cite",
        "u", "mark", "dl", "dt", "dd", "ol", "ul", "li", "table", "caption", "thead", "tbody", "tfoot", "tr", "td",
        "th", "figure", "figcaption", "ruby", "rt", "rp", "address", "abbr", "hr", "br"
    ]

    private(set) var title = ""
    private(set) var wordCount = 0
    private(set) var pictures = [Picture]()
    private(set) var anchors = [String: Int]()
    private(set) var body = ""
    private var position = 0
    private var visited = 0
    private var outputLimit = 12 * 1024 * 1024

    /// The indexer and reader traverse the same sanitized tree. A picture's ordinal is a
    /// position within the document, including skipped images, never a resource filename.
    init(_ document: Document, rendering: CompanionRenderContext? = nil) throws {
        guard let root = document.body() else { throw CompanionError.invalidBook }
        title = CompanionMarkup.line(try document.title())
        if title.isEmpty { title = CompanionMarkup.line(try root.select("h1,h2").first()?.text() ?? "") }
        try walk(root, depth: 0, caption: "", marked: false, rendering: rendering)
    }

    private mutating func append(_ value: String) throws {
        outputLimit -= value.utf8.count
        guard outputLimit >= 0 else { throw CompanionError.tooLarge }
        body += value
    }

    private mutating func walk(_ node: Node, depth: Int, caption: String, marked: Bool,
                               rendering: CompanionRenderContext?) throws {
        visited += 1
        guard visited <= 120_000, depth <= 96 else { throw CompanionError.tooLarge }
        if visited.isMultiple(of: 256) { try Task.checkCancellation() }
        if let text = node as? TextNode {
            let value = text.getWholeText()
            var boundary = true
            for character in value {
                if boundary && !character.isWhitespace { wordCount += 1 }
                boundary = character.isWhitespace
            }
            if rendering != nil { try append(CompanionRenderContext.escape(value)) }
            return
        }
        guard let element = node as? Element else { return }
        let tag = String(element.tagName().split(separator: ":").last ?? "").lowercased()
        guard !Self.omitted.contains(tag) else { return }
        position += 1
        let identifier = try element.attr("id")
        let anchor = identifier.isEmpty && tag == "a" ? try element.attr("name") : identifier
        if !anchor.isEmpty, anchor.utf8.count <= 1024, anchors[anchor] == nil {
            guard anchors.count < 8192 else { throw CompanionError.tooLarge }
            anchors[anchor] = position
            if rendering != nil { try append("<span id=\"\(CompanionRenderContext.anchor(anchor))\"></span>") }
        }
        let type = try element.attr("epub:type")
        let isMarked = marked || type.lowercased().contains("illustration")
        if tag == "img" || tag == "image" {
            guard pictures.count < 4096 else { throw CompanionError.tooLarge }
            var reference = try element.attr(tag == "img" ? "src" : "xlink:href")
            if reference.isEmpty { reference = try element.attr("xlink:href") }
            if reference.isEmpty { reference = try element.attr("href") }
            let alt = try [element.attr("alt"), element.attr("title"), caption].first { !$0.isEmpty } ?? ""
            pictures.append(Picture(reference: reference, alt: CompanionMarkup.line(alt), caption: caption, marked: isMarked, position: position))
            if let rendering { try append(rendering.image(ordinal: pictures.count - 1)) }
            return
        }
        var outputTag: String?
        if let rendering {
            if Self.tags.contains(tag) {
                try append("<\(tag)>")
                if tag != "hr" && tag != "br" { outputTag = tag }
            } else if tag == "a", let destination = rendering.link(try element.attr("href")) {
                try append("<a href=\"\(destination)\">")
                outputTag = "a"
            }
        }
        let figureCaption = tag == "figure" ? CompanionMarkup.line(try element.select("figcaption").first()?.text() ?? "") : caption
        for child in element.getChildNodes() {
            try walk(child, depth: depth + 1, caption: figureCaption, marked: isMarked, rendering: rendering)
        }
        if let outputTag { try append("</\(outputTag)>") }
    }
}
