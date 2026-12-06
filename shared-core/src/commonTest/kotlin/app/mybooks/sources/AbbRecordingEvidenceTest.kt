package app.mybooks.sources

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.assertEquals

class AbbRecordingEvidenceTest {
    private val first = CatalogBook("audible", "one", "Through Adversity: A LitRPG Adventure", "Alexander Wales", series = "Worth the Candle #1")
    private fun abb(title: String, vararg names: String) = CatalogBook("audiobookbay", "/abss/item/", title, "Alexander Wales")
        .let { it.copy(abbEvidence = AbbRecordingEvidence(title, it.author, names.toList())) }

    @Test fun exactPostedBookOneFilenameEstablishesAliasWithoutInventingFirstVolume() {
        val book = abb("Worth the Candle", "Worth the Candle Through Adversity Book 1 - 01.m4b", "Worth the Candle Through Adversity Book 1 - 44.m4b")
        assertTrue(sameDetailWork(first, book))
        assertTrue(sameDetailWork(book, first))
        assertFalse(sameDetailWork(first, book.copy(abbEvidence = null)))
        assertFalse(sameDetailWork(first.copy(series = "Worth the Candle #2"), book))
        assertEquals("Worth the Candle", book.title)
    }

    @Test fun exactJoinedBookTwoNameNeedsAuthorSeriesVolumeAndFileCorroboration() {
        val second = first.copy(title = "Trust and Consequences: A LitRPG Adventure", series = "Worth the Candle #2")
        val book = abb("Worth the Candle - Trustand Consequences - Book2", "WorththeCandleTrustandConsequencesPart1WorththeCandleBook2.m4a", "WorththeCandleTrustandConsequencesPart2WorththeCandleBook2.m4a")
        assertTrue(sameDetailWork(second, book))
        assertTrue(sameDetailWork(book, second))
        assertFalse(sameDetailWork(second, book.copy(abbEvidence = null)))
        assertFalse(sameDetailWork(second.copy(author = "Someone Else"), book))
        assertFalse(sameDetailWork(second.copy(series = null), book))
        assertFalse(sameDetailWork(second.copy(series = "Another Series #2"), book))
        assertFalse(sameDetailWork(first, book))
    }

    @Test fun conflictingFilesTitlesAndCollectionsNeverBorrowAnAlias() {
        val filename = "Worth the Candle Through Adversity Book 1 - 01.m4b"
        assertFalse(sameDetailWork(first, abb("Worth the Candle Collection", filename)))
        assertFalse(sameDetailWork(first, abb("Worth the Candle - Different Story - Book1", filename)))
        assertFalse(sameDetailWork(first, abb("Worth the Candle", filename, "Worth the Candle Through Adversity Book 2.m4b")))
        assertFalse(sameDetailWork(first, abb("Worth the Candle", "Through Adversity Book 1.m4b")))
        assertFalse(sameDetailWork(first, abb("Worth the Candle")))
        assertFalse(sameDetailWork(first, abb("Worth the Candle", "Worth the Candle Through Adversity Book 1-3.m4b")))
        val original = abb("Worth the Candle", filename)
        assertFalse(sameDetailWork(first, original.copy(abbEvidence = original.abbEvidence!!.copy(author = "Other"))))
    }
    @Test fun shortTitleDoesNotMatchLongerTitleComponents() {
        val war = first.copy(title = "War", series = "Example Saga #1")
        val other = abb("Example Saga - Warden - Book1", "Example Saga Warden Book 1.mp3")
        assertFalse(verifiedAbbReference(other, war))
    }

}
