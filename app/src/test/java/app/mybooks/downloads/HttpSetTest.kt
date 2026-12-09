package app.mybooks.downloads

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
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/** Serves a fixed body per path, recording requests. */
private class PathDispatcher(val files: MutableMap<String, ByteArray>, val type: String = "audio/mpeg") : Dispatcher() {
    val requests = CopyOnWriteArrayList<RecordedRequest>()
    override fun dispatch(request: RecordedRequest): MockResponse {
        requests += request
        val body = files[request.path] ?: return MockResponse().setResponseCode(404)
        return MockResponse().setResponseCode(200).setHeader("Content-Type", type).setBody(Buffer().write(body))
    }
}

private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

class HttpSetEngineTest {
    @get:Rule val tmp = TemporaryFolder()
    private val server = MockWebServer()
    private lateinit var dir: File

    @Before fun setUp() { server.start(); dir = tmp.newFolder("job") }
    @After fun tearDown() { server.shutdown() }

    private fun engine(valid: (String) -> Boolean = { true }) =
        HttpSetEngine(HttpDownloader(allowCleartext = true, maxAttempts = 1, backoffMs = { 0 }, spaceReserve = 0), valid, spaceReserve = 0)

    private fun run(e: HttpSetEngine, inputs: List<HttpFileInput>) =
        runBlocking { e.download(inputs, dir, onStatus = {}, onProgress = { _, _ -> }) }

    private fun url(p: String) = server.url(p).toString()

    @Test fun filesAreStagedInStableNaturalOrderWithPositionPrefix() {
        val d = PathDispatcher(mutableMapOf()).also { server.dispatcher = it }
        val names = listOf("Chapter 10.mp3", "Chapter 2.mp3", "Chapter 1.mp3", "Chapter 11.mp3")
        names.forEachIndexed { i, n -> d.files["/f$i"] = audioBytes(2_000 + i, seed = i) }
        val staged = run(engine(), names.mapIndexed { i, n -> HttpFileInput(url("/f$i"), n) })
        assertEquals(
            listOf("001 - Chapter 1.mp3", "002 - Chapter 2.mp3", "003 - Chapter 10.mp3", "004 - Chapter 11.mp3"),
            staged.map { it.name },
        )
        // Content follows the order: Chapter 1 was /f2.
        assertEquals(audioBytes(2_002, seed = 2).toList(), File(dir, staged[0].path).readBytes().toList())
        assertEquals(names.size, d.requests.size)
        assertTrue(staged.all { it.mime == "audio/mpeg" })
    }

    @Test fun explicitPlaylistOrderWinsOverAlphabeticalChapterTitles() {
        val d = PathDispatcher(mutableMapOf("/a" to audioBytes(1000), "/b" to audioBytes(1100, 2))).also { server.dispatcher = it }
        val staged = run(engine(), listOf(HttpFileInput(url("/a"), "Zoo", sequence = 0), HttpFileInput(url("/b"), "Arrival", sequence = 1)))
        assertEquals(listOf("001 - Zoo.mp3", "002 - Arrival.mp3"), staged.map { it.name })
    }

    @Test fun finishedFilesAreReusedOnResumeAndNoUrlIsPersisted() {
        val d = PathDispatcher(mutableMapOf("/a" to audioBytes(1_000), "/b" to audioBytes(1_100, 2))).also { server.dispatcher = it }
        val inputs = listOf(HttpFileInput(url("/a?sig=SECRET123"), "a.mp3"), HttpFileInput(url("/b?sig=SECRET123"), "b.mp3"))
        // /a?sig=... path includes the query; serve it.
        d.files["/a?sig=SECRET123"] = d.files["/a"]!!; d.files["/b?sig=SECRET123"] = d.files["/b"]!!
        run(engine(), inputs)
        d.requests.clear()
        val again = run(engine(), inputs)
        assertEquals(2, again.size)
        assertEquals("nothing re-fetched", 0, d.requests.size)
        dir.walkTopDown().filter { it.isFile }.forEach {
            val text = String(it.readBytes(), Charsets.ISO_8859_1)
            assertFalse("${it.name} leaks a url", text.contains("SECRET123") || text.contains("127.0.0.1") || text.contains("http://"))
        }
    }

    @Test fun changedFileListDiscardsEarlierStaging() {
        val d = PathDispatcher(mutableMapOf("/a" to audioBytes(1_000), "/b" to audioBytes(1_100, 2), "/c" to audioBytes(900, 3))).also { server.dispatcher = it }
        run(engine(), listOf(HttpFileInput(url("/a"), "a.mp3"), HttpFileInput(url("/b"), "b.mp3")))
        d.requests.clear()
        val staged = run(engine(), listOf(HttpFileInput(url("/a"), "a.mp3"), HttpFileInput(url("/c"), "c.mp3")))
        assertEquals(listOf("001 - a.mp3", "002 - c.mp3"), staged.map { it.name })
        assertEquals("everything refetched", 2, d.requests.size)
    }

