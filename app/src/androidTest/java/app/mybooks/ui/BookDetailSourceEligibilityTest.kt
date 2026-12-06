package app.mybooks.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.mybooks.AudiobookApp
import app.mybooks.data.AudioTrack
import app.mybooks.data.Book
import app.mybooks.data.ThemeMode
import app.mybooks.design.DesignCapture
import app.mybooks.design.DesignComponent
import app.mybooks.sources.*
import app.mybooks.sources.soulseek.SoulseekSource
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/** Production catalog/saved detail screens, real source selection and deterministic stale responses. */
class BookDetailSourceEligibilityTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app get() = compose.activity.application as AudiobookApp
    private val source = SourceInfo(SoulseekSource.ID, "Soulseek", "", true)
    private val seed = CatalogBook("goodreads", "eligibility-work", "Old Man's War", "John Scalzi")
    private val stale = seed.copy(sourceId = SoulseekSource.ID, id = "0123456789abcdef01234567",
        availabilityLabel = "MP3 · 64 kbps · Ready now", sizeBytes = 120_000_000)
    private val requests = CopyOnWriteArrayList<Pair<String, String>>()
    private val recordings = CopyOnWriteArrayList<String>()
    private var playRequests = 0

    @Before fun isolatedOnly() {
        assumeTrue(compose.activity.packageName in setOf("app.mybooks.redesignqa", "app.mybooks.dialqa", "app.mybooks.workshopqa"))
    }

    private fun show(saved: Boolean, staleOffers: Boolean) {
        val offers = if (staleOffers) listOf(stale) else emptyList()
        val local = Book(id = "eligibility-local", title = seed.title, author = seed.author,
            sourceId = SoulseekSource.ID, sourceBookId = stale.id,
            tracks = listOf(AudioTrack("file:///isolated-fixture.mp3", "Local audio", 120_000)))
        compose.setContent {
            CompositionLocalProvider(
                LocalDetailCatalogLoader provides { _: String -> CatalogSearchBatch(offers, emptyMap(), 0) },
                LocalDetailRecordingLoader provides { recordings += it.sourceId; it },
                LocalDetailSourceAccessLoader provides { _, _, _ -> DetailSourceAccess() },
                LocalDetailSourceSearchLoader provides { id, query ->
                    requests += id to query
                    CatalogSearchBatch(offers, emptyMap(), 0)
                },
            ) {
                DesignComponent(ThemeMode.DARK) {
                    if (saved) BookDetail(app, local, listOf(source), listOf(local), emptyList(), emptyList(),
                        onTaste = { _, _ -> }, onBrowseTarget = {}, onSimilar = {}, onPlay = { playRequests++ },
                        onFinish = {}, onFollow = {}, onRemove = {}, onUnlink = {}, onRemoveBook = {}, onDownload = {},
                        onSave = {}, onManageLists = {}, onRelink = {}, onOfferDownload = {}, onSignIn = {},
                        onRefreshAudible = {}, onOpenBook = {}, onSeriesPlay = {})
                    else DiscoverDetail(app, CatalogGroup("eligibility-catalog", seed, listOf(seed) + offers),
                        listOf(source), emptyList(), emptyList(), onDismiss = {}, onSave = {}, onFollow = {},
                        onDownload = {}, onSignIn = {}, onPlay = {}, onCheckAudibleLibrary = {})
                }
            }
        }
    }

    private fun select(on: Boolean) {
        compose.runOnIdle { app.sources.selectDiscoverySources(if (on) setOf(SoulseekSource.ID) else emptySet()) }
        compose.waitForIdle()
    }
    private fun assertOff() {
        compose.onNodeWithText("Search Soulseek").assertDoesNotExist()
        compose.onNodeWithText("Soulseek").assertDoesNotExist()
        compose.onNodeWithContentDescription("Search Soulseek").assertDoesNotExist()
        compose.onNodeWithContentDescription("More Soulseek options").assertDoesNotExist()
        compose.onNodeWithContentDescription("Back to book details").assertDoesNotExist()
    }
    private fun originalSelection() = app.sources.sources.value.filter { app.sources.discoveryEnabled(it.id) }.map { it.id }.toSet()

    @Test fun catalogOffOnOffClosesManualSearchAndKeepsEnabledLookupWorking() {
        val original = originalSelection()
        try {
            app.sources.selectDiscoverySources(emptySet())
            show(saved = false, staleOffers = false)
            compose.waitForIdle(); assertOff()
            assertTrue(requests.isEmpty())
            select(true)
            compose.onNodeWithText("Search Soulseek").performScrollTo().assertIsDisplayed()
            DesignCapture.capture(compose, "book-detail-source-enabled-dark", hasText("Search Soulseek"),
                "Actual catalog detail with enabled Soulseek manual search", ThemeMode.DARK, "book-details", "full-screen")
            compose.onNodeWithText("Search Soulseek").performClick()
            compose.waitUntil(5_000) { requests.isNotEmpty() }
            assertEquals(SoulseekSource.ID to "Old Mans War John Scalzi", requests.single())
            compose.onNodeWithContentDescription("Back to book details").assertIsDisplayed()
            select(false); assertOff()
            assertEquals(1, requests.size)
            DesignCapture.capture(compose, "book-detail-source-disabled-dark", hasText("Sources"),
                "Actual catalog detail after disabling Soulseek; its open search sheet is dismissed", ThemeMode.DARK, "book-details", "full-screen")
        } finally { app.sources.selectDiscoverySources(original) }
    }

    @Test fun savedOffOnOffDropsStalePeerOffersAndPreservesLocalPlay() {
        val original = originalSelection()
        try {
            app.sources.selectDiscoverySources(emptySet())
            show(saved = true, staleOffers = true)
            compose.waitForIdle(); assertOff()
            assertFalse(recordings.contains(SoulseekSource.ID))
            compose.onNodeWithText("Play").performScrollTo().performClick()
            assertEquals(1, playRequests)
            select(true)
            compose.onNodeWithContentDescription("More Soulseek options").performScrollTo().assertIsDisplayed()
            select(false); assertOff()
            compose.onNodeWithText("Play").performScrollTo().assertIsDisplayed().performClick()
            assertEquals(2, playRequests)
            assertTrue(requests.isEmpty())
        } finally { app.sources.selectDiscoverySources(original) }
    }
}
