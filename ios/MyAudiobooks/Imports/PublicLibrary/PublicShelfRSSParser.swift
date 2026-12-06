import Foundation

/// Direct-child RSS mapping with bounded text and no external XML entities.
enum PublicShelfRSSParser {
    static func parse(_ data: Data, spec: PublicLibrarySpec, shelf: String) throws -> [PublicShelfEntry] {
        guard data.count <= PublicLibrarySpec.maxBytes, let xml = String(data: data, encoding: .utf8),
              xml.range(of: "<!\\s*(?:DOCTYPE|ENTITY)\\b", options: [.regularExpression, .caseInsensitive]) == nil else {
            throw SourceError.invalid("The public shelf response is too large or contains an unsafe XML declaration.")
        }
        let delegate = RSSDelegate(spec: spec, shelf: shelf)
        let parser = XMLParser(data: data)
        parser.shouldResolveExternalEntities = false
        parser.shouldProcessNamespaces = false
        parser.delegate = delegate
        guard parser.parse(), delegate.failure == nil, delegate.sawRoot, delegate.sawChannel else {
            throw delegate.failure ?? SourceError.invalid("The public shelf response is not valid RSS.")
        }
        return delegate.entries
    }
}
private final class RSSDelegate: NSObject, XMLParserDelegate {
    let spec: PublicLibrarySpec
    let shelf: String
    var entries: [PublicShelfEntry] = []
    var failure: Error?
    var sawRoot = false
    var sawChannel = false
    private var stack: [String] = []
    private var fields: [String: String]?
    private var activeField: String?
    private let wanted: Set<String>
    init(spec: PublicLibrarySpec, shelf: String) { self.spec = spec; self.shelf = shelf; wanted = Set(spec.fields.values) }
    private func reject(_ parser: XMLParser, _ message: String) { failure = SourceError.invalid(message); parser.abortParsing() }
    func parser(_ parser: XMLParser, didStartElement name: String, namespaceURI: String?, qualifiedName qName: String?, attributes: [String: String] = [:]) {
        stack.append(name)
        if stack.count == 1 {
            guard name == "rss" else { reject(parser, "The public shelf response is not RSS."); return }
            sawRoot = true
        }
        if stack == ["rss", "channel"] { sawChannel = true }
        if stack == ["rss", "channel", "item"] {
            guard entries.count < PublicLibrarySpec.maxPageBooks else { reject(parser, "The public shelf returned more than 100 books in one page."); return }
            fields = [:]; activeField = nil
        } else if stack.count == 4, Array(stack.prefix(3)) == ["rss", "channel", "item"], wanted.contains(name), fields?[name] == nil {
            fields?[name] = ""; activeField = name
        }
        if stack.count > 64 { reject(parser, "The public shelf XML is nested too deeply.") }
    }
    func parser(_ parser: XMLParser, foundCharacters text: String) { append(text) }
    func parser(_ parser: XMLParser, foundCDATA data: Data) { if let text = String(data: data, encoding: .utf8) { append(text) } }
    private func append(_ text: String) {
        guard let activeField, let previous = fields?[activeField], previous.count < 20000 else { return }
        fields?[activeField] = previous + text.prefix(20000 - previous.count)
    }
    func parser(_ parser: XMLParser, didEndElement name: String, namespaceURI: String?, qualifiedName qName: String?) {
        if stack == ["rss", "channel", "item"], let fields {
            do { entries.append(try spec.entry(fields, shelf: shelf)) }
            catch { failure = error; parser.abortParsing() }
            self.fields = nil; activeField = nil
        } else if stack.count == 4 { activeField = nil }
        if !stack.isEmpty { stack.removeLast() }
    }
    func parser(_ parser: XMLParser, resolveExternalEntityName name: String, systemID: String?) -> Data? {
        reject(parser, "External XML entities are not permitted."); return nil
    }
    func parser(_ parser: XMLParser, foundExternalEntityDeclarationWithName name: String, publicID: String?, systemID: String?) {
        reject(parser, "External XML entities are not permitted.")
    }
}
