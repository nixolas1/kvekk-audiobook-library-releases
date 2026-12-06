package app.mybooks.sources

import org.junit.Assert.*
import org.junit.Test

class BookLanguageTest {
    @Test fun preferredLanguagesAppearFirstInApprovedOrder() {
        assertEquals(listOf("English", "Norwegian", "Spanish", "German", "French", "Swedish",
            "Danish", "Dutch", "Italian", "Portuguese"), bookLanguages.take(10).map { it.name })
    }

    private fun book(language: String?, id: String = language.orEmpty()) =
        CatalogBook("test", id, "A book", "An author", language = language)

    @Test fun sourceNamesCodesAndRegionalCodesAreCanonical() {
        mapOf(
            "german" to "de", "english" to "en", "mandarin_chinese" to "zh",
            "en-US" to "en", "es_ES" to "es", "zh-Hans" to "zh",
            "nb" to "no", "nob" to "no", "norsk" to "no", "nynorsk" to "no",
            "Deutsch" to "de", "  Español  " to "es", "chi" to "zh",
            "हिन्दी" to "hi", "中文" to "zh", "fre" to "fr", "ces" to "cs",
            "  Klingon  " to "klingon",
        ).forEach { (raw, expected) -> assertEquals(raw, expected, canonicalLanguage(raw)) }
        assertNull(canonicalLanguage(null))
        assertNull(canonicalLanguage(" \t"))
        bookLanguages.forEach { language ->
            assertEquals(language.code, canonicalLanguage(language.name))
            assertEquals(language.code, canonicalLanguage(language.code))
        }
    }

    @Test fun inactiveFilterAlwaysAllowsBooks() {
        val filter = LanguageFilter(includeUnknown = false)
        assertFalse(filter.active)
        listOf(null, "german", "klingon").forEach { assertTrue(filter.allows(book(it))) }
        val books = listOf(book("de"), book(null))
        assertSame(books, books.filterLanguages(filter))
    }

    @Test fun selectedLanguagesAndUnknownPreferenceAreIndependent() {
        val filter = LanguageFilter(setOf("en", "no", "es"))
        assertTrue(filter.active)
        listOf("english", "nb", "spanish").forEach { assertTrue(filter.allows(book(it))) }
        listOf("german", "klingon").forEach { assertFalse(filter.allows(book(it))) }
        assertTrue(filter.allows(book(null)))
        assertTrue(filter.allows(book(" ")))
        assertFalse(filter.copy(includeUnknown = false).allows(book(null)))
        assertFalse(filter.copy(includeUnknown = false).allows(book(" ")))
        assertEquals(listOf(book("english"), book(null)),
            listOf(book("german"), book("english"), book(null)).filterLanguages(filter))
    }

    @Test fun groupsKeepOnlyPassingOffersAndReplaceDeniedDisplayBook() {
        val german = book("german")
        val english = book("english")
        val unknown = book(null)
        val groups = listOf(
            CatalogGroup("mixed", german, listOf(german, english, unknown)),
            CatalogGroup("denied", german, listOf(german)),
            CatalogGroup("allowed", english, listOf(english, german)),
        )
        val filtered = groups.filterLanguages(LanguageFilter(setOf("en")))
        assertEquals(listOf("mixed", "allowed"), filtered.map { it.key })
        assertEquals(english, filtered.first().book)
        assertEquals(listOf(english, unknown), filtered.first().offers)
        assertSame(english, filtered.last().book)
        assertEquals(listOf(english), filtered.last().offers)
        assertEquals(listOf(english), groups.filterLanguages(LanguageFilter(setOf("en"), false)).first().offers)
        assertSame(groups, groups.filterLanguages(LanguageFilter()))
    }
}
