package app.mybooks.downloads

import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/** Converts the synthetic AAXC fixture (see scripts/create-audible-fixture.py) and plays the result. */
@RunWith(AndroidJUnit4::class)
class AudibleConversionTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val work = File(context.cacheDir, "audible-${UUID.randomUUID()}")
    private lateinit var input: File
    private lateinit var key: String
    private lateinit var iv: String
    private lateinit var wrongKey: String

    @Before fun setUp() {
        work.mkdirs()
        input = File(work, "book.aaxc")
        instrumentation.context.assets.open("audible-fixture/fixture.aaxc").use { s -> input.outputStream().use { s.copyTo(it) } }
        val json = JSONObject(instrumentation.context.assets.open("audible-fixture/fixture.json").bufferedReader().readText())
        key = json.getString("key"); iv = json.getString("iv"); wrongKey = json.getString("wrongKey")
    }

    @After fun tearDown() { work.deleteRecursively() }

    @Test fun convertsAndPlaysWithMedia3() = runBlocking {
        val output = File(work, "book.m4b")
        val progress = java.util.concurrent.CopyOnWriteArrayList<AudioPreparationProgress>()
        AudibleAudioConverter().convert(input, output, key, iv) { progress += it }
        for (step in AudioPreparationStep.entries) {
            val updates = progress.filter { it.step == step }
            assertTrue("Missing $step progress", updates.isNotEmpty())
            assertTrue("Missing $step duration: $updates", updates.all { it.durationMs in 5_500..6_500 })
            assertTrue("Missing measured $step progress: $updates", updates.any { it.processedMs > 0 })
        }
        assertTrue(output.length() > 10_000)
        val head = output.inputStream().use { s -> ByteArray(12).also { s.read(it) } }
        assertEquals("ftyp", String(head, 4, 4))
        assertNotEquals("aaxc", String(head, 8, 4))
        assertEquals(listOf(output.name), work.list()!!.filter { it.startsWith("book.m4b") })
        var player: ExoPlayer? = null
        try {
            withContext(Dispatchers.Main) {
                player = ExoPlayer.Builder(context).build().apply {
                    setMediaItem(MediaItem.fromUri(android.net.Uri.fromFile(output))); prepare(); play()
                }
            }
            withTimeout(12_000) {
                while (withContext(Dispatchers.Main) { player!!.currentPosition < 800 }) {
                    withContext(Dispatchers.Main) { check(player!!.playerError == null) { "Playback failed: ${player!!.playerError}" } }
                    delay(100)
                }
            }
            val duration = withContext(Dispatchers.Main) { player!!.duration }
            assertTrue("duration $duration", duration in 5_500..6_500)
        } finally {
            withContext(Dispatchers.Main) { player?.release() }
        }
    }

    @Test fun wrongKeyNeverPublishesOutput() = runBlocking {
        val output = File(work, "bad.m4b")
        val error = runCatching { AudibleAudioConverter().convert(input, output, wrongKey, iv) }.exceptionOrNull()
        assertTrue("expected conversion failure, got $error", error is AudibleConversionException)
        assertFalse(output.exists())
        assertTrue(work.list()!!.none { it.contains("bad.m4b") })
        assertFalse(error!!.message!!.contains(wrongKey, ignoreCase = true))
        assertFalse(error.message!!.contains(work.path))
    }

    @Test fun malformedKeysAreRejectedBeforeFFmpegRuns() = runBlocking {
        for ((k, v) in listOf("short" to iv, key to "zz".repeat(16), key.dropLast(2) to iv, "$key$key" to iv)) {
            val output = File(work, "never.m4b")
            val error = runCatching { AudibleAudioConverter().convert(input, output, k, v) }.exceptionOrNull()
            assertTrue(error is AudibleConversionException)
            assertFalse(output.exists())
        }
    }

    @Test fun cancellationDeletesPartialOutput() = runBlocking {
        val output = File(work, "cancel.m4b")
        val job = launch(Dispatchers.Default) { AudibleAudioConverter().convert(input, output, key, iv) }
        job.cancelAndJoin()
        assertFalse(output.exists() && job.isCancelled)
        assertTrue(work.list()!!.none { it.endsWith(".part") })
    }
}
