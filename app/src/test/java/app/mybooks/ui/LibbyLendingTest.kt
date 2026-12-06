package app.mybooks.ui

import app.mybooks.sources.CatalogBook
import app.mybooks.sources.libby.LibbyHold
import app.mybooks.sources.libby.LibbyLendingAction
import app.mybooks.sources.libby.LibbyLendingDenial
import app.mybooks.sources.libby.LibbyLendingRejection
import app.mybooks.sources.libby.LibbyLoan
import org.junit.Assert.*
import org.junit.Test

class LibbyLendingTest {
    private val offer = CatalogBook("no.deichman.libby", "oslo:7000001", "The Lantern Library", "Mira Vale",
        durationMs = 15_360_000, sizeBytes = 117_000_000, availabilityLabel = "Not available now: place a hold · Oslo Public Library")

    @Test fun libraryNameAndAvailabilityComeFromTheMappedSuffix() {
        assertEquals("Oslo Public Library", libbyOfferLibraryName(offer))
        assertEquals("Not available", libbyOfferAvailability(offer))
        val available = offer.copy(availabilityLabel = "Available to borrow now · Queer Liberation Library")
        assertEquals("Available now", libbyOfferAvailability(available))
        assertEquals("Queer Liberation Library", libbyOfferLibraryName(available))
        assertNull(libbyOfferLibraryName(offer.copy(availabilityLabel = "Not available now: place a hold")))
        assertNull(libbyOfferLibraryName(offer.copy(availabilityLabel = null)))
        assertNull(libbyOfferAvailability(offer.copy(availabilityLabel = null)))
        assertNull(libbyOfferAvailability(offer.copy(availabilityLabel = "Borrowed")))
        assertNull(libbyOfferAvailability(offer.copy(availabilityLabel = "Availability unknown · Oslo Public Library")))
        val libraryOnly = offer.copy(availabilityLabel = "Oslo Public Library")
        assertNull(libbyOfferAvailability(libraryOnly))
        assertEquals("Oslo Public Library", libbyOfferLibraryName(libraryOnly))
    }

    @Test fun rowStatusPrefersConfirmedLoanThenHoldThenCatalog() {
        val now = 1_700_000_000_000L
        val day = 86_400_000L
        val loan = LibbyLoan("7000001", "card-a", "The Lantern Library", "Mira Vale", null, libraryKey = "oslo", dueAtEpochMs = now + day * 3 + 1)
        assertEquals("In your loans · 4 days left", libbyRowStatus(offer, listOf(loan), null, now))
        assertEquals("In your loans · 1 day left", libbyRowStatus(offer, listOf(loan.copy(dueAtEpochMs = now + day)), null, now))
        assertEquals("In your loans · 0 days left", libbyRowStatus(offer, listOf(loan.copy(dueAtEpochMs = now - 5)), null, now))
        assertEquals("In your loans", libbyRowStatus(offer, listOf(loan.copy(dueAtEpochMs = null)), null, now))
        assertEquals("On hold · You’re #3 in line", libbyRowStatus(offer, emptyList(), LibbyHold("card-a", "7000001", "The Lantern Library", 3, "oslo"), now))
        assertEquals("Not available", libbyRowStatus(offer, emptyList(), null, now))
        assertNull(libbyRowStatus(offer.copy(availabilityLabel = null), emptyList(), null, now))
        assertEquals(3, libbyLoanDaysLeft(now + day * 2 + 1, now))
        assertEquals(1, libbyLoanDaysLeft(now + 1, now))
        assertNull(libbyLoanDaysLeft(null, now))
        assertNull(libbyLoanDaysLeft(0, now))
    }

    @Test fun rejectionMessageCarriesStatusAndReasonOnly() {
        val rejection = LibbyLendingRejection(LibbyLendingAction.HOLD, 400, "PatronHasHoldOnTitle", null)
        assertEquals("Libby rejected the hold (400 PatronHasHoldOnTitle). Open the title in Libby instead.", libbyLendingRejectionMessage(rejection))
        assertEquals("Libby rejected the loan (500). Open the title in Libby instead.", libbyLendingRejectionMessage(LibbyLendingRejection(LibbyLendingAction.BORROW, 500, null, null)))
        assertEquals("Libby could not confirm the hold. Try again or open the title in Libby.", libbyLendingRejectionMessage(LibbyLendingRejection(LibbyLendingAction.HOLD, null, null, null)))
        assertEquals("Libby rejected the hold (400). Open the title in Libby instead.", libbyLendingRejectionMessage(LibbyLendingRejection(LibbyLendingAction.HOLD, 400, "private patron prose@example.org", null)))
        assertEquals("Hold limit reached on this card", libbyLendingDenialReason(LibbyLendingDenial.HOLD_LIMIT))
        assertEquals("No copies at this library", libbyLendingDenialReason(LibbyLendingDenial.NO_COPIES))
    }

    @Test fun libraryAliasesMatchOnlyWhenProvenByTheSameCard() {
        val aliases = setOf("fixturelibrary", "fixturelib-main")
        for (requested in aliases) {
            assertTrue(libbyLibraryMatches(requested, "fixturelib-main", aliases))
            val loan = LibbyLoan("7000001", "card-a", "Loan", "Author", null,
                libraryKey = "fixturelib-main", libraryKeys = aliases)
            assertTrue(libbyLoanMatches(offer.copy(id = "$requested:7000001"), loan))
            assertFalse(libbyLoanMatches(offer.copy(id = "$requested:wrong-title"), loan))
        }
        assertFalse(libbyLibraryMatches("wrong-library", "fixturelib-main", aliases))
        assertFalse(libbyLibraryMatches("fixturelibrary", "unrelated-library", aliases))
        assertFalse(libbyLibraryMatches("fixturelibrary", null, aliases))
        assertFalse(libbyLibraryMatches("fixturelibrary", "fixturelib-main", emptySet()))
    }

    @Test fun queueFactsStayScopedAndOmitUnknowns() {
        val queued = offer.copy(libbyAvailability = app.mybooks.sources.LibbyCatalogAvailability("oslo", "7000001", 2, 21))
        assertEquals("2 waiting · About 3 weeks", libbyQueueSummary(queued))
        assertNull(libbyQueueSummary(queued.copy(id = "other:7000001")))
        assertNull(libbyQueueSummary(queued.copy(id = "oslo:other")))
        assertNull(libbyQueueSummary(queued.copy(sourceId = "other")))
        assertNull(libbyQueueSummary(queued.copy(availabilityLabel = "Available now · Oslo")))
        assertNull(libbyQueueSummary(offer))
        assertEquals("0 waiting", libbyQueueSummary(queued.copy(libbyAvailability = queued.libbyAvailability!!.copy(holdsCount = 0, estimatedWaitDays = 0))))
        assertEquals("About 1 day", libbyQueueSummary(queued.copy(libbyAvailability = queued.libbyAvailability!!.copy(holdsCount = null, estimatedWaitDays = 1))))
        for (days in listOf(8, 15)) assertEquals("2 waiting · About $days days",
            libbyQueueSummary(queued.copy(libbyAvailability = queued.libbyAvailability!!.copy(estimatedWaitDays = days))))
        assertEquals("On hold", libbyRowStatus(offer, emptyList(), LibbyHold("card", "7000001", "Title", 0)))
    }

}
