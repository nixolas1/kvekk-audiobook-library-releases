package app.mybooks.sources.downpour

import app.mybooks.sources.CatalogBook
import org.junit.Assert.*
import org.junit.Test

class DownpourEmptyLibraryTest {
    private val book = CatalogBook("downpour", "book-jsm3", "Automatic Noodle", "Annalee Newitz")
    // The two sentences were observed in the signed-in retailer page. Only this small wrapper is constructed.
    private val notice = "<div><h5>Your library is empty.</h5><p>Find your next favorite book in the store!</p></div>"
    private fun library(body: String = notice, flags: String = "", settled: Boolean = true) =
        "<section class='shopify-section--my-library' data-kvekk-library-settled='$settled' $flags>$body</section>"
    private fun parse(html: String = library(), url: String = DownpourAccessStore.LIBRARY_URL) =
        DownpourAccessStore.parseRenderedPage(url, html, book, "observed-empty-session", 1000L)

    @Test fun affirmativeNoticeIsAnEmptyLibraryObservationOnDefaultCanonicalLibrary() {
        val result = parse()
        assertEquals(DownpourAccessStatus.EMPTY_LIBRARY, result.status)
        assertEquals(DownpourAccessStore.LIBRARY_URL, result.providerEntryUrl)
        assertEquals(book.id, result.editionId)
        assertEquals(DownpourAccessStatus.EMPTY_LIBRARY, parse(library("<p>Your library is empty.\n Find your next favorite book in the store!</p>")).status)
    }

    @Test fun filteredPaginatedOtherRoutesAndUnscopedMessagesRemainUnknown() {
        for (url in listOf("${DownpourAccessStore.LIBRARY_URL}?page=2", "${DownpourAccessStore.LIBRARY_URL}?q=Automatic",
            "${DownpourAccessStore.LIBRARY_URL}?format=audiobook", "${DownpourAccessStore.LIBRARY_URL}#audiobooks",
            "https://downpour.com/products/book-jsm3", "https://evil.test/pages/my-library")) {
            assertEquals(url, DownpourAccessStatus.UNKNOWN, parse(url = url).status)
        }
        assertEquals(DownpourAccessStatus.UNKNOWN, parse(notice).status)
        assertEquals(DownpourAccessStatus.UNKNOWN, parse(library(flags = "data-kvekk-library-filtered='true'")).status)
    }

    @Test fun loadingSignedOutAndPartialEmptyFormatMessagesNeverBecomeWholeLibraryProof() {
        assertEquals(DownpourAccessStatus.UNKNOWN, parse(library(settled = false)).status)
        assertEquals(DownpourAccessStatus.UNKNOWN, parse(library(flags = "data-kvekk-library-loading='true'")).status)
        assertEquals(DownpourAccessStatus.UNKNOWN, parse(library("<div role='progressbar'>Loading</div>$notice")).status)
        assertEquals(DownpourAccessStatus.UNKNOWN, parse(library("<p>Your library is empty.</p>")).status)
        assertEquals(DownpourAccessStatus.UNKNOWN, parse(library("<p>No audiobooks match this filter.</p>")).status)
        val signedOut = "<div class='empty-state'><h5>You must be signed in to access your library.</h5></div>"
        assertEquals(DownpourAccessStatus.SIGNED_OUT, parse(library(signedOut + notice)).status)
    }

    @Test fun normalCardReturnKeepsOnlySettledRepeatedEmptyEvidenceAndRechecksAfterInvalidation() {
        var now = 1000L
        val store = DownpourAccessStore { now }
        val session = requireNotNull(store.beginAutomaticCheck(book))
        repeat(3) { index ->
            store.observe(session, book, DownpourAccessStore.LIBRARY_URL, library())
            assertEquals(if (index < 2) DownpourAccessStatus.UNKNOWN else DownpourAccessStatus.EMPTY_LIBRARY, store.current(book).status)
            now += 1_000
        }
        store.finishAutomaticCheck(book, session)
        assertNull(store.beginAutomaticCheck(book))
        assertEquals(DownpourAccessStatus.EMPTY_LIBRARY, store.current(book).status)
        store.invalidate(session)
        assertEquals(DownpourAccessStatus.UNKNOWN, store.current(book).status)
        val refreshedSession = store.beginSession()
        repeat(3) { store.observe(refreshedSession, book, DownpourAccessStore.LIBRARY_URL, library()); now += 1_000 }
        assertEquals(DownpourAccessStatus.EMPTY_LIBRARY, store.current(book).status)
        try { store.requireDownloadable(book); fail("An empty shelf cannot authorize a download") }
        catch (_: IllegalStateException) { }
        now += DownpourAccessStore.MAX_AGE_MS + 1
        assertEquals(DownpourAccessStatus.UNKNOWN, store.current(book).status)
    }

