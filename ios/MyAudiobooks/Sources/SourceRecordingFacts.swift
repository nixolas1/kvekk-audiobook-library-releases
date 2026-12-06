import Foundation
import CoreFoundation

/// Bounded optional recording facts; malformed facts remain unknown.
enum SourceRecordingFacts {
    static func uploadDate(_ raw: String?) -> String? {
        guard let raw else { return nil }
        let value = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        if value.range(of: "^[0-9]{4}-[0-9]{2}-[0-9]{2}$", options: .regularExpression) != nil {
            return AudibleProtocol.releaseDate(value)
        }
        let formatter = ISO8601DateFormatter()
        guard formatter.date(from: value) != nil else { return nil }
        return AudibleProtocol.releaseDate(value)
    }
    static func seeders(_ raw: String?) -> Int? {
        guard let raw, let count = Int(raw.trimmingCharacters(in: .whitespacesAndNewlines)), count >= 0, count <= Int(Int32.max) else { return nil }
        return count
    }
    static func language(_ raw: String?) -> String? {
        guard let raw else { return nil }
        let value = sourceText(raw, limit: 80)
        return value.isEmpty ? nil : value
    }
    static func ratingNumber(_ value: Any?) -> String? {
        guard let number = value as? NSNumber, CFGetTypeID(number) != CFBooleanGetTypeID() else { return nil }
        return number.stringValue
    }
    static func providerRating(_ raw: String?, count: String?) -> (rating: Double, count: Int)? {
        guard let raw, let value = Double(raw), value.isFinite, value > 0, value <= 5,
              let count, let votes = Int(count), votes > 0, votes <= Int(Int32.max) else { return nil }
        return (value, votes)
    }
    static func providerRatingURL(_ raw: String?, hosts: Set<String>, provider: String) -> String? {
        guard let raw, let url = URL(string: raw), let host = url.host?.lowercased(),
              (provider == "goodreads" ? host == "www.goodreads.com" : AudibleMarket.all.contains(where: { host == "www.audible." + $0.domain })),
              let safe = try? SourceURLPolicy.validate(url, hosts: hosts),
              (provider == "goodreads" ? safe.path.hasPrefix("/book/show/") : safe.path.hasPrefix("/pd/")) else { return nil }
        return safe.absoluteString
    }
    static func isFutureRelease(_ raw: String?, now: Date = Date()) -> Bool {
        guard let raw, let date = uploadDate(raw) else { return false }
        let formatter = DateFormatter(); formatter.calendar = Calendar(identifier: .gregorian)
        formatter.locale = Locale(identifier: "en_US_POSIX"); formatter.timeZone = TimeZone(secondsFromGMT: 0)
        formatter.dateFormat = "yyyy-MM-dd"
        return date > formatter.string(from: now)
    }

}
