import Foundation

private final class DASHNode {
    let name: String
    let attributes: [String: String]
    var children: [DASHNode] = []
    var text = ""
    init(_ name: String, _ attributes: [String: String]) { self.name = name; self.attributes = attributes }
    func child(_ name: String) -> DASHNode? { children.first { $0.name == name } }
}
private final class DASHTree: NSObject, XMLParserDelegate {
    var root: DASHNode?
    var stack: [DASHNode] = []
    var count = 0
    var invalid = false
    func parser(_ parser: XMLParser, didStartElement elementName: String, namespaceURI: String?, qualifiedName qName: String?, attributes attributeDict: [String: String]) {
        count += 1
        guard count <= 100_000, stack.count < 24 else { invalid = true; parser.abortParsing(); return }
        let node = DASHNode(elementName.components(separatedBy: ":").last ?? elementName, attributeDict)
        if let parent = stack.last { parent.children.append(node) } else { root = node }
        stack.append(node)
    }
    func parser(_ parser: XMLParser, foundCharacters string: String) { stack.last?.text += string }
    func parser(_ parser: XMLParser, didEndElement elementName: String, namespaceURI: String?, qualifiedName qName: String?) { if !stack.isEmpty { stack.removeLast() } }
    func parser(_ parser: XMLParser, resolveExternalEntityName name: String, systemID: String?) -> Data? { invalid = true; parser.abortParsing(); return nil }
}

