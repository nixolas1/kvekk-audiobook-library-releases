package app.mybooks.ui

import app.mybooks.sources.CatalogBook
import app.mybooks.sources.libby.LibbyCard
import app.mybooks.sources.libby.LibbyLoan
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale

class LibbyTitleScopeTest {
    private fun book(id: String, source: String = "no.deichman.libby") = CatalogBook(source, id, "Fixture", "Author")
    private val loan = LibbyLoan("42", "card-a", "Fixture", "Author", null, libraryKey = "deichman")

    @Test fun catalogueMatchRequiresExactLibraryAndRecording() {
        assertTrue(libbyLoanMatches(book("deichman:42"), loan))
        assertFalse(libbyLoanMatches(book("bergen:42"), loan))
        assertFalse(libbyLoanMatches(book("deichman:43"), loan))
        assertFalse(libbyLoanMatches(book("deichman:42", "other"), loan))
    }
    @Test fun explicitLoanReferenceRequiresExactCard() {
        assertTrue(libbyLoanMatches(book("loan:card-a:42"), loan))
        assertFalse(libbyLoanMatches(book("loan:card-b:42"), loan))
        assertFalse(libbyLoanMatches(book("loan:card-a:43"), loan))
    }
    @Test fun legacyNumbersHaveDeichmanScopeAndOpaqueIdsFallBackToSelectedLibrary() {
        assertEquals("deichman" to "42", libbyTitleScope(book("42")))
        assertTrue(libbyLoanMatches(book("42"), loan))
        assertEquals("https://libbyapp.com/library/bergen/everything/page-1/42", libbyOfficialUrl(book("bergen:42"), "deichman"))
        assertEquals("https://libbyapp.com/library/bergen", libbyOfficialUrl(book("loan:card-a:42"), "bergen"))
        assertEquals("https://libbyapp.com/library/bergen", libbyOfficialUrl(null, "bergen"))
    }
    @Test fun loanAttributionFormatsLibraryAndDueDateWithoutRedundantCard() {
        val card = LibbyCard("card-a", "Main Card", "deichman", "Deichman", "1")
        val datedLoan = loan.copy(
            libraryName = "Deichman",
            dueAtEpochMs = Instant.parse("2026-10-14T12:00:00Z").toEpochMilli(),
            cardName = "Main Card",
        )
        val attribution = libbyLoanAttribution(datedLoan, listOf(datedLoan), listOf(card), zoneId = ZoneOffset.UTC, locale = Locale.US)
        assertEquals("Deichman", attribution.libraryLabel)
        assertNull(attribution.cardLabel)
        assertEquals("Due Oct 14", attribution.dueLabel)
        assertEquals("Deichman · Due Oct 14", attribution.subtitle())
    }
    @Test fun loanAttributionIncludesCardWhenMultipleCardsShareLibraryOrTitle() {
        val firstCard = LibbyCard("card-a", "Main Card", "deichman", "Deichman", "1")
        val secondSameLibraryCard = LibbyCard("card-b", "", "deichman", "Deichman", "1")
        val sameLibraryAttribution = libbyLoanAttribution(
            loan.copy(libraryName = "Deichman", cardName = "Main Card"),
            listOf(loan),
            listOf(firstCard, secondSameLibraryCard),
        )
        assertEquals("Main Card", sameLibraryAttribution.cardLabel)

        val bergenCard = LibbyCard("card-b", "", "bergen", "Bergen Public Library", "2")
        val deichmanLoan = loan.copy(libraryName = "Deichman", cardName = "Main Card")
        val bergenLoan = loan.copy(cardId = "card-b", libraryKey = "bergen", libraryName = null, cardName = null)
        val allLoans = listOf(deichmanLoan, bergenLoan)
        val cards = listOf(firstCard, bergenCard)
        assertEquals("Main Card", libbyLoanAttribution(deichmanLoan, allLoans, cards).cardLabel)
        val bergenAttribution = libbyLoanAttribution(bergenLoan, allLoans, cards)
        assertEquals("Bergen Public Library", bergenAttribution.libraryLabel)
        assertEquals("Card …rd-b", bergenAttribution.cardLabel)
    }
    @Test fun libraryFiltersDeduplicateLibrariesAndFilterLoans() {
        val deichmanLoan = loan.copy(libraryName = null)
        val bergenLoan = loan.copy(id = "99", cardId = "card-b", libraryKey = "bergen", libraryName = "Bergen Public Library")
        val cards = listOf(
            LibbyCard("card-a", "Card A", "deichman", "Deichman", "1"),
            LibbyCard("card-b", "Card B", "bergen", "Bergen Public Library", "2"),
            LibbyCard("card-c", "Card C", "nypl", "New York Public Library", "3"),
        )
        val filters = libbyLibraryFilters(listOf(deichmanLoan, bergenLoan), cards)
        assertEquals(
            listOf(
                LibbyLibraryFilter("key:deichman", "Deichman", 1),
                LibbyLibraryFilter("key:bergen", "Bergen Public Library", 1),
                LibbyLibraryFilter("key:nypl", "New York Public Library", 0),
            ),
            filters,
        )
        assertEquals(listOf(deichmanLoan, bergenLoan), libbyFilterLoans(listOf(deichmanLoan, bergenLoan), null, cards))
        assertEquals(listOf(bergenLoan), libbyFilterLoans(listOf(deichmanLoan, bergenLoan), "key:bergen", cards))
        assertTrue(libbyFilterLoans(listOf(deichmanLoan, bergenLoan), "key:nypl", cards).isEmpty())
    }
}
