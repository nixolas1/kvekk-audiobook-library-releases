package app.mybooks.downloads

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.atomic.AtomicInteger

class DownloadNetworkEnforcementTest {
    @get:Rule val tmp = TemporaryFolder()
    private val server = MockWebServer()
    private val serviceStarts = AtomicInteger()
    private val made = mutableListOf<DownloadCoordinator>()
    private var metered = true
    private var change: (() -> Unit)? = null
    private val network = object : NetworkWatcher {
        override fun isMetered() = metered
        override fun register(onChange: () -> Unit): () -> Unit { change = onChange; return { change = null } }
    }

    @Before fun setUp() { server.start() }
    @After fun tearDown() { made.forEach { it.shutdown() }; server.shutdown() }

    private fun coordinator(policy: DownloadNetworkPolicy?) = DownloadCoordinator(isPlayDistribution = false,
        destination = { "dest" }, onComplete = { _, _ -> }, root = tmp.newFolder("transfers"), publisher = DirPublisher(tmp.newFolder("out")),
        http = HttpDownloader(allowCleartext = true, maxAttempts = 2, backoffMs = { 0 }, spaceReserve = 0),
        validate = { _, _ -> null }, startService = { serviceStarts.incrementAndGet() },
        torrentFactory = { throw IllegalStateException("none") }, streamFactory = { throw IllegalStateException("none") },
        networkPolicy = policy,
    ).also { made += it }

    private fun policy(mode: DownloadNetworkMode) =
        DownloadNetworkPolicy({ mode.key }, { }, network)

    private fun DownloadCoordinator.waitFor(id: String, ms: Long = 15_000, test: (TransferJob) -> Boolean): TransferJob = runBlocking {
        val t0 = System.currentTimeMillis()
        while (System.currentTimeMillis() - t0 < ms) {
            jobs.value.firstOrNull { it.id == id }?.takeIf(test)?.let { return@runBlocking it }
            delay(25)
        }
        throw AssertionError("job $id: ${jobs.value.firstOrNull { it.id == id }}")
    }

    @Test fun meteredNetworkHoldsNewDownloadUntilExplicitResumeOnAllowedNetwork() {
        server.dispatcher = RangeDispatcher(audioBytes(60_000))
        val c = coordinator(policy(DownloadNetworkMode.UNMETERED_ONLY))
        val id = c.enqueue("Held", server.url("/book.mp3").toString(), TransferKind.HTTP)
        val held = c.waitFor(id) { it.state == TransferStates.PAUSED }
        assertEquals(DownloadNetworkPolicy.BLOCKED_REASON, held.error)
        assertEquals(0, server.requestCount)
        assertEquals("no foreground service for blocked work", 0, serviceStarts.get())

        metered = false
        change?.invoke()
        delay1()
        assertEquals("allowed network does not resume by itself", TransferStates.PAUSED, c.jobs.value.single().state)
        c.resume(id)
        c.waitFor(id) { it.state == TransferStates.READY }
    }

    @Test fun defaultPolicyAllowsMetered() {
        server.dispatcher = RangeDispatcher(audioBytes(60_000))
        val c = coordinator(policy(DownloadNetworkMode.ANY))
        val id = c.enqueue("Free", server.url("/book.mp3").toString(), TransferKind.HTTP)
        c.waitFor(id) { it.state == TransferStates.READY }
    }

    @Test fun networkBecomingMeteredPausesActiveTransferAndKeepsPartial() {
        server.dispatcher = RangeDispatcher(audioBytes(600_000), throttleBytes = 20_000, throttleMs = 100)
        metered = false
        val c = coordinator(policy(DownloadNetworkMode.UNMETERED_ONLY))
        val id = c.enqueue("Moving", server.url("/book.mp3").toString(), TransferKind.HTTP)
        c.waitFor(id) { it.state == TransferStates.DOWNLOADING && it.progress > 0f }
        metered = true
        change?.invoke()
        val paused = c.waitFor(id) { it.state == TransferStates.PAUSED && it.error != null }
        assertEquals(DownloadNetworkPolicy.BLOCKED_REASON, paused.error)
        assertTrue(java.io.File(tmp.root, "transfers/jobs/$id/data.part").length() > 0)
    }

    @Test fun manualPauseKeepsPriorityOverNetworkReason() {
        server.dispatcher = RangeDispatcher(audioBytes(600_000), throttleBytes = 20_000, throttleMs = 100)
        metered = false
        val c = coordinator(policy(DownloadNetworkMode.UNMETERED_ONLY))
        val id = c.enqueue("Manual", server.url("/book.mp3").toString(), TransferKind.HTTP)
        c.waitFor(id) { it.state == TransferStates.DOWNLOADING }
        c.pause(id)
        val paused = c.waitFor(id) { it.state == TransferStates.PAUSED }
        assertNull(paused.error)
    }

    private fun delay1() = Thread.sleep(300)
}