enum DASHManifest {
    static func parse(_ data: Data, base: URL) throws -> StreamManifest {
        guard data.count <= 2 * 1024 * 1024,
              let raw = String(data: data, encoding: .utf8),
              !raw.localizedCaseInsensitiveContains("<!DOCTYPE"), !raw.localizedCaseInsensitiveContains("<!ENTITY") else { throw StreamFailure.unsupported }
        let tree = DASHTree(), parser = XMLParser(data: data)
        parser.delegate = tree; parser.shouldResolveExternalEntities = false
        guard parser.parse(), !tree.invalid, let root = tree.root, root.name == "MPD",
              root.attributes["type"] == nil || root.attributes["type"] == "static" else { throw StreamFailure.invalid("Only finished, unprotected DASH audio can be downloaded.") }
        guard !containsProtection(root) else { throw StreamFailure.unsupported }
        let periods = root.children.filter { $0.name == "Period" }
        guard !periods.isEmpty, periods.count <= 1000 else { throw StreamFailure.unsupported }
        let rootBase = try resolvedBase(root, base)
        let fullDuration = try seconds(root.attributes["mediaPresentationDuration"])
        var parts: [StreamPart] = []
        for (index, period) in periods.enumerated() {
            var duration = try seconds(period.attributes["duration"])
            if duration == nil {
                let start = try period.attributes["start"].map { try periodStart($0) } ?? (index == 0 ? 0 : nil)
                if let start {
                    if index + 1 < periods.count, let nextRaw = periods[index + 1].attributes["start"] { duration = try periodStart(nextRaw) - start }
                    else if let fullDuration { duration = fullDuration - start }
                }
            }
            if let duration, !duration.isFinite || duration <= 0 { throw StreamFailure.unsupported }
            let manifest = try parsePeriod(period, base: rootBase, duration: duration)
            parts += manifest.parts
            guard parts.reduce(0, { $0 + $1.segments.count }) <= StreamManifest.maximumSegments else { throw StreamFailure.unsupported }
        }
        return StreamManifest(parts: parts)
    }
    private static func periodStart(_ raw: String) throws -> Double {
        if raw == "PT0S" || raw == "PT0.0S" { return 0 }
        guard let value = try seconds(raw) else { throw StreamFailure.unsupported }; return value
    }
    private static func parsePeriod(_ period: DASHNode, base: URL, duration: Double?) throws -> StreamManifest {
        let periodBase = try resolvedBase(period, base)
        for adaptation in period.children where adaptation.name == "AdaptationSet" {
            let adaptationBase = try resolvedBase(adaptation, periodBase)
            for representation in adaptation.children where representation.name == "Representation" {
                let type = representation.attributes["mimeType"] ?? adaptation.attributes["mimeType"] ?? ""
                let content = representation.attributes["contentType"] ?? adaptation.attributes["contentType"] ?? ""
                let codecs = representation.attributes["codecs"] ?? adaptation.attributes["codecs"] ?? ""
                guard type.hasPrefix("audio/") || content == "audio" else { continue }
                guard codecs.isEmpty || ["mp4a", "mp3", "opus", "vorbis", "flac", "fLaC"].contains(where: { codecs.hasPrefix($0) }) else { continue }
                let locator = try resolvedBase(representation, adaptationBase)
                if let list = representation.child("SegmentList") ?? adaptation.child("SegmentList") {
                    return try segmentList(list, base: locator)
                }
                if let template = representation.child("SegmentTemplate") ?? adaptation.child("SegmentTemplate") {
                    var fields = adaptation.child("SegmentTemplate")?.attributes ?? [:]
                    template.attributes.forEach { fields[$0] = $1 }
                    return try segmentTemplate(template, inheritedTimeline: adaptation.child("SegmentTemplate")?.child("SegmentTimeline"), fields: fields,
                        representation: representation.attributes, base: locator, duration: duration)
                }
                // A finite SegmentBase/SIDX recording can be downloaded in full; no remote index is handed to FFmpeg.
                if let single = representation.child("SegmentBase") ?? adaptation.child("SegmentBase") ?? period.child("SegmentBase") {
                    guard locator != base else { throw StreamFailure.unsupported }
                    var segments: [StreamSegment] = []
                    if let initialization = single.child("Initialization"), let source = initialization.attributes["sourceURL"], !source.isEmpty {
                        segments.append(StreamSegment(url: try HLSManifest.url(source, base: locator), range: try range(initialization.attributes["range"])))
                    }
                    segments.append(StreamSegment(url: locator, wholeFile: true))
                    return StreamManifest(segments: segments)
                }
                if representation.child("BaseURL") != nil { return StreamManifest(segments: [StreamSegment(url: locator, wholeFile: true)]) }
            }
        }
        throw StreamFailure.invalid("This DASH recording has no supported audio representation.")
    }
    private static func containsProtection(_ node: DASHNode) -> Bool {
        node.name == "ContentProtection" || node.children.contains(where: containsProtection)
    }
    private static func resolvedBase(_ node: DASHNode, _ base: URL) throws -> URL {
        guard let child = node.child("BaseURL") else { return base }
        return try HLSManifest.url(child.text.trimmingCharacters(in: .whitespacesAndNewlines), base: base)
    }
    private static func seconds(_ raw: String?) throws -> Double? {
        guard let raw else { return nil }
        let pattern = #"^PT(?:(\d+(?:\.\d+)?)H)?(?:(\d+(?:\.\d+)?)M)?(?:(\d+(?:\.\d+)?)S)?$"#
        guard let regex = try? NSRegularExpression(pattern: pattern), let match = regex.firstMatch(in: raw, range: NSRange(raw.startIndex..., in: raw)) else { throw StreamFailure.unsupported }
        let string = raw as NSString
        let factors: [Double] = [3600, 60, 1]
        var total = 0.0
        for index in 1...3 where match.range(at: index).location != NSNotFound {
            total += (Double(string.substring(with: match.range(at: index))) ?? 0) * factors[index - 1]
        }
        guard total.isFinite, total > 0, total <= 365 * 86400 else { throw StreamFailure.unsupported }
        return total
    }
    private static func range(_ raw: String?) throws -> StreamByteRange? {
        guard let raw else { return nil }
        let parts = raw.split(separator: "-")
        guard parts.count == 2, let start = Int64(parts[0]), let end = Int64(parts[1]), start >= 0, end >= start,
              end - start < 64 * 1024 * 1024 else { throw StreamFailure.unsupported }
        return StreamByteRange(offset: start, length: end - start + 1)
    }
    private static func segmentList(_ node: DASHNode, base: URL) throws -> StreamManifest {
        var segments: [StreamSegment] = []
        if let initialization = node.child("Initialization") {
            segments.append(StreamSegment(url: try HLSManifest.url(initialization.attributes["sourceURL"] ?? base.absoluteString, base: base), range: try range(initialization.attributes["range"])))
        }
        for child in node.children where child.name == "SegmentURL" {
            guard segments.count < StreamManifest.maximumSegments, let media = child.attributes["media"] else { throw StreamFailure.unsupported }
            let locator = try HLSManifest.url(media, base: base)
            let bytes = try range(child.attributes["mediaRange"])
            let whole = bytes == nil && ["mp3", "m4a", "m4b", "mp4", "flac", "ogg", "opus"].contains(locator.pathExtension.lowercased())
            segments.append(StreamSegment(url: locator, range: bytes, wholeFile: whole))
        }
        guard !segments.isEmpty, node.children.contains(where: { $0.name == "SegmentURL" }) else { throw StreamFailure.unsupported }
        return StreamManifest(segments: segments)
    }
    private static func segmentTemplate(_ node: DASHNode, inheritedTimeline: DASHNode?, fields: [String: String], representation: [String: String], base: URL, duration: Double?) throws -> StreamManifest {
        guard let media = fields["media"], let scale = Int64(fields["timescale"] ?? "1"), scale > 0,
              let start = Int64(fields["startNumber"] ?? "1"), start >= 0 else { throw StreamFailure.unsupported }
        var segments: [StreamSegment] = []
        if let initialization = fields["initialization"] {
            segments.append(StreamSegment(url: try HLSManifest.url(expand(initialization, representation: representation, number: start, time: 0), base: base)))
        }
        var positions: [Int64] = []
        if let timeline = node.child("SegmentTimeline") ?? inheritedTimeline {
            let entries = timeline.children.filter { $0.name == "S" }
            var cursor: Int64 = 0
            for (index, entry) in entries.enumerated() {
                guard let d = Int64(entry.attributes["d"] ?? ""), d > 0, let repeatCount = Int64(entry.attributes["r"] ?? "0"), repeatCount >= -1, repeatCount < Int64.max else { throw StreamFailure.unsupported }
                if let raw = entry.attributes["t"] { guard let t = Int64(raw), t >= 0 else { throw StreamFailure.unsupported }; cursor = t }
                var count = repeatCount + 1
                if repeatCount == -1 {
                    let end: Int64
                    if index + 1 < entries.count, let t = entries[index + 1].attributes["t"], let next = Int64(t) { end = next }
                    else if let duration, duration * Double(scale) < Double(Int64.max) { end = Int64(ceil(duration * Double(scale))) }
                    else { throw StreamFailure.unsupported }
                    guard end > cursor else { throw StreamFailure.unsupported }
                    count = (end - cursor - 1) / d + 1
                }
                guard count > 0, count <= Int64(StreamManifest.maximumSegments - positions.count), d <= Int64.max / count, cursor <= Int64.max - d * count else { throw StreamFailure.unsupported }
                for _ in 0..<count { positions.append(cursor); cursor += d }
            }
        } else {
            guard let duration, let d = Int64(fields["duration"] ?? ""), d > 0 else { throw StreamFailure.unsupported }
            let rawCount = ceil(duration * Double(scale) / Double(d))
            guard rawCount.isFinite, rawCount > 0, rawCount <= Double(StreamManifest.maximumSegments) else { throw StreamFailure.unsupported }
            for index in 0..<Int(rawCount) {
                guard Int64(index) <= Int64.max / d else { throw StreamFailure.unsupported }
                positions.append(Int64(index) * d)
            }
        }
        guard !positions.isEmpty, start <= Int64.max - Int64(positions.count) else { throw StreamFailure.unsupported }
        for (index, time) in positions.enumerated() {
            segments.append(StreamSegment(url: try HLSManifest.url(expand(media, representation: representation, number: start + Int64(index), time: time), base: base)))
        }
        return StreamManifest(segments: segments)
    }
    private static func expand(_ template: String, representation: [String: String], number: Int64, time: Int64) throws -> String {
        var result = template.replacingOccurrences(of: "$$", with: "\u{1}")
        for (name, value) in [("RepresentationID", representation["id"] ?? ""), ("Bandwidth", representation["bandwidth"] ?? ""), ("Number", String(number)), ("Time", String(time))] {
            result = result.replacingOccurrences(of: "$" + name + "$", with: value)
            let pattern = "\\$" + name + #"%0([1-9][0-9]?)d\$"#
            if let regex = try? NSRegularExpression(pattern: pattern) {
                for match in regex.matches(in: result, range: NSRange(result.startIndex..., in: result)).reversed() {
                    let string = result as NSString
                    guard let width = Int(string.substring(with: match.range(at: 1))), width <= 20,
                          let range = Range(match.range, in: result) else { throw StreamFailure.unsupported }
                    result.replaceSubrange(range, with: String(repeating: "0", count: max(0, width - value.count)) + value)
                }
            }
        }
        guard !result.contains("$") else { throw StreamFailure.unsupported }
        return result.replacingOccurrences(of: "\u{1}", with: "$")
    }
}
