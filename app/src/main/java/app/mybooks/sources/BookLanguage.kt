package app.mybooks.sources

import java.util.Locale

data class BookLanguage(val code: String, val name: String)

val bookLanguages: List<BookLanguage> = listOf(
    "en" to "English", "no" to "Norwegian", "es" to "Spanish", "de" to "German",
    "fr" to "French", "sv" to "Swedish", "da" to "Danish", "nl" to "Dutch",
    "it" to "Italian", "pt" to "Portuguese",
    "zh" to "Mandarin Chinese", "hi" to "Hindi", "ar" to "Arabic", "bn" to "Bengali",
    "ru" to "Russian", "ur" to "Urdu", "id" to "Indonesian",
    "ja" to "Japanese", "mr" to "Marathi", "te" to "Telugu", "tr" to "Turkish",
    "ta" to "Tamil", "vi" to "Vietnamese", "ko" to "Korean",
    "th" to "Thai", "gu" to "Gujarati", "fa" to "Persian", "pl" to "Polish",
    "uk" to "Ukrainian", "kn" to "Kannada", "ml" to "Malayalam", "pa" to "Punjabi",
    "ro" to "Romanian", "el" to "Greek", "cs" to "Czech",
    "hu" to "Hungarian", "he" to "Hebrew",
    "fi" to "Finnish", "ca" to "Catalan",
).map { (code, name) -> BookLanguage(code, name) }

private val languageAliases = buildMap {
    bookLanguages.forEach { put(it.code, it.code); put(it.name.lowercase(Locale.ROOT), it.code) }
    listOf(
        "en|eng", "zh|zho|chi|cmn|chinese|mandarin|mandarin_chinese|中文|普通话|汉语|漢語",
        "hi|hin|हिन्दी|हिंदी", "es|spa|español|espanol|castellano|castilian",
        "fr|fra|fre|français|francais", "ar|ara|العربية", "bn|ben|বাংলা|bangla",
        "pt|por|português|portugues", "ru|rus|русский", "ur|urd|اردو",
        "id|ind|bahasa indonesia|in", "de|deu|ger|deutsch", "ja|jpn|日本語",
        "mr|mar|मराठी", "te|tel|తెలుగు", "tr|tur|türkçe|turkce", "ta|tam|தமிழ்",
        "vi|vie|tiếng việt|tieng viet", "ko|kor|한국어", "it|ita|italiano",
        "th|tha|ไทย", "gu|guj|ગુજરાતી", "fa|fas|per|فارسی|farsi",
        "pl|pol|polski", "uk|ukr|українська", "kn|kan|ಕನ್ನಡ", "ml|mal|മലയാളം",
        "pa|pan|ਪੰਜਾਬੀ|پنجابی|panjabi", "nl|nld|dut|nederlands|flemish",
        "ro|ron|rum|română|romana", "el|ell|gre|ελληνικά", "cs|ces|cze|čeština|cestina",
        "sv|swe|svenska", "hu|hun|magyar", "he|heb|עברית|iw", "da|dan|dansk",
        "fi|fin|suomi", "no|nor|nob|nno|nb|nn|norsk|bokmål|bokmal|nynorsk|norwegian bokmål|norwegian bokmal|norwegian nynorsk",
        "ca|cat|català|catala",
    ).forEach { aliases ->
        val parts = aliases.split('|')
        parts.forEach { put(it, parts.first()) }
    }
}

fun canonicalLanguage(raw: String?): String? {
    val normalized = raw?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return null
    val prefix = normalized.substringBefore('-').substringBefore('_')
    val key = if (prefix.length in 2..3 && prefix.all { it in 'a'..'z' }) prefix else normalized
    return languageAliases[key] ?: normalized
}

data class LanguageFilter(val allowed: Set<String> = emptySet(), val includeUnknown: Boolean = true) {
    val active: Boolean get() = allowed.isNotEmpty()
    fun allows(book: CatalogBook): Boolean {
        if (!active) return true
        val code = canonicalLanguage(book.language) ?: return includeUnknown
        return code in allowed
    }
}

fun List<CatalogBook>.filterLanguages(filter: LanguageFilter): List<CatalogBook> =
    if (!filter.active) this else this.filter(filter::allows)

@JvmName("filterGroupLanguages")
fun List<CatalogGroup>.filterLanguages(filter: LanguageFilter): List<CatalogGroup> =
    if (!filter.active) this else mapNotNull { group ->
        val offers = group.offers.filterLanguages(filter)
        if (offers.isEmpty()) null else group.copy(
            book = group.book.takeIf(filter::allows) ?: offers.first(), offers = offers)
    }
