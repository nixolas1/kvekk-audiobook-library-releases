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

    @Test(timeout = 30_000) fun postRepeatingWrittenByWithoutReadByIsRejectedInLinearTime() {
        val book = CatalogBook("audiobookbay", "/abss/one/", "Worth the Candle", "Alexander Wales")
        val doc = Jsoup.parse(
            "<div class=\"postTitle\"><h1 itemprop=\"name\">Worth the Candle - Alexander Wales</h1></div>" +
                "<div class=\"postContent\">${"Written by Alexander Wales ".repeat(120_000)}</div>", // about 3 MiB
        )
        assertNull(parseAbbRecordingEvidence(book, doc))
    }

    @Test fun authorClaimKeepsTheLazyScanSemantics() {
        assertEquals("Alexander Wales", writtenByReadByAuthor("Written by Alexander Wales Read by Eric Michael Summerer Format: MP3"))
        assertEquals("A. Written by B", writtenByReadByAuthor("Written by A. Written by B Read by C")) // The first "Written by" wins.
        assertEquals("Read by", writtenByReadByAuthor("Written by    Read by Read by X")) // Too close to be the terminator.
        assertEquals("", writtenByReadByAuthor("Written by    Read by X")) // Only the leading whitespace can be the group.
        assertNull(writtenByReadByAuthor("Written by  Read by X"))
        assertNull(writtenByReadByAuthor("Written by: X Read by: Y"))
        assertEquals("X", writtenByReadByAuthor("WRITTEN BY\tX  READ BY Y"))
    }
}
