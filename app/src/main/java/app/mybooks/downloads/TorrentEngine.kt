package app.mybooks.downloads

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.libtorrent4j.AddTorrentParams
import org.libtorrent4j.AlertListener
import org.libtorrent4j.Priority
import org.libtorrent4j.SessionManager
import org.libtorrent4j.SessionParams
import org.libtorrent4j.TorrentHandle
import org.libtorrent4j.TorrentInfo
import org.libtorrent4j.TorrentStatus
import org.libtorrent4j.TcpEndpoint
import org.libtorrent4j.alerts.PeerConnectAlert
import org.libtorrent4j.alerts.Alert
import org.libtorrent4j.alerts.AlertType
import org.libtorrent4j.alerts.FileErrorAlert
import org.libtorrent4j.alerts.SaveResumeDataAlert
import org.libtorrent4j.alerts.SaveResumeDataFailedAlert
import org.libtorrent4j.alerts.TorrentErrorAlert
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap

/**
 * libtorrent4j wrapper. The native library is touched only when a torrent job actually runs, and
 * every native failure surfaces as [TransferFailure] so it can never crash app startup.
 *
 * Magnet metadata comes from `fetchMagnet` (a full .torrent buffer). Data transfer starts only after
 * the caller supplies a file selection; unselected files get [Priority.IGNORE]. Resume data is written
 * atomically on libtorrent's save-resume alerts and replayed through `SessionManager.download`.
 * Torrents are removed from the session when they stop or finish: this engine never seeds.
 */
internal open class TorrentEngine {
    class Entry(val index: Int, val path: String, val bytes: Long)
    class Meta(val name: String, val files: List<Entry>)

    private class Reg(val resumeFile: File) {
        @Volatile var error: String? = null
        @Volatile var pending: CompletableDeferred<Boolean>? = null
    }

    private val regs = ConcurrentHashMap<String, Reg>()
    private val metadataPeers = ConcurrentHashMap<String, MutableSet<TorrentPeerHint>>()
    private val lock = Any()
    private var session: SessionManager? = null
    private var startFailure: Throwable? = null
    // Keep the DHT routing table in memory while the file picker releases network resources.
    private var sessionState: ByteArray? = null

    private val listener = object : AlertListener {
        override fun types(): IntArray = intArrayOf(
            AlertType.SAVE_RESUME_DATA.swig(), AlertType.SAVE_RESUME_DATA_FAILED.swig(),
            AlertType.TORRENT_ERROR.swig(), AlertType.FILE_ERROR.swig(), AlertType.PEER_CONNECT.swig(),
        )

        override fun alert(alert: Alert<*>) {
            try {
                when (alert) {
                    is PeerConnectAlert -> {
                        val peers = metadataPeers[alert.handle().infoHash().toHex()] ?: return
                        val endpoint = alert.endpoint()
                        if (peers.size < TorrentPeerHints.MAX_PEERS) peers += TorrentPeerHint(endpoint.address().toString(), endpoint.port())
                    }
                    is SaveResumeDataAlert -> {
                        val hash = alert.handle().infoHash().toHex()
                        metadataPeers[hash]?.let { peers ->
                            alert.params().peers().take(TorrentPeerHints.MAX_PEERS - peers.size).forEach {
                                peers += TorrentPeerHint(it.address().toString(), it.port())
                            }
                        }
                        val reg = regs[hash] ?: return
                        val ok = runCatching {
                            writeAtomically(reg.resumeFile, AddTorrentParams.writeResumeDataBuf(alert.params()))
                        }.isSuccess
                        reg.pending?.complete(ok)
                    }
                    is SaveResumeDataFailedAlert -> regs[alert.handle().infoHash().toHex()]?.pending?.complete(false)
                    is TorrentErrorAlert -> regs[alert.handle().infoHash().toHex()]?.error =
                        "The torrent engine reported an error (${alert.error().message})."
                    is FileErrorAlert -> regs[alert.handle().infoHash().toHex()]?.error =
                        if (alert.error().message.contains("space", ignoreCase = true)) "The device is out of storage space."
                        else "The torrent engine could not write to storage."
                    else -> Unit
                }
            } catch (_: Throwable) {
                // Alerts arrive on a native-driven thread; never let one escape.
            }
        }
    }

