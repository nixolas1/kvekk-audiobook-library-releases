package app.mybooks.sources.plugins.html

import app.mybooks.sources.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

class AbbRecordingDetailsTest {
    private fun fixture(name: String) = requireNotNull(javaClass.getResource("/abb-real-alias/$name.html")).readText()

    @Test fun freshlyCapturedListingAndDetailCellsProveBothIndividualVolumes() {
        val listing = HtmlContentParser.parseDocument(fixture("search"), "https://audiobookbay.lu/?s=worth+the+candle".toHttpUrl())
        val books = HtmlContentParser.parseSearch(abbPackage(), listing, "https://audiobookbay.lu/".toHttpUrl())
        assertEquals(2, books.size)
        val first = books.single { it.title == "Worth the Candle" }
        val second = books.single { "Trustand" in it.title }
        val references = listOf(
            CatalogBook("audible", "one", "Through Adversity: A LitRPG Adventure", "Alexander Wales", series = "Worth the Candle #1"),
            CatalogBook("audible", "two", "Trust and Consequences: A LitRPG Adventure", "Alexander Wales", series = "Worth the Candle #2"))
        listOf(first, second).forEachIndexed { i, book ->
            val evidence = parseAbbRecordingEvidence(book, Jsoup.parse(fixture("book${i + 1}")))
            assertNotNull(evidence)
            assertEquals(1, evidence!!.audioFiles.size) // 44 chapters / 2 parts collapse to one exact claim.
            val verified = book.copy(abbEvidence = evidence)
            assertTrue(sameDetailWork(references[i], verified))
            assertFalse(sameDetailWork(references[1 - i], verified))
            assertEquals(book.title, verified.title)
            assertEquals(book.id, verified.id)
        }
    }

    @Test fun differentDetailTitleOrCreditCannotSupplyAliasEvidence() {
        val book = CatalogBook("audiobookbay", "/abss/one/", "Worth the Candle", "Alexander Wales")
        val original = fixture("book1")
        assertNull(parseAbbRecordingEvidence(book, Jsoup.parse(original.replace("<h1 itemprop=\"name\">Worth the Candle", "<h1 itemprop=\"name\">Different Work"))))
        assertNull(parseAbbRecordingEvidence(book, Jsoup.parse(original.replace("itemprop=\"author\" itemtype=\"https://schema.org/Person\">Alexander Wales", "itemprop=\"author\" itemtype=\"https://schema.org/Person\">Other Writer"))))
    }
}
