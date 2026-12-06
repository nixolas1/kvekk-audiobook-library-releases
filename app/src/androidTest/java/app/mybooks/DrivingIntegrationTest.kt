package app.mybooks

import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.media3.common.MediaItem
import androidx.media3.session.MediaBrowser
import androidx.media3.session.SessionToken
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.data.AudioTrack
import app.mybooks.data.Book
import app.mybooks.playback.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class DrivingIntegrationTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app get() = compose.activity.application as AudiobookApp
    private val overlay get() = InstrumentationRegistry.getArguments().getString("drivingQaOverlay") == "true"

    @Test fun legacyBrowserUsesSamePermissionBoundary() {
        assumeTrue(app.packageName == "app.mybooks.redesignqa")
        var browser: android.media.browse.MediaBrowser? = null
        var controller: android.media.session.MediaController? = null
        val id = "driving-legacy-fixture"
        val file = File(app.filesDir, "$id.wav")
        val completed = java.util.concurrent.CountDownLatch(1)
        var connected = false
        try {
            if (overlay) {
                InstrumentationRegistry.getInstrumentation().context.assets.open("playback-check.wav").use { input ->
                    file.outputStream().use(input::copyTo)
                }
                runBlocking { app.library.dao.save(Book(id = id, title = "Legacy driving fixture", author = "Legacy QA",
                    tracks = listOf(AudioTrack(Uri.fromFile(file).toString(), "One", 4000),
                        AudioTrack(Uri.fromFile(file).toString(), "Two", 4000)), trackIndex = 1, positionMs = 500, lastPlayedAt = 2)) }
            }
            compose.runOnUiThread {
                browser = android.media.browse.MediaBrowser(app, ComponentName(app, AudioService::class.java),
                    object : android.media.browse.MediaBrowser.ConnectionCallback() {
                        override fun onConnected() { connected = true; completed.countDown() }
                        override fun onConnectionFailed() { completed.countDown() }
                    }, null)
                browser!!.connect()
            }
            assertTrue("Legacy browser callback", completed.await(15, TimeUnit.SECONDS))
            assertEquals("Only the QA overlay admits this non-Auto host", overlay, connected)
            if (overlay) {
                val loaded = java.util.concurrent.CountDownLatch(1)
                var containsFixture = false
                compose.runOnUiThread {
                    assertEquals("driving:root", browser!!.root)
                    browser!!.subscribe("driving:library", object : android.media.browse.MediaBrowser.SubscriptionCallback() {
                        override fun onChildrenLoaded(parentId: String, children: MutableList<android.media.browse.MediaBrowser.MediaItem>) {
                            containsFixture = children.any { it.mediaId == "driving:book:$id" }; loaded.countDown()
                        }
                        override fun onError(parentId: String) { loaded.countDown() }
                    })
                    controller = android.media.session.MediaController(app, browser!!.sessionToken)
                }
                assertTrue(loaded.await(10, TimeUnit.SECONDS)); assertTrue(containsFixture)
                compose.runOnUiThread { controller!!.transportControls.playFromMediaId("driving:book:$id", null) }
                compose.waitUntil(15_000) {
                    val state = controller!!.playbackState
                    state?.state == android.media.session.PlaybackState.STATE_PLAYING && state.position > 1000
                }
                compose.runOnUiThread { controller!!.transportControls.pause() }
                compose.waitUntil(10_000) { controller!!.playbackState?.state == android.media.session.PlaybackState.STATE_PAUSED }
                compose.waitUntil(10_000) { runBlocking { (app.library.dao.book(id)?.positionMs ?: 0) > 500 } }
                assertEquals(1, runBlocking { app.library.dao.book(id)!!.trackIndex })
                compose.runOnUiThread { controller!!.transportControls.playFromSearch("Legacy driving fixture", null) }
                compose.waitUntil(15_000) { controller!!.playbackState?.state == android.media.session.PlaybackState.STATE_PLAYING }
                compose.runOnUiThread { controller!!.transportControls.pause() }
            }
        } finally {
            compose.runOnUiThread { browser?.disconnect() }
            if (overlay) {
                app.stopService(Intent(app, AudioService::class.java))
                runBlocking { app.library.dao.book(id)?.let { app.library.dao.removeBook(it) } }
                file.delete()
            }
        }
    }

    @Test fun browserBoundaryAndActualPlayback() {
        assumeTrue(app.packageName == "app.mybooks.redesignqa")
        val id = "driving-integration-fixture"
        val file = File(app.filesDir, "$id.wav")
        var browser: MediaBrowser? = null
        var phone: PlaybackConnection? = null
        try {
            InstrumentationRegistry.getInstrumentation().context.assets.open("playback-check.wav").use { input ->
                file.outputStream().use(input::copyTo)
            }
            val book = Book(id = id, title = "Driving fixture", author = "QA listener", tracks = listOf(
                AudioTrack(Uri.fromFile(file).toString(), "Chapter One", 4000),
                AudioTrack(Uri.fromFile(file).toString(), "Chapter Two", 4000)), trackIndex = 1, positionMs = 700,
                lastPlayedAt = 1)
            runBlocking { app.library.dao.save(book) }
            lateinit var future: com.google.common.util.concurrent.ListenableFuture<MediaBrowser>
            compose.runOnUiThread {
                future = MediaBrowser.Builder(app, SessionToken(app, ComponentName(app, AudioService::class.java))).buildAsync()
            }
            browser = future.get(15, TimeUnit.SECONDS)
            lateinit var root: com.google.common.util.concurrent.ListenableFuture<androidx.media3.session.LibraryResult<MediaItem>>
            compose.runOnUiThread { root = browser!!.getLibraryRoot(null) }
            val rootResult = root.get(10, TimeUnit.SECONDS)
            if (overlay) {
                assertEquals(0, rootResult.resultCode)
                assertEquals("driving:root", rootResult.value!!.mediaId)
                lateinit var children: com.google.common.util.concurrent.ListenableFuture<androidx.media3.session.LibraryResult<com.google.common.collect.ImmutableList<MediaItem>>>
                compose.runOnUiThread { children = browser!!.getChildren("driving:library", 0, 100, null) }
                val items = children.get(10, TimeUnit.SECONDS)
                assertEquals(0, items.resultCode)
                assertTrue(items.value!!.any { it.mediaId == "driving:book:$id" })
                compose.runOnUiThread {
                    browser!!.setMediaItem(MediaItem.Builder().setMediaId("driving:book:$id").build())
                    browser!!.prepare(); browser!!.play()
                }
            } else {
                assertTrue("Non-Auto browser must not receive a library root", rootResult.resultCode != 0)
                compose.runOnUiThread { phone = PlaybackConnection(app); phone!!.play(book) }
            }
            compose.waitUntil(15_000) {
                var advancing = false
                compose.runOnUiThread {
                    advancing = if (overlay) browser!!.isPlaying && browser!!.currentPosition > 1200
                    else phone!!.state.value.playing && phone!!.state.value.positionMs > 1200
                }
                advancing
            }
            if (overlay) {
                compose.runOnUiThread { browser!!.pause() }
                compose.waitUntil(10_000) { runBlocking { (app.library.dao.book(id)?.positionMs ?: 0) > 700 } }
            }
            if (!overlay) {
                compose.runOnUiThread { assertTrue(phone!!.state.value.playing); phone!!.pause() }
                compose.waitUntil(10_000) { !phone!!.state.value.playing }
            }
            if (!overlay) compose.waitUntil(10_000) { runBlocking { (app.library.dao.book(id)?.positionMs ?: 0) > 700 } }
        } finally {
            compose.runOnUiThread { phone?.stop(); phone?.release(); browser?.release() }
            app.stopService(Intent(app, AudioService::class.java))
            runBlocking { app.library.dao.book(id)?.let { app.library.dao.removeBook(it) } }
            file.delete()
        }
    }
}
