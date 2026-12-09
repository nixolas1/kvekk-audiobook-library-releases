package app.mybooks.downloads

import app.mybooks.sources.soulseek.SoulseekDownloadEngine
import app.mybooks.sources.soulseek.SoulseekSource
import app.mybooks.sources.soulseek.SoulseekStagedResult
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class SoulseekDownloadCoordinatorTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var root: File
    private lateinit var out: File
    private lateinit var publisher: DirPublisher
    private val completed = CopyOnWriteArrayList<Pair<TransferJob, List<DownloadedAudio>>>()
    private val serviceStarts = AtomicInteger()
    private val made = mutableListOf<DownloadCoordinator>()

    @Before
    fun setUp() {
        root = tmp.newFolder("transfers")
        out = tmp.newFolder("out")
        publisher = DirPublisher(out)
    }

    @After
    fun tearDown() {
        made.forEach { it.shutdown() }
    }

    private fun coordinator(engine: SoulseekDownloadEngine) = DownloadCoordinator(isPlayDistribution = false,
        destination = { "dest" },
        onComplete = { job, assets -> completed += job to assets },
        root = root,
        publisher = publisher,
        http = HttpDownloader(allowCleartext = true, maxAttempts = 1, backoffMs = { 0 }, spaceReserve = 0),
        validate = UrlRules::problem,
        startService = { serviceStarts.incrementAndGet() },
        torrentFactory = { throw IllegalStateException("no torrents in unit test") },
        streamFactory = { throw IllegalStateException("no streams in unit test") },
        soulseekFactory = { engine },
    ).also { made += it }

    private fun DownloadCoordinator.await(id: String, state: String, ms: Long = 15_000): TransferJob = runBlocking {
        val t0 = System.currentTimeMillis()
        while (System.currentTimeMillis() - t0 < ms) {
            jobs.value.firstOrNull { it.id == id }?.takeIf { it.state == state }?.let { return@runBlocking it }
            delay(25)
        }
        throw AssertionError("job $id never reached $state; is ${jobs.value.firstOrNull { it.id == id }}")
    }

    @Test
    fun soulseekDownloadPublishesValidAudioCallsOnCompleteAndCleansStagingDir() {
        val expectedOfferId = "0123456789abcdef01234567"
        val m4bBytes = fakeAudioBytes("Dune.m4b", 128)
        val receivedOfferIds = CopyOnWriteArrayList<String>()

        val engine = object : SoulseekDownloadEngine {
            override suspend fun downloadOffer(
                offerId: String,
                stagingDir: File,
                onStatus: (String, String?) -> Unit,
                onProgress: (Long, Long) -> Unit,
            ): List<SoulseekStagedResult> {
                receivedOfferIds += offerId
                onStatus(TransferStates.DOWNLOADING, "Downloading from peer")
                val staged = File(stagingDir, "track-0000.audio")
                staged.writeBytes(m4bBytes)
                onProgress(m4bBytes.size.toLong(), m4bBytes.size.toLong())
                return listOf(
                    SoulseekStagedResult(
                        relativePath = staged.name,
                        displayName = "Dune.m4b",
                        expectedBytes = m4bBytes.size.toLong(),
                    ),
                )
            }
        }

        val c = coordinator(engine)
        val id = c.enqueue("Dune", "soulseek:$expectedOfferId", TransferKind.SOULSEEK, SoulseekSource.ID)
        val ready = c.await(id, TransferStates.READY)

        assertEquals(listOf(expectedOfferId), receivedOfferIds)
        assertEquals(1, completed.size)
        val (completedJob, assets) = completed.single()
        assertEquals(id, completedJob.id)
        assertEquals(SoulseekSource.ID, completedJob.originSourceId)
        assertEquals(1, assets.size)
        assertEquals("Dune.m4b", assets.single().name)
        assertEquals("audio/mp4", assets.single().mimeType)
        val publishedFile = File(URI(assets.single().uri))
        assertTrue(publishedFile.isFile)
        assertArrayEquals(m4bBytes, publishedFile.readBytes())
        assertEquals(m4bBytes.size.toLong(), ready.totalBytes)
        assertFalse("job staging directory must be cleaned up", File(root, "jobs/$id").exists())
    }

    @Test
    fun soulseekRejectsSpoofedNonAudioBytesWithoutPublishing() {
        val spoofedText = "This is plain text pretending to be an MP3 audiobook file!".toByteArray(Charsets.UTF_8)
        val engine = object : SoulseekDownloadEngine {
            override suspend fun downloadOffer(
                offerId: String,
                stagingDir: File,
                onStatus: (String, String?) -> Unit,
                onProgress: (Long, Long) -> Unit,
            ): List<SoulseekStagedResult> {
                val staged = File(stagingDir, "track-0000.audio")
                staged.writeBytes(spoofedText)
                onProgress(spoofedText.size.toLong(), spoofedText.size.toLong())
                return listOf(
                    SoulseekStagedResult(
                        relativePath = staged.name,
                        displayName = "fake-chapter.mp3",
                        expectedBytes = spoofedText.size.toLong(),
                    ),
                )
            }
        }

        val c = coordinator(engine)
        val id = c.enqueue("Spoofed Book", "soulseek:fedcba9876543210fedcba98", TransferKind.SOULSEEK, SoulseekSource.ID)
        val failed = c.await(id, TransferStates.FAILED)

        assertTrue(failed.error.orEmpty().contains("not a recognised audio file", ignoreCase = true))
        assertTrue("spoofed non-audio must never complete", completed.isEmpty())
        assertTrue("spoofed non-audio must never be published", out.listFiles().orEmpty().isEmpty())
    }
}