    private fun session(): SessionManager = synchronized(lock) {
        session?.let { return it }
        startFailure?.let { throw unavailable(it) }
        try {
            val params = sessionState?.let { runCatching { SessionParams(it) }.getOrNull() } ?: SessionParams()
            val settings = params.settings
            settings.activeDownloads(3)
            settings.activeSeeds(0)
            // Old source releases often put dead trackers ahead of working ones. Try each
            // supplied tier during the metadata window, without adding any external trackers.
            settings.setBoolean(org.libtorrent4j.swig.settings_pack.bool_types.announce_to_all_tiers.swigValue(), true)
            settings.setBoolean(org.libtorrent4j.swig.settings_pack.bool_types.ssrf_mitigation.swigValue(), true)
            settings.setBoolean(org.libtorrent4j.swig.settings_pack.bool_types.apply_ip_filter_to_trackers.swigValue(), true)
            params.swig().ip_filter = configuredTorrentIpFilter()
            params.setSettings(settings)
            SessionManager(false).also {
                it.addListener(listener)
                it.start(params)
                session = it
            }
        } catch (t: Throwable) {
            startFailure = t
            throw unavailable(t)
        }
    }

    private fun unavailable(t: Throwable) = TransferFailure(
        "Torrent downloads are unavailable on this device (the native torrent library failed to start).", cause = t,
    )

    /** Returns the .torrent bytes, or null if no metadata arrived within [timeoutSec]. */
    open suspend fun fetchMetadata(magnet: String, timeoutSec: Int, tempDir: File): ByteArray? {
        val safeMagnet = TorrentNetworkPolicy.sanitizedMagnet(magnet)
            ?: throw TransferFailure("The magnet link is not valid.")
        val s = session()
        tempDir.mkdirs()
        val hash = try { AddTorrentParams.parseMagnetUri(safeMagnet).infoHashes.best.toHex() }
            catch (e: IllegalArgumentException) { throw TransferFailure("The magnet link is not valid.", cause = e) }
        val peers = ConcurrentHashMap.newKeySet<TorrentPeerHint>()
        metadataPeers[hash] = peers
        val result = try { withContext(Dispatchers.IO) {
            // Debug-only numeric diagnostics; never include source URLs, hashes, tracker or peer addresses.
            val diagnostics = if (app.mybooks.BuildConfig.DEBUG) launch {
                while (isActive) {
                    delay(10_000)
                    android.util.Log.d("TorrentNetwork", "metadata wait: running=${s.isRunning} dht=${s.isDhtRunning} nodes=${s.dhtNodes()}")
                }
            } else null
            try {
                runInterruptible { s.fetchMagnet(safeMagnet, timeoutSec, tempDir) }
            } catch (e: IllegalArgumentException) {
                throw TransferFailure("The magnet link is not valid.", cause = e)
            } catch (e: LinkageError) {
                throw unavailable(e)
            } finally {
                diagnostics?.cancel()
            }
        } } finally { metadataPeers.remove(hash) }
        currentCoroutineContext().ensureActive()
        if (result != null && result.isNotEmpty()) TorrentPeerHints.write(File(tempDir, "peers"), hash, peers)
        return result?.takeIf { it.isNotEmpty() }
    }

    open fun parse(torrent: ByteArray): Meta {
        val ti = TorrentInfo(torrent)
        val fs = ti.files()
        val files = (0 until ti.numFiles()).filter { !fs.padFileAt(it) }
            .map { Entry(it, fs.filePath(it), fs.fileSize(it)) }
        return Meta(ti.name(), files)
    }

