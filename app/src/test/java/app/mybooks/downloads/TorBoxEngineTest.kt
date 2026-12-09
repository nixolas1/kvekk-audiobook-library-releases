package app.mybooks.downloads

import app.mybooks.downloads.torbox.TorBoxException
import app.mybooks.downloads.torbox.TorBoxFile
import app.mybooks.downloads.torbox.TorBoxStatus
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

private const val SECRET = "SIGNEDTOKEN123456789012345"

/** Serves file bodies by path (query ignored) and records which paths were requested. */
internal class FileServer(val contents: MutableMap<String, ByteArray>) : Dispatcher() {
    val requested = CopyOnWriteArrayList<String>()
    @Volatile var forbidden = false
    override fun dispatch(request: RecordedRequest): MockResponse {
        val path = request.path!!.substringBefore('?')
        requested += path
        if (forbidden) return MockResponse().setResponseCode(403)
        val body = contents[path] ?: return MockResponse().setResponseCode(404)
        return MockResponse().setHeader("Content-Type", "audio/mpeg").setHeader("ETag", "\"v1\"").setBody(Buffer().write(body))
    }
}

internal class FakeRemote(var files: List<TorBoxFile>, private val server: MockWebServer) : TorBoxRemote {
    @Volatile var signedIn = true
    @Volatile var ready = true
    @Volatile var filesVisible = true
    @Volatile var statusError: TorBoxException? = null
    val creates = AtomicInteger()
    val urlRequests = AtomicInteger()
    override fun isAuthenticated() = signedIn
    override suspend fun create(magnet: String): Long { creates.incrementAndGet(); return 4242L }
    override suspend fun status(id: Long): TorBoxStatus {
        statusError?.let { throw it }
        val total = files.sumOf { it.sizeBytes }
        return TorBoxStatus(id, "T", if (filesVisible) files else emptyList(), ready, if (ready) total else total / 2, total, "")
    }
    override suspend fun downloadUrl(torrentId: Long, fileId: Int): String {
        urlRequests.incrementAndGet()
        return server.url("/f$fileId?token=$SECRET").toString()
    }
}

class TorBoxEngineTest {
    @get:Rule val tmp = TemporaryFolder()
    private val server = MockWebServer()
    private lateinit var dir: File
    private lateinit var remote: FakeRemote
    private lateinit var files: FileServer
    private val pauses = CopyOnWriteArrayList<Long>()
    private val magnet = "magnet:?xt=urn:btih:" + "a".repeat(40)
    private val remoteFiles = listOf(
        TorBoxFile(1, "T/cover.jpg", 10), TorBoxFile(2, "T/01 One.mp3", 3000), TorBoxFile(3, "T/02 Two.mp3", 4000),
    )

    @Before fun setUp() {
        server.start(); dir = tmp.newFolder("job")
        remote = FakeRemote(remoteFiles, server)
        files = FileServer(mutableMapOf("/f2" to audioBytes(3000, 2), "/f3" to audioBytes(4000, 3))).also { server.dispatcher = it }
    }

    @After fun tearDown() { server.shutdown() }

    private fun engine(r: TorBoxRemote = remote, maxMetadataPolls: Int = 40) = TorBoxEngine(
        r, HttpDownloader(allowCleartext = true, maxAttempts = 2, backoffMs = { 0 }, spaceReserve = 0),
        pause = { pauses += it }, spaceReserve = 0, validUrl = { true }, maxMetadataPolls = maxMetadataPolls,
    )

    private fun choices() = remoteFiles.map { TorrentFileChoice(it.id, it.name, it.sizeBytes) }
    private fun run(e: TorBoxEngine, selected: Set<Int>) = runBlocking {
        e.download(magnet, dir, choices(), selected, {}, { _, _ -> })
    }
    private fun failure(block: () -> Unit): TransferFailure = try { block(); throw AssertionError("expected failure") } catch (e: TransferFailure) { e }

