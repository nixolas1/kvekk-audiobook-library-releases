package app.mybooks.playback

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.AudiobookApp
import app.mybooks.data.AudioTrack
import app.mybooks.data.Book
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.sin

/**
 * Real AudioService + MediaController: the notification/headset custom commands (previous chapter, rewind, forward, next chapter).
 * Uses a generated 130 s low-rate tone per file, so seeks never reach a file end. Guarded to the isolated QA package.
 */
@RunWith(AndroidJUnit4::class)
class SystemMediaControlsTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val app get() = context.applicationContext as AudiobookApp
    private val seekPreference by lazy { SeekPreference.get(context) }
    private val prefs = context.getSharedPreferences("seek_intervals", android.content.Context.MODE_PRIVATE)
    private val savedPrefs = prefs.all.toMap()
    private val dir = File(context.cacheDir, "system-media-controls-${UUID.randomUUID()}")
    private lateinit var book: Book
    private lateinit var connection: PlaybackConnection
    private var controller: MediaController? = null

    private companion object {
        const val PREVIOUS_CHAPTER = "app.mybooks.media.PREVIOUS_CHAPTER"
        const val NEXT_CHAPTER = "app.mybooks.media.NEXT_CHAPTER"
        const val REWIND = "app.mybooks.media.REWIND"
        const val FORWARD = "app.mybooks.media.FORWARD"
        val ACTIONS = listOf(PREVIOUS_CHAPTER, REWIND, FORWARD, NEXT_CHAPTER)
        const val TRACK_MS = 130_000L
    }

    /** 8 kHz mono 16-bit sine of [seconds]; about 2 MB, with a real WAV header so ExoPlayer reports the true duration. */
    private fun wav(file: File, seconds: Int, hz: Double) {
        val rate = 8000
        val samples = rate * seconds
        val data = ByteBuffer.allocate(samples * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until samples) data.putShort((sin(2 * PI * hz * i / rate) * 6000).toInt().toShort())
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(36 + data.capacity()); put("WAVEfmt ".toByteArray())
            putInt(16); putShort(1); putShort(1); putInt(rate); putInt(rate * 2); putShort(2); putShort(16)
            put("data".toByteArray()); putInt(data.capacity())
        }
        file.outputStream().use { it.write(header.array()); it.write(data.array()) }
    }

    @Before fun setUp() {
        assumeTrue("Run only in the isolated QA package", context.packageName in setOf("app.mybooks.redesignqa", "app.mybooks.seekrestore.discoveryqa"))
        dir.mkdirs()
        val files = listOf(220.0, 330.0).mapIndexed { i, hz -> File(dir, "Chapter ${i + 1}.wav").also { wav(it, (TRACK_MS / 1000).toInt(), hz) } }
        book = Book(title = "System media controls", tracks = files.map { AudioTrack(Uri.fromFile(it).toString(), it.name, TRACK_MS) })
        kotlinx.coroutines.runBlocking { app.library.dao.save(book) }
        seekPreference.update(SeekIntervals(10, 5))
        lateinit var future: com.google.common.util.concurrent.ListenableFuture<MediaController>
        instrumentation.runOnMainSync {
            connection = PlaybackConnection(context)
            future = MediaController.Builder(context, SessionToken(context, ComponentName(context, AudioService::class.java))).buildAsync()
            connection.play(book)
        }
        controller = future.get(15, TimeUnit.SECONDS)
        await { it.bookId == book.id && it.chapters.size == 2 && !it.chaptersLoading }
    }

    @After fun tearDown() {
        if (!::connection.isInitialized) return
        instrumentation.runOnMainSync {
            connection.stop(); connection.release()
            controller?.release()
        }
        kotlinx.coroutines.runBlocking { app.library.dao.removeBook(book) }
        ListeningHistory.get(context).removeBook(book.id)
        val editor = prefs.edit().clear()
        savedPrefs.forEach { (k, v) -> if (v is Int) editor.putInt(k, v) }
        editor.commit()
        seekPreference.update(SeekIntervals(savedPrefs["back"] as? Int ?: 20, savedPrefs["forward"] as? Int ?: 30))
        dir.deleteRecursively()
    }

    private fun await(timeoutMs: Long = 20_000, what: String = "condition", condition: (PlaybackState) -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (!condition(connection.state.value)) {
            assertTrue("timed out waiting for $what; state=${connection.state.value}", System.currentTimeMillis() < end); Thread.sleep(100)
        }
    }
    private fun main(block: () -> Unit) = instrumentation.runOnMainSync(block)
    private fun send(action: String): SessionResult {
        var future: com.google.common.util.concurrent.ListenableFuture<SessionResult>? = null
        main { future = controller!!.sendCustomCommand(SessionCommand(action, Bundle.EMPTY), Bundle.EMPTY) }
        return future!!.get(10, TimeUnit.SECONDS)
    }
    private fun position(): Long { var p = 0L; main { p = controller!!.currentPosition }; return p }
    private fun track(): Int { var t = 0; main { t = controller!!.currentMediaItemIndex }; return t }
    private fun playing(): Boolean { var p = false; main { p = controller!!.isPlaying }; return p }
    private fun seekPaused(trackIndex: Int, positionMs: Long) {
        main { connection.seekTrack(trackIndex, positionMs) }
        await(what = "seek to $trackIndex@$positionMs") { it.trackIndex == trackIndex && it.positionMs in positionMs..positionMs + 500 }
    }
    private fun pause() { main { connection.pause() }; await(what = "paused") { !it.playing } }
    private fun assertSuccess(action: String) {
        val code = send(action).resultCode
        assertEquals("$action result", SessionResult.RESULT_SUCCESS, code)
    }

    @Test fun buttonsAndCommandsAreExposedToSystemControllers() {
        await(what = "playing") { it.playing }
        val advertised = ArrayList<String?>(); val available = HashMap<String, Boolean>()
        main {
            controller!!.mediaButtonPreferences.mapTo(advertised) { it.sessionCommand?.customAction }
            ACTIONS.forEach { available[it] = controller!!.availableSessionCommands.contains(SessionCommand(it, Bundle.EMPTY)) }
        }
        ACTIONS.forEach { assertTrue("$it missing from mediaButtonPreferences $advertised", it in advertised); assertEquals("$it not an available command", true, available[it]) }
    }

    @Test fun rewindAndForwardFollowSeekPreferencesAndKeepPauseState() {
        await(what = "audio advancing") { it.playing && it.positionMs > 800 }
        val first = connection.state.value.positionMs
        await(what = "position progress") { it.positionMs > first + 500 }
        pause()
        seekPaused(0, 60_000)
        assertSuccess(REWIND); await(what = "rewind 10 s") { it.positionMs in 49_900..50_500 }
        assertSuccess(FORWARD); await(what = "forward 5 s") { it.positionMs in 54_900..55_500 }
        assertFalse("rewind/forward must not resume", playing())

        seekPreference.update(SeekIntervals(5, 10))
        await(what = "preference state") { seekPreference.state.value == SeekIntervals(5, 10) }
        assertSuccess(REWIND); await(what = "rewind 5 s") { it.positionMs in 49_900..50_500 }
        assertSuccess(FORWARD); await(what = "forward 10 s") { it.positionMs in 59_900..60_500 }
        assertFalse(playing())
        // the notification buttons' labels follow the preference
        var labels = emptyList<String>()
        val end = System.currentTimeMillis() + 5000
        while (System.currentTimeMillis() < end) {
            main { labels = controller!!.mediaButtonPreferences.filter { it.sessionCommand?.customAction in listOf(REWIND, FORWARD) }.map { it.displayName.toString() } }
            if (labels.size == 2 && labels.any { "5" in it } && labels.any { "10" in it }) break
            Thread.sleep(100)
        }
        assertTrue("button labels $labels should mention 5 and 10", labels.size == 2 && labels.any { "5" in it } && labels.any { "10" in it })
    }

    @Test fun chapterCommandsCrossFilesAndKeepPauseState() {
        await(what = "playing") { it.playing }
        pause()
        seekPaused(0, 10_000)
        assertSuccess(NEXT_CHAPTER); await(what = "next chapter") { it.trackIndex == 1 && it.currentChapterIndex == 1 && it.positionMs < 1_000 }
        assertFalse(playing())
        seekPaused(1, 2_000)
        assertSuccess(PREVIOUS_CHAPTER); await(what = "previous within 3 s goes back") { it.trackIndex == 0 && it.currentChapterIndex == 0 }
        assertEquals(0, track()); assertFalse(playing())
        seekPaused(1, 20_000)
        assertSuccess(PREVIOUS_CHAPTER); await(what = "previous after 3 s restarts") { it.trackIndex == 1 && it.positionMs < 1_000 }
        assertEquals(1, track()); assertFalse(playing())
        assertTrue(position() < 1_000)
        assertEquals(SessionResult.RESULT_SUCCESS, send(NEXT_CHAPTER).resultCode)  // last chapter: no-op, still paused on the same file
        Thread.sleep(500); assertEquals(1, track()); assertFalse(playing())
    }

    @Test fun commandsKeepPlayingWhenPlayingAndNotificationShadeScreenshot() {
        await(what = "playing") { it.playing && it.positionMs > 500 }
        seekPreference.update(SeekIntervals(10, 5))
        main { connection.seekTrack(0, 30_000) }
        await(what = "seek while playing") { it.positionMs >= 30_000 }
        assertSuccess(FORWARD)
        await(what = "forward while playing") { it.playing && it.positionMs >= 35_000 }
        assertTrue("forward while playing must keep playing", playing())

        // Shade capture: let the media notification post, open the shade, pause so the frame is stable.
        Thread.sleep(1500)
        val ui = instrumentation.uiAutomation
        assertTrue(ui.performGlobalAction(AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS))
        Thread.sleep(1500)
        pause()
        Thread.sleep(500)
        // Exercise the real System UI action, not only a controller belonging to the app.
        fun find(node: android.view.accessibility.AccessibilityNodeInfo?, label: String): android.view.accessibility.AccessibilityNodeInfo? {
            if (node == null) return null
            if (node.contentDescription?.toString() == label) return node
            for (i in 0 until node.childCount) find(node.getChild(i), label)?.let { return it }
            return null
        }
        val before = position()
        val rewindButton = find(ui.rootInActiveWindow, "Rewind 10s")
        assertNotNull("System media rewind button", rewindButton)
        assertTrue(rewindButton!!.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK))
        await(what = "system rewind") { kotlin.math.abs(it.positionMs - (before - 10_000)) < 500 }
        assertFalse(playing())
        val shot: Bitmap = ui.takeScreenshot()!!
        val target = File(context.cacheDir, "system-media-controls.png")
        try {
            target.outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
            assertTrue(target.length() > 0)
        } finally {
            ui.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
            shot.recycle()
        }
        assertFalse(playing())
    }
}
