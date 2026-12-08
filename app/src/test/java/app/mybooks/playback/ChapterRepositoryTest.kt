package app.mybooks.playback

import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ChapterRepositoryTest {
    private lateinit var dir: File
    private val probed = mutableListOf<String>()
    private val sizes = mutableMapOf<String, Long>()
    private var results = mutableMapOf<String, ProbeResult?>()
    private val probe = object : ChapterProbe {
        override suspend fun probe(track: ChapterTrack): ProbeResult? { probed += track.uri; return results[track.uri] }
        override fun currentSize(track: ChapterTrack) = sizes[track.uri] ?: 0L
    }

    @Before fun setUp() { dir = Files.createTempDirectory("chapters").toFile() }
    @After fun tearDown() { dir.deleteRecursively() }

    private fun repo(cache: File? = File(dir, "cache"), now: () -> Long = System::currentTimeMillis, disk: Int = 300) =
        ChapterRepository(cache, probe, Dispatchers.Unconfined, maxDiskEntries = disk, clock = now)
    private fun track(i: Int, uri: String = "file:///b/$i.mp3", name: String = "File $i.mp3", duration: Long = 0) = ChapterTrack(i, uri, name, duration)

    @Test fun nativeOfflineChaptersUsePrivateMetadataWithoutProbingCiphertext() = runBlocking {
        val expected = listOf(AudioChapter("One", 0, 0, 5000), AudioChapter("Two", 0, 5000, 10000))
        val repository = ChapterRepository(File(dir, "native"), probe, Dispatchers.Unconfined, offlineChapters = { expected })
        val actual = repository.load("native", listOf(track(0, "audible-offline://opaque", "Book", 10000).copy(offlinePackage = true)))
        assertEquals(expected, actual); assertTrue(probed.isEmpty())
        assertFalse(File(dir, "native").exists())
    }

    @Test fun sourceChaptersSurviveRepositoryRestartWithoutProbing() = runBlocking {
        val tracks = listOf(
            track(0, duration = 1000).copy(chapters = listOf(RawChapter("Opening", 0, null))),
            track(1, duration = 2000).copy(chapters = listOf(RawChapter("Opening", 0, null), RawChapter("Next", 500, null))),
        )
        val expected = listOf(AudioChapter("Opening", 0, 0, 1000), AudioChapter("Opening", 1, 0, 500), AudioChapter("Next", 1, 500, 2000))
        assertEquals(expected, repo().load("libby", tracks))
        assertEquals(expected, repo().load("libby", tracks))
        assertTrue(probed.isEmpty())
    }

    @Test fun embeddedChaptersAreUsedAndProbeDurationFramesTheLastOne() = runBlocking {
        results["file:///b/0.m4b"] = ProbeResult(120_000, listOf(RawChapter("Intro", 0, 30_000), RawChapter("Main", 30_000, 90_000)))
        val chapters = repo().load("acq", listOf(track(0, "file:///b/0.m4b", "book.m4b")))
        assertEquals(listOf(AudioChapter("Intro", 0, 0, 30_000), AudioChapter("Main", 0, 30_000, 120_000)), chapters)
    }

    @Test fun oneFilePerChapterBooksUseFileNamesAndMeasuredDurations() = runBlocking {
        results["file:///b/0.mp3"] = ProbeResult(61_000, emptyList()); results["file:///b/1.mp3"] = null
        val chapters = repo().load(null, listOf(track(0), track(1, duration = 5_000), track(2, uri = "content://x/2")))
        assertEquals(listOf(AudioChapter("File 0", 0, 0, 61_000), AudioChapter("File 1", 1, 0, 5_000), AudioChapter("File 2", 2, 0, null)), chapters)
    }

    @Test fun networkAndOfflinePackageTracksAreNeverProbed() = runBlocking {
        val chapters = repo().load(null, listOf(track(0, "https://example.com/a.mp3", "A.mp3", 9_000), track(1, "file:///p", "P.mp3").copy(offlinePackage = true),
            track(2, "ftp://h/c.mp3", "C.mp3")))
        assertTrue(probed.isEmpty())
        assertEquals(listOf("A", "P", "C"), chapters.map { it.title })
    }

    @Test fun probeFailureFallsBackAndIsNotCached() = runBlocking {
        val repo = repo(); val t = track(0)
        assertEquals(1, repo.load(null, listOf(t)).size)
        results[t.uri] = ProbeResult(1_000, listOf(RawChapter("Real", 0, null), RawChapter("Two", 500, null)))
        assertEquals(listOf("Real", "Two"), repo.load(null, listOf(t)).map { it.title })
        assertEquals(2, probed.size)
    }

    @Test fun resultsAreCachedInMemoryAndOnDisk() = runBlocking {
        val t = track(0); results[t.uri] = ProbeResult(10_000, listOf(RawChapter("A", 0, 5_000), RawChapter("B", 5_000, 10_000)))
        val first = repo().load("acq", listOf(t))
        repo().load("acq", listOf(t)).also { assertEquals(first, it) } // a new instance reads the disk entry
        repo().apply { load("acq", listOf(t)); load("acq", listOf(t)) }
        assertEquals(1, probed.size)
        val files = File(dir, "cache").listFiles()!!
        assertEquals(1, files.size); assertFalse(files.single().readText().contains("file:///")) // no URIs stored
    }

    @Test fun changedSizeDurationOrAcquisitionInvalidatesTheEntry() = runBlocking {
        val t = track(0, duration = 1_000); results[t.uri] = ProbeResult(1_000, emptyList()); sizes[t.uri] = 100
        repo().load("a", listOf(t)); repo().load("a", listOf(t)); assertEquals(1, probed.size)
        sizes[t.uri] = 101; repo().load("a", listOf(t)); assertEquals(2, probed.size)
        repo().load("b", listOf(t)); assertEquals(3, probed.size)
        repo().load("b", listOf(t.copy(durationMs = 2_000))); assertEquals(4, probed.size)
    }

    @Test fun corruptOversizedAndExpiredEntriesAreReprobed() = runBlocking {
        val t = track(0); results[t.uri] = ProbeResult(1_000, emptyList()); var now = 1_000_000_000L
        val repo = repo(now = { now }); repo.load(null, listOf(t))
        val entry = File(dir, "cache").listFiles()!!.single()
        entry.writeText("{not json"); repo().load(null, listOf(t)); assertEquals(2, probed.size)
        val entry2 = File(dir, "cache").listFiles()!!.single(); entry2.writeText("x".repeat(1_100_000)); repo().load(null, listOf(t)); assertEquals(3, probed.size)
        now += 200L * 24 * 3600 * 1000; entry2.setLastModified(1_000); repo(now = { now }).load(null, listOf(t)); assertEquals(4, probed.size)
    }

    @Test fun diskCacheIsBounded() = runBlocking {
        var now = 1_000_000_000L; val repo = repo(now = { now.also { now += 1_000 } }, disk = 3)
        for (i in 0 until 8) { val t = track(i); results[t.uri] = ProbeResult(1_000, emptyList()); repo.load(null, listOf(t)) }
        assertEquals(3, File(dir, "cache").listFiles()!!.count { it.name.endsWith(".json") })
    }

    @Test fun missingCacheDirectoryStillWorksInMemory() = runBlocking {
        val t = track(0); results[t.uri] = ProbeResult(1_000, emptyList()); val repo = repo(cache = null)
        repo.load(null, listOf(t)); repo.load(null, listOf(t)); assertEquals(1, probed.size)
        val unwritable = File(dir, "file").also { it.writeText("") }
        repo(cache = File(unwritable, "sub")).load(null, listOf(t)) // mkdirs fails: must not throw
        Unit
    }

    @Test fun cancellationStopsTheLoadAndDoesNotCache() = runBlocking {
        val started = CompletableDeferred<Unit>(); var finished = false
        val slow = object : ChapterProbe {
            override suspend fun probe(track: ChapterTrack): ProbeResult? { started.complete(Unit); try { awaitCancellation() } finally { finished = true } }
            override fun currentSize(track: ChapterTrack) = 0L
        }
        val job = async(Dispatchers.Default) { ChapterRepository(File(dir, "c"), slow, Dispatchers.Default).load(null, listOf(track(0), track(1))) }
        started.await(); job.cancelAndJoin()
        assertTrue(finished); assertTrue(job.isCancelled)
        assertTrue(File(dir, "c").listFiles().isNullOrEmpty())
    }

    @Test fun unreadableMetadataNeverThrows() = runBlocking {
        val throwing = object : ChapterProbe {
            override suspend fun probe(track: ChapterTrack): ProbeResult? = throw IllegalStateException("boom")
            override fun currentSize(track: ChapterTrack): Long = throw IllegalStateException("stat")
        }
        // A throwing probe is a bug, but a throwing size lookup must not matter; the connection also guards the whole load.
        val sizeFail = object : ChapterProbe {
            override suspend fun probe(track: ChapterTrack) = ProbeResult(2_000, emptyList())
            override fun currentSize(track: ChapterTrack): Long = throw IllegalStateException("stat")
        }
        assertEquals(1, ChapterRepository(null, sizeFail, Dispatchers.Unconfined).load(null, listOf(track(0))).size)
        assertTrue(runCatching { ChapterRepository(null, throwing, Dispatchers.Unconfined).load(null, listOf(track(0))) }.isFailure)
        assertTrue(ChapterRepository(null, probe, Dispatchers.Unconfined).load(null, emptyList()).isEmpty())
    }
}
