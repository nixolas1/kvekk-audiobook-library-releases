import Foundation

/// Keeps unsupported portable fields rather than silently dropping them on a round trip.
enum JSONValue: Codable, Equatable, Sendable {
    case object([String: JSONValue]), array([JSONValue]), string(String), number(Decimal), bool(Bool), null
    init(from decoder: Decoder) throws {
        let c = try decoder.singleValueContainer()
        if c.decodeNil() { self = .null }
        else if let b = try? c.decode(Bool.self) { self = .bool(b) }
        else if let s = try? c.decode(String.self) { self = .string(s) }
        else if let n = try? c.decode(Decimal.self) { self = .number(n) }
        else if let a = try? c.decode([JSONValue].self) { self = .array(a) }
        else { self = .object(try c.decode([String: JSONValue].self)) }
    }
    func encode(to encoder: Encoder) throws {
        var c = encoder.singleValueContainer()
        switch self {
        case .object(let v): try c.encode(v)
        case .array(let v): try c.encode(v)
        case .string(let v): try c.encode(v)
        case .number(let v): try c.encode(v)
        case .bool(let v): try c.encode(v)
        case .null: try c.encodeNil()
        }
    }
    var object: [String: JSONValue]? { if case .object(let v) = self { return v }; return nil }
    var array: [JSONValue]? { if case .array(let v) = self { return v }; return nil }
    var string: String? { if case .string(let v) = self { return v }; return nil }
    var bool: Bool? { if case .bool(let v) = self { return v }; return nil }
    var double: Double? { if case .number(let v) = self { return NSDecimalNumber(decimal: v).doubleValue }; return nil }
    var int64: Int64? {
        guard case .number(let v) = self else { return nil }
        let number = NSDecimalNumber(decimal: v), candidate = number.int64Value
        return Decimal(candidate) == v ? candidate : nil
    }
    static func integer(_ value: Int64) -> Self { .number(Decimal(value)) }
    static func real(_ value: Double) -> Self { .number(Decimal(value.isFinite ? value : 0)) }
}

extension Dictionary where Key == String, Value == JSONValue {
    func text(_ key: String, default fallback: String = "") -> String { self[key]?.string ?? fallback }
    func integer(_ key: String, default fallback: Int64 = 0) -> Int64 { self[key]?.int64 ?? fallback }
}
