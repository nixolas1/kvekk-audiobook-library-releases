package app.mybooks.data

import app.mybooks.sources.CatalogBook
import org.junit.Assert.*
import org.junit.Test
import java.net.URI
import java.net.URLDecoder

class BookSupportLinksTest {
    private val downloaded = Book(title = "Fixture", finished = true, sourceId = "goodreads",
        acquisitionId = "completed-job", acquisitionSourceId = "audiobookbay", acquisitionKind = "TORRENT")

    @Test fun supportRequiresFinishedCompletedAbbAcquisitionRegardlessOfMetadataSource() {
        assertTrue(shouldOfferBookSupport(downloaded))
        assertTrue(shouldOfferBookSupport(downloaded.copy(acquisitionKind = "TORBOX")))
        assertFalse(shouldOfferBookSupport(downloaded.copy(finished = false)))
        assertFalse(shouldOfferBookSupport(downloaded.copy(acquisitionId = null)))
        assertFalse(shouldOfferBookSupport(downloaded.copy(acquisitionId = " ")))
        assertFalse(shouldOfferBookSupport(downloaded.copy(acquisitionSourceId = null)))
        assertFalse(shouldOfferBookSupport(downloaded.copy(acquisitionSourceId = "librivox")))
        // A failed replacement offer may change its pending format; completed origin stays authoritative.
        assertTrue(shouldOfferBookSupport(downloaded.copy(acquisitionKind = "HTTP")))
        assertFalse(shouldOfferBookSupport(downloaded.copy(sourceId = "audiobookbay", acquisitionSourceId = "audible")))
        assertFalse(shouldOfferBookSupport(Book(title = "Fixture", sourceId = "audiobookbay", finished = true)))
    }

    @Test fun worldCatUsesTitleAuthorWithoutPromotingWorkIsbnToRecordingIdentity() {
        val seed = CatalogBook("fixture", "42", "A & B / Æther?", "Jane O'Writer", isbn = "9781250395627")
        val url = worldCatLookupUrl(seed)
        assertEquals("https", URI(url).scheme)
        assertEquals("search.worldcat.org", URI(url).host)
        assertEquals("ti:A & B / Æther? au:Jane O'Writer", URLDecoder.decode(URI(url).rawQuery.substringAfter("q="), "UTF-8"))
        assertFalse(url.contains("/isbn/"))
    }

    @Test fun onlyValidatedExplicitRecordingIsbnUsesExactLookup() {
        val seed = CatalogBook("fixture", "42", "Fixture", "Unknown author")
        assertEquals("https://search.worldcat.org/isbn/9781250395627", worldCatLookupUrl(seed, "978-1-250-39562-7"))
        assertTrue(worldCatLookupUrl(seed, "9781250395628").contains("/search?q="))
        assertFalse(worldCatLookupUrl(seed).contains("Unknown"))
        assertEquals("ti:Fixture", URLDecoder.decode(URI(worldCatLookupUrl(seed)).rawQuery.substringAfter("q="), "UTF-8"))
    }
}