    @Test fun sizeMismatchAndShaMismatchFailAndKeepNothing() {
        val data = audioBytes(1_000)
        PathDispatcher(mutableMapOf("/a" to data)).also { server.dispatcher = it }
        val badSize = runCatching { run(engine(), listOf(HttpFileInput(url("/a"), "a.mp3", expectedBytes = 999))) }.exceptionOrNull()
        assertTrue(badSize is TransferFailure)
        assertFalse(File(dir, "set-000.audio").exists()); assertFalse(File(dir, "set-000.part").exists())
        val badSha = runCatching { run(engine(), listOf(HttpFileInput(url("/a"), "a.mp3", 1_000, "0".repeat(64)))) }.exceptionOrNull()
        assertTrue(badSha is TransferFailure)
        assertFalse(File(dir, "set-000.audio").exists())
        val ok = run(engine(), listOf(HttpFileInput(url("/a"), "a.mp3", 1_000, sha(data).uppercase())))
        assertEquals(1, ok.size)
    }

    @Test fun nonAudioIsRejected() {
        PathDispatcher(mutableMapOf("/a" to ByteArray(500) { 'x'.code.toByte() })).also { server.dispatcher = it }
        val e = runCatching { run(engine(), listOf(HttpFileInput(url("/a"), "a.mp3"))) }.exceptionOrNull()
        assertTrue(e is TransferFailure)
        assertFalse(File(dir, "set-000.audio").exists())
        PathDispatcher(mutableMapOf("/a" to audioBytes(500)), type = "text/html").also { server.dispatcher = it }
        assertTrue(runCatching { run(engine(), listOf(HttpFileInput(url("/a"), "a.mp3"))) }.exceptionOrNull() is TransferFailure)
    }

    @Test fun maliciousUrlsAreRejectedBeforeAnyRequest() {
        val d = PathDispatcher(mutableMapOf("/a" to audioBytes(500))).also { server.dispatcher = it }
        val real = engine { UrlRules.httpsUrl(it) != null }
        for (bad in listOf(
            "http://cdn.example.org/a.mp3", "https://user:pw@cdn.example.org/a.mp3", "https://127.0.0.1/a.mp3",
            "https://localhost/a.mp3", "https://[::1]/a.mp3", "https://printer.local/a.mp3", "file:///etc/passwd", "ftp://e.org/a.mp3",
            "https://cdn.example.org/a b.mp3",
        )) {
            val e = runCatching { run(real, listOf(HttpFileInput("https://cdn.example.org/ok.mp3", "ok.mp3"), HttpFileInput(bad, "evil.mp3"))) }.exceptionOrNull()
            assertTrue("accepted $bad", e is TransferFailure)
            assertFalse("message leaks url", e!!.message!!.contains("example.org") || e.message!!.contains("127.0.0.1"))
        }
        assertEquals("nothing fetched, even for the valid first entry", 0, d.requests.size)
    }

    @Test fun listBoundsAndBadMetadataAreRejected() {
        server.dispatcher = PathDispatcher(mutableMapOf())
        fun fails(inputs: List<HttpFileInput>) = assertTrue(runCatching { run(engine(), inputs) }.exceptionOrNull() is TransferFailure)
        fails(emptyList())
        fails(List(501) { HttpFileInput(url("/f$it"), "c$it.mp3") })
        fails(listOf(HttpFileInput(url("/a"), "a.mp3", expectedBytes = 0)))
        fails(listOf(HttpFileInput(url("/a"), "a.mp3", expectedBytes = -5)))
        fails(listOf(HttpFileInput(url("/a"), "a.mp3", sha256 = "nothex")))
    }

    @Test fun unsafeNamesNeverEscapeStaging() {
        PathDispatcher(mutableMapOf("/a" to audioBytes(500))).also { server.dispatcher = it }
        val staged = run(engine(), listOf(HttpFileInput(url("/a"), "../../etc/pass\\wd.mp3")))
        assertFalse(staged.single().name.contains('/') || staged.single().name.contains('\\'))
        assertEquals(dir.canonicalPath, File(dir, staged.single().path).canonicalFile.parentFile.path)
    }

    @Test fun redactedToString() {
        assertFalse(HttpFileInput("https://x.org/secret-token", "n", 1, "ab").toString().contains("secret"))
    }
}

class HttpSetCoordinatorTest {
    @get:Rule val tmp = TemporaryFolder()
    private val server = MockWebServer()
    private lateinit var root: File
    private lateinit var out: File
    private val completed = CopyOnWriteArrayList<Pair<TransferJob, List<DownloadedAudio>>>()
    private val made = mutableListOf<DownloadCoordinator>()
    private val resolves = AtomicInteger()

    @Before fun setUp() { server.start(); root = tmp.newFolder("transfers"); out = tmp.newFolder("out") }
    @After fun tearDown() { made.forEach { it.shutdown() }; server.shutdown() }

