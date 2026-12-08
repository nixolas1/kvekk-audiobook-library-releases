import Foundation
import SwiftSoup

/// Static selectors/transforms only. Optional account declarations are validated but never executed here.
enum HTMLSourceRules {
    static func selector(_ raw: String) throws -> String {
        let value = raw.trimmingCharacters(in: .whitespacesAndNewlines), lower = value.lowercased()
        guard !value.isEmpty, value.count <= 512, !value.unicodeScalars.contains(where: CharacterSet.controlCharacters.contains),
              !lower.contains("~="), !lower.contains(":matches"), lower.components(separatedBy: ":has(").count <= 3,
              lower.components(separatedBy: ":not(").count <= 4 else { throw SourceError.invalid("This source uses an unsafe or oversized CSS selector.") }
        _ = try SwiftSoup.parseHTML("").select(value)
        return value
    }
    static func validate(_ root: SourceJSON) throws {
        let caps = root["capabilities"].strings
        guard root["protocolVersion"].text == "1", caps.contains("catalog.search"), Set(caps).count == caps.count,
              Set(caps).isSubset(of: ["catalog.search", "acquisition.resolve", "account.sign-in"]),
              let id = root["id"].text, id.range(of: "^[a-z0-9][a-z0-9._-]{2,63}$", options: .regularExpression) != nil,
              !SourcePackage.reservedNativeIDs.contains(id),
              let name = root["name"].text, !name.isEmpty, let version = root["version"].text,
              version.range(of: "^[0-9A-Za-z][0-9A-Za-z.+-]{0,31}$", options: .regularExpression) != nil else { throw SourceError.invalid("Invalid HTML source identity or capabilities.") }
        let domains = root["domains"].strings, hosts = Set(domains)
        guard (1...8).contains(domains.count), hosts.count == domains.count, domains.allSatisfy(SourceURLPolicy.validateHost),
              let base = root["baseUrl"].text.flatMap(URL.init(string:)), base.query == nil, base.path.isEmpty || base.path == "/" else { throw SourceError.invalid("Invalid HTML source domains or base origin.") }
        _ = try SourceURLPolicy.validate(base, hosts: hosts)
        let path = root["bookPath"], prefix = path["prefix"].text ?? "", suffix = path["suffix"].text ?? ""
        guard prefix.hasPrefix("/"), prefix.count <= 80, suffix.count <= 20,
              !(prefix + suffix).contains(where: { $0.isWhitespace || "?#\\".contains($0) }),
              (1...500).contains(Int(path["maxSegment"].text ?? "300") ?? 0),
              ["declared", "any-https"].contains(root["coverPolicy"].text ?? "declared") else { throw SourceError.invalid("Invalid HTML source book path or cover policy.") }
        let search = root["search"]
        let searchText = search["url"].text ?? ""
        guard let question = searchText.firstIndex(of: "?"), searchText[question...].contains("{query}"),
              !searchText[..<question].contains("{query}"), URL(string: searchText.replacingOccurrences(of: "{query}", with: "probe"))?.host == base.host,
              Set(search["fields"].object.keys).isSubset(of: ["id", "title", "author", "description", "cover", "series", "tags", "sizeBytes", "language", "uploadDate", "seeders"]) else { throw SourceError.invalid("Invalid HTML search URL or mapped fields.") }
        _ = try SourceURLTemplate(searchText, hosts: hosts, variables: ["query"])
        guard ["plus", "percent"].contains(search["queryEncoding"].text ?? "percent"),
              (1...50).contains(Int(search["maxResults"].text ?? "50") ?? 0), !search["fields"]["id"].object.isEmpty || search["fields"]["id"].text != nil,
              !search["fields"]["title"].object.isEmpty || search["fields"]["title"].text != nil else { throw SourceError.invalid("Invalid HTML search declarations.") }
        _ = try selector(search["recognize"].text ?? ""); _ = try selector(search["item"].text ?? "")
        if let login = search["loginRequired"].text { _ = try selector(login) }
        for spec in search["fields"].object.values { try validateField(spec) }
        if caps.contains("acquisition.resolve") {
            let detail = root["detail"]
            _ = try selector(detail["recognize"].text ?? "")
            if let login = detail["loginRequired"].text { _ = try selector(login) }
            if let magnet = detail["magnet"].text { _ = try selector(magnet) }
            if detail["title"].text != nil || !detail["title"].object.isEmpty { try validateField(detail["title"]) }
            for key in ["rows", "label", "value"] { _ = try selector(detail["table"][key].text ?? "") }
            guard (1...6).contains(detail["infoHashLabels"].strings.count), detail["infoHashLabels"].strings.allSatisfy({ !$0.isEmpty && $0.count <= 60 }), detail["trackerLabels"].strings.count <= 6 else { throw SourceError.invalid("Invalid torrent table labels.") }
            guard (0...30).contains(Int(detail["maxTrackers"].text ?? "12") ?? 0),
                  Set(detail["trackerSchemes"].strings).isSubset(of: ["http", "https", "udp"]) else { throw SourceError.invalid("Unsupported torrent tracker declaration.") }
        }
        let auth = root["authentication"]
        guard caps.contains("account.sign-in") == !auth.object.isEmpty else { throw SourceError.invalid("HTML account capability does not match its declaration.") }
        if !auth.object.isEmpty { try validateAccount(auth, hosts: hosts) }
    }
    static func validateField(_ spec: SourceJSON, depth: Int = 0) throws {
        guard depth <= 4 else { throw SourceError.invalid("HTML fields are nested too deeply.") }
        if let query = spec.text { _ = try selector(query); return }
        guard !spec.object.isEmpty, Set(spec.object.keys).isSubset(of: ["selector", "attr", "text", "pick", "transforms", "fallbacks", "parts", "join"]),
              ["text", "own", "raw"].contains(spec["text"].text ?? "text"), ["first", "last", "all"].contains(spec["pick"].text ?? "first"),
              spec["transforms"].array.count <= 8, spec["parts"].array.count <= 8, spec["fallbacks"].array.count <= 8 else { throw SourceError.invalid("Unsupported HTML field syntax.") }
        if let query = spec["selector"].text { _ = try selector(query) }
        if let attr = spec["attr"].text { guard attr.range(of: "^[A-Za-z][A-Za-z0-9:_-]{0,79}$", options: .regularExpression) != nil else { throw SourceError.invalid("Invalid HTML attribute.") } }
        for transform in spec["transforms"].array {
            guard let type = transform["type"].text,
                  ["trim", "lowercase", "prefix", "suffix", "replace", "stripPrefix", "stripSuffix", "between", "splitFirst", "splitLast", "split", "maxLength", "sizeToBytes"].contains(type),
                  transform.object.values.allSatisfy({ $0.strings.allSatisfy { $0.count <= 120 } }) else { throw SourceError.invalid("Unsupported HTML transform.") }
            if ["prefix", "suffix", "stripPrefix", "stripSuffix"].contains(type), transform["text"].text?.isEmpty != false { throw SourceError.invalid("HTML transform requires text.") }
            if type == "between", (transform["start"].text == nil && transform["end"].text == nil) || [transform["start"].text, transform["end"].text].compactMap({ $0 }).contains("") { throw SourceError.invalid("Invalid HTML text boundaries.") }
            if type == "replace", transform["from"].text?.isEmpty != false { throw SourceError.invalid("HTML replacement needs a nonempty literal.") }
            if ["splitFirst", "splitLast"].contains(type), transform["separator"].text?.isEmpty != false || !["before", "after"].contains(transform["part"].text ?? "before") { throw SourceError.invalid("Invalid HTML split transform.") }
            if type == "split", transform["separators"].strings.isEmpty || transform["separators"].strings.count > 4 || transform["separators"].strings.contains("") { throw SourceError.invalid("Invalid HTML separators.") }
            if type == "maxLength", !(1...4000).contains(Int(transform["max"].text ?? "0") ?? 0) { throw SourceError.invalid("Invalid HTML text length.") }
        }
        guard (spec["join"].text ?? "").unicodeScalars.prefix(121).count <= 120 else { throw SourceError.tooLarge }
        for nested in spec["parts"].array + spec["fallbacks"].array { try validateField(nested, depth: depth + 1) }
    }
    private static func validateAccount(_ auth: SourceJSON, hosts: Set<String>) throws {
        let cookies = auth["cookieHosts"].strings
        guard auth["type"].text == "html-form", (1...4).contains(cookies.count), Set(cookies).isSubset(of: hosts),
              (30...3600).contains(Int(auth["recheckSeconds"].text ?? "300") ?? 0) else { throw SourceError.invalid("Invalid optional account permission boundary.") }
        for raw in [auth["loginUrl"].text, auth["verify"]["url"].text] {
            guard let url = raw.flatMap(URL.init(string:)) else { throw SourceError.invalid("Account declarations require fixed login and verification URLs.") }
            _ = try SourceURLPolicy.validate(url, hosts: Set(cookies))
        }
        let form = auth["form"]
        _ = try selector(form["username"].text ?? "")
        for key in ["selector", "password", "hidden", "imageSubmit"] where form[key].text != nil { _ = try selector(form[key].text!) }
        for query in auth["verify"]["loginForms"].strings { _ = try selector(query) }
        if let query = auth["verify"]["passwordForm"].text { _ = try selector(query) }
        if let query = auth["challenge"]["noticeSelector"].text { _ = try selector(query) }
        if let query = auth["logout"]["linkSelector"].text { _ = try selector(query) }
        guard (1...6).contains(auth["verify"]["loginHints"].strings.count), (1...6).contains(auth["verify"]["authenticated"].array.count) else { throw SourceError.invalid("Account verification needs independent positive evidence declarations.") }
        for rule in auth["verify"]["authenticated"].array { try validateRule(rule, depth: 0) }
    }
    private static func validateRule(_ rule: SourceJSON, depth: Int) throws {
        guard depth <= 1 else { throw SourceError.invalid("Account verification is nested too deeply.") }
        if let query = rule["selector"].text { _ = try selector(query); guard (1...20).contains(Int(rule["minCount"].text ?? "1") ?? 0) else { throw SourceError.invalid("Invalid verification count.") } }
        else if !rule["textAny"].strings.isEmpty { guard rule["textAny"].strings.count <= 16, (1...rule["textAny"].strings.count).contains(Int(rule["minMatches"].text ?? "1") ?? 0), rule["textAny"].strings.allSatisfy({ $0.count <= 40 }) else { throw SourceError.invalid("Invalid verification literals.") } }
        else if (1...4).contains(rule["all"].array.count) { for child in rule["all"].array { try validateRule(child, depth: depth + 1) } }
        else { throw SourceError.invalid("Unsupported account verification declaration.") }
    }
    /// One instance is shared by all fields/rows extracted from a page.
    final class ExtractionBudget {
        private var remainingNodes: Int
        private var remainingScalars: Int
        private var remainingSteps: Int
        init(nodes: Int = 500_000, scalars: Int = 2_000_000, steps: Int = 1_000_000) {
            remainingNodes = nodes; remainingScalars = scalars; remainingSteps = steps
        }
        private let deadline = ProcessInfo.processInfo.systemUptime + 5
        func step(nodes: Int = 0, scalars: Int = 0) throws {
            try Task.checkCancellation()
            remainingNodes -= nodes; remainingScalars -= scalars; remainingSteps -= 1
            guard remainingNodes >= 0, remainingScalars >= 0, remainingSteps >= 0,
                  ProcessInfo.processInfo.systemUptime < deadline else { throw SourceError.tooLarge }
        }
    }
    static let maximumFieldScalars = 20_000
    private static func bounded(_ value: String, budget: ExtractionBudget) throws -> String {
        let result = sourcePrefix(value, scalars: maximumFieldScalars)
        try budget.step(scalars: result.unicodeScalars.count)
        return result
    }
    private static func fieldText(_ node: Node, mode: String, budget: ExtractionBudget) throws -> String {
        if mode == "own" {
            try budget.step(nodes: 1)
            // ownText examines direct text/br children, never nested element content.
            for _ in node.getChildNodes() { try budget.step(nodes: 1) }
            guard let element = node as? Element else { return "" }
            return try bounded(element.ownText(), budget: budget)
        }
        var pending = [node], output = "", remaining = maximumFieldScalars
        while let current = pending.popLast() {
            try budget.step(nodes: 1)
            if mode == "raw" {
                let raw: String?
                if let text = current as? TextNode { raw = text.getWholeText() }
                else { raw = current.nodeName() == "br" ? "\n" : nil }
                if let raw {
                    let part = sourcePrefix(raw, scalars: remaining)
                    let emitted = part.unicodeScalars.count
                    try budget.step(scalars: emitted)
                    remaining -= emitted; output += part
                    if remaining == 0 { break }
                }
            }
            pending.append(contentsOf: current.getChildNodes().reversed())
        }
        if mode == "raw" { return output }
        guard let element = node as? Element else { return "" }
        return try bounded(element.text(), budget: budget)
    }
    static func values(_ spec: SourceJSON, in scope: Element, budget: ExtractionBudget = ExtractionBudget(), depth: Int = 0) throws -> [String] {
        try budget.step()
        guard depth <= 4 else { throw SourceError.tooLarge }
        if let query = spec.text {
            guard let node = try scope.select(query).first() else { return [] }
            let text = try fieldText(node, mode: "text", budget: budget)
            return text.isEmpty ? [] : [text]
        }
        var output: [String] = []
        if !spec["parts"].array.isEmpty {
            for child in spec["parts"].array {
                output += try values(child, in: scope, budget: budget, depth: depth + 1)
                guard output.count <= 200 else { throw SourceError.tooLarge }
            }
        } else {
            let nodes = try spec["selector"].text.map { Array(try scope.select($0).array().prefix(200)) } ?? [scope]
            let picked = spec["pick"].text == "all" ? nodes : spec["pick"].text == "last" ? Array(nodes.suffix(1)) : Array(nodes.prefix(1))
            for node in picked {
                try budget.step()
                if let attribute = spec["attr"].text { output.append(try bounded(node.attr(attribute), budget: budget)) }
                else { output.append(try fieldText(node, mode: spec["text"].text ?? "text", budget: budget)) }
            }
        }
        for transform in spec["transforms"].array {
            try budget.step()
            var next: [String] = []
            for value in output {
                next += try apply(transform, to: value, budget: budget)
                guard next.count <= 200 else { throw SourceError.tooLarge }
            }
            output = next
        }
        output = output.map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }.filter { !$0.isEmpty }
        if output.isEmpty {
            for fallback in spec["fallbacks"].array {
                let found = try values(fallback, in: scope, budget: budget, depth: depth + 1)
                if !found.isEmpty { return found }
            }
        }
        if let separator = spec["join"].text, !output.isEmpty {
            var joined = ""
            for value in output {
                joined = try concatenate(joined, joined.isEmpty ? "" : separator, value, budget: budget)
            }
            return [joined]
        }
        return output
    }
    /// Check capacity before concatenation or replacement allocates an expanded value.
    private static func concatenate(_ parts: String..., budget: ExtractionBudget) throws -> String {
        var count = 0
        for part in parts {
            count += part.unicodeScalars.prefix(maximumFieldScalars + 1).count
            guard count <= maximumFieldScalars else { throw SourceError.tooLarge }
        }
        try budget.step(scalars: count)
        return parts.joined()
    }
    private static func apply(_ rule: SourceJSON, to value: String, budget: ExtractionBudget) throws -> [String] {
        try budget.step()
        let text = rule["text"].text ?? ""
        switch rule["type"].text {
        case "trim": return [value.trimmingCharacters(in: .whitespacesAndNewlines)]
        case "lowercase": return [try bounded(value.lowercased(), budget: budget)]
        case "prefix": return value.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? [] : [try concatenate(text, value, budget: budget)]
        case "suffix": return value.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? [] : [try concatenate(value, text, budget: budget)]
        case "replace":
            let from = rule["from"].text ?? "", to = rule["to"].text ?? ""
            guard !from.isEmpty else { throw SourceError.tooLarge }
            var rest = value[...], output = "", count = 0
            while let range = rest.range(of: from) {
                try budget.step()
                let prefix = String(rest[..<range.lowerBound])
                count += prefix.unicodeScalars.count + to.unicodeScalars.prefix(maximumFieldScalars + 1).count
                guard count <= maximumFieldScalars else { throw SourceError.tooLarge }
                output += prefix; output += to; rest = rest[range.upperBound...]
            }
            count += rest.unicodeScalars.count
            guard count <= maximumFieldScalars else { throw SourceError.tooLarge }
            try budget.step(scalars: count)
            output.append(contentsOf: rest)
            return [output]
        case "stripPrefix": return [value.hasPrefix(text) ? String(value.dropFirst(text.count)) : value]
        case "stripSuffix": return [value.hasSuffix(text) ? String(value.dropLast(text.count)) : value]
        case "between":
            var selected = value[...]
            if let start = rule["start"].text { guard let range = selected.range(of: start) else { return [] }; selected = selected[range.upperBound...] }
            if let end = rule["end"].text, let range = selected.range(of: end) { selected = selected[..<range.lowerBound] }
            return [String(selected)]
        case "splitFirst", "splitLast":
            let trimmed = value.trimmingCharacters(in: .whitespacesAndNewlines), separator = rule["separator"].text ?? ""
            let range = trimmed.range(of: separator, options: rule["type"].text == "splitLast" ? .backwards : [])
            guard let range, range.lowerBound > trimmed.startIndex, range.upperBound < trimmed.endIndex else { return rule["part"].text == "after" ? [] : [trimmed] }
            return [rule["part"].text == "after" ? String(trimmed[range.upperBound...]) : String(trimmed[..<range.lowerBound])]
        case "split":
            var values = [value]
            for separator in rule["separators"].strings {
                guard !separator.isEmpty else { throw SourceError.tooLarge }
                var pieces: [String] = []
                for value in values {
                    var rest = value[...]
                    while let range = rest.range(of: separator) {
                        try budget.step()
                        guard pieces.count < 199 else { throw SourceError.tooLarge }
                        pieces.append(String(rest[..<range.lowerBound])); rest = rest[range.upperBound...]
                    }
                    guard pieces.count < 200 else { throw SourceError.tooLarge }
                    pieces.append(String(rest))
                }
                values = pieces
            }
            return values
        case "maxLength": return [String(value.prefix(Int(rule["max"].text ?? "1000") ?? 1000))]
        case "sizeToBytes":
            let bounded = String(value.prefix(500))
            guard let match = bounded.range(of: "[0-9]+(?:\\.[0-9]+)?\\s*[KMGT]B", options: [.regularExpression, .caseInsensitive]) else { return [] }
            let token = bounded[match].uppercased(), number = token.prefix { $0.isNumber || $0 == "." }, unit = token.suffix(2)
            guard let count = Double(number), let exponent = ["KB": 10, "MB": 20, "GB": 30, "TB": 40][String(unit)], count * pow(2, Double(exponent)) < Double(Int64.max) else { return [] }
            return [String(Int64(count * pow(2, Double(exponent))))]
        default: return []
        }
    }
}
