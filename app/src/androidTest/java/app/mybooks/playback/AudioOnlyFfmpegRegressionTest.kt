package app.mybooks.playback

import android.content.ContentValues
import android.net.Uri
import android.provider.MediaStore
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.data.isAudioFile
import app.mybooks.media.NativeAudio
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.FFmpegKitConfig
import com.arthenica.ffmpegkit.ReturnCode
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

/** Exercises packaged native decoders and the production path/SAF chapter probe, not file extensions alone. */
class AudioOnlyFfmpegRegressionTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test fun importedFormatsDecodeAndProbeThroughPathsAndSaf() = runBlocking {
        check(context.packageName == "app.mybooks.coverqa") { "Use isolated QA" }
        val root = File(context.cacheDir, "format-probe-${UUID.randomUUID()}").apply { mkdirs() }
        val formats = mapOf("mp3" to "audio/mpeg", "m4b" to "audio/mp4", "m4a" to "audio/mp4",
            "aac" to "audio/aac", "ogg" to "audio/ogg", "opus" to "audio/ogg",
            "flac" to "audio/flac", "wav" to "audio/wav")
        try {
            val files = formats.map { (extension, mime) -> "tone.$extension" to mime } +
                listOf("tone-with-cover.mp3" to "audio/mpeg", "tone-with-cover.m4b" to "audio/mp4")
            for ((name, mime) in files) {
                val extension = name.substringAfterLast('.')
                assertTrue("Must remain importable: $name", isAudioFile(name))
                val file = File(root, name)
                instrumentation.context.assets.open("audio-formats/$name").use { input -> file.outputStream().use(input::copyTo) }
                val probe = FfprobeChapterProbe(context)
                val pathResult = requireNotNull(probe.probe(ChapterTrack(0, Uri.fromFile(file).toString(), name))) { "Path probe failed: $name" }
                assertTrue("Path duration $name: $pathResult", pathResult.durationMs?.let { it in 800L..1400L } == true)
                NativeAudio.lock.withLock {
                    try {
                        val session = FFmpegKit.executeWithArguments(arrayOf("-v", "quiet", "-xerror", "-err_detect", "explode",
                            "-protocol_whitelist", "file", "-i", file.path, "-map", "0:a:0", "-f", "null", "-"))
                        assertTrue("Full decode failed: $name", ReturnCode.isSuccess(session.returnCode))
                    } finally { FFmpegKitConfig.clearSessions() }
                }
                val values = ContentValues().apply {
                    put(MediaStore.Audio.Media.DISPLAY_NAME, "format-${UUID.randomUUID()}.$extension")
                    put(MediaStore.Audio.Media.MIME_TYPE, mime)
                    put(MediaStore.Audio.Media.RELATIVE_PATH, "Music/KvekkFormatQA")
                }
                val uri = requireNotNull(context.contentResolver.insert(MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values))
                try {
                    context.contentResolver.openOutputStream(uri)!!.use { output -> file.inputStream().use { it.copyTo(output) } }
                    val result = requireNotNull(probe.probe(ChapterTrack(0, uri.toString(), name))) { "SAF probe failed: $name" }
                    assertTrue("SAF duration $name: $result", result.durationMs?.let { it in 800L..1400L } == true)
                    assertEquals(file.length(), probe.currentSize(ChapterTrack(0, uri.toString(), name)))
                } finally { context.contentResolver.delete(uri, null, null) }
            }
        } finally { root.deleteRecursively() }
    }
}
