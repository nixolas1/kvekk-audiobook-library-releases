import Foundation

struct LibraryThingContribution: Codable, Sendable {
    var books: [SourceBook] = []
    var support: [String: Set<String>] = [:]
    var warning: String? = nil
}
struct LibraryThingCandidate: Codable, Sendable {
    let work: String
    let isbns: [String]
    let origins: Set<String>
}
enum LibraryThingProtocol {
    static func isbn(_ value: String) -> String? {
        let value = value.replacingOccurrences(of: "-", with: "").replacingOccurrences(of: " ", with: "").uppercased()
        let chars = Array(value)
        if chars.count == 13, value.hasPrefix("978") || value.hasPrefix("979"), chars.allSatisfy({ $0.isASCII && $0.isNumber }) {
            let sum = chars.prefix(12).enumerated().reduce(0) { $0 + ($1.element.wholeNumberValue ?? 0) * ($1.offset % 2 == 0 ? 1 : 3) }
            return (10 - sum % 10) % 10 == chars[12].wholeNumberValue ? value : nil
        }
        if chars.count == 10, chars.prefix(9).allSatisfy({ $0.isASCII && $0.isNumber }), chars[9].isNumber || chars[9] == "X" {
            let sum = chars.enumerated().reduce(0) { $0 + (10 - $1.offset) * ($1.element == "X" ? 10 : $1.element.wholeNumberValue ?? -100) }
            guard sum % 11 == 0 else { return nil }
            let prefix = "978" + String(chars.prefix(9)), digits = Array(prefix)
            let check = (10 - digits.enumerated().reduce(0) { $0 + ($1.element.wholeNumberValue ?? 0) * ($1.offset % 2 == 0 ? 1 : 3) } % 10) % 10
            return prefix + String(check)
        }
        return nil
    }
    static func evidence(_ data: Data, inputs: [String: String]) throws -> [LibraryThingCandidate] {
        guard let root = try JSONSerialization.jsonObject(with: data) as? [String: Any] else { throw LibraryThingFailure.invalidResponse }
        if root["errorCode"] as? String == "bnf00003" { return [] }
        guard let request = root["request"] as? [[String: Any]],
              let recommendations = root["recommendations"] as? [[String: Any]], recommendations.count <= 1000 else { throw LibraryThingFailure.invalidResponse }
        var origins: [String: String] = [:]
        for row in request {
            guard let number = row["isbn"] as? String, let isbn = isbn(number), let work = text(row["work"]), let origin = inputs[isbn] else { continue }
            origins[work] = origin
        }
        guard Set(origins.values) == Set(inputs.values) else { throw LibraryThingFailure.invalidResponse }
        return recommendations.prefix(16).compactMap { row in
            guard let work = text(row["work"]), work.range(of: "^[0-9]+$", options: .regularExpression) != nil else { return nil }
            let source = Set((row["fromworks"] as? [Any] ?? []).compactMap { text($0).flatMap { origins[$0] } })
            let numbers = Array((row["isbns"] as? [String] ?? []).compactMap(isbn).prefix(2))
            guard !source.isEmpty, !numbers.isEmpty else { return nil }
            return LibraryThingCandidate(work: work, isbns: numbers, origins: source)
        }
    }
    private static func text(_ value: Any?) -> String? { value as? String ?? (value as? NSNumber)?.stringValue }
}
enum LibraryThingFailure: Error, LocalizedError {
    case invalidKey, invalidResponse, quota, unavailable
    var errorDescription: String? {
        switch self {
        case .invalidKey: "Enter your personal LibraryThing API key (8–256 letters, digits, underscores or hyphens)."
        case .invalidResponse: "LibraryThing returned recommendations that could not be matched safely."
        case .quota: "The recommendation request limit was reached. Try again later. Failed requests also count."
        case .unavailable: "Recommendations are unavailable. Your library was kept."
        }
    }
}