    /**
     * Downloads only [selected] file indices into [saveDir] and returns when they are complete and
     * verified by libtorrent. On cancellation or failure the torrent is removed from the session after
     * its resume data is saved, so partial data is kept for a later resume.
     */
    open suspend fun download(
        torrent: ByteArray, saveDir: File, resumeFile: File, selected: Set<Int>,
        onStatus: (done: Long, total: Long, detail: String) -> Unit,
    ) {
        val s = session()
        val ti = TorrentInfo(torrent)
        val hash = ti.infoHash()
        val key = hash.toHex()
        val reg = Reg(resumeFile)
        regs[key] = reg
        var handle: TorrentHandle? = null
        try {
            saveDir.mkdirs()
            s.find(hash)?.takeIf { it.isValid }?.let { s.remove(it); delay(500) }
            val priorities = Array(ti.numFiles()) { if (it in selected) Priority.DEFAULT else Priority.IGNORE }
            // .torrent files omit peers discovered during the metadata handshake. Keep those hints
            // across the file picker, including for private torrents that cannot use DHT afterward.
            val peers = TorrentPeerHints.read(File(resumeFile.parentFile, "fetch/peers"), key).mapNotNull {
                runCatching { TcpEndpoint(it.address, it.port) }.getOrNull()
            }
            s.download(ti, saveDir, resumeFile.takeIf { it.isFile && it.length() > 0 }, priorities, peers, org.libtorrent4j.TorrentFlags.APPLY_IP_FILTER)
            for (i in 0 until 100) {
                handle = s.find(hash)?.takeIf { it.isValid }
                if (handle != null) break
                currentCoroutineContext().ensureActive()
                delay(150)
            }
            val h = handle ?: throw TransferFailure("The torrent engine did not accept the torrent.")
            h.resume()

            var lastSave = System.nanoTime()
            while (true) {
                currentCoroutineContext().ensureActive()
                reg.error?.let { throw TransferFailure(it) }
                if (!h.isValid) throw TransferFailure("The torrent was removed from the engine unexpectedly.")
                val st = h.status()
                onStatus(st.totalWantedDone(), st.totalWanted(), describe(st))
                if (st.isFinished || st.isSeeding) break
                if (System.nanoTime() - lastSave > 30_000_000_000L && h.needSaveResumeData()) {
                    h.saveResumeData(TorrentHandle.FLUSH_DISK_CACHE)
                    lastSave = System.nanoTime()
                }
                delay(1000)
            }
            val progress = h.fileProgress()
            val fs = ti.files()
            for (i in selected) {
                if (i >= progress.size || progress[i] != fs.fileSize(i)) {
                    throw TransferFailure("The torrent engine reported completion but a selected file is incomplete.")
                }
            }
        } finally {
            withContext(NonCancellable) {
                handle?.takeIf { it.isValid }?.let { h ->
                    withTimeoutOrNull(6_000) {
                        val pending = CompletableDeferred<Boolean>()
                        reg.pending = pending
                        h.saveResumeData(TorrentHandle.FLUSH_DISK_CACHE)
                        pending.await()
                    }
                    runCatching { s.remove(h) } // keeps files: no delete flags
                }
                regs.remove(key)
            }
        }
    }

    private fun describe(st: TorrentStatus): String = when (st.state()) {
        TorrentStatus.State.CHECKING_FILES, TorrentStatus.State.CHECKING_RESUME_DATA -> "Verifying existing data"
        TorrentStatus.State.DOWNLOADING_METADATA -> "Fetching metadata"
        else -> if (st.numPeers() == 0) "Waiting for peers"
        else "${st.numPeers()} peers · ${st.downloadRate() / 1024} KB/s"
    }

    /** Stops the native session. Blocking; call off the main thread. */
    open fun shutdown() {
        synchronized(lock) {
            val s = session ?: return
            // Serialize before stopping; starting the next session waits until the old sockets close.
            runCatching { s.saveState() }.getOrNull()?.takeIf { it.size <= 2 * 1024 * 1024 }?.let { sessionState = it }
            runCatching { s.stop() }
            session = null
        }
    }

    companion object {
        fun writeAtomically(target: File, bytes: ByteArray) {
            target.parentFile?.mkdirs()
            val tmp = File(target.path + ".tmp")
            FileOutputStream(tmp).use { it.write(bytes); it.flush(); it.fd.sync() }
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        }
    }
}
