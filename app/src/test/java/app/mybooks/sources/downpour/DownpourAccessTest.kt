package app.mybooks.sources.downpour

import app.mybooks.sources.CatalogBook
import org.junit.Assert.*
import org.junit.Test

/** Positive account/edition/export markup is constructed. Only the signed-out fragment is a live capture. */
class DownpourAccessTest {
    private val book = CatalogBook("downpour", "book-jsm3", "Automatic Noodle", "Annalee Newitz", isbn = "9781250395627")
    private fun signedOut() = requireNotNull(javaClass.getResource("/downpour/library-signed-out.html")).readText()
    private fun library(content: String) = "<section class='shopify-section--my-library'><div class='bookshelf-data-container'>$content</div></section>"
    private fun entry(id: String = book.id, actions: String = "", text: String = "") =
        "<product-item id='owned-fixture'><a href='/products/$id'>Sample edition</a><span data-format='audiobook'>Audiobook</span>$text$actions</product-item>"
    private fun parse(html: String, url: String = DownpourAccessStore.LIBRARY_URL) =
        DownpourAccessStore.parseRenderedPage(url, html, book, "fixture-account-session", 1000)

    @Test fun actualPublicLibraryFragmentProvesSignedOutOnlyAtItsOfficialRoute() {
        assertEquals(DownpourAccessStatus.SIGNED_OUT, parse(signedOut()).status)
        for (url in listOf("https://evil.test/pages/my-library", "http://downpour.com/pages/my-library",
            "https://user:secret@downpour.com/pages/my-library", "https://downpour.com:444/pages/my-library",
            "https://downpour.com/account/orders", "https://my.downpour.com"))
            assertEquals(DownpourAccessStatus.UNKNOWN, parse(signedOut(), url).status)
        assertEquals(DownpourAccessStatus.UNKNOWN, parse("<h5>You must be signed in to access your library.</h5>").status)
    }

    @Test fun absencePurchaseHistoryAndForeignEditionsNeverProveOwnership() {
        assertEquals(DownpourAccessStatus.UNKNOWN, parse(library("")).status)
        assertEquals(DownpourAccessStatus.UNKNOWN, parse("<title>Just a moment...</title>").status)
        assertEquals(DownpourAccessStatus.UNKNOWN, parse(library(entry("book-other", "<button>Download</button>"))).status)
        assertEquals(DownpourAccessStatus.UNKNOWN, parse(library(entry(actions = "<button>Download</button>", text = "ISBN: 9781250395634"))).status)
        assertEquals(DownpourAccessStatus.UNKNOWN, parse("<section class='order-history'>${entry(actions = "<button>Download invoice</button>")}</section>").status)
        assertEquals(DownpourAccessStatus.UNKNOWN, parse(library("<div class='recommendations'>${entry(actions = "<button>Download</button>")}</div>")).status)
    }

    @Test fun exactLibraryPlaybackProofDoesNotBecomeAnExport() {
        val owned = parse(library(entry(actions = "<button data-action='play-book'>Play</button>")))
        assertEquals(DownpourAccessStatus.OWNED, owned.status)
        assertEquals(DownpourAccessStatus.APP_ONLY,
            parse(library(entry(actions = "<button>Download</button>", text = "This Title is App Exclusive"))).status)
        assertEquals(DownpourAccessStatus.UNOWNED,
            parse(library(entry(text = "You do not own this title"))).status)
        assertEquals(DownpourAccessStatus.UNKNOWN, parse(library(entry(text = "Purchased on 1 January"))).status)
    }

    @Test fun onlyEnabledFullBookControlWithinTheExactEditionCanBecomeDownloadable() {
        assertEquals(DownpourAccessStatus.DOWNLOADABLE, parse(library(entry(actions = "<button>Download full audiobook</button>"))).status)
        for (action in listOf("<button disabled>Download</button>", "<button disabled='disabled'>Download</button>",
            "<button aria-disabled='true'>Download</button>", "<button>Download sample</button>", "<button>Play sample</button>"))
            assertNotEquals(DownpourAccessStatus.DOWNLOADABLE, parse(library(entry(actions = action))).status)
    }

