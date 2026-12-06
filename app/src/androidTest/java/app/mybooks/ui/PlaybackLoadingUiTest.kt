package app.mybooks.ui

import androidx.activity.ComponentActivity
import android.content.ComponentName
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import app.mybooks.playback.AudioService
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.AudiobookApp
import app.mybooks.data.*
import app.mybooks.playback.PlaybackConnection
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Gate actual Media3 input, not a fake loading timer. Never runs against the real library. */
class PlaybackLoadingUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app get() = compose.activity.application as AudiobookApp
    private fun capture(name: String) {
        compose.waitForIdle()
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        File(app.getExternalFilesDir(null), "$name.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }

    @Test fun actualBufferingCanCancelRetryAndRecoverFromProtectedPreparationFailure() {
        assumeTrue(app.packageName == "app.mybooks.redesignqa")
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val audio = InstrumentationRegistry.getInstrumentation().context.assets.open("playback-check.wav").use { it.readBytes() }
        val server = MockWebServer().apply { dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path?.startsWith("/delayed") == true) { entered.countDown(); release.await(20, TimeUnit.SECONDS) }
                return MockResponse().setHeader("Content-Type", "audio/wav").setBody(Buffer().write(audio))
            }
        }; start() }
        val delayed = Book(title = "Preparing a listen", author = "Fixture author", tracks = listOf(AudioTrack(server.url("/delayed.wav").toString(), "Audio", 4000)))
        val failed = Book(title = "Unavailable protected fixture", tracks = listOf(AudioTrack("audible-offline://${UUID.randomUUID()}", "Protected audio")))
        val ready = Book(title = "Ready after retry", tracks = listOf(AudioTrack(server.url("/ready.wav").toString(), "Audio", 4000)))
        val books = listOf(delayed, failed, ready)
        val original = app.preferences.state.value
        var full by mutableStateOf(true)
        var captureGeneration by mutableIntStateOf(0)
        lateinit var connection: PlaybackConnection
        runBlocking { books.forEach { app.library.dao.save(it) } }
        compose.runOnUiThread {
            app.preferences.update(original.copy(autoSleep = false))
            connection = PlaybackConnection(app)
            // Exercise cancel/retry immediately, before the async controller connection can settle.
            connection.play(delayed); connection.pause(); connection.toggle()
            assertTrue(connection.state.value.loading)
            assertEquals(delayed.id, connection.state.value.bookId)
        }
        try {
            compose.setContent { AppTheme(ThemeMode.LIGHT) { Surface(Modifier.fillMaxSize().safeDrawingPadding()) {
                val state by connection.state.collectAsState()
                val book = books.firstOrNull { it.id == state.bookId } ?: delayed
                key(captureGeneration) {
                if (full) PlayerPanel(app, connection, state, book, 20, {}, {})
                else Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                    MiniPlayer(state, book, onClick = {}, onToggle = connection::toggle)
                }
                }
            } } }
            fun captureAnimated(name: String) {
                // Infinite animations are skipped by the automatic Compose test clock.
                // Recreate only the UI under a manual clock, leaving real Media3 state untouched.
                compose.mainClock.autoAdvance = false
                try {
                    compose.runOnUiThread { captureGeneration++ }
                    compose.mainClock.advanceTimeBy(450)
                    capture(name)
                    compose.mainClock.advanceTimeBy(350)
                    capture("$name-phase2")
                } finally { compose.mainClock.autoAdvance = true }
            }
            compose.runOnIdle {
                connection.play(delayed)
                assertTrue(connection.state.value.loading)
                assertEquals(delayed.id, connection.state.value.bookId)
                connection.play(delayed) // A second start while pending must not enqueue another selection.
            }
            assertTrue(entered.await(10, TimeUnit.SECONDS))
            compose.waitUntil(10_000) { connection.state.value.loading }
            compose.onNodeWithContentDescription("Cancel loading").assertIsDisplayed()
            fun left(label: String) = compose.onNode(hasContentDescription(label, substring = true)).fetchSemanticsNode().boundsInRoot.left
            assertTrue(left("Playback speed,") < left("Sleep timer,"))
            assertTrue(left("Sleep timer,") < left("Equalizer,"))
            captureAnimated("playback-loading-full")
            compose.runOnIdle { full = false }
            compose.onNodeWithContentDescription("Cancel loading").assertIsDisplayed()
            captureAnimated("playback-loading-mini")
            compose.onNodeWithContentDescription("Cancel loading").performClick()
            compose.waitUntil(5_000) { !connection.state.value.loading }
            release.countDown()
            compose.runOnIdle { assertFalse(connection.state.value.playing) }
            compose.runOnIdle { connection.toggle() }
            compose.waitUntil(10_000) { connection.state.value.playing && connection.state.value.positionMs > 0 && !connection.state.value.loading }
            // Notification-style resume and a controller attaching to an already-active service
            // must adopt the service output latch rather than trusting a cached isPlaying flag.
            compose.runOnIdle { connection.pause() }
            lateinit var externalFuture: com.google.common.util.concurrent.ListenableFuture<MediaController>
            compose.runOnUiThread { externalFuture = MediaController.Builder(app,
                SessionToken(app, ComponentName(app, AudioService::class.java))).buildAsync() }
            val external = externalFuture.get(10, TimeUnit.SECONDS)
            lateinit var attached: PlaybackConnection
            try {
                compose.runOnUiThread { external.play() }
                compose.waitUntil(10_000) { connection.state.value.playing && !connection.state.value.loading }
                compose.runOnUiThread { attached = PlaybackConnection(app) }
                try {
                    compose.waitUntil(10_000) { attached.state.value.bookId == delayed.id && attached.state.value.playing && !attached.state.value.loading }
                } finally { compose.runOnUiThread { attached.release() } }
            } finally { compose.runOnUiThread { MediaController.releaseFuture(externalFuture) } }
            compose.runOnIdle { connection.play(failed); assertEquals(failed.id, connection.state.value.bookId) }
            compose.waitUntil(10_000) { connection.state.value.error != null && !connection.state.value.loading }
            compose.runOnIdle { assertEquals(failed.id, connection.state.value.bookId); connection.play(ready) }
            compose.waitUntil(10_000) { connection.state.value.bookId == ready.id && connection.state.value.playing && !connection.state.value.loading }
            compose.runOnIdle { assertNull(connection.state.value.error) }
        } finally {
            release.countDown()
            compose.runOnUiThread { connection.stop(); connection.release(); app.preferences.update(original) }
            runBlocking { books.forEach { app.library.dao.removeBook(it) } }
            server.shutdown()
        }
    }
}