    @Test fun hydrationToAnyRealShelfItemRevokesEmptyEvidenceWithoutInventingOwnership() {
        var now = 1000L
        val store = DownpourAccessStore { now }
        val session = store.beginSession()
        repeat(3) { store.observe(session, book, DownpourAccessStore.LIBRARY_URL, library()); now += 1_000 }
        assertEquals(DownpourAccessStatus.EMPTY_LIBRARY, store.current(book).status)
        val populated = "<div class='bookshelf-data-container'><product-item><a href='/products/unrelated'>Other edition</a></product-item></div>"
        val contradictory = parse(library(notice + populated))
        assertEquals(DownpourAccessStatus.UNKNOWN, contradictory.status)
        assertTrue(contradictory.signedInLibrary)
        store.observe(session, book, DownpourAccessStore.LIBRARY_URL, library(populated))
        assertEquals(DownpourAccessStatus.UNKNOWN, store.current(book).status)
        assertTrue(store.current(book).signedInLibrary)
        now += 1_000
        store.observe(session, book, DownpourAccessStore.LIBRARY_URL, library())
        assertEquals(DownpourAccessStatus.UNKNOWN, store.current(book).status)
    }

    @Test fun filterAndLoadingChangesResetTheRepeatedEmptyCandidate() {
        var now = 1000L
        val store = DownpourAccessStore { now }
        val session = store.beginSession()
        repeat(2) { store.observe(session, book, DownpourAccessStore.LIBRARY_URL, library()); now += 1_000 }
        store.observe(session, book, DownpourAccessStore.LIBRARY_URL, library(flags = "data-kvekk-library-filtered='true'"))
        now += 1_000
        store.observe(session, book, DownpourAccessStore.LIBRARY_URL, library())
        assertEquals(DownpourAccessStatus.UNKNOWN, store.current(book).status)
        store.observe(session, book, DownpourAccessStore.LIBRARY_URL, library(flags = "data-kvekk-library-loading='true'"))
        now += 1_000
        store.observe(session, book, DownpourAccessStore.LIBRARY_URL, library())
        assertEquals(DownpourAccessStatus.UNKNOWN, store.current(book).status)
    }
    @Test fun exactProductWithoutPlayerDoesNotForgetAJustConfirmedSignedInShelf() {
        val store = DownpourAccessStore { 1000L }
        val session = store.beginSession()
        val populated = "<div class='bookshelf-data-container'><product-item><a href='/products/unrelated'>Other edition</a></product-item></div>"
        store.observe(session, book, DownpourAccessStore.LIBRARY_URL, library(populated))
        assertTrue(store.current(book).signedInLibrary)
        store.observe(session, book, DownpourSource.productUrl(book.id), "<main><div class='product-form'></div></main>")
        assertEquals(DownpourAccessStatus.UNKNOWN, store.current(book).status)
        assertTrue(store.current(book).signedInLibrary)
    }

    @Test fun automaticProductFallbackWaitsForARealLoadedSignedInShelf() {
        var now = 1000L
        val store = DownpourAccessStore { now }
        val session = store.beginSession()
        val placeholder = "<div class='bookshelf-data-container'><product-item></product-item></div>"
        store.observe(session, book, DownpourAccessStore.LIBRARY_URL, library(placeholder, settled = false))
        assertFalse(store.shouldCheckExactProduct(book))
        repeat(3) { store.observe(session, book, DownpourAccessStore.LIBRARY_URL, library()); now += 1_000 }
        assertEquals(DownpourAccessStatus.EMPTY_LIBRARY, store.current(book).status)
        assertFalse(store.shouldCheckExactProduct(book))
        val populated = "<div class='bookshelf-data-container'><product-item><a href='/products/unrelated'>Other edition</a></product-item></div>"
        store.observe(session, book, DownpourAccessStore.LIBRARY_URL, library(populated, flags = "data-kvekk-library-loading='true'"))
        assertFalse(store.shouldCheckExactProduct(book))
        store.observe(session, book, DownpourAccessStore.LIBRARY_URL, library(populated))
        assertEquals(DownpourAccessStatus.UNKNOWN, store.current(book).status)
        assertTrue(store.shouldCheckExactProduct(book))
        store.observe(session, book, DownpourSource.productUrl(book.id), "<main><div class='product-form'></div></main>")
        assertTrue(store.current(book).signedInLibrary)
        assertEquals(DownpourAccessStatus.UNKNOWN, store.current(book).status)
    }

}
