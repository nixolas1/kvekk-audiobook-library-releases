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
            let part = String(component)
            guard let match = regex.firstMatch(in: part, range: NSRange(part.startIndex..., in: part)),
                  let keyRange = Range(match.range(at: 1), in: part) else { throw SourceError.invalid("Unsupported JSON path: \(path)") }
            let key = String(part[keyRange]); let bracket = match.range(at: 2)
            values = values.flatMap { value -> [SourceJSON] in
                let selected = value[key]
                guard bracket.location != NSNotFound else { return [selected] }
                let index = (part as NSString).substring(with: bracket)
                if index.isEmpty { return selected.array }
                guard let number = Int(index), selected.array.indices.contains(number) else { return [] }
                return [selected.array[number]]
            }
        }
        return values
    }
    func mapped(_ specification: SourceJSON) throws -> [String] {
        for path in specification.strings {
            let values = try select(path).flatMap(\.strings).filter { !$0.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
            if !values.isEmpty { return values }
        }
        return []
    }
}

func sourceText(_ raw: String, limit: Int = 20_000) -> String {
    let stripped = raw.replacingOccurrences(of: "<[^>]*>", with: " ", options: .regularExpression)
    let decoded = [("&amp;", "&"), ("&quot;", "\""), ("&#39;", "'"), ("&lt;", "<"), ("&gt;", ">"), ("&nbsp;", " ")]
        .reduce(stripped) { $0.replacingOccurrences(of: $1.0, with: $1.1) }
    return String(decoded.replacingOccurrences(of: "\\s+", with: " ", options: .regularExpression).trimmingCharacters(in: .whitespacesAndNewlines).prefix(limit))
}
