package app.mybooks.sources.kobo

import app.mybooks.sources.FetchResult
import app.mybooks.sources.HttpFetcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class KoboOwnedDiscoveryTest {
    private val owned = KoboBackupBook("owned-revision", "One Book", "Sample Author", "https://storedownloads.kobo.com/private")

    @Test fun ownedSearchSurvivesUnavailableStorefrontWithoutExposingDeliveryLink() = runBlocking {
        val source = KoboSource(HttpFetcher { _, _ -> FetchResult(403, "challenge") }, ownedLibrary = { listOf(owned) })
        val result = source.search("Sample Author").single()
        assertEquals("owned-revision", result.id)
        assertEquals("In your Kobo library", result.availabilityLabel)
        assertNull(result.audioUrl)
        assertNull(result.sourceUrl)
    }

    @Test fun ownedMatchesDoNotHideOtherStorefrontBooksBySameAuthor() = runBlocking {
        val html = """<a href="https://www.kobo.com/audiobook/another-book"><span class="title">Another Book</span></a>"""
        val source = KoboSource(HttpFetcher { _, _ -> FetchResult(200, html) }, ownedLibrary = { listOf(owned) })
        assertEquals(listOf("owned-revision", "another-book"), source.search("Sample Author").map { it.id })
    }

    @Test fun storefrontMatchingRequiresAuthorAndKeepsMultipleOwnedRecordingChoicesExplicit() {
        val second = KoboBackupBook("another-revision", "One Book", "Sample Author", "private")
        val public = app.mybooks.sources.CatalogBook("kobo", "public-product", "One Book", "Sample Author")
        assertEquals(listOf("owned-revision", "another-revision"), matchingOwnedKoboEditions(public, listOf(owned, second)).map { it.id })
        assertTrue(matchingOwnedKoboEditions(public.copy(author = "Unknown author"), listOf(owned)).isEmpty())
        assertTrue(matchingOwnedKoboEditions(public.copy(title = "Another Book"), listOf(owned)).isEmpty())
        assertEquals(listOf(owned), matchingOwnedKoboEditions(public.copy(id = owned.id, author = "Unknown author"), listOf(owned, second)))
    }

    @Test fun durableReferenceTargetsExactBookAndRecordingWithoutCapabilityLinks() {
        val reference = KoboDownloadReference.encode("saved-record", "owned-revision")
        assertEquals("saved-record" to "owned-revision", KoboDownloadReference.decode(reference))
        for (bad in listOf("saved~record~extra", "saved~", "~record", "saved~https://example.com/audio", "saved~one\n")) {
            try { KoboDownloadReference.decode(bad); fail("Invalid reference accepted") }
            catch (_: IllegalArgumentException) { }
        }
    }
}
