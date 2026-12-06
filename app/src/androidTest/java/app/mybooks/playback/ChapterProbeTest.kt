package app.mybooks.playback

import android.content.ContentValues
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.media.NativeAudio
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.FFmpegKitConfig
import com.arthenica.ffmpegkit.ReturnCode
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/**
 * Native chapter probing against a generated 6 s, 3-chapter container (a sine tone made by FFmpeg itself; no real media
 * is stored in the repo). Covers file:// and content:// (MediaStore, read through FFmpegKit's SAF protocol) inputs.
 */
@RunWith(AndroidJUnit4::class)
class ChapterProbeTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val work = File(context.cacheDir, "chapter-probe-${UUID.randomUUID()}")
    private lateinit var fixture: File
    private val inserted = mutableListOf<Uri>()

    @Before fun setUp() {
        work.mkdirs()
        fixture = File(work, "chapters.m4b")
        generateFixture(fixture)
    }

    @After fun tearDown() {
        inserted.forEach { runCatching { context.contentResolver.delete(it, null, null) } }
        work.deleteRecursively()
    }

    private fun generateFixture(out: File) = runBlocking {
        val audio = File(work, "source.wav")
        instrumentation.context.assets.open("playback-check.wav").use { input -> audio.outputStream().use(input::copyTo) }
        val meta = File(work, "meta.txt").apply {
            writeText(";FFMETADATA1\ntitle=Synthetic\n" + listOf("Opening" to 0, "The Middle" to 2000, "Finale" to 4000).joinToString("") { (t, s) ->
                "[CHAPTER]\nTIMEBASE=1/1000\nSTART=$s\nEND=${s + 2000}\ntitle=$t\n" })
        }
        val base = arrayOf("-hide_banner", "-nostdin", "-loglevel", "quiet", "-y", "-stream_loop", "-1", "-i", audio.absolutePath,
            "-i", meta.absolutePath, "-t", "6", "-map", "0:a", "-map_metadata", "1", "-map_chapters", "1")
        // AAC in an iPod/M4B container like real audiobooks; PCM in MOV if this FFmpeg build has no AAC encoder.
        val attempts = listOf(arrayOf("-c:a", "aac", "-b:a", "24k", "-ac", "1", "-f", "ipod"), arrayOf("-c:a", "pcm_s16le", "-ac", "1", "-f", "mov"))
        val ok = NativeAudio.lock.withLock {
            withContext(Dispatchers.IO) {
                try { attempts.any { FFmpegKit.executeWithArguments(base + it + out.absolutePath).returnCode.let(ReturnCode::isSuccess) && out.length() > 0 } }
                finally { FFmpegKitConfig.clearSessions() }
            }
        }
        assertTrue("could not generate the chapter fixture", ok)
    }

    private fun track(index: Int, file: File = fixture, name: String = file.name) = ChapterTrack(index, Uri.fromFile(file).toString(), name)
    private fun probe() = FfprobeChapterProbe(context)

    @Test fun fileProbeReadsEmbeddedChaptersAndDuration() = runBlocking {
        val result = probe().probe(track(0))!!
        assertEquals(listOf("Opening", "The Middle", "Finale"), result.chapters.map { it.title })
        assertEquals(listOf(0L, 2000L, 4000L), result.chapters.map { it.startMs })
        assertTrue("duration ${result.durationMs}", result.durationMs!! in 5_800..6_400)
        assertEquals(fixture.length(), probe().currentSize(track(0)))
    }

    @Test fun contentUriProbeReadsChaptersThroughSaf() = runBlocking {
        assumeTrue("MediaStore insert without permission needs API 29+", Build.VERSION.SDK_INT >= 29)
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, "chapter-probe-${UUID.randomUUID()}.m4b"); put(MediaStore.Audio.Media.MIME_TYPE, "audio/mp4")
            put(MediaStore.Audio.Media.RELATIVE_PATH, "Music/MyAudiobooksTest")
        }
        val uri = context.contentResolver.insert(MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)!!.also { inserted += it }
        context.contentResolver.openOutputStream(uri)!!.use { out -> fixture.inputStream().use { it.copyTo(out) } }
        val t = ChapterTrack(0, uri.toString(), "chapters.m4b")
        val result = probe().probe(t)!!
        assertEquals(listOf("Opening", "The Middle", "Finale"), result.chapters.map { it.title })
        assertEquals(fixture.length(), probe().currentSize(t))
        assertTrue(result.durationMs!! in 5_800..6_400)
    }

    @Test fun unreadableAndCorruptFilesFallBackWithoutThrowing() = runBlocking {
        assertNull(probe().probe(track(0, File(work, "missing.m4b"))))
        val junk = File(work, "junk.mp3").apply { writeBytes(ByteArray(4096) { (it * 31).toByte() }) }
        val result = probe().probe(track(0, junk))
        assertTrue(result == null || result.chapters.isEmpty())
        val chapters = ChapterRepository(null, probe()).load(null, listOf(track(0, junk, "junk.mp3"), track(1, File(work, "missing.m4b"), "gone.m4b")))
        assertEquals(listOf("junk", "gone"), chapters.map { it.title })
    }

    @Test fun repositoryMergesEmbeddedAndFilePerChapterAndCachesOnDisk() = runBlocking {
        val second = File(work, "Epilogue.wav")
        instrumentation.context.assets.open("playback-check.wav").use { s -> second.outputStream().use { s.copyTo(it) } }
        val tracks = listOf(track(0), track(1, second))
        val cache = File(work, "cache")
        val first = ChapterRepository(cache, probe()).load("job-1", tracks)
        assertEquals(listOf("Opening", "The Middle", "Finale", "Epilogue"), first.map { it.title })
        assertEquals(listOf(0, 0, 0, 1), first.map { it.trackIndex })
        assertTrue(first.all { it.endMs != null && it.endMs!! > it.startMs })
        assertEquals(2, cache.listFiles()!!.count { it.name.endsWith(".json") })
        val real = probe()
        val offline = object : ChapterProbe { // a warm cache must answer without touching the native layer
            override suspend fun probe(track: ChapterTrack): ProbeResult? = throw AssertionError("cache miss for ${track.name}")
            override fun currentSize(track: ChapterTrack) = real.currentSize(track)
        }
        assertEquals(first, ChapterRepository(cache, offline).load("job-1", tracks))
        // A different acquisition (re-download) is a different key and is probed again.
        assertEquals(first.map { it.title }, ChapterRepository(cache, probe()).load("job-2", tracks).map { it.title })
        assertEquals(4, cache.listFiles()!!.count { it.name.endsWith(".json") })
    }

    @Test fun cancelledProbeReleasesTheNativeLockOnlyAfterNativeFinishes() = runBlocking {
        val job = launch(Dispatchers.Default) { repeat(50) { probe().probe(track(0)) } }
        delay(100); job.cancelAndJoin()
        withTimeout(10_000) { NativeAudio.lock.withLock { } } // not leaked by cancellation
        assertNotNull(probe().probe(track(0))) // the native layer is still usable afterwards
    }

    @Test fun networkUrisAreNeverHandedToFFmpeg() = runBlocking {
        val chapters = ChapterRepository(null, probe()).load(null, listOf(ChapterTrack(0, "http://127.0.0.1:9/never.mp3", "Remote.mp3", 3_000)))
        assertEquals(listOf(AudioChapter("Remote", 0, 0, 3_000)), chapters)
        assertNull(probe().probe(ChapterTrack(0, "http://127.0.0.1:9/never.mp3", "Remote.mp3")))
    }
}
