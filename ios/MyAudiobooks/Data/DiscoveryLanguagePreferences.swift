import Foundation
import Observation

struct DiscoveryLanguageFilter: Codable, Equatable, Sendable {
    var allowed = Set<String>()
    var includeUnknown = true
    var active: Bool { !allowed.isEmpty }
    static let languages: [(code: String, name: String)] = [
        ("en", "English"),
        ("no", "Norwegian"),
        ("es", "Spanish"),
        ("de", "German"),
        ("fr", "French"),
        ("sv", "Swedish"),
        ("da", "Danish"),
        ("nl", "Dutch"),
        ("it", "Italian"),
        ("pt", "Portuguese"),
        ("zh", "Mandarin Chinese"),
        ("hi", "Hindi"),
        ("ar", "Arabic"),
        ("bn", "Bengali"),
        ("ru", "Russian"),
        ("ur", "Urdu"),
        ("id", "Indonesian"),
        ("ja", "Japanese"),
        ("mr", "Marathi"),
        ("te", "Telugu"),
        ("tr", "Turkish"),
        ("ta", "Tamil"),
        ("vi", "Vietnamese"),
        ("ko", "Korean"),
        ("th", "Thai"),
        ("gu", "Gujarati"),
        ("fa", "Persian"),
        ("pl", "Polish"),
        ("uk", "Ukrainian"),
        ("kn", "Kannada"),
        ("ml", "Malayalam"),
        ("pa", "Punjabi"),
        ("ro", "Romanian"),
        ("el", "Greek"),
        ("cs", "Czech"),
        ("hu", "Hungarian"),
        ("he", "Hebrew"),
        ("fi", "Finnish"),
        ("ca", "Catalan")
    ]
    private static let aliases: [String: String] = {
        var aliases = Dictionary(uniqueKeysWithValues: languages.flatMap { [($0.code, $0.code), ($0.name.lowercased(), $0.code)] })
        for alias in ["en", "eng"] { aliases[alias] = "en" }
        for alias in ["zh", "zho", "chi", "cmn", "chinese", "mandarin", "mandarin_chinese", "中文", "普通话", "汉语", "漢語"] { aliases[alias] = "zh" }
        for alias in ["hi", "hin", "हिन्दी", "हिंदी"] { aliases[alias] = "hi" }
        for alias in ["es", "spa", "español", "espanol", "castellano", "castilian"] { aliases[alias] = "es" }
        for alias in ["fr", "fra", "fre", "français", "francais"] { aliases[alias] = "fr" }
        for alias in ["ar", "ara", "العربية"] { aliases[alias] = "ar" }
        for alias in ["bn", "ben", "বাংলা", "bangla"] { aliases[alias] = "bn" }
        for alias in ["pt", "por", "português", "portugues"] { aliases[alias] = "pt" }
        for alias in ["ru", "rus", "русский"] { aliases[alias] = "ru" }
        for alias in ["ur", "urd", "اردو"] { aliases[alias] = "ur" }
        for alias in ["id", "ind", "bahasa indonesia", "in"] { aliases[alias] = "id" }
        for alias in ["de", "deu", "ger", "deutsch"] { aliases[alias] = "de" }
        for alias in ["ja", "jpn", "日本語"] { aliases[alias] = "ja" }
        for alias in ["mr", "mar", "मराठी"] { aliases[alias] = "mr" }
        for alias in ["te", "tel", "తెలుగు"] { aliases[alias] = "te" }
        for alias in ["tr", "tur", "türkçe", "turkce"] { aliases[alias] = "tr" }
        for alias in ["ta", "tam", "தமிழ்"] { aliases[alias] = "ta" }
        for alias in ["vi", "vie", "tiếng việt", "tieng viet"] { aliases[alias] = "vi" }
        for alias in ["ko", "kor", "한국어"] { aliases[alias] = "ko" }
        for alias in ["it", "ita", "italiano"] { aliases[alias] = "it" }
        for alias in ["th", "tha", "ไทย"] { aliases[alias] = "th" }
        for alias in ["gu", "guj", "ગુજરાતી"] { aliases[alias] = "gu" }
        for alias in ["fa", "fas", "per", "فارسی", "farsi"] { aliases[alias] = "fa" }
        for alias in ["pl", "pol", "polski"] { aliases[alias] = "pl" }
        for alias in ["uk", "ukr", "українська"] { aliases[alias] = "uk" }
        for alias in ["kn", "kan", "ಕನ್ನಡ"] { aliases[alias] = "kn" }
        for alias in ["ml", "mal", "മലയാളം"] { aliases[alias] = "ml" }
        for alias in ["pa", "pan", "ਪੰਜਾਬੀ", "پنجابی", "panjabi"] { aliases[alias] = "pa" }
        for alias in ["nl", "nld", "dut", "nederlands", "flemish"] { aliases[alias] = "nl" }
        for alias in ["ro", "ron", "rum", "română", "romana"] { aliases[alias] = "ro" }
        for alias in ["el", "ell", "gre", "ελληνικά"] { aliases[alias] = "el" }
        for alias in ["cs", "ces", "cze", "čeština", "cestina"] { aliases[alias] = "cs" }
        for alias in ["sv", "swe", "svenska"] { aliases[alias] = "sv" }
        for alias in ["hu", "hun", "magyar"] { aliases[alias] = "hu" }
        for alias in ["he", "heb", "עברית", "iw"] { aliases[alias] = "he" }
        for alias in ["da", "dan", "dansk"] { aliases[alias] = "da" }
        for alias in ["fi", "fin", "suomi"] { aliases[alias] = "fi" }
        for alias in ["no", "nor", "nob", "nno", "nb", "nn", "norsk", "bokmål", "bokmal", "nynorsk", "norwegian bokmål", "norwegian bokmal", "norwegian nynorsk"] { aliases[alias] = "no" }
        for alias in ["ca", "cat", "català", "catala"] { aliases[alias] = "ca" }
        return aliases
    }()
    static func canonical(_ raw: String?) -> String? {
        guard let raw = raw?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased(), !raw.isEmpty else { return nil }
        let prefix = raw.components(separatedBy: CharacterSet(charactersIn: "-_"))[0]
        return aliases[prefix] ?? aliases[raw] ?? raw
    }
    func accepts(_ book: SourceBook) -> Bool {
        guard active else { return true }
        guard let value = Self.canonical(book.language) else { return includeUnknown }
        return allowed.contains(value)
    }
}
@MainActor @Observable final class LanguagePreferences {
    private let defaults: UserDefaults
    private(set) var filter: DiscoveryLanguageFilter
    private(set) var error: String?
    init(defaults: UserDefaults) {
        self.defaults = defaults
        filter = defaults.data(forKey: "discovery.languages.v1").flatMap { try? JSONDecoder().decode(DiscoveryLanguageFilter.self, from: $0) } ?? DiscoveryLanguageFilter()
    }
    func setAll(_ all: Bool) {
        var next = filter
        if all { next.allowed = [] }
        else if next.allowed.isEmpty { next.allowed = ["en"]; if let locale = DiscoveryLanguageFilter.canonical(Locale.current.language.languageCode?.identifier), DiscoveryLanguageFilter.languages.contains(where: { $0.code == locale }) { next.allowed.insert(locale) } }
        save(next)
    }
    func set(_ code: String, enabled: Bool) { var next = filter; if enabled { next.allowed.insert(code) } else { next.allowed.remove(code) }; save(next) }
    func includeUnknown(_ include: Bool) { var next = filter; next.includeUnknown = include; save(next) }
    private func save(_ next: DiscoveryLanguageFilter) {
        do { defaults.set(try JSONEncoder().encode(next), forKey: "discovery.languages.v1"); filter = next; error = nil }
        catch { self.error = error.localizedDescription }
    }
}
