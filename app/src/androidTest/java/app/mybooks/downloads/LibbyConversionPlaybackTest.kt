package app.mybooks.downloads

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.sources.libby.LibbyChapter
import com.arthenica.ffmpegkit.FFprobeKit
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.ReturnCode
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class LibbyConversionPlaybackTest {
    @Test fun originalMultipartPlaylistPlaysAcrossBoundaryAndSeeksAfterMetadataRestart() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName == "app.mybooks.libbydesignqa")
        val dir = File(context.cacheDir, "libby-original-${UUID.randomUUID()}").apply { mkdirs() }
        var player: ExoPlayer? = null
        try {
            val parts = (1..2).map { index -> File(dir, "source$index.mp3").also { file ->
                InstrumentationRegistry.getInstrumentation().context.assets.open("libby/part-$index.mp3").use { input ->
                    file.outputStream().use { input.copyTo(it) }
                }
            } }
            val staged = LibbyMultipart.stage(app.mybooks.sources.libby.LibbyAudio(parts,
                listOf(LibbyChapter("Opening", 0), LibbyChapter("Next chapter", 2500))), dir) {
                LibbyAudioConverter().partDurationMs(it)
            }
            val converter = app.mybooks.data.TrackConverter()
            val tracks = converter.decode(converter.encode(staged.map {
                app.mybooks.data.AudioTrack(Uri.fromFile(File(dir, it.path)).toString(), it.name, it.durationMs,
                    sizeBytes = it.bytes, chapters = it.chapters)
            }))
            staged.zip(parts).forEach { (track, source) -> assertArrayEquals(source.readBytes(), File(dir, track.path).readBytes()) }
            val chapters = app.mybooks.playback.ChapterRepository(null, object : app.mybooks.playback.ChapterProbe {
                override suspend fun probe(track: app.mybooks.playback.ChapterTrack): app.mybooks.playback.ProbeResult? = error("Source chapters must be durable")
                override fun currentSize(track: app.mybooks.playback.ChapterTrack) = track.sizeBytes
            }).load("fixture", tracks.mapIndexed { index, t -> app.mybooks.playback.ChapterTrack(index, t.uri, t.name, t.durationMs, t.sizeBytes, chapters = t.chapters) })
            assertTrue(chapters.any { it.title == "Next chapter" && it.trackIndex == 1 })
            withContext(Dispatchers.Main) {
                player = ExoPlayer.Builder(context).build().apply {
                    setMediaItems(tracks.map { MediaItem.fromUri(it.uri) }); prepare(); play()
                }
            }
            withTimeout(15000) {
                while (!withContext(Dispatchers.Main) { player!!.currentMediaItemIndex == 1 && player!!.currentPosition > 300 }) {
                    withContext(Dispatchers.Main) { assertNull(player!!.playerError) }; delay(50)
                }
            }
            val chapter = chapters.first { it.title == "Next chapter" }
            withContext(Dispatchers.Main) { player!!.seekTo(chapter.trackIndex, chapter.startMs); player!!.play() }
            withTimeout(15000) {
                while (!withContext(Dispatchers.Main) { player!!.currentPosition > chapter.startMs + 250 }) {
                    withContext(Dispatchers.Main) { assertNull(player!!.playerError) }; delay(50)
                }
            }
            withContext(Dispatchers.Main) { assertTrue(player!!.isPlaying); assertNull(player!!.playerError) }
        } finally { withContext(Dispatchers.Main) { player?.release() }; dir.deleteRecursively() }
    }

    @Test fun manyOrderedPartsBecomeChapteredPlayableM4b() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName != "app.mybooks" && context.packageName != "no.nixo.kvekk") { "Use an isolated QA package" }
        val dir = File(context.cacheDir, "libby-fixture-${UUID.randomUUID()}").apply { mkdirs() }
        var player: ExoPlayer? = null
        try {
            val parts = (1..44).map { index ->
                File(dir, "$index.mp3").also { file ->
                    InstrumentationRegistry.getInstrumentation().context.assets.open("libby/part-${(index - 1) % 2 + 1}.mp3").use { input ->
                        file.outputStream().use { output -> input.copyTo(output) }
                    }
                }
            }
            val output = File(dir, "book.m4b")
            val chapterList = parts.indices.map { LibbyChapter("Part ${it + 1}", it * 2000L) }
            LibbyAudioConverter().convert(parts, chapterList, "Fixture", "Fixture author", output)
            assertEquals("mp3", codec(output))
            val atoms = java.io.RandomAccessFile(output, "r").use { file ->
                buildList {
                    while (file.filePointer + 8 <= file.length()) {
                        val start = file.filePointer
                        val length = file.readInt().toLong() and 0xffffffffL
                        val type = ByteArray(4).also(file::readFully).toString(Charsets.US_ASCII)
                        add(type)
                        val size = if (length == 1L) file.readLong() else length
                        if (size < 8 || start + size > file.length()) break
                        file.seek(start + size)
                    }
                }
            }
            assertTrue("Offline output avoids a full-file faststart rewrite", atoms.indexOf("mdat") < atoms.indexOf("moov"))
            assertTrue(parts.all { it.isFile && it.length() > 0 })
            val concat = File(dir, "original-payload.txt").apply {
                writeText(parts.joinToString("\n") { "file '${it.canonicalPath}'" })
            }
            // Hash compressed packets, not decoded PCM: a transcode must fail this assertion.
            val originalHash = payloadHash(arrayOf("-f", "concat", "-safe", "0", "-i", concat.path))
            assertEquals(originalHash, payloadHash(arrayOf("-i", output.path)))
            val chapters = FFprobeKit.executeWithArguments(arrayOf("-v", "quiet", "-i", output.path, "-show_chapters", "-of", "json")).output.orEmpty()
            val chapterArray = org.json.JSONObject(chapters).getJSONArray("chapters")
            assertEquals(44, chapterArray.length())
            assertTrue(chapters.contains("Part 1")); assertTrue(chapters.contains("Part 44"))
            withContext(Dispatchers.Main) {
                player = ExoPlayer.Builder(context).build().apply {
                    setMediaItem(MediaItem.fromUri(Uri.fromFile(output))); prepare(); play()
                }
            }
            withTimeout(15_000) {
                while (withContext(Dispatchers.Main) { player!!.currentPosition < 700L }) {
                    withContext(Dispatchers.Main) { assertNull(player!!.playerError) }
                    delay(50)
                }
            }
            withContext(Dispatchers.Main) { player!!.pause(); player!!.seekTo(2000L); player!!.play() }
            withTimeout(15_000) {
                while (withContext(Dispatchers.Main) { player!!.currentPosition < 2500L }) {
                    withContext(Dispatchers.Main) { assertNull(player!!.playerError) }
                    delay(50)
                }
            }
        } finally {
            withContext(Dispatchers.Main) { player?.release() }
            dir.deleteRecursively()
        }
    }

    @Test fun cancellationBeforeValidationNeverPublishesOrRemovesSourceParts() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName != "app.mybooks" && context.packageName != "no.nixo.kvekk")
        val dir = File(context.cacheDir, "libby-cancel-${UUID.randomUUID()}").apply { mkdirs() }
        try {
            val part = File(dir, "source.mp3")
            InstrumentationRegistry.getInstrumentation().context.assets.open("libby/part-1.mp3").use { input ->
                part.outputStream().use { input.copyTo(it) }
            }
            val original = part.readBytes()
            val output = File(dir, "book.m4b")
            var reachedVerification = false
            lateinit var conversion: Job
            conversion = launch(start = CoroutineStart.LAZY) {
                LibbyAudioConverter().convert(listOf(part), listOf(LibbyChapter("First", 0)), "Fixture", "Author", output) {
                    if (it.step == AudioPreparationStep.VERIFYING) {
                        reachedVerification = true
                        conversion.cancel()
                    }
                }
            }
            conversion.start()
            withTimeout(15_000) { conversion.join() }
            assertTrue(reachedVerification)
            assertTrue(conversion.isCancelled)
            assertFalse(output.exists())
            assertFalse(File(dir, "libby-output.part").exists())
            assertFalse(File(dir, "libby-concat.txt").exists())
            assertFalse(File(dir, "libby-metadata.txt").exists())
            assertArrayEquals(original, part.readBytes())
        } finally { dir.deleteRecursively() }
    }

    @Test fun corruptPartCancelsSiblingProbesAndKeepsInputsWithoutPublishing() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName != "app.mybooks" && context.packageName != "no.nixo.kvekk")
        val dir = File(context.cacheDir, "libby-corrupt-${UUID.randomUUID()}").apply { mkdirs() }
        try {
            val parts = (1..3).map { index -> File(dir, "$index.mp3").also { file ->
                if (index == 2) file.writeText("This is not audio")
                else InstrumentationRegistry.getInstrumentation().context.assets.open("libby/part-1.mp3").use { input ->
                    file.outputStream().use { input.copyTo(it) }
                }
            } }
            val originals = parts.map { it.readBytes() }
            val output = File(dir, "book.m4b")
            val failure = runCatching {
                LibbyAudioConverter().convert(parts, listOf(LibbyChapter("First", 0)), "Fixture", "Author", output)
            }.exceptionOrNull()
            assertTrue(failure is TransferFailure)
            assertFalse(output.exists())
            assertFalse(File(dir, "libby-output.part").exists())
            parts.forEachIndexed { index, file -> assertArrayEquals(originals[index], file.readBytes()) }
        } finally { dir.deleteRecursively() }
    }

    @Test fun unsuitablePcmPartsUseAacFallback() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName != "app.mybooks" && context.packageName != "no.nixo.kvekk")
        val dir = File(context.cacheDir, "libby-fallback-${UUID.randomUUID()}").apply { mkdirs() }
        try {
            val source = File(dir, "source.wav")
            InstrumentationRegistry.getInstrumentation().context.assets.open("playback-check.wav").use { input ->
                source.outputStream().use { output -> input.copyTo(output) }
            }
            val sourceBytes = source.readBytes()
            val output = File(dir, "book.m4b")
            LibbyAudioConverter().convert(listOf(source), listOf(LibbyChapter("First", 0)), "Fixture", "Author", output)
            assertEquals("aac", codec(output))
            assertArrayEquals(sourceBytes, source.readBytes())
            assertFalse(File(dir, "libby-output.part").exists())
        } finally { dir.deleteRecursively() }
    }

    private fun codec(file: File): String = FFprobeKit.executeWithArguments(arrayOf("-v", "quiet", "-i", file.path,
        "-select_streams", "a:0", "-show_entries", "stream=codec_name", "-of", "default=noprint_wrappers=1:nokey=1")).output.orEmpty().trim()

    private fun payloadHash(input: Array<String>): String {
        val hashFile = File.createTempFile("libby-payload-", ".md5", InstrumentationRegistry.getInstrumentation().targetContext.cacheDir)
        try {
            val session = FFmpegKit.executeWithArguments(arrayOf("-v", "quiet", "-y") + input +
                arrayOf("-map", "0:a:0", "-c:a", "copy", "-f", "hash", "-hash", "md5", hashFile.path))
            assertTrue(ReturnCode.isSuccess(session.returnCode))
            return hashFile.readText().trim().also { assertTrue(it.matches(Regex("MD5=[0-9a-fA-F]{32}"))) }
        } finally { hashFile.delete() }
    }

}