    @Test fun resolveWaitsForMetadataAndCreatesTheCloudTorrentOnlyOnceAcrossResumes() = runBlocking {
        remote.filesVisible = false
        val first = failure { runBlocking { engine(maxMetadataPolls = 2).resolve(magnet, dir) {} } }
        assertTrue(first.message!!.contains("resume"))
        assertEquals("4242", File(dir, TorBoxEngine.ID_FILE).readText())
        remote.filesVisible = true
        val list = engine().resolve(magnet, dir) {} // a "resumed" call from a fresh engine instance
        assertEquals(1, remote.creates.get())
        assertEquals(listOf(2, 3, 1), list.map { it.index }) // audio paths sort before cover art
        assertEquals(listOf(2000L, 3000L), pauses.toList()) // metadata backoff 2s, 3s
    }

    @Test fun downloadsOnlySelectedAudioFilesAfterWaitingWithBackoffAndReturnsVerifiedStagedFiles() {
        remote.ready = false
        var polls = 0
        val e = TorBoxEngine(
            remote, HttpDownloader(allowCleartext = true, spaceReserve = 0),
            pause = { pauses += it; if (++polls == 3) remote.ready = true }, spaceReserve = 0, validUrl = { true },
        )
        val details = mutableListOf<String>()
        val staged = runBlocking { e.download(magnet, dir, choices(), setOf(3), { details += it }, { _, _ -> }) }
        assertEquals(listOf(5000L, 10000L, 15000L), pauses.toList())
        assertTrue(details.any { it.startsWith("TorBox is preparing your files · 50%") })
        assertEquals(listOf("/f3"), files.requested.toList())
        val s = staged.single()
        assertEquals("02 Two.mp3", s.name); assertEquals("audio/mpeg", s.mime); assertEquals(4000L, s.bytes)
        assertEquals("torbox-3.audio", s.path)
        assertTrue(File(dir, s.path).readBytes().contentEquals(audioBytes(4000, 3)))
        assertFalse(File(dir, "torbox-3.audio.meta").exists())
    }

    private val discFiles = listOf(
        TorBoxFile(90, "B/Disc 2/Chapter 3.mp3", 1000), TorBoxFile(7, "B/Disc 1/Chapter 10.mp3", 1001),
        TorBoxFile(55, "B/Disc 2/Chapter 1.mp3", 1002), TorBoxFile(3, "B/Disc 1/Chapter 2.mp3", 1003),
        TorBoxFile(12, "B/Disc 1/Chapter 1.mp3", 1004),
    )
    private val discOrder = listOf("Chapter 1.mp3", "Chapter 2.mp3", "Chapter 10.mp3", "Chapter 1.mp3", "Chapter 3.mp3")

    @Test fun resolveListsFilesInNaturalSourcePathOrderRegardlessOfFileIds() {
        val r = FakeRemote(discFiles, server)
        val list = runBlocking { engine(r).resolve(magnet, dir) {} }
        assertEquals(listOf(12, 3, 7, 55, 90), list.map { it.index })
        assertEquals(discOrder, list.map { it.name.substringAfterLast('/') })
    }

    @Test fun downloadStagesInNaturalSourcePathOrderKeepingDiscGroupsBeforeFlattening() {
        val r = FakeRemote(discFiles, server)
        files.contents.clear()
        discFiles.forEachIndexed { i, f -> files.contents["/f${f.id}"] = audioBytes(f.sizeBytes.toInt(), i + 1) }
        val all = discFiles.map { TorrentFileChoice(it.id, it.name, it.sizeBytes) }
        val staged = runBlocking { engine(r).download(magnet, dir, all, all.map { it.index }.toSet(), {}, { _, _ -> }) }
        // Disc 1 (ch 1, 2, 10) then Disc 2 (ch 1, 3): a flattened-name sort would interleave the two discs.
        assertEquals(listOf("/f12", "/f3", "/f7", "/f55", "/f90"), files.requested.toList())
        assertEquals(discOrder, staged.map { it.name })
        assertEquals(listOf(12, 3, 7, 55, 90).map { "torbox-$it.audio" }, staged.map { it.path })
    }

    @Test fun refusesNonAudioAndUnselectedEntries() {
        assertEquals(0, failure { run(engine(), setOf(1)) }.let { remote.creates.get() })
        assertTrue(files.requested.isEmpty())
        failure { run(engine(), emptySet()) }
    }

