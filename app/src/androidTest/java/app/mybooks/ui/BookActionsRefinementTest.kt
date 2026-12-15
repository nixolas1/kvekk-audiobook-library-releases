package app.mybooks.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.AudiobookApp
import app.mybooks.data.*
import app.mybooks.design.DesignCapture
import app.mybooks.playback.AudioService
import app.mybooks.playback.PlaybackConnection
import app.mybooks.playback.ListeningHistory
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID

/** Complete app navigation with real local audio; cancellation must preserve the fixture bytes. */
class BookActionsRefinementTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun libraryBookMenuOpensSeriesAndClearsFinishedWithoutLosingProgress() {
        val app = compose.activity.application as AudiobookApp
        assumeTrue(app.packageName in setOf("app.mybooks.redesignqa", "app.mybooks.workshopqa"))
        val originalSettings = app.preferences.state.value
        val display = app.getSharedPreferences("library_display", 0)
        val originalSeries = display.getBoolean("series", true)
        val audio = File(app.filesDir, "library-finished-${UUID.randomUUID()}.wav")
        InstrumentationRegistry.getInstrumentation().context.assets.open("playback-check.wav").use { input ->
            audio.outputStream().use { input.copyTo(it) }
        }
        val originalBytes = audio.readBytes()
        val book = Book(title = "Sample Lantern · Finished volume", author = "Sample Lantern Author",
            series = "Sample Finished Lantern Saga #1", finished = true,
            tracks = listOf(AudioTrack(Uri.fromFile(audio).toString(), audio.name, 4000, managed = true, sizeBytes = audio.length())),
            positionMs = 1000, lastPlayedAt = 123456)
        val progress = PlaybackProgress(book.id, 0, 1500, 234567)
        var playback: PlaybackConnection? = null
        fun click(label: String) = compose.onNode(hasText(label) and hasClickAction()).performClick()
        fun openOptions() {
            DesignCapture.awaitDisplayed(compose, hasContentDescription("Options for ${book.title}"))
            compose.onNodeWithContentDescription("Options for ${book.title}").performClick()
        }
        try {
            runBlocking {
                app.library.dao.save(book)
                app.library.dao.persistProgress(progress)
            }
            display.edit().putBoolean("series", false).commit()
            app.preferences.update(originalSettings.copy(theme = ThemeMode.DARK, librarySort = LibrarySort.ADDED, librarySortDescending = true))
            compose.runOnUiThread { compose.activity.enableEdgeToEdge(); playback = PlaybackConnection(app) }
            DesignCapture.launchListener(compose, app, requireNotNull(playback))
            DesignCapture.awaitDisplayed(compose, hasText("Library") and hasClickAction())
            click("Library")
            DesignCapture.awaitDisplayed(compose, hasText("Books") and hasClickAction())
            click("Books")
            openOptions()
            compose.onNodeWithText("Open book details").assertDoesNotExist()
            compose.onNodeWithText("Go to series").assertIsDisplayed().assertIsEnabled().assertHasClickAction()
            compose.onNodeWithText("Mark as not finished").assertIsDisplayed()
            compose.onNodeWithText("Remove from library").assertIsDisplayed()
            compose.onNodeWithText("Keeps your listening position and history").assertDoesNotExist()
            compose.onNodeWithText("Audio files stay.", substring = true).assertIsDisplayed()
            DesignCapture.capture(compose, "library-finished-book-actions", hasText("Mark as not finished"),
                "Actual Library Books menu; finished saved series volume with persisted listening position",
                ThemeMode.DARK, "library-finished-actions")
            click("Go to series")
            DesignCapture.awaitDisplayed(compose, hasText("Sample Finished Lantern Saga"))
            compose.onNodeWithText("Sample Finished Lantern Saga").assertIsDisplayed()
            compose.onNodeWithContentDescription("Back to book details").performClick()
            openOptions()
            click("Mark as not finished")
            compose.waitUntil(10_000) { runBlocking { app.library.dao.book(book.id)?.finished == false } }
            val saved = runBlocking { app.library.dao.book(book.id)!! }
            assertFalse(saved.finished)
            assertEquals(progress.position, saved.positionMs)
            assertEquals(progress.track, saved.trackIndex)
            assertEquals(progress.playedAt, saved.lastPlayedAt)
            assertEquals(progress, runBlocking { app.library.dao.savedProgress(book.id) })
            assertEquals(book.tracks, saved.tracks)
            assertArrayEquals(originalBytes, audio.readBytes())
            openOptions()
            compose.onNodeWithText("Mark as finished").assertIsDisplayed()
            compose.onNodeWithText("Mark as not finished").assertDoesNotExist()
            DesignCapture.capture(compose, "library-book-unfinished-progress-kept", hasText("Mark as finished"),
                "Library menu reopened after clearing finished status; Room flag false, persisted position and original audio retained",
                ThemeMode.DARK, "library-finished-actions")
        } finally {
            playback?.let { connection -> compose.runOnUiThread { connection.release() } }
            runBlocking { app.library.dao.book(book.id)?.let { app.library.dao.removeBook(it) } }
            audio.delete()
            display.edit().putBoolean("series", originalSeries).commit()
            app.preferences.update(originalSettings)
        }
    }

    @Test fun finishedLocalBookOffersRatingSafeDeletionAndUploadFromOnDevice() {
        val app = compose.activity.application as AudiobookApp
        assumeTrue(app.packageName == "app.mybooks.redesignqa")
        assumeTrue(app.audiobookshelf.state.value.connection?.connected != true)
        val originalSettings = app.preferences.state.value
        val display = app.getSharedPreferences("library_display", 0)
        val originalSeries = display.getBoolean("series", true)
        val audio = File(app.filesDir, "book-actions-${UUID.randomUUID()}.wav")
        InstrumentationRegistry.getInstrumentation().context.assets.open("playback-check.wav").use { input ->
            audio.outputStream().use { input.copyTo(it) }
        }
        val originalBytes = audio.readBytes()
        val book = Book(title = "The Last Lantern", author = "Sample Author", series = "Sample Lantern Saga #1", finished = true,
            tracks = listOf(AudioTrack(Uri.fromFile(audio).toString(), audio.name, 4000, managed = true, sizeBytes = audio.length())))
        var playback: PlaybackConnection? = null
        fun click(label: String) = compose.onNode(hasText(label) and hasClickAction()).performClick()
        fun capture(name: String, ready: SemanticsMatcher) = DesignCapture.capture(compose, name, ready,
            "Finished managed WAV fixture; disconnected Audiobookshelf", ThemeMode.DARK, "book-actions")
        try {
            // Earlier versions of the adjacent generated-audio fixture omitted this cleanup.
            // Only remove its recognizable task-owned records in the isolated QA package.
            runBlocking {
                app.library.dao.allBooks().filter { old -> old.title == "Chapter controls check" &&
                    old.tracks.isNotEmpty() && old.tracks.all { it.uri.contains("/chapter-controls-") } }.forEach { old ->
                    ListeningHistory.get(app).removeBook(old.id)
                    app.getSharedPreferences("chapter-numbering", 0).edit().remove("${old.id}.intros").commit()
                    app.library.dao.removeBook(old)
                }
            }
            runBlocking { app.library.dao.save(book) }
            display.edit().putBoolean("series", false).commit()
            app.preferences.update(originalSettings.copy(theme = ThemeMode.DARK, librarySort = LibrarySort.ADDED))
            compose.runOnUiThread { compose.activity.enableEdgeToEdge(); playback = PlaybackConnection(app) }
            DesignCapture.launchListener(compose, app, requireNotNull(playback))
            DesignCapture.awaitDisplayed(compose, hasText("On device") and hasClickAction())
            compose.onNode(hasText("On device") and hasClickAction()).performScrollTo().performClick()
            DesignCapture.awaitDisplayed(compose, hasText(book.title))
            capture("book-actions-on-device-list", hasText(book.title))
            compose.onNodeWithContentDescription("Options for ${book.title}").performClick()
            DesignCapture.awaitDisplayed(compose, hasText("Send to Audiobookshelf"))
            capture("book-actions-on-device-options", hasText("Send to Audiobookshelf"))
            compose.onNodeWithText("Go to series").assertIsDisplayed()
            click("Go to series")
            DesignCapture.awaitDisplayed(compose, hasText("Sample Lantern Saga"))
            compose.onNodeWithText("Sample Lantern Saga").assertIsDisplayed()
            compose.onNodeWithContentDescription("Back to book details").performClick()
            DesignCapture.awaitDisplayed(compose, hasContentDescription("Options for ${book.title}"))
            compose.onNodeWithContentDescription("Options for ${book.title}").performClick()
            DesignCapture.awaitDisplayed(compose, hasText("Send to Audiobookshelf"))
            click("Send to Audiobookshelf")
            DesignCapture.awaitDisplayed(compose, hasText("Connect Audiobookshelf"))
            capture("book-actions-upload-connect", hasText("Connect Audiobookshelf"))
            DesignCapture.pressBack()
            DesignCapture.awaitDisplayed(compose, hasText("Close") and hasClickAction())
            click("Close")
            compose.onNode(hasText(book.title) and hasClickAction()).performClick()
            DesignCapture.awaitDisplayed(compose, hasText("By"))
            capture("book-actions-finished-detail-top", hasText("By"))
            compose.onNodeWithText("Mark as not finished").assertDoesNotExist()
            compose.onAllNodes(hasText("Listen again") and hasClickAction()).assertCountEquals(1)
            compose.onNodeWithContentDescription("Like").performScrollTo().assertIsDisplayed()
            compose.onNodeWithContentDescription("Not for me").assertIsDisplayed()
            compose.onNodeWithText("Rate:").assertIsDisplayed()
            val rateBounds = compose.onNodeWithText("Rate:").fetchSemanticsNode().boundsInRoot
            val finishedBounds = compose.onNode(hasText("Finished") and !hasClickAction()).fetchSemanticsNode().boundsInRoot
            val dislikeBounds = compose.onNodeWithContentDescription("Not for me").fetchSemanticsNode().boundsInRoot
            assertTrue("Finished status, Rate label and thumbs fit one row", finishedBounds.right <= rateBounds.left && rateBounds.right < dislikeBounds.left)
            assertEquals(rateBounds.center.y, dislikeBounds.center.y, 2f)
            compose.onNodeWithText("Delete files").performScrollTo().assertIsDisplayed()
            compose.onNodeWithContentDescription("Send to Audiobookshelf").assertIsDisplayed()
            compose.onNodeWithContentDescription("More book actions").assertIsDisplayed()
            val uploadBounds = compose.onNodeWithContentDescription("Send to Audiobookshelf").fetchSemanticsNode().boundsInRoot
            val deleteBounds = compose.onNodeWithText("Delete files").fetchSemanticsNode().boundsInRoot
            assertEquals("Upload and delete share one utility row", uploadBounds.center.y, deleteBounds.center.y, 2f)
            capture("book-actions-finished-detail-local", hasText("Delete files"))
            compose.onNodeWithContentDescription("More book actions").performClick()
            DesignCapture.awaitDisplayed(compose, hasText("Mark as not finished"))
            capture("book-actions-finished-detail-more", hasText("Mark as not finished"))
            DesignCapture.pressBack()
            compose.onNodeWithText("Delete files").performClick()
            DesignCapture.awaitDisplayed(compose, hasText("Remove downloaded audio?"))
            capture("book-actions-delete-confirmation", hasText("Remove downloaded audio?"))
            click("Keep files")
            compose.onNodeWithText("Remove downloaded audio?").assertDoesNotExist()
            assertArrayEquals(originalBytes, audio.readBytes())
            val saved = runBlocking { app.library.dao.book(book.id) }
            assertTrue(saved?.finished == true)
            assertEquals(book.tracks, saved?.tracks)
        } finally {
            playback?.let { connection -> compose.runOnUiThread { connection.stop(); connection.release() } }
            app.stopService(Intent(app, AudioService::class.java))
            runBlocking { app.library.dao.book(book.id)?.let { app.library.dao.removeBook(it) } }
            audio.delete()
            display.edit().putBoolean("series", originalSeries).commit()
            app.preferences.update(originalSettings)
        }
    }
}
