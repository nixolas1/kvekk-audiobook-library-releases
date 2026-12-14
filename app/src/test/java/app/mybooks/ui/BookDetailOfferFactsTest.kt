package app.mybooks.ui

import app.mybooks.sources.CatalogBook
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class BookDetailOfferFactsTest {
    private val displayed = CatalogBook("audible", "B000000001", "Title", "Author",
        durationMs = 3_600_000, releaseDate = "2026-10-24", narrator = "Reader")

    @Test fun malformedLandingPagesDoNotBreakOfferRendering() {
        for (url in listOf("https://source.example/a%zz", "https://source.example/book?q=|")) {
            val offer = displayed.copy(sourceId = "audiobookbay", id = url, sourceUrl = url)
            assertNull(detailSourceLandingPage(offer, "www.audible.com", setOf("source.example")))
        }
        val audible = displayed.copy(id = "invalid", audibleUrl = "https://www.audible.com/bad%", sourceUrl = null)
        assertNull(detailSourceLandingPage(audible, "www.audible.com"))
    }

    @Test fun libroEditionsKeepTheirRecordingFactsAndPreferExactOwnedId() {
        val older = displayed.copy(sourceId = "librofm", id = "9780000000001", releaseDate = "2001-01-01")
        val newer = older.copy(id = "9780000000002", releaseDate = "2020-01-01", durationMs = 7_200_000)
        val groups = detailSourceEditions(listOf(older, displayed, newer), setOf(newer.id))
        assertEquals(2, groups.size)
        assertEquals(listOf(newer, older), groups.first())
        assertEquals("Jan 1, 2020", detailOfferRelease(groups.first().first(), displayed))
        assertEquals("Jan 1, 2001", detailOfferRelease(groups.first().last(), displayed))
    }

    @Test fun genericAvailabilityPromptDoesNotBecomeRecordingMetadata() {
        assertTrue(detailOfferFacts(displayed.copy(availabilityLabel = "Check availability"), displayed).isEmpty())
        assertTrue(detailOfferFacts(displayed.copy(availabilityLabel = "Check edition and availability on Libro.fm"), displayed).isEmpty())
        assertEquals(listOf("Borrowed"), detailOfferFacts(displayed.copy(availabilityLabel = "Borrowed"), displayed))
    }

    @Test fun sameRecordingAtTwoLibrariesIsOneEditionGroup() {
        val oslo = displayed.copy(sourceId = "no.deichman.libby", id = "oslo:7000001", title = "The Lantern Library", author = "Mira Vale",
            durationMs = 15_360_000, sizeBytes = 117_000_000, narrator = null, releaseDate = null,
            availabilityLabel = "Not available now: place a hold · Oslo Public Library")
        val queer = oslo.copy(id = "queerlib:7000001", availabilityLabel = "Not available now: place a hold · Queer Liberation Library")
        val groups = detailSourceEditions(listOf(oslo, queer, displayed), emptySet())
        assertEquals(2, groups.size)
        assertEquals(listOf(oslo, queer), groups.first())
        assertEquals(listOf(displayed), groups.last())
        // A different edition at the second library keeps its own card.
        val otherEdition = queer.copy(id = "queerlib:7000002", durationMs = oslo.durationMs + 60_000)
        assertEquals(3, detailSourceEditions(listOf(oslo, otherEdition, displayed), emptySet()).size)
    }

    @Test fun unknownRecordingFactsKeepOffersApart() {
        val noSize = displayed.copy(sourceId = "no.deichman.libby", id = "a:1", sizeBytes = 0)
        assertEquals(2, detailSourceEditions(listOf(noSize, noSize.copy(id = "b:1")), emptySet()).size)
        val noDuration = displayed.copy(sourceId = "no.deichman.libby", id = "a:1", durationMs = 0)
        assertEquals(2, detailSourceEditions(listOf(noDuration, noDuration.copy(id = "b:1")), emptySet()).size)
        val noAuthor = displayed.copy(sourceId = "no.deichman.libby", id = "a:1", author = "")
        assertEquals(2, detailSourceEditions(listOf(noAuthor, noAuthor.copy(id = "b:1")), emptySet()).size)
    }

    @Test fun identicalFactsFromOtherSourcesGroupWithinTheirSourceOnly() {
        val hoopla = displayed.copy(sourceId = "hoopla", id = "1001", sizeBytes = 123_000_000, narrator = null, releaseDate = null, availabilityLabel = null)
        val hooplaAgain = hoopla.copy(id = "1002")
        val audible = displayed.copy(sourceId = "audible", id = "B000000001", sizeBytes = 123_000_000)
        val groups = detailSourceEditions(listOf(hoopla, audible, hooplaAgain), emptySet())
        assertEquals(2, groups.size)
        assertEquals(listOf(hoopla, hooplaAgain), groups.first())
        assertEquals(listOf(audible), groups.last())
    }

    @Test fun groupingUsesRequestedRecordingKeyAndKeepsOtherFactsOnTheirOffer() {
        val base = displayed.copy(sizeBytes = 123_000_000)
        for (changed in listOf(base.copy(id = "narrator", narrator = "Different reader"),
            base.copy(id = "language", language = "German"), base.copy(id = "release", releaseDate = "2025-01-01"),
            base.copy(id = "format", audioKind = "flac"), base.copy(id = "price", priceLabel = "USD 9.99"))) {
            assertEquals(listOf(listOf(base, changed)), detailSourceEditions(listOf(base, changed), emptySet()))
            assertEquals(changed, detailSourceEditions(listOf(base, changed), emptySet()).single().last())
        }
    }

    @Test fun differingLibraryNarratorsStayOnTheirLibraryRows() {
        val first = displayed.copy(sourceId = "no.deichman.libby", sizeBytes = 123_000_000)
        val second = first.copy(id = "other", narrator = "Other reader", language = "German")
        assertNull(libbySharedNarrator(listOf(first, second)))
        assertEquals(listOf("Reader"), libbyVaryingRowFacts(first, listOf(first, second)))
        assertEquals(listOf("Other reader", "Deutsch"), libbyVaryingRowFacts(second, listOf(first, second)))
        assertEquals("Reader", libbySharedNarrator(listOf(first, first.copy(id = "same"))))
    }

    @Test fun primaryActionsOnlySuppressSameAudibleRecording() {
        assertTrue(mainAudibleActionsCover(displayed, displayed.id))
        assertTrue(mainAudibleActionsCover(displayed.copy(sourceId = "audible.owned"), displayed.id))
        assertFalse(mainAudibleActionsCover(displayed, null)) // discovery has no main section
        assertFalse(mainAudibleActionsCover(displayed.copy(id = "B000000002"), displayed.id))
        assertFalse(mainAudibleActionsCover(displayed.copy(sourceId = "audiobookbay"), displayed.id))
    }

    @Test fun audibleOnlySuppressesFactsAlreadyDisplayed() {
        assertTrue(detailOfferFacts(displayed, displayed).isEmpty())
        assertNull(detailOfferRelease(displayed, displayed))
        assertNull(detailOfferNarrator(displayed, displayed))
        val alternate = displayed.copy(durationMs = 7_200_000, releaseDate = "2026-10-25", narrator = "Other reader", language = "German")
        assertEquals(listOf("2 h"), detailOfferFacts(alternate, displayed))
        assertEquals("Deutsch", detailOfferLanguage(alternate))
        assertNull(detailOfferLanguage(displayed))
        assertEquals("Oct 25, 2026", detailOfferRelease(alternate, displayed))
        assertEquals("Other reader", detailOfferNarrator(alternate, displayed))
        assertEquals(listOf("1 h"), detailOfferFacts(displayed.copy(sourceId = "other"), displayed))
    }

    @Test fun audibleDownloadChoicesOwnSizeAndQualityInsteadOfRepeatingCatalogEstimate() {
        val audible = displayed.copy(sizeBytes = 123_000_000)
        assertTrue(detailOfferFacts(audible, displayed).isEmpty())
        assertEquals(listOf("1 h", "117 MB"), detailOfferFacts(audible.copy(sourceId = "other"), displayed))
    }

    @Test fun abbPreservesZeroSeedersAndDistinguishesUploadFromRelease() {
        val abb = displayed.copy(sourceId = "audiobookbay", durationMs = 0, releaseDate = null,
            uploadDate = "2026-10-23", seeders = 0)
        assertEquals(listOf("Uploaded Oct 23, 2026", "0 seeders"), detailOfferFacts(abb, displayed))
        assertNull(detailOfferRelease(abb, displayed))
        assertTrue(detailOfferFacts(abb.copy(uploadDate = null, seeders = null), displayed).isEmpty())
    }

    @Test fun audibleLibraryStatesRequireConfirmedEvidenceAndStayDistinct() {
        assertEquals(AudibleLibraryStatus.Owned, audibleLibraryStatus(true, true, false, false))
        assertEquals(AudibleLibraryStatus.Absent, audibleLibraryStatus(false, true, true, false))
        assertEquals(AudibleLibraryStatus.SignedOut, audibleLibraryStatus(false, false, false, false))
        assertEquals(AudibleLibraryStatus.Unknown, audibleLibraryStatus(false, true, false, false))
        assertEquals(AudibleLibraryStatus.Unavailable, audibleLibraryStatus(false, true, false, true))
        assertEquals(AudibleLibraryStatus.Absent, audibleLibraryStatus(false, true, true, true))
        assertEquals("English", detailOfferLanguage(displayed.copy(language = "eng")))
        assertEquals("Source supplied language", detailOfferLanguage(displayed.copy(language = "Source supplied language")))
    }

    @Test fun externalActionUsesExactLandingPageAndNeverAcquisitionLocator() {
        val landing = "https://audiobookbay.example/audio/title/"
        val abb = displayed.copy(sourceId = "audiobookbay", id = landing, sourceUrl = landing, audioUrl = "magnet:?xt=fixture")
        assertEquals(landing, detailSourceLandingPage(abb, "www.audible.co.uk", setOf("audiobookbay.example")))
        assertNull(detailSourceLandingPage(abb.copy(id = "unknown", sourceUrl = "magnet:?xt=fixture"), "www.audible.com"))
        assertNull(detailSourceLandingPage(abb.copy(id = "unknown", sourceUrl = "https://example.com/book.torrent"), "www.audible.com"))
        assertNull(detailSourceLandingPage(abb.copy(id = "unknown", sourceUrl = "https://example.com/book.mp3"), "www.audible.com"))
        assertEquals(landing, detailSourceLandingPage(abb.copy(id = "unknown", sourceUrl = landing, audioUrl = landing), "www.audible.com", setOf("audiobookbay.example")))
        assertEquals("https://www.audible.co.uk/pd/B000000001", detailSourceLandingPage(displayed, "www.audible.co.uk"))
        assertEquals("https://www.audible.de/pd/B000000001", detailSourceLandingPage(displayed.copy(audibleUrl = "https://www.audible.de/pd/B000000001"), "www.audible.co.uk"))
    }

    @Test fun sourceLandingPagesRejectForeignAndLegacyUnsafeUrls() {
        val hosts = setOf("source.example")
        for (url in listOf("https://evil.example/book", "http://source.example/book", "https://127.0.0.1/book", "https://user@source.example/book")) {
            val offer = displayed.copy(sourceId = "audiobookbay", id = url, sourceUrl = url)
            assertNull(url, detailSourceLandingPage(offer, "www.audible.com", hosts))
        }
        val legacy = displayed.copy(sourceId = "audiobookbay", id = "https://source.example/book", sourceUrl = null)
        assertEquals(legacy.id, detailSourceLandingPage(legacy, "www.audible.com", hosts))
        assertNull(detailSourceLandingPage(legacy, "www.audible.com"))
        assertNull(detailSourceLandingPage(displayed.copy(sourceId = "other", sourceUrl = "https://www.audible.com/book"), "www.audible.com", hosts))
    }

    @Test fun futureReleaseDefaultIsConservativeAtTodayBoundary() {
        val today = LocalDate.of(2026, 10, 24)
        assertTrue(detailReleaseIsFuture("2026-10-25", today))
        assertFalse(detailReleaseIsFuture("2026-10-24", today))
        assertTrue(detailReleaseIsFuture("2027", today))
        assertTrue(detailReleaseIsFuture("2026-11", today))
        assertTrue(detailReleaseIsFuture("2026-10-25T12:00:00Z", today))
        assertFalse(detailReleaseIsFuture("2026", today))
        assertFalse(detailReleaseIsFuture("2026-10", today))
        assertFalse(detailReleaseIsFuture("2026-13-01", today))
        assertFalse(detailReleaseIsFuture(null, today))
        assertFalse(detailReleaseIsFuture("unknown", today))
    }
}
