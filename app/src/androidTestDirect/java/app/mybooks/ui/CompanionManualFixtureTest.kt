package app.mybooks.ui

import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.companion.CompanionStore
import app.mybooks.AudiobookApp
import app.mybooks.data.AudioTrack
import app.mybooks.data.Book
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Explicit opt-in handoff fixture; leaves only its own sample in the isolated QA library. */
class CompanionManualFixtureTest {
    @Test fun prepareManualCompanionSample() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        assumeTrue(InstrumentationRegistry.getArguments().getString("prepareCompanionSample") == "true")
        val app = instrumentation.targetContext.applicationContext as AudiobookApp
        check(app.packageName == "app.mybooks.redesignqa")
        val id = "companion-manual-alice-sample"
        val file = File(app.filesDir, "$id.wav")
        if (!file.exists()) {
            val rate = 8000
            val dataSize = rate * 2 * 120
            val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
                .put("RIFF".toByteArray()).putInt(36 + dataSize).put("WAVEfmt ".toByteArray())
                .putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2)
                .putShort(2).putShort(16).put("data".toByteArray()).putInt(dataSize).array()
            file.outputStream().use { output ->
                output.write(header)
                val second = ByteBuffer.allocate(rate * 2).order(ByteOrder.LITTLE_ENDIAN)
                repeat(rate) { second.putShort((kotlin.math.sin(it * 2 * Math.PI * 220 / rate) * 500).toInt().toShort()) }
                repeat(120) { output.write(second.array()) }
            }
        }
        app.library.dao.save(Book(id = id, title = "Alice's Adventures in Wonderland", author = "Lewis Carroll",
            tracks = listOf(AudioTrack(Uri.fromFile(file).toString(), "Synthetic audio sample · Chapter 1", 120_000)), durationMs = 120_000))
        app.welcome.finish(skipped = true)
        app.companion.clear(id)
        check(CompanionStore(File(app.filesDir, "companion")).epubFile(id) == null)
    }
}
