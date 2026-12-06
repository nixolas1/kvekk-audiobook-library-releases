package app.mybooks.downloads

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.libtorrent4j.AlertListener
import org.libtorrent4j.SessionManager
import org.libtorrent4j.SessionParams
import org.libtorrent4j.Sha1Hash
import org.libtorrent4j.alerts.Alert
import org.libtorrent4j.alerts.AlertType
import org.libtorrent4j.alerts.SessionStatsAlert
import org.libtorrent4j.alerts.TrackerErrorAlert
import org.libtorrent4j.alerts.TrackerReplyAlert
import org.libtorrent4j.swig.libtorrent
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * MANUAL diagnostic, skipped unless run with `-e networkProbe true`. Fetches magnet metadata only
 * (never payload) on an independent libtorrent session and logs numeric DHT / peer / traffic
 * counters every ~10s for at most 90s, plus a sanitized tracker error message.
 *
 * Output goes to logcat tag [TAG]. Never logs URLs, hostnames, peers or IP addresses.
 */
@RunWith(AndroidJUnit4::class)
class TorrentNetworkProbeTest {
    private val trackerErrors = AtomicInteger()
    private val trackerReplies = AtomicInteger()
    private val lastTrackerError = AtomicReference("none")
    private val dhtMessagesIn = AtomicLong(-1)
    private val dhtMessagesOut = AtomicLong(-1)
    private val netRecvBytes = AtomicLong(-1)
    private val netSentBytes = AtomicLong(-1)
    private val dhtNodesMetric = AtomicLong(-1)

    // Metric indexes are resolved once the native session exists; -1 means the metric is unknown.
    @Volatile private var idxDhtIn = -1
    @Volatile private var idxDhtOut = -1
    @Volatile private var idxRecv = -1
    @Volatile private var idxSent = -1
    @Volatile private var idxDhtNodes = -1

    private val listener = object : AlertListener {
        override fun types(): IntArray = intArrayOf(
            AlertType.SESSION_STATS.swig(), AlertType.TRACKER_ERROR.swig(), AlertType.TRACKER_REPLY.swig(),
        )

        override fun alert(alert: Alert<*>) {
            try {
                when (alert) {
                    is SessionStatsAlert -> {
                        if (idxDhtIn >= 0) dhtMessagesIn.set(alert.value(idxDhtIn))
                        if (idxDhtOut >= 0) dhtMessagesOut.set(alert.value(idxDhtOut))
                        if (idxRecv >= 0) netRecvBytes.set(alert.value(idxRecv))
                        if (idxSent >= 0) netSentBytes.set(alert.value(idxSent))
                        if (idxDhtNodes >= 0) dhtNodesMetric.set(alert.value(idxDhtNodes))
                    }
                    is TrackerErrorAlert -> {
                        trackerErrors.incrementAndGet()
                        lastTrackerError.set(sanitize("${alert.error().message} ${alert.errorMessage()}"))
                    }
                    is TrackerReplyAlert -> trackerReplies.incrementAndGet()
                    else -> Unit
                }
            } catch (_: Throwable) {
                // Alerts arrive on a native-driven thread; never let one escape.
            }
        }
    }

    @Test fun probeNativeTorrentNetwork() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue("manual diagnostic: pass -e networkProbe true", args.getString("networkProbe") == "true")

        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val tempDir = File(cache, "torrent-network-probe").apply { deleteRecursively(); mkdirs() }
        val magnet = "magnet:?xt=urn:btih:$HASH&tr=$TRACKER_OPENTRACKR&tr=$TRACKER_EU_ORG"