    @Test fun notSignedInFailsBeforeAnyRemoteCall() {
        remote.signedIn = false
        failure { runBlocking { engine().resolve(magnet, dir) {} } }
        failure { run(engine(), setOf(2)) }
        assertEquals(0, remote.creates.get()); assertEquals(0, remote.urlRequests.get())
    }

    @Test fun refusedSignedLinkRetriesOnceWithAFreshLinkThenFailsWithoutLeakingTheUrl() {
        files.forbidden = true
        val f = failure { run(engine(), setOf(2)) }
        assertEquals(2, remote.urlRequests.get())
        assertFalse(f.message!!.contains(SECRET)); assertFalse(f.message!!.contains("http"))
        assertTrue(f.retryable)
        assertEquals(2, files.requested.size)
        dir.walkTopDown().filter { it.isFile }.forEach { assertFalse(it.path, it.readText().contains(SECRET)) }
    }

    @Test fun clientErrorsAreRedactedAndPermanentOnesStopPolling() {
        remote.statusError = TorBoxException.Auth()
        remote.ready = false
        val f = failure { run(engine(), setOf(2)) }
        assertEquals("TorBox rejected the API key.", f.message)
        assertFalse(f.retryable)
        assertTrue("no retry loop on auth failure", pauses.isEmpty())
        assertFalse(TorBoxEngine.redact("see https://x.torbox.app/dl?token=$SECRET now").contains(SECRET))
        assertFalse(TorBoxEngine.redact(SECRET).contains(SECRET))
    }

    @Test fun transientStatusFailuresAreBoundedNotUnlimited() {
        remote.statusError = TorBoxException.Network()
        failure { run(engine(), setOf(2)) }
        assertEquals(2, pauses.size) // 3 attempts, 2 pauses between them
    }

    @Test fun finishedFilesAreNotDownloadedAgainAfterAPartialRun() {
        files.contents.remove("/f3") // second file unavailable on the first run
        failure { run(engine(), setOf(2, 3)) }
        assertTrue(File(dir, "torbox-2.audio").isFile)
        assertFalse("never staged as finished", File(dir, "torbox-3.audio").exists())
        files.requested.clear()
        files.contents["/f3"] = audioBytes(4000, 3)
        val staged = run(engine(), setOf(2, 3))
        assertEquals(listOf("/f3"), files.requested.toList())
        assertEquals(listOf("torbox-2.audio", "torbox-3.audio"), staged.map { it.path })
        assertEquals(1, remote.creates.get())
    }

    @Test fun truncatedCachedFileIsFetchedAgainRatherThanTrusted() {
        File(dir, "torbox-2.audio").writeBytes(audioBytes(100, 2))
        val staged = run(engine(), setOf(2))
        assertEquals(listOf("/f2"), files.requested.toList())
        assertEquals(3000L, staged.single().bytes)
    }

    @Test fun contentThatIsNotAudioIsRejectedAndNeverStaged() {
        files.contents["/f2"] = ByteArray(3000) { 'x'.code.toByte() }
        failure { run(engine(), setOf(2)) }
        assertFalse(File(dir, "torbox-2.audio").exists())
    }

    @Test fun serverSizeMismatchAndChangedRemoteListAreRejected() {
        files.contents["/f2"] = audioBytes(2999, 2)
        failure { run(engine(), setOf(2)) }
        assertFalse(File(dir, "torbox-2.audio").exists())
        remote.files = listOf(TorBoxFile(2, "T/01 One.mp3", 3001))
        files.requested.clear()
        failure { run(engine(), setOf(2)) }
        assertTrue(files.requested.isEmpty())
        // zero-size remote files are never "completed"
        val empty = listOf(TorrentFileChoice(2, "a.mp3", 0))
        failure { runBlocking { engine().download(magnet, dir, empty, setOf(2), {}, { _, _ -> }) } }
    }

    @Test fun deletedRemoteTorrentForgetsTheIdSoResumeAddsItAgainOnce() {
        runBlocking { engine().resolve(magnet, dir) {} }
        remote.statusError = TorBoxException.NotFound()
        failure { run(engine(), setOf(2)) }
        assertFalse(File(dir, TorBoxEngine.ID_FILE).exists())
        remote.statusError = null
        run(engine(), setOf(2))
        assertEquals(2, remote.creates.get())
    }

