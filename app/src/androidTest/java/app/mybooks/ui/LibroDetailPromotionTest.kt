package app.mybooks.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.mybooks.AudiobookApp
import app.mybooks.data.AudioTrack
import app.mybooks.data.Book
import app.mybooks.data.ThemeMode
import app.mybooks.design.DesignComponent
import app.mybooks.sources.*
import app.mybooks.sources.libro.LibroAccountUi
import app.mybooks.sources.libro.LibroNativeUi
import app.mybooks.sources.libro.LibroSource
import app.mybooks.ui.sources.NativeSourceUi
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** Verifies Libro.fm top-of-detail promotion only happens for confirmed owned & downloadable recordings. */
class LibroDetailPromotionTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app get() = compose.activity.application as AudiobookApp
    private val libroSource = SourceInfo(LibroSource.ID, "Libro.fm", "", true)
    private val offer = CatalogBook(
        sourceId = LibroSource.ID,
        id = "9780756404741",
        title = "The Name of the Wind",
        author = "Patrick Rothfuss",
        narrator = "Rupert Degas",
        durationMs = 101_040_000,
        sizeBytes = 740_000_000,
        priceLabel = "USD 39.89",
        sourceUrl = "https://libro.fm/audiobooks/9780756404741",
    )

    @Before fun isolatedOnly() {
        assumeTrue(compose.activity.packageName in setOf("app.mybooks.redesignqa", "app.mybooks.dialqa", "app.mybooks.workshopqa"))
    }

    private fun fakeAccount(signedIn: Boolean, owned: Boolean, supportsM4b: Boolean = owned) = object : LibroAccountUi {
        override fun isSignedIn() = signedIn
        override suspend fun signIn(email: String, password: String) = Unit
        override suspend fun library(): List<CatalogBook> = if (owned) listOf(offer) else emptyList()
        override fun disconnect() = Unit
        override suspend fun supportsDownload(isbn: String) = supportsM4b
    }

    private fun withLibroFixture(signedIn: Boolean, owned: Boolean, supportsM4b: Boolean = owned, block: () -> Unit) {
        val originalSelection = app.sources.sources.value
            .filter { app.sources.discoveryEnabled(it.id) }
            .map { it.id }
            .toSet()
        @Suppress("UNCHECKED_CAST")
        val bindings = app.nativeSourceUi as MutableMap<String, NativeSourceUi>
        val previous = requireNotNull(bindings.put(LibroSource.ID, LibroNativeUi(app, app.libroLibrary, fakeAccount(signedIn, owned, supportsM4b))))
        try {
            app.sources.selectDiscoverySources(setOf(LibroSource.ID))
            block()
        } finally {
            bindings[LibroSource.ID] = previous
            app.sources.selectDiscoverySources(originalSelection)
        }
    }

    private fun showCatalog(saved: List<Book> = emptyList(), owned: Boolean = false) {
        val access = DetailSourceAccess(ownedLibroIds = if (owned) setOf(offer.id) else emptySet())
        compose.setContent {
            CompositionLocalProvider(
                LocalDetailCatalogLoader provides { _: String -> CatalogSearchBatch(listOf(offer), emptyMap(), 0) },
                LocalDetailRecordingLoader provides { it },
                LocalDetailSourceAccessLoader provides { _, _, _ -> access },
            ) {
                DesignComponent(ThemeMode.DARK) {
                    DiscoverDetail(
                        app = app,
                        group = CatalogGroup(catalogWorkKey(offer), offer, listOf(offer)),
                        sources = listOf(libroSource),
                        saved = saved,
                        follows = emptyList(),
                        onDismiss = {},
                        onSave = {},
                        onFollow = {},
                        onDownload = {},
                        onSignIn = {},
                        onPlay = {},
                        onCheckAudibleLibrary = {},
                    )
                }
            }
        }
    }

    private fun showSaved(book: Book, owned: Boolean = false) {
        val access = DetailSourceAccess(ownedLibroIds = if (owned) setOf(offer.id) else emptySet())
        compose.setContent {
            CompositionLocalProvider(
                LocalDetailCatalogLoader provides { _: String -> CatalogSearchBatch(listOf(offer), emptyMap(), 0) },
                LocalDetailRecordingLoader provides { it },
                LocalDetailSourceAccessLoader provides { _, _, _ -> access },
            ) {
                DesignComponent(ThemeMode.DARK) {
                    BookDetail(
                        app = app,
                        book = book,
                        registeredSources = listOf(libroSource),
                        saved = listOf(book),
                        follows = emptyList(),
                        taste = emptyList(),
                        onTaste = { _, _ -> },
                        onBrowseTarget = {},
                        onSimilar = {},
                        onPlay = {},
                        onFinish = {},
                        onFollow = {},
                        onRemove = {},
                        onUnlink = {},
                        onRemoveBook = {},
                        onDownload = {},
                        onSave = {},
                        onManageLists = {},
                        onRelink = {},
                        onOfferDownload = {},
                        onSignIn = {},
                        onRefreshAudible = {},
                        onOpenBook = {},
                        onSeriesPlay = {},
                    )
                }
            }
        }
    }

    @Test fun unownedLibroStaysInSourceCardAndNeverPromotesAboveSources() = withLibroFixture(signedIn = true, owned = false) {
        showCatalog()
        val inCard = hasAnyAncestor(hasTestTag("detail-source-card-librofm"))
        compose.onNodeWithTag("detail-source-card-librofm").performScrollTo()
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText("Not in Libro.fm library") and inCard).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("This recording is not in your Libro.fm library.").assertDoesNotExist()
        compose.onNodeWithText("Buy on Libro.fm").assertDoesNotExist()
        compose.onNodeWithText("Download M4B from Libro.fm").assertDoesNotExist()
        compose.onNode(hasText("Not in Libro.fm library") and inCard).assertIsDisplayed()
        compose.onNode(hasText("Check library") and inCard).assertIsDisplayed()
        compose.onNode(hasText("Buy") and inCard).assertIsDisplayed()
    }

    @Test fun ownedDownloadableLibroPromotesAboveSourcesAndSuppressesCardDuplicate() = withLibroFixture(signedIn = true, owned = true, supportsM4b = true) {
        showCatalog(owned = true)
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("Download M4B from Libro.fm").fetchSemanticsNodes().isNotEmpty()
        }
        val downloadBounds = compose.onNodeWithText("Download M4B from Libro.fm").performScrollTo().assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val sourcesBounds = compose.onNodeWithText("Sources").fetchSemanticsNode().boundsInRoot
        assertTrue("Promoted Download M4B action should appear above Sources", downloadBounds.top < sourcesBounds.top)
        val inCard = hasAnyAncestor(hasTestTag("detail-source-card-librofm"))
        compose.onNodeWithTag("detail-source-card-librofm").performScrollTo()
        compose.onAllNodes(hasText("Download") and inCard).assertCountEquals(0)
        compose.onAllNodes(hasText("Buy") and inCard).assertCountEquals(0)
    }

    @Test fun downloadedLibroShowsPlayAtTopWithoutDownloadPromotion() = withLibroFixture(signedIn = true, owned = true, supportsM4b = true) {
        val local = Book(
            id = "libro-promo-local",
            title = offer.title,
            author = offer.author,
            sourceId = LibroSource.ID,
            sourceBookId = offer.id,
            tracks = listOf(AudioTrack("file:///isolated-libro.m4b", "Local audio", 120_000)),
        )
        showCatalog(saved = listOf(local), owned = true)
        val playBounds = compose.onNodeWithText("Play").performScrollTo().assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val sourcesBounds = compose.onNodeWithText("Sources").fetchSemanticsNode().boundsInRoot
        assertTrue("Play action should appear above Sources", playBounds.top < sourcesBounds.top)
        compose.onNodeWithText("Download M4B from Libro.fm").assertDoesNotExist()
        compose.onNodeWithText("This recording is not in your Libro.fm library.").assertDoesNotExist()
    }

    @Test fun savedUnownedLibroInBookDetailStaysInSourceCard() = withLibroFixture(signedIn = true, owned = false) {
        val savedBook = Book(
            id = "libro-promo-saved",
            title = offer.title,
            author = offer.author,
            sourceId = LibroSource.ID,
            sourceBookId = offer.id,
            narrator = offer.narrator,
            durationMs = offer.durationMs,
        )
        showSaved(savedBook)
        val inCard = hasAnyAncestor(hasTestTag("detail-source-card-librofm"))
        compose.onNodeWithTag("detail-source-card-librofm").performScrollTo()
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText("Not in Libro.fm library") and inCard).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("This recording is not in your Libro.fm library.").assertDoesNotExist()
        compose.onNodeWithText("Buy on Libro.fm").assertDoesNotExist()
        compose.onNodeWithText("Download M4B from Libro.fm").assertDoesNotExist()
        compose.onNode(hasText("Not in Libro.fm library") and inCard).assertIsDisplayed()
        compose.onNode(hasText("Check library") and inCard).assertIsDisplayed()
        compose.onNode(hasText("Buy") and inCard).assertIsDisplayed()
    }
}