    private fun coordinator(resolver: (suspend (String) -> List<HttpFileInput>)?) = DownloadCoordinator(
        isPlayDistribution = false,
        destination = { "dest" }, onComplete = { t, a -> completed += t to a }, root = root, publisher = DirPublisher(out),
        http = HttpDownloader(allowCleartext = true, maxAttempts = 1, backoffMs = { 0 }, spaceReserve = 0),
        validate = UrlRules::problem, startService = {},
        torrentFactory = { throw IllegalStateException("none") }, streamFactory = { throw IllegalStateException("none") },
        httpFilesResolver = resolver,
        httpSetFactory = { HttpSetEngine(HttpDownloader(allowCleartext = true, maxAttempts = 1, backoffMs = { 0 }, spaceReserve = 0), { true }, 0) },
    ).also { made += it }

    private fun DownloadCoordinator.await(id: String, state: String): TransferJob = runBlocking {
        val t0 = System.currentTimeMillis()
        while (System.currentTimeMillis() - t0 < 15_000) {
            jobs.value.firstOrNull { it.id == id }?.takeIf { it.state == state }?.let { return@runBlocking it }
            delay(25)
        }
        throw AssertionError("job $id never reached $state; is ${jobs.value.firstOrNull { it.id == id }}")
    }

    @Test fun invalidReferencesFailAtEnqueue() {
        val c = coordinator { emptyList() }
        for (bad in listOf("https://cdn.example.org/a.mp3", "src:book/with/slash", "nocolon", "src:", "UP:case", "magnet:?xt=urn:btih:" + "a".repeat(40))) {
            val id = c.enqueue("x", bad, TransferKind.HTTP_SET)
            val job = c.jobs.value.single { it.id == id }.also { c.dismiss(it.id) }
            assertEquals(bad, TransferStates.FAILED, job.state)
        }
    }

    @Test fun chaptersPublishTogetherInOrderAsOneBook() {
        val names = listOf("Chapter 3", "Chapter 12", "Chapter 1", "Chapter 2")
        val files = mutableMapOf<String, ByteArray>()
        names.forEachIndexed { i, _ -> files["/c$i.mp3?token=SECRETTOKEN"] = audioBytes(3_000 + i, seed = i + 1) }
        server.dispatcher = PathDispatcher(files)
        val c = coordinator { locator ->
            resolves.incrementAndGet(); assertEquals("demo:book-1", locator)
            names.mapIndexed { i, n -> HttpFileInput(server.url("/c$i.mp3?token=SECRETTOKEN").toString(), n, 3_000L + i) }
        }
        val id = c.enqueue("Big Book", "demo:book-1", TransferKind.HTTP_SET)
        val job = c.await(id, TransferStates.READY)
        assertEquals(1f, job.progress)
        val (done, assets) = completed.single()
        assertEquals("HTTP_SET", done.kind.name)
        assertEquals("demo:book-1", done.source)
        assertEquals(
            listOf("001 - Chapter 1.mp3", "002 - Chapter 2.mp3", "003 - Chapter 3.mp3", "004 - Chapter 12.mp3"),
            assets.map { File(java.net.URI(it.uri)).name },
        )
        assertTrue(assets.all { File(java.net.URI(it.uri)).parentFile!!.name == "Big Book" })
        assertEquals(4, File(out, "Big Book").list()!!.size)
        assertFalse("staging removed", File(root, "jobs/$id").exists())
        // No URL or token reached the durable job list.
        val persisted = File(root, "jobs-v${JobStore.SCHEMA}.json").readText()
        assertFalse(persisted.contains("SECRETTOKEN") || persisted.contains("http"))
        assertTrue(persisted.contains("demo:book-1"))
    }

    @Test fun unresolvedOrFailingSourceFailsWithoutLeakingAndResumeResolvesAgain() {
        val data = audioBytes(1_500)
        server.dispatcher = PathDispatcher(mutableMapOf("/a.mp3" to data))
        var broken = true
        val c = coordinator {
            resolves.incrementAndGet()
            if (broken) throw IllegalStateException("boom https://secret.example/x?t=SECRET")
            listOf(HttpFileInput(server.url("/a.mp3").toString(), "a.mp3", 1_500))
        }
        val id = c.enqueue("B", "demo:b", TransferKind.HTTP_SET)
        val failed = c.await(id, TransferStates.FAILED)
        assertNotNull(failed.error); assertFalse(failed.error!!.contains("SECRET"))
        broken = false
        c.resume(id); c.await(id, TransferStates.READY)
        assertEquals(2, resolves.get())
        assertEquals(1, completed.single().second.size)
    }

    @Test fun withoutResolverTheJobFails() {
        val c = coordinator(null)
        val id = c.enqueue("B", "demo:b", TransferKind.HTTP_SET)
        assertNotNull(c.await(id, TransferStates.FAILED).error)
    }
}