        // Same session setup as TorrentEngine.session(), but an independent instance.
        val params = SessionParams()
        val settings = params.settings
        settings.activeDownloads(3)
        settings.activeSeeds(0)
        params.setSettings(settings)
        val sm = SessionManager(false)
        try {
            sm.addListener(listener)
            sm.start(params)
            idxDhtIn = libtorrent.find_metric_idx_ex("dht.messages_in")
            idxDhtOut = libtorrent.find_metric_idx_ex("dht.messages_out")
            idxRecv = libtorrent.find_metric_idx_ex("net.recv_bytes")
            idxSent = libtorrent.find_metric_idx_ex("net.sent_bytes")
            idxDhtNodes = libtorrent.find_metric_idx_ex("dht.dht_nodes")
            log("start running=${sm.isRunning} dhtRunning=${sm.isDhtRunning} metrics=${listOf(idxDhtIn, idxDhtOut, idxRecv, idxSent, idxDhtNodes).count { it >= 0 }}/5")

            val hash = Sha1Hash.parseHex(HASH)
            runBlocking {
                val fetch = async(Dispatchers.IO) {
                    runCatching { runInterruptible { sm.fetchMagnet(magnet, TOTAL_SEC, tempDir) } }
                }
                var tick = 0
                var done = false
                while (!done && tick < TOTAL_SEC / TICK_SEC) {
                    val result = withTimeoutOrNull(TICK_SEC * 1000L) { fetch.await() }
                    tick++
                    if (result != null) {
                        val bytes = result.getOrNull()?.size ?: 0
                        log("t=${tick * TICK_SEC}s fetchDone metadata=${bytes > 0} bytes=$bytes failure=${result.exceptionOrNull()?.javaClass?.simpleName ?: "none"}")
                        done = true
                    } else {
                        sm.postSessionStats()
                        report(sm, hash, tick * TICK_SEC)
                    }
                }
                if (!done) {
                    log("cap reached after ${TOTAL_SEC}s without metadata; cancelling fetch")
                    fetch.cancelAndJoin()
                }
            }
            sm.postSessionStats()
            Thread.sleep(500)
            report(sm, hash, -1)
        } finally {
            runCatching { sm.stop() }
            tempDir.deleteRecursively()
            log("session stopped")
        }
    }

    private fun report(sm: SessionManager, hash: Sha1Hash, elapsedSec: Int) {
        val status = runCatching { sm.find(hash)?.takeIf { it.isValid }?.status() }.getOrNull()
        val peers = if (status == null) "torrent=none" else
            "torrent=${status.state()} numPeers=${status.numPeers()} listPeers=${status.listPeers()} " +
                "connCandidates=${status.connectCandidates()} connections=${status.numConnections()} " +
                "seeds=${status.numSeeds()} dlBytes=${status.totalDownload()}"
        log(
            "t=${if (elapsedSec < 0) "final" else "${elapsedSec}s"} dhtNodes=${sm.dhtNodes()} " +
                "dhtNodesMetric=${dhtNodesMetric.get()} dhtRunning=${sm.isDhtRunning} " +
                "dhtMsgIn=${dhtMessagesIn.get()} dhtMsgOut=${dhtMessagesOut.get()} " +
                "netRecvBytes=${netRecvBytes.get()} netSentBytes=${netSentBytes.get()} $peers " +
                "trackerErrors=${trackerErrors.get()} trackerReplies=${trackerReplies.get()} " +
                "lastTrackerError=${lastTrackerError.get()}",
        )
    }

    private fun log(message: String) {
        Log.i(TAG, message)
    }

    private fun sanitize(raw: String): String = raw
        .replace(Regex("[A-Za-z][A-Za-z0-9+.-]*://\\S+"), "<url>")
        .replace(Regex("\\b\\d{1,3}(\\.\\d{1,3}){3}(:\\d+)?\\b"), "<ip>")
        .replace(Regex("[0-9A-Fa-f]*:[0-9A-Fa-f:]*:[0-9A-Fa-f]*"), "<ip>")
        .replace(Regex("\\b[A-Za-z0-9-]+(\\.[A-Za-z0-9-]+)+(:\\d+)?\\b"), "<host>")
        .replace(Regex("\\s+"), " ")
        .trim()
        .take(MAX_ERROR_CHARS)
        .ifEmpty { "none" }

    private companion object {
        const val TAG = "TorrentNetProbe"
        const val HASH = "d71636306a815cdccf6c70afe607557f395f3c72"
        const val TRACKER_OPENTRACKR = "udp://tracker.opentrackr.org:1337/announce"
        const val TRACKER_EU_ORG = "udp://tracker.torrent.eu.org:451/announce"
        const val TOTAL_SEC = 90
        const val TICK_SEC = 10
        const val MAX_ERROR_CHARS = 80
    }
}
