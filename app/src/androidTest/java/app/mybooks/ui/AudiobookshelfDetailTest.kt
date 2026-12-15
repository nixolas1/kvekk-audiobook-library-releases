package app.mybooks.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.AudiobookApp
import app.mybooks.data.AudioTrack
import app.mybooks.data.Book
import app.mybooks.data.ThemeMode
import app.mybooks.design.DesignCapture
import app.mybooks.design.DesignComponent
import app.mybooks.sources.CatalogSearchBatch
import app.mybooks.sources.SourceInfo
import app.mybooks.sources.discoveryBook
import app.mybooks.ui.sources.NativeSourceUi
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class AudiobookshelfDetailTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun remoteRecordingOffersStreamAndSizedDownload() {
        val app = compose.activity.application as AudiobookApp
        assumeTrue(app.packageName in setOf("app.mybooks.redesignqa", "app.mybooks.workshopqa", "app.mybooks.dialqa"))
        val source = SourceInfo("audiobookshelf", "Audiobookshelf", "", true)
        val cover = File(app.cacheDir, "abs-detail-cover.jpg")
        InstrumentationRegistry.getInstrumentation().context.assets.open("website-fixtures/cover-0.jpg").use { input ->
            cover.outputStream().use(input::copyTo)
        }
        val remote = Book(
            id = "abs-detail", sourceId = source.id, sourceBookId = "server:listener:library:recording",
            title = "Dungeon Crawler Carl", author = "Matt Dinniman", narrator = "Jeff Hays",
            coverUrl = cover.toURI().toString(), series = "Dungeon Crawler Carl #1",
            tracks = listOf(AudioTrack("abs://abs-detail/0", "Book")), positionMs = 50_000,
            durationMs = 47_400_000, sizeBytes = 1_181_116_006, releaseDate = "2020-09-21",
        )
        val current = mutableStateOf(remote)
        var streams = 0
        var downloads = 0
        val previousSelection = app.sources.sources.value.filter { app.sources.discoveryEnabled(it.id) }.map { it.id }.toSet()
        @Suppress("UNCHECKED_CAST")
        val bindings = app.nativeSourceUi as MutableMap<String, NativeSourceUi>
        val provider = bindings.getValue(source.id)
        // Simulate a connected server without changing accounts or making a transfer.
        bindings[source.id] = object : NativeSourceUi by provider {
            @Composable override fun rememberCanPromoteBookDownload(book: Book) = provider.hasBookDownloadActions(book)
        }
        try {
            app.sources.selectDiscoverySources(setOf(source.id))
            compose.setContent {
                val book = current.value
                CompositionLocalProvider(
                    LocalDetailCatalogLoader provides { _: String -> CatalogSearchBatch(listOf(book.discoveryBook()), emptyMap(), 0) },
                    LocalDetailRecordingLoader provides { it },
                    LocalDetailSourceAccessLoader provides { _, _, _ -> DetailSourceAccess() },
                ) {
                    DesignComponent(ThemeMode.DARK) {
                        BookDetailSheet(onDismiss = {}) {
                            BookDetail(app, book, listOf(source), listOf(book), emptyList(), emptyList(),
                                onTaste = { _, _ -> }, onBrowseTarget = {}, onSimilar = {}, onPlay = { streams++ },
                                onFinish = {}, onFollow = {}, onRemove = {}, onUnlink = {}, onRemoveBook = {},
                                onDownload = { downloads++ }, onSave = {}, onManageLists = {}, onRelink = {},
                                onOfferDownload = {}, onSignIn = {}, onRefreshAudible = {}, onOpenBook = {}, onSeriesPlay = {})
                        }
                    }
                }
            }
            val stream = compose.onNodeWithText("Stream")
            val download = compose.onNodeWithText("Download · 1.1 GB")
            val heading = compose.onNodeWithText("In your Audiobookshelf")
            download.performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Size").assertDoesNotExist()
            compose.onNodeWithText("Continue listening").assertDoesNotExist()
            compose.onNodeWithText("Download from Audiobookshelf").assertDoesNotExist()
            val primary = stream.fetchSemanticsNode().boundsInRoot
            val secondary = download.fetchSemanticsNode().boundsInRoot
            assertTrue(heading.fetchSemanticsNode().boundsInRoot.bottom <= primary.top)
            assertTrue(primary.bottom <= secondary.top)
            assertEquals(primary.width, secondary.width, 1f)
            DesignCapture.capture(compose, "audiobookshelf-detail", hasText("Stream"),
                "Remote recording with reported download size", ThemeMode.DARK, "audiobookshelf-detail")
            stream.performClick()
            download.performClick()
            compose.runOnIdle { assertEquals(1, streams); assertEquals(1, downloads) }
            compose.onNodeWithText("Other audiobook sources").performScrollTo()
            DesignCapture.capture(compose, "audiobookshelf-sources", hasText("Sources"),
                "Source comparison below stream and download", ThemeMode.DARK, "audiobookshelf-detail")
            compose.runOnIdle { current.value = remote.copy(sizeBytes = 0) }
            compose.onNodeWithText("Download").performScrollTo().assertIsDisplayed()
            download.assertDoesNotExist()
            compose.runOnIdle { current.value = remote.copy(tracks = listOf(AudioTrack("file:///local.m4b", "Book"))) }
            compose.onNodeWithText("Continue listening").performScrollTo().assertIsDisplayed()
            heading.assertDoesNotExist()
            stream.assertDoesNotExist()
            download.assertDoesNotExist()
        } finally {
            bindings[source.id] = provider
            app.sources.selectDiscoverySources(previousSelection)
            cover.delete()
        }
    }
}
