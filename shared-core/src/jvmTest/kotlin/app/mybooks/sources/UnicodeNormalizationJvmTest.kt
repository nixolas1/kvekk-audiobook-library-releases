package app.mybooks.sources

import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.test.Test
import kotlin.test.assertEquals

class UnicodeNormalizationJvmTest {
    @Test fun preservesUnicodeCategoriesAndReplacementRules() {
        // U+0301 is Mn; U+0903 is Mc. Ranking and identity deliberately differ here.
        val marked = "e\u0301\u0903"
        assertEquals("e\u0903", replaceUnicodePattern(marked, "\\p{Mn}+", ""))
        assertEquals("e", replaceUnicodePattern(marked, "\\p{M}+", ""))
        assertEquals("東京 ٣", replaceUnicodePattern("東京!?٣", "[^\\p{L}\\p{N}]+", " "))
        assertEquals("東京٣", replaceUnicodePattern("東京!?٣", "[^\\p{L}\\p{N}]", ""))
        assertEquals("a__b", replaceUnicodePattern("a!?b", "[^\\p{L}\\p{N}]", "_"))
    }

    @Test fun arbitraryPatternsRetainReplacementSemantics() {
        assertEquals("b:12", replaceUnicodePattern("12:b", "(\\d+):(\\w+)", "$2:$1"))
    }

    @Test fun concurrentCatalogNormalizationKeepsMatchersIndependent() {
        val executor = Executors.newFixedThreadPool(4)
        try {
            val tasks = (0 until 4).map { worker -> Callable {
                repeat(200) { iteration ->
                    val suffix = "$worker$iteration"
                    assertEquals("amelie $suffix", SearchRanking.normalize("Amélie! $suffix"))
                    assertEquals("work:amelie$suffix|jose", catalogWorkKey(
                        CatalogBook("test", suffix, "The Amélie $suffix", "José"),
                    ))
                }
            } }
            executor.invokeAll(tasks).forEach { it.get() }
        } finally {
            executor.shutdownNow()
        }
    }
}
