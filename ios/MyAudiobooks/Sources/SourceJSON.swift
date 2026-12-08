import Foundation

indirect enum SourceJSON: Decodable, Sendable {
    case object([String: SourceJSON]), array([SourceJSON]), string(String), number(Double), bool(Bool), null
    init(from decoder: Decoder) throws {
        let value = try decoder.singleValueContainer()
        if value.decodeNil() { self = .null }
        else if let bool = try? value.decode(Bool.self) { self = .bool(bool) }
        else if let string = try? value.decode(String.self) { self = .string(string) }
        else if let number = try? value.decode(Double.self) { self = .number(number) }
        else if let array = try? value.decode([SourceJSON].self) { self = .array(array) }
        else { self = .object(try value.decode([String: SourceJSON].self)) }
    }
    subscript(_ key: String) -> SourceJSON { if case .object(let object) = self { return object[key] ?? .null }; return .null }
    var object: [String: SourceJSON] { if case .object(let object) = self { return object }; return [:] }
    var array: [SourceJSON] { if case .array(let array) = self { return array }; return [] }
    var text: String? {
        switch self {
        case .string(let value): return value
        case .number(let value): return value.rounded() == value && abs(value) < 1e16 ? String(format: "%.0f", value) : String(value)
        case .bool(let value): return value ? "true" : "false"
        default: return nil
        }
    }
    var strings: [String] { if case .array(let values) = self { return values.flatMap(\.strings) }; return text.map { [$0] } ?? [] }
    func select(_ path: String) throws -> [SourceJSON] {
        if path.isEmpty { return [self] }
        var values = [self]
        let regex = try NSRegularExpression(pattern: "^([A-Za-z_][A-Za-z0-9_-]*)(?:\\[(\\d*)\\])?$")
        for component in path.split(separator: ".", omittingEmptySubsequences: false) {
            try Task.checkCancellation()
            let part = String(component)
            guard let match = regex.firstMatch(in: part, range: NSRange(part.startIndex..., in: part)),
                  let keyRange = Range(match.range(at: 1), in: part) else { throw SourceError.invalid("Unsupported JSON path: \(path)") }
            let key = String(part[keyRange]); let bracket = match.range(at: 2)
            var next: [SourceJSON] = []
            for value in values {
                try Task.checkCancellation()
                let found: [SourceJSON] = try { () throws -> [SourceJSON] in
                let selected = value[key]
                guard bracket.location != NSNotFound else { return [selected] }
                let index = (part as NSString).substring(with: bracket)
                if index.isEmpty { return selected.array }
                guard let number = Int(index), selected.array.indices.contains(number) else { return [] }
                return [selected.array[number]]
                }()
                guard next.count + found.count <= 2000 else { throw SourceError.tooLarge }
                next += found
            }
            values = next
        }
        return values
    }
    /// A mapped field has at most 200 values and 20,000 scalars in total.
    static func fieldStrings(_ values: [SourceJSON]) throws -> [String] {
        var output: [String] = [], remaining = 20_000, visited = 0
        func append(_ value: SourceJSON, depth: Int) throws {
            try Task.checkCancellation()
            visited += 1
            guard visited <= 2000, depth <= 32 else { throw SourceError.tooLarge }
            guard output.count < 200, remaining > 0 else { return }
            if case .array(let children) = value {
                for child in children {
                    try append(child, depth: depth + 1)
                    if output.count >= 200 || remaining == 0 { break }
                }
            } else if let raw = value.text {
                let bounded = sourcePrefix(raw, scalars: remaining)
                remaining -= bounded.unicodeScalars.count
                output.append(bounded)
            }
        }
        for value in values {
            try append(value, depth: 0)
            if output.count >= 200 || remaining == 0 { break }
        }
        return output
    }
    func mapped(_ specification: SourceJSON) throws -> [String] {
        for path in specification.strings {
            let values = try Self.fieldStrings(select(path)).filter { !$0.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
            if !values.isEmpty { return values }
        }
        return []
    }
}

/// Scalar caps bound work even for a single grapheme containing many combining marks.
func sourcePrefix(_ raw: String, scalars: Int) -> String {
    String(String.UnicodeScalarView(raw.unicodeScalars.prefix(max(0, scalars))))
}

func sourceText(_ raw: String, limit: Int = 20_000) -> String {
    let limit = min(20_000, max(0, limit))
    guard limit > 0 else { return "" }
    let bounded = sourcePrefix(raw, scalars: max(1024, limit * 4))
    var stripped = "", tag = "", inTag = false
    for scalar in bounded.unicodeScalars {
        if inTag {
            tag.unicodeScalars.append(scalar)
            if scalar == ">" { stripped += " "; tag = ""; inTag = false }
        } else if scalar == "<" {
            tag = "<"; inTag = true
        } else { stripped.unicodeScalars.append(scalar) }
    }
    // Like the previous tag pattern, an unterminated opener is ordinary text.
    stripped += tag
    let decoded = [("&amp;", "&"), ("&quot;", "\""), ("&#39;", "'"), ("&lt;", "<"), ("&gt;", ">"), ("&nbsp;", " ")]
        .reduce(stripped) { $0.replacingOccurrences(of: $1.0, with: $1.1) }
    return String(decoded.replacingOccurrences(of: "\\s+", with: " ", options: .regularExpression).trimmingCharacters(in: .whitespacesAndNewlines).prefix(limit))
}

/// Keep untrusted decoding/mapping off the UI executor and under the source deadline.
enum SourceParsing {
    static func run<Value: Sendable>(_ operation: @escaping @Sendable () throws -> Value) async throws -> Value {
        try await SourceOperationDeadline.run(seconds: 10) { try operation() }
    }
}
