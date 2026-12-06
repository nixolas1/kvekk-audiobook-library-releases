package app.mybooks.downloads

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

/** The shared original-tone AAX fixture uses deterministic test activation bytes, never an account. */
class ClassicAaxConversionTest {
    @Test fun classicAaxDecryptsAndPlaysWhileWrongActivationPublishesNothing() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        check(context.packageName == "app.mybooks.coverqa") { "Use isolated QA" }
        val directory = File(context.cacheDir, "classic-aax-${UUID.randomUUID()}").apply { mkdirs() }
        var player: ExoPlayer? = null
        try {
            val input = File(directory, "synthetic.aax")
            instrumentation.context.assets.open("audible-fixture/synthetic.aax").use { source -> input.outputStream().use(source::copyTo) }
            val original = input.readBytes()
            val output = File(directory, "book.m4b")
            AudibleAudioConverter().convertAax(input, output, "11223344")
            assertTrue(output.length() > 1000)
            assertArrayEquals(original, input.readBytes())
            withContext(Dispatchers.Main) {
                player = ExoPlayer.Builder(context).build().apply {
                    setMediaItem(MediaItem.fromUri(Uri.fromFile(output))); prepare(); play()
                }
            }
            withTimeout(12_000) {
                while (withContext(Dispatchers.Main) { player!!.currentPosition < 800 }) {
                    withContext(Dispatchers.Main) { assertNull(player!!.playerError) }
                    delay(50)
                }
            }
            val bad = File(directory, "bad.m4b")
            val error = runCatching { AudibleAudioConverter().convertAax(input, bad, "00000000") }.exceptionOrNull()
            assertTrue(error is AudibleConversionException)
            assertFalse(bad.exists())
            assertTrue(directory.list()!!.none { it.endsWith(".part") })
        } finally {
            withContext(Dispatchers.Main) { player?.release() }
            directory.deleteRecursively()
        }
    }
}
