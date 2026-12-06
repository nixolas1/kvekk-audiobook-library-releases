package app.mybooks.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.AudiobookApp
import app.mybooks.data.*
import app.mybooks.design.DesignComponent
import app.mybooks.design.DesignCapture
import app.mybooks.playback.AudioService
import app.mybooks.playback.PlaybackConnection
import app.mybooks.sources.*
import app.mybooks.sources.purchase.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID

/** Invented sample book, offers and local tone in the isolated QA app. No provider purchase or loan. */
class BookSupportJourneyTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @Test fun newlyLikedFinishedAbbGetsPersistentInsightBelowListenAgain() = detail(oldLike = false, expected = true)
    @Test fun previouslyLikedFinishedAbbShowsInsightWithoutAnotherRating() = detail(oldLike = true, expected = true)
    @Test fun likedUnfinishedAbbDoesNotShowInsight() = detail(oldLike = true, finished = false, expected = false)
    @Test fun likedFinishedOtherAcquisitionDoesNotShowInsight() = detail(oldLike = true, origin = "librivox", expected = false)
    @Test fun likedFinishedMetadataOnlyMatchDoesNotShowInsight() = detail(oldLike = true, origin = null, expected = false)

    private fun detail(oldLike: Boolean, finished: Boolean = true, origin: String? = "audiobookbay", expected: Boolean) {
        val app = compose.activity.application as AudiobookApp
        assumeTrue(app.packageName == "app.mybooks.redesignqa")
        val original = app.preferences.state.value
        val display = app.getSharedPreferences("library_display", 0)
        val series = display.getBoolean("series", true)
        val audio = File(app.cacheDir, "enjoyed-insight-${UUID.randomUUID()}.mp3")
        InstrumentationRegistry.getInstrumentation().context.assets.open("downpour/generated-tone.mp3").use { input -> audio.outputStream().use { input.copyTo(it) } }
        val book = Book(id = "book-support-qa-fixture", title = "Sample · A Lantern for Tomorrow", author = "Sample Author",
            sourceId = "goodreads", sourceBookId = "12345", finished = finished,
            tracks = listOf(AudioTrack(Uri.fromFile(audio).toString(), audio.name, 10_000)),
            acquisitionId = origin?.let { "completed-qa-job" }, acquisitionKind = "TORRENT", acquisitionSourceId = origin)
        val work = book.discoveryBook()
        val offers = listOf(
            CatalogBook("downpour", "book-qa-lantern", book.title, book.author, narrator = "Sample Narrator", priceLabel = "Sample USD 12.00", sourceUrl = "https://downpour.com/products/book-qa-lantern"),
            CatalogBook("kobo", "sample-lantern", book.title, book.author, sourceUrl = "https://www.kobo.com/us/en/audiobook/sample-lantern"),
            CatalogBook("downpour", "book-unrelated", "Sample · Another Book", "Other Author"),
            CatalogBook("no.deichman.libby", "deichman:42", book.title, book.author, sourceUrl = "https://libbyapp.com/library/deichman/everything/page-1/42"))
        var playback: PlaybackConnection? = null
        try {
            runBlocking {
                app.library.dao.clearFeedback(catalogWorkKey(work)); app.library.dao.save(book)
                if (oldLike) app.library.dao.feedback(DiscoveryFeedback(catalogWorkKey(work), Json.encodeToString(work), "liked", 1))
            }
            display.edit().putBoolean("series", false).commit()
            app.preferences.update(original.copy(theme = ThemeMode.DARK, librarySort = LibrarySort.ADDED))
            compose.runOnUiThread { compose.activity.enableEdgeToEdge(); playback = PlaybackConnection(app) }
            app.welcome.finish(skipped = true)
            compose.setContent { CompositionLocalProvider(LocalDetailCatalogLoader provides { _: String -> CatalogSearchBatch(offers, emptyMap(), 0) },
                LocalPurchaseOffersLoader provides { seed, native, _ -> PurchaseOffers(
                    nativeOffers = PurchaseOfferResolver.matchedNativeOffers(seed, native),
                    merchants = listOf(PurchaseMerchant("Audible", "https://www.goodreads.com/book_link/follow/1?book_id=12345", PurchaseFormat.AUDIOBOOK, "https://www.goodreads.com/book/12345/get_a_copy"),
                        PurchaseMerchant("Amazon", "https://www.goodreads.com/book_link/follow/2?book_id=12345", PurchaseFormat.UNKNOWN, "https://www.goodreads.com/book/12345/get_a_copy")), checkedAt = 1) }) {
                MyAudiobooks(app, requireNotNull(playback))
            } }
            DesignCapture.awaitDisplayed(compose, hasText(book.title) and hasClickAction())
            compose.onNode(hasText(book.title) and hasClickAction()).performClick()
            DesignCapture.awaitDisplayed(compose, hasText(if (finished) "Listen again" else "Play") and hasClickAction())
            if (!oldLike) {
                compose.onNodeWithTag("book-support-insight").assertDoesNotExist()
                compose.onNodeWithContentDescription("Like").performScrollTo().performClick()
            }
            compose.onNodeWithText("Not now").assertDoesNotExist()
            if (!expected) {
                compose.waitForIdle(); compose.onNodeWithTag("book-support-insight").assertDoesNotExist(); return
            }
            DesignCapture.awaitDisplayed(compose, hasTestTag("book-support-insight"))
            compose.onNodeWithTag("book-support-insight").performScrollTo().assertIsDisplayed()
            val nativeDownpour = hasText("Downpour") and hasAnyAncestor(hasTestTag("book-support-insight"))
            DesignCapture.awaitDisplayed(compose, nativeDownpour)
            compose.onNode(hasText("Kobo") and hasAnyAncestor(hasTestTag("book-support-insight"))).assertExists()
            compose.onNode(hasText("Audible") and hasAnyAncestor(hasTestTag("book-support-insight"))).assertExists()
            compose.onNode(hasText("Amazon") and hasAnyAncestor(hasTestTag("book-support-insight"))).assertExists()
            val play = compose.onNodeWithText("Listen again").fetchSemanticsNode().boundsInRoot
            val insight = compose.onNodeWithTag("book-support-insight").fetchSemanticsNode().boundsInRoot
            assertTrue("Enjoyed insight follows Listen again", play.bottom <= insight.top)
            val badge = compose.onNodeWithTag("book-support-heart-badge").fetchSemanticsNode().boundsInRoot
            val density = app.resources.displayMetrics.density
            val layoutGapDp = (badge.top - play.bottom) / density
            assertEquals("Listen again to heart badge layout gap", 24f, layoutGapDp, 0.5f)
            val measurements = "{\"density\":$density,\"buttonBottomPx\":${play.bottom},\"badgeTopPx\":${badge.top},\"layoutGapDp\":$layoutGapDp}"
            File(app.getExternalFilesDir(null), "design-captures/enjoyed-spacing-measurements.json").apply { parentFile!!.mkdirs(); writeText(measurements) }
            compose.onNodeWithText("Enjoyed this book?").assertExists()
            compose.onNodeWithText("Buy a copy to support the author").assertExists()
            compose.onNode(hasTestTag("worldcat-library-lookup") and hasAnyAncestor(hasTestTag("book-support-insight"))).assertDoesNotExist()
            compose.onNode(hasText("Sample · Another Book") and hasAnyAncestor(hasTestTag("book-support-insight"))).assertDoesNotExist()
            DesignCapture.capture(compose, if (oldLike) "enjoyed-existing-like-dark" else "enjoyed-new-like-dark", hasTestTag("book-support-insight"),
                "Actual saved-book detail, constructed finished ABB acquisition and exact retailer offers; generated tone, no live availability", ThemeMode.DARK, "enjoyed-insight")
            DesignCapture.pressBack()
            compose.onNode(hasText(book.title) and hasClickAction()).performClick()
            DesignCapture.awaitDisplayed(compose, hasTestTag("book-support-insight"))
            compose.onNodeWithTag("book-support-insight").performScrollTo().assertIsDisplayed()
            assertTrue(runBlocking { app.library.dao.book(book.id) }!!.finished)
            compose.onNodeWithTag("worldcat-library-lookup").assertDoesNotExist()
            compose.onNodeWithTag("other-audiobook-sources").performScrollTo().performClick()
            compose.onNodeWithTag("worldcat-library-lookup").performScrollTo().assertIsDisplayed()
            compose.onNode(hasTestTag("worldcat-library-lookup") and hasAnyAncestor(hasTestTag("book-library-sources"))).assertExists()
            if (oldLike) DesignCapture.capture(compose, "enjoyed-library-area-dark", hasTestTag("worldcat-library-lookup"),
                "Actual saved-book expanded Other audiobook sources; external WorldCat is last; no holding or loan claim", ThemeMode.DARK, "enjoyed-insight")
            if (oldLike) {
                compose.onNode(hasText("Kobo") and hasClickAction() and hasAnyAncestor(hasTestTag("book-support-insight"))).performScrollTo().performClick()
                compose.waitForIdle()
                DesignCapture.capture(compose, "enjoyed-kobo-options-dark", hasText("Close"),
                    "Native Kobo options reached from persistent insight; sample edition, no browser navigation", ThemeMode.DARK, "enjoyed-insight")
                DesignCapture.awaitDisplayed(compose, hasText("Open edition on Kobo") and hasAnyAncestor(isDialog() and hasAnyDescendant(hasText("Close"))))
                compose.onNode(hasText("Open my Kobo library") and hasAnyAncestor(isDialog() and hasAnyDescendant(hasText("Close")))).assertIsDisplayed()
                compose.onNodeWithText("Close").performClick()
                compose.onNodeWithContentDescription("Like").performScrollTo().performClick()
                compose.waitUntil(10_000) { compose.onAllNodesWithTag("book-support-insight").fetchSemanticsNodes().isEmpty() }
                compose.onNodeWithContentDescription("Like").performClick()
                DesignCapture.awaitDisplayed(compose, hasTestTag("book-support-insight"))
                runBlocking { app.library.dao.save(app.library.dao.book(book.id)!!.copy(finished = false)) }
                compose.waitUntil(10_000) { compose.onAllNodesWithTag("book-support-insight").fetchSemanticsNodes().isEmpty() }
            }
        } finally {
            playback?.let { connection -> compose.runOnUiThread { connection.stop(); connection.release() } }
            app.stopService(Intent(app, AudioService::class.java))
            runBlocking { app.library.dao.clearFeedback(catalogWorkKey(work)); app.library.dao.book(book.id)?.let { app.library.dao.removeBook(it) } }
            audio.delete(); display.edit().putBoolean("series", series).commit(); app.preferences.update(original)
        }
    }
    @Test fun retailerRowsRetryExpandAndOpenProviderReturnedUrls() {
        val app = compose.activity.application as AudiobookApp
        assumeTrue(app.packageName == "app.mybooks.redesignqa")
        val local = Book(title = "Sample · Retailer options", author = "Sample Author", finished = true,
            acquisitionId = "completed-fixture", acquisitionSourceId = "audiobookbay")
        val seed = local.discoveryBook()
        val opened = mutableListOf<String>()
        var loads = 0
        val merchants = listOf("Audible", "Amazon", "Apple Books", "Google Play", "Barnes & Noble").mapIndexed { index, label ->
            PurchaseMerchant(label, "https://www.goodreads.com/book_link/follow/${index + 1}?book_id=42",
                if (label == "Audible") PurchaseFormat.AUDIOBOOK else PurchaseFormat.UNKNOWN, "https://www.goodreads.com/book/42/get_a_copy")
        }
        compose.setContent { CompositionLocalProvider(
            LocalUriHandler provides object : UriHandler { override fun openUri(uri: String) { opened += uri } },
            LocalPurchaseOffersLoader provides { _, _, force ->
                loads++
                if (!force) error("Constructed initial retailer failure")
                PurchaseOffers(merchants = merchants, checkedAt = 1)
            }) {
            DesignComponent(ThemeMode.LIGHT) { EnjoyedBookInsight(app, seed, local, listOf(Taste(seed, "liked")), emptyList()) }
        } }
        DesignCapture.awaitDisplayed(compose, hasText("Check again"))
        compose.onNodeWithText("No purchase links found yet.").assertIsDisplayed()
        compose.onNodeWithText("Check again").performClick()
        DesignCapture.awaitDisplayed(compose, hasText("More shops"))
        compose.onNodeWithText("Barnes & Noble").assertDoesNotExist()
        compose.onNodeWithText("More shops").performClick()
        compose.onNodeWithText("Barnes & Noble").assertIsDisplayed()
        compose.onNodeWithText("Audible").performClick()
        compose.runOnIdle { assertEquals(listOf(merchants.first().url), opened); assertEquals(2, loads) }
        compose.onNodeWithText("Fewer shops").performClick()
        compose.onNodeWithText("Barnes & Noble").assertDoesNotExist()
        compose.onNodeWithTag("worldcat-library-lookup").assertDoesNotExist()
    }

}
