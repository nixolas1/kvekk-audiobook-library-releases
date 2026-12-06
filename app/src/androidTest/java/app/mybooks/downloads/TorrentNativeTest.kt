package app.mybooks.downloads

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.libtorrent4j.SessionManager
import org.libtorrent4j.SessionParams
import org.libtorrent4j.TorrentInfo
import java.net.ServerSocket
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class TorrentNativeTest {
    @Test fun magnetKeepsItsOnlyPeerAcrossTheFilePicker() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val root = File(instrumentation.targetContext.cacheDir, "torrent-peer-handoff").apply { deleteRecursively(); mkdirs() }
        val torrent = instrumentation.context.assets.open("playback-check-handoff.torrent").use { it.readBytes() }
        val audio = instrumentation.context.assets.open("playback-check.wav").use { it.readBytes() }
        val seedDir = File(root, "seed").apply { mkdirs() }
        File(seedDir, "playback-check.wav").writeBytes(audio)
        val port = ServerSocket(0).use { it.localPort }
        val params = SessionParams()
        val settings = params.settings
        settings.listenInterfaces("127.0.0.1:$port")
        settings.setEnableDht(false)
        settings.setBoolean(org.libtorrent4j.swig.settings_pack.bool_types.enable_lsd.swigValue(), false)
        settings.activeSeeds(2)
        params.setSettings(settings)
        val seed = SessionManager(false)
        val engine = TorrentEngine()
        try {
            seed.start(params)
            val info = TorrentInfo(torrent)
            assertFalse("The test seed must advertise metadata", info.isPrivate)
            seed.download(info, seedDir)
            withTimeout(15_000) {
                while (seed.find(info.infoHash())?.status()?.isSeeding != true) delay(100)
            }
            val job = File(root, "job").apply { mkdirs() }
            // The sole known peer is supplied with the magnet. The seed has DHT and LAN discovery
            // disabled, so a new torrent session needs the peer hints to find it again.
            val magnet = "magnet:?xt=urn:btih:${info.infoHash().toHex()}&x.pe=127.0.0.1:$port"
            assertEquals("Magnet has an explicit peer", 1, org.libtorrent4j.AddTorrentParams.parseMagnetUri(magnet).peers().size)
            val metadata = withTimeout(20_000) { engine.fetchMetadata(magnet, 15, File(job, "fetch")) }
            assertNotNull(metadata)
            assertTrue(TorrentPeerHints.read(File(job, "fetch/peers"), info.infoHash().toHex()).isNotEmpty())
            withContext(Dispatchers.IO) { engine.shutdown() }
            val destination = File(job, "data")
            withTimeout(25_000) { engine.download(metadata!!, destination, File(job, "resume.fastresume"), setOf(0)) { _, _, _ -> } }
            assertArrayEquals(audio, File(destination, "playback-check.wav").readBytes())
        } finally {
            withContext(Dispatchers.IO) { engine.shutdown(); seed.stop() }
            root.deleteRecursively()
        }
    }

    @Test fun nativeEngineVerifiesExistingTorrentAndSavesResumeData() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val folder = File(context.cacheDir, "torrent-verification").apply { mkdirs() }
        val torrent = instrumentation.context.assets.open("playback-check.torrent").use { it.readBytes() }
        val audio = instrumentation.context.assets.open("playback-check.wav").use { it.readBytes() }
        File(folder, "playback-check.wav").writeBytes(audio)
        val engine = TorrentEngine()
        try {
            val metadata = engine.parse(torrent)
            assertEquals(1, metadata.files.size)
            assertEquals(audio.size.toLong(), metadata.files.single().bytes)
            val resume = File(folder, "resume.dat")
            withTimeout(40_000) { engine.download(torrent, folder, resume, setOf(0)) { _, _, _ -> } }
            assertTrue(resume.isFile)
            assertTrue(resume.length() > 0)
            assertArrayEquals(audio, File(folder, "playback-check.wav").readBytes())
            // File selection stops the idle session. The same engine must restore its saved session
            // state and use the existing torrent resume data without changing verified audio.
            engine.shutdown()
            withTimeout(40_000) { engine.download(torrent, folder, resume, setOf(0)) { _, _, _ -> } }
            assertArrayEquals(audio, File(folder, "playback-check.wav").readBytes())
        } finally { engine.shutdown() }
    }
}
