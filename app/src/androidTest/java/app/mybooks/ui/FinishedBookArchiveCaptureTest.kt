package app.mybooks.ui

import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.mybooks.AudiobookApp
import app.mybooks.data.*
import app.mybooks.design.DesignCapture
import app.mybooks.playback.PlaybackConnection
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File

class FinishedBookArchiveCaptureTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun finishedPageOpensExplicitArchiveReviewAndBackKeepsAudio() {
        val app = compose.activity.application as AudiobookApp
        check(app.packageName == "app.mybooks.coverqa")
        check(runBlocking { app.library.dao.allBooks().isEmpty() })
        val settings = app.preferences.state.value
        val local = File(app.filesDir, "finished-screen-fixture.m4a").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val book = Book(title = "The Last Lantern", author = "Morgan Vale", finished = true,
            durationMs = 3_600_000, tracks = listOf(AudioTrack(local.toURI().toString(), local.name, 3_600_000, managed = true, sizeBytes = local.length())))
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = MockResponse().setHeader("Content-Type", "application/json").setBody(when (request.path) {
                "/status" -> """{"isInit":true}"""
                "/api/me" -> """{"id":"capture-user","username":"Sample listener","permissions":{"download":true,"upload":true}}"""
                "/api/libraries" -> """{"libraries":[{"id":"capture-library","name":"My audiobook shelf","mediaType":"book","folders":[{"id":"capture-folder","fullPath":"/audiobooks/finished"}]}]}"""
                else -> "{}"
            })
        }
        server.start()
        var playback: PlaybackConnection? = null
        try {
            runBlocking {
                app.audiobookshelf.connect(server.url("/").newBuilder().host("127.0.0.1").build().toString(), apiKey = "synthetic-fixture-key", allowLanHttp = true)
                app.library.dao.save(book)
            }
            app.preferences.update(settings.copy(theme = ThemeMode.DARK))
            compose.runOnUiThread { compose.activity.enableEdgeToEdge(); playback = PlaybackConnection(app) }
            DesignCapture.launchListener(compose, app, requireNotNull(playback))
            DesignCapture.awaitDisplayed(compose, hasText(book.title))
            compose.onNodeWithText(book.title).performClick()
            val archive = hasText("Upload and delete local audio") and hasClickAction()
            DesignCapture.awaitDisplayed(compose, hasText("Listen again"))
            compose.onNode(archive).performScrollTo()
            val listen = compose.onNodeWithText("Listen again").fetchSemanticsNode().boundsInRoot
            val action = compose.onNode(archive).fetchSemanticsNode().boundsInRoot
            val relatedActionGap = 8 * compose.activity.resources.displayMetrics.density
            assertTrue("Archive keeps an 8dp gap below Listen again", action.top - listen.bottom >= relatedActionGap - 1)
            DesignCapture.capture(compose, "finished-book-archive-action-dark", archive,
                "Actual listener finished-book detail; managed local fixture; no upload performed", ThemeMode.DARK, "finished-archive")
            compose.onNode(archive).performClick()
            DesignCapture.awaitDisplayed(compose, hasText("Archive finished book"))
            compose.onNodeWithText("/audiobooks/finished").assertIsDisplayed()
            // The finished detail and full-screen review are both native dialogs. Compose keeps
            // the underlying semantics; the last matching action belongs to the topmost review.
            compose.onAllNodes(archive).assertCountEquals(2).onLast().performScrollTo().assertIsEnabled()
            DesignCapture.capture(compose, "finished-book-archive-review-dark", hasText("Archive finished book"),
                "Actual listener archive destination review; explicit destructive action not pressed", ThemeMode.DARK, "finished-archive")
            compose.onNodeWithContentDescription("Back").performClick()
            assertTrue(local.exists())
            assertEquals(book.tracks, runBlocking { app.library.dao.book(book.id) }!!.tracks)
            assertEquals(0, app.audiobookshelf.state.value.uploadJobs.count { it.book.id == book.id })
        } finally {
            playback?.let { compose.runOnUiThread { it.stop(); it.release() } }
            runBlocking { app.audiobookshelf.disconnect(); app.library.dao.removeBook(book) }
            app.preferences.update(settings); local.delete(); server.shutdown()
        }
    }
}