    @Test fun aNewAccountSessionRejectsAnOlderInFlightObservation() {
        val store = DownpourAccessStore { 1000L }
        val first = store.beginSession()
        store.observe(first, book, DownpourAccessStore.LIBRARY_URL, library(entry(actions = "<button>Download</button>")))
        store.requireDownloadable(book)
        val second = store.beginSession()
        assertEquals(DownpourAccessStatus.UNKNOWN, store.current(book).status)
        store.observe(first, book, DownpourAccessStore.LIBRARY_URL, library(entry(actions = "<button>Download</button>")))
        assertEquals(DownpourAccessStatus.UNKNOWN, store.current(book).status)
        store.observe(second, book, DownpourAccessStore.LIBRARY_URL, signedOut())
        assertEquals(DownpourAccessStatus.SIGNED_OUT, store.current(book).status)
        store.observe(second, book, DownpourAccessStore.LIBRARY_URL, library(entry(actions = "<button>Download</button>")))
        store.invalidate(first)
        assertEquals(DownpourAccessStatus.DOWNLOADABLE, store.current(book).status)
    }

    @Test fun signOutInvalidatesAllPreviouslyVerifiedEditionsInTheSession() {
        val store = DownpourAccessStore { 1000L }
        val session = store.beginSession()
        store.observe(session, book, DownpourAccessStore.LIBRARY_URL, library(entry(actions = "<button>Download</button>")))
        store.observe(session, book.copy(id = "book-other"), DownpourAccessStore.LIBRARY_URL, signedOut())
        assertNotEquals(DownpourAccessStatus.DOWNLOADABLE, store.current(book).status)
    }

    @Test fun expiryClockRollbackAndRecheckRemoveDownloadAuthority() {
        var now = 1000L
        val store = DownpourAccessStore { now }
        val session = store.beginSession()
        store.observe(session, book, DownpourAccessStore.LIBRARY_URL, library(entry(actions = "<button>Download title</button>")))
        store.requireDownloadable(book)
        now += DownpourAccessStore.MAX_AGE_MS + 1
        assertEquals(DownpourAccessStatus.UNKNOWN, store.current(book).status)
        try { store.requireDownloadable(book); fail("Expired authority accepted") } catch (_: IllegalStateException) { }
        now = 999
        assertEquals(DownpourAccessStatus.UNKNOWN, store.current(book).status)
        now = 2000
        store.observe(session, book, DownpourAccessStore.LIBRARY_URL, library(entry(actions = "<button>Download</button>")))
        store.invalidate(session)
        assertEquals(DownpourAccessStatus.UNKNOWN, store.current(book).status)
    }

    @Test fun automaticChecksCoalescePerEditionButNewKnownIsbnCanRecheckImmediately() {
        val store = DownpourAccessStore { 1000L }
        val unknownIsbn = book.copy(isbn = null)
        assertNotNull(store.beginAutomaticCheck(unknownIsbn))
        assertNull(store.beginAutomaticCheck(unknownIsbn))
        store.finishAutomaticCheck(unknownIsbn)
        assertNull(store.beginAutomaticCheck(unknownIsbn))
        assertNotNull(store.beginAutomaticCheck(book))
    }

    @Test fun exactActiveAudiobookPlayerProvesLibraryAccessButNeverFileExport() {
        val player = """<main><div class="product-form bookshelf-player--active"><bookshelf-player data-variant-title="Audiobook" data-variant-sku="constructed-sku">
            <div class="bookshelf-player__container" role="region" aria-label="Audiobook Player"><button data-action="play-book">Play</button></div>
            </bookshelf-player></div></main>"""
        val url = DownpourSource.productUrl(book.id)
        assertEquals(DownpourAccessStatus.OWNED, parse(player, url).status)
        assertEquals(DownpourAccessStatus.UNKNOWN, parse(player, DownpourSource.productUrl("book-other")).status)
        assertEquals(DownpourAccessStatus.UNKNOWN, parse(player.replace("Audiobook Player", "Audiobook sample"), url).status)
        assertEquals(DownpourAccessStatus.UNKNOWN, parse(player.replace("bookshelf-player--active", "public-preview"), url).status)
        assertEquals(DownpourAccessStatus.UNKNOWN, parse(player.replace("<button data-action", "<button disabled data-action"), url).status)
    }
}
