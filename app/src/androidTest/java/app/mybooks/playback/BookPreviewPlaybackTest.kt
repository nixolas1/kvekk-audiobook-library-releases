package app.mybooks.playback

import android.content.ComponentName
import android.content.Intent
import android.media.AudioManager
import android.media.AudioFocusRequest
import android.media.AudioAttributes
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.rules.ActivityScenarioRule
import app.mybooks.MainActivity
import org.junit.Rule
import app.mybooks.AudiobookApp
import app.mybooks.data.AudioTrack
import app.mybooks.data.Book
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Generated AAC decoding in an isolated app; never run against the listener's account package. */
class BookPreviewPlaybackTest {
    @get:Rule val activity = ActivityScenarioRule(MainActivity::class.java)
    @Test fun samplePausesMainDecodesAndStaysOutsideLibraryAcrossLifecycleAndOwners() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext as AudiobookApp
        check(app.packageName == "app.mybooks.previewqa")
        val beforeIds = app.library.dao.allBooks().map { it.id }.toSet()
        val bytes = instrumentation.context.assets.open("libro/generated-tone.m4b").use { it.readBytes() }
        val file = File(app.cacheDir, "preview-main-${UUID.randomUUID()}.m4b").apply { writeBytes(bytes) }
        val book = Book(id = "preview-main-${UUID.randomUUID()}", title = "Synthetic main audiobook",
            tracks = listOf(AudioTrack(file.toURI().toString(), "Generated AAC.m4b", durationMs = 5000)))
        app.library.dao.save(book)
        val future = withContext(Dispatchers.Main) { MediaController.Builder(app, SessionToken(app, ComponentName(app, AudioService::class.java))).buildAsync() }
        val mainController = withContext(Dispatchers.IO) { future.get(15, TimeUnit.SECONDS) }
        val engines = mutableListOf<ExoPlayer>()
        var created = 0
        val main = withContext(Dispatchers.Main) { PlaybackConnection(app) }
        val previews = withContext(Dispatchers.Main) {
            BookPreviewPlayer(app, main::pause) {
                created++
                ExoPlayer.Builder(app).setMediaSourceFactory(DefaultMediaSourceFactory(DataSource.Factory { ByteArrayDataSource(bytes) }))
                    .build().also { engines.add(it) }
            }
        }
        val parent = Any()
        val child = Any()
        suspend fun await(condition: () -> Boolean) = withTimeout(15_000) { while (!withContext(Dispatchers.Main) { condition() }) delay(20) }
        try {
            withContext(Dispatchers.Main) {
                previews.enter(parent)
                assertEquals("No player or audio focus before an explicit sample gesture", 0, created)
                main.play(book)
            }
            await { mainController.isPlaying && mainController.currentPosition > 100 }
            withContext(Dispatchers.Main) {
                previews.toggle(parent, "invalid", "file:///never-play.m4b")
                assertNotNull(previews.state.value.error)
                assertTrue(mainController.isPlaying)
                assertEquals(0, created)
                previews.toggle(parent, "cancelled", "https://samples.example.test/cancelled.m4b")
                assertTrue(previews.state.value.loading)
                previews.toggle(parent, "cancelled", "https://samples.example.test/cancelled.m4b")
                assertNull(previews.state.value.recordingKey)
            }
            await { !mainController.isPlaying }
            withContext(Dispatchers.Main) { mainController.play() }
            await { mainController.isPlaying }
            withContext(Dispatchers.Main) { previews.toggle(parent, "fixture:a", "https://samples.example.test/a.m4b") }
            await { previews.state.value.playing && previews.state.value.positionMs > 200 && !mainController.isPlaying }
            withContext(Dispatchers.Main) {
                assertTrue("Sample duration comes from actual decoded audio", previews.state.value.durationMs in 4000..6000)
                assertTrue(mainController.currentMediaItem!!.mediaId.startsWith(book.id))
                previews.toggle(parent, "fixture:a", "https://samples.example.test/a.m4b")
            }
            await { previews.state.value.paused }
            val paused = previews.state.value.positionMs
            delay(150)
            withContext(Dispatchers.Main) { assertEquals(paused, previews.state.value.positionMs); previews.toggle(parent, "fixture:a", "https://samples.example.test/a.m4b") }
            await { previews.state.value.playing && previews.state.value.positionMs > paused + 100 }
            withContext(Dispatchers.Main) {
                previews.enter(child)
                assertEquals("fixture:a", previews.state.value.recordingKey)
                assertTrue(previews.state.value.playing)
                assertFalse(mainController.isPlaying)
                previews.toggle(child, "fixture:b", "https://samples.example.test/b.m4b")
            }
            await { previews.state.value.playing && previews.state.value.positionMs > 100 }
            withContext(Dispatchers.Main) {
                assertEquals(3, created)
                previews.leave(parent) // Disposing a retained background detail cannot stop the active child.
                assertEquals("fixture:b", previews.state.value.recordingKey)
                previews.setForeground(false)
                assertNull(previews.state.value.recordingKey)
                previews.setForeground(true)
                assertNull(previews.state.value.recordingKey)
                assertFalse(mainController.isPlaying)
                previews.toggle(child, "fixture:c", "https://samples.example.test/c.m4b")
            }
            await { previews.state.value.playing }
            val audioManager = app.getSystemService(AudioManager::class.java)
            val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setOnAudioFocusChangeListener { }.build()
            withContext(Dispatchers.Main) { assertEquals(AudioManager.AUDIOFOCUS_REQUEST_GRANTED, audioManager.requestAudioFocus(focus)) }
            await { previews.state.value.recordingKey == null }
            withContext(Dispatchers.Main) { audioManager.abandonAudioFocusRequest(focus) }
            delay(100)
            withContext(Dispatchers.Main) {
                assertNull(previews.state.value.recordingKey)
                assertFalse(mainController.isPlaying)
                previews.toggle(child, "fixture:completion", "https://samples.example.test/completion.m4b")
            }
            await { previews.state.value.playing }
            withContext(Dispatchers.Main) { engines.last().seekTo(4900) }
            await { previews.state.value.recordingKey == null }
            withContext(Dispatchers.Main) {
                assertFalse(mainController.isPlaying)
                previews.toggle(child, "fixture:d", "https://samples.example.test/d.m4b")
            }
            await { previews.state.value.playing }
            withContext(Dispatchers.Main) {
                previews.leave(child)
                assertEquals("fixture:d", previews.state.value.recordingKey)
                assertTrue(previews.state.value.playing)
                assertFalse(mainController.isPlaying)
                previews.toggleCurrent()
            }
            await { previews.state.value.paused }
            withContext(Dispatchers.Main) {
                assertEquals("fixture:d", previews.state.value.recordingKey)
                previews.toggleCurrent()
            }
            await { previews.state.value.playing }
            withContext(Dispatchers.Main) {
                previews.dismiss()
                assertNull(previews.state.value.recordingKey)
                assertFalse(previews.state.value.active)
                assertFalse(mainController.isPlaying)
            }
            assertEquals(beforeIds + book.id, app.library.dao.allBooks().map { it.id }.toSet())
            assertTrue(ListeningHistory.get(app).events.value.all { it.bookId in beforeIds || it.bookId == book.id })
        } finally {
            withContext(Dispatchers.Main) {
                previews.release()
                main.stop(); main.release()
                mainController.release()
            }
            app.stopService(Intent(app, AudioService::class.java))
            app.library.dao.book(book.id)?.let { app.library.dao.removeBook(it) }
            ListeningHistory.get(app).removeBook(book.id)
            file.delete()
        }
    }
}