    @Test fun remoteNamesNeverBecomePaths() {
        remote.files = listOf(TorBoxFile(2, "../../etc/evil.mp3", 3000))
        val list = listOf(TorrentFileChoice(2, "../../etc/evil.mp3", 3000))
        val staged = runBlocking { engine().download(magnet, dir, list, setOf(2), {}, { _, _ -> }) }
        assertEquals("torbox-2.audio", staged.single().path)
        assertEquals("evil.mp3", staged.single().name)
        assertTrue(File(dir, staged.single().path).isFile)
    }
}

class TorBoxCoordinatorTest {
    @get:Rule val tmp = TemporaryFolder()
    private val server = MockWebServer()
    private lateinit var root: File
    private lateinit var out: File
    private lateinit var remote: FakeRemote
    private lateinit var files: FileServer
    private val completed = CopyOnWriteArrayList<List<DownloadedAudio>>()
    private val made = mutableListOf<DownloadCoordinator>()
    private val magnet = "magnet:?xt=urn:btih:" + "b".repeat(40)

    @Before fun setUp() {
        server.start(); root = tmp.newFolder("transfers"); out = tmp.newFolder("out")
        remote = FakeRemote(
            listOf(TorBoxFile(1, "T/cover.jpg", 10), TorBoxFile(2, "T/01 One.mp3", 3000), TorBoxFile(3, "T/02 Two.m4b", 4000)), server,
        )
        files = FileServer(mutableMapOf("/f2" to audioBytes(3000, 2), "/f3" to ByteArray(4000).also {
            byteArrayOf(0, 0, 0, 32).copyInto(it); "ftypM4B ".toByteArray().copyInto(it, 4)
        })).also { server.dispatcher = it }
    }

    @After fun tearDown() { made.forEach { it.shutdown() }; server.shutdown() }

    private fun coordinator(sign: Boolean = true) = DownloadCoordinator(isPlayDistribution = false,
        destination = { "dest" }, onComplete = { _, a -> completed += a }, root = root, publisher = DirPublisher(out),
        http = HttpDownloader(allowCleartext = true, maxAttempts = 2, backoffMs = { 0 }, spaceReserve = 0),
        validate = UrlRules::problem, startService = {}, torrentFactory = { throw IllegalStateException("no native") },
        streamFactory = { throw IllegalStateException("no streams") },
        torBoxFactory = if (sign) ({
            TorBoxEngine(remote, HttpDownloader(allowCleartext = true, maxAttempts = 2, backoffMs = { 0 }, spaceReserve = 0),
                pause = { delay(20) }, spaceReserve = 0, validUrl = { true })
        }) else null,
    ).also { made += it }

    private fun DownloadCoordinator.await(id: String, state: String, ms: Long = 15_000): TransferJob = runBlocking {
        val t0 = System.currentTimeMillis()
        while (System.currentTimeMillis() - t0 < ms) {
            jobs.value.firstOrNull { it.id == id }?.takeIf { it.state == state }?.let { return@runBlocking it }
            delay(25)
        }
        throw AssertionError("job $id never reached $state; is ${jobs.value.firstOrNull { it.id == id }}")
    }

    @Test fun selectionThenOnlyChosenAudioIsPublishedThroughTheNormalPublisher() {
        val c = coordinator()
        val id = c.enqueue("Cloud", magnet, TransferKind.TORBOX)
        val job = c.await(id, TransferStates.SELECTING_FILES)
        assertEquals(listOf(2, 3), job.files.map { it.index })
        Thread.sleep(300)
        assertTrue("no payload before selection", files.requested.isEmpty())
        c.selectFiles(id, setOf(1)); c.selectFiles(id, emptySet())
        assertEquals(TransferStates.SELECTING_FILES, c.jobs.value.single().state)
        c.selectFiles(id, setOf(3))
        c.await(id, TransferStates.READY)
        assertEquals(listOf("/f3"), files.requested.toList())
        assertEquals(listOf("02 Two.m4b"), completed.single().map { it.name })
        assertEquals(setOf("02 Two.m4b"), File(out, "Cloud").list()!!.toSet())
        assertFalse("staging cleaned", File(root, "jobs/$id").exists())
        assertEquals(1, remote.creates.get())
    }

    @Test fun singleAudioFileIsDownloadedWithoutAskingAndNonAudioIsIgnored() {
        remote = FakeRemote(listOf(TorBoxFile(1, "T/cover.jpg", 10), TorBoxFile(2, "T/01 One.mp3", 3000)), server)
        val c = coordinator()
        val id = c.enqueue("Cloud", magnet, TransferKind.TORBOX)
        c.await(id, TransferStates.READY)
        assertEquals(listOf("/f2"), files.requested.toList())
        assertEquals(listOf("01 One.mp3"), completed.single().map { it.name })
        assertTrue(c.jobs.value.none { it.state == TransferStates.SELECTING_FILES })
    }

    @Test fun pauseWhileCloudPreparingThenResumeReusesTheSameRemoteTorrent() {
        val c = coordinator()
        val id = c.enqueue("Cloud", magnet, TransferKind.TORBOX)
        c.await(id, TransferStates.SELECTING_FILES)
        remote.ready = false
        c.selectFiles(id, setOf(2))
        val t0 = System.currentTimeMillis()
        while (c.jobs.value.single().detail?.contains("preparing") != true && System.currentTimeMillis() - t0 < 8000) Thread.sleep(20)
        assertTrue(c.jobs.value.single().detail!!.startsWith("TorBox is preparing"))
        c.pause(id); c.await(id, TransferStates.PAUSED)
        assertTrue(File(root, "jobs/$id/${TorBoxEngine.ID_FILE}").isFile)
        remote.ready = true
        c.resume(id); c.await(id, TransferStates.READY)
        assertEquals("a pause/resume must not add a second cloud torrent", 1, remote.creates.get())
    }

    @Test fun resumeAfterRestartKeepsSelectionAndRemoteIdAndLeaksNoSecrets() {
        val c1 = coordinator()
        val id = c1.enqueue("Cloud", magnet, TransferKind.TORBOX)
        c1.await(id, TransferStates.SELECTING_FILES); Thread.sleep(200)
        remote.ready = false
        c1.selectFiles(id, setOf(2))
        Thread.sleep(300); c1.shutdown(); Thread.sleep(500)
        val c2 = coordinator()
        assertEquals(TransferStates.PAUSED, c2.jobs.value.single().state)
        remote.ready = true
        c2.resume(id); c2.await(id, TransferStates.READY)
        assertEquals(1, remote.creates.get())
        assertFalse(root.walkTopDown().filter { it.isFile }.any { it.readText().contains(SECRET) })
    }

    @Test fun signedUrlRefusalIsASafeResumableFailure() {
        files.forbidden = true
        val c = coordinator()
        val id = c.enqueue("Cloud", magnet, TransferKind.TORBOX)
        c.await(id, TransferStates.SELECTING_FILES)
        c.selectFiles(id, setOf(2))
        val failed = c.await(id, TransferStates.FAILED)
        assertFalse(failed.error!!.contains(SECRET)); assertNotNull(failed.error)
        assertFalse(root.walkTopDown().filter { it.isFile }.any { it.readText().contains(SECRET) })
        assertTrue(completed.isEmpty())
    }

    @Test fun missingClientFailsClearlyAndCancelNeverTouchesTheRemote() {
        val none = coordinator(sign = false)
        val a = none.enqueue("X", magnet, TransferKind.TORBOX)
        assertTrue(none.await(a, TransferStates.FAILED).error!!.contains("TorBox"))

        val c = coordinator()
        val id = c.enqueue("Cloud2", "magnet:?xt=urn:btih:" + "c".repeat(40), TransferKind.TORBOX)
        c.await(id, TransferStates.SELECTING_FILES)
        remote.ready = false
        c.selectFiles(id, setOf(2))
        Thread.sleep(200)
        c.cancel(id); c.await(id, TransferStates.CANCELLED)
        assertFalse(File(root, "jobs/$id").exists())
        assertTrue(files.requested.isEmpty())
    }

    @Test fun invalidMagnetIsRejectedUpFront() {
        assertNotNull(UrlRules.problem("https://example.org/a.torrent", TransferKind.TORBOX))
    }
}
