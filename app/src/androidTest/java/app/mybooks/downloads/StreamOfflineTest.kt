package app.mybooks.downloads

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.MainActivity
import kotlinx.coroutines.*
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class StreamOfflineTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun hlsPlaysAfterServerIsStopped() = verifyOffline(TransferKind.HLS, "hls/audio.m3u8", MimeTypes.APPLICATION_M3U8)
    @Test fun dashPlaysAfterServerIsStopped() = verifyOffline(TransferKind.DASH, "dash/audio.mpd", MimeTypes.APPLICATION_MPD)

    private fun verifyOffline(kind: TransferKind, path: String, mime: String) = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val name = request.path.orEmpty().substringBefore('?').removePrefix("/")
                return try {
                    val bytes = instrumentation.context.assets.open(name).use { it.readBytes() }
                    MockResponse().setBody(Buffer().write(bytes)).setHeader("Content-Type", when {
                        name.endsWith("m3u8") -> "application/vnd.apple.mpegurl"
                        name.endsWith("mpd") -> "application/dash+xml"
                        name.endsWith("ts") -> "video/mp2t"
                        else -> "audio/mp4"
                    })
                } catch (_: Exception) { MockResponse().setResponseCode(404) }
            }
        }
        server.start()
        val id = UUID.randomUUID().toString()
        val url = server.url("/$path").toString()
        val engine = StreamEngine(context, File(context.cacheDir, "offline-$id"))
        var player: ExoPlayer? = null
        try {
            engine.start(id, url, kind)
            withTimeout(30_000) {
                while (true) {
                    val snapshot = engine.snapshot(id)
                    check(snapshot?.failed != true) { "Stream download failed" }
                    if (snapshot?.state == Download.STATE_COMPLETED) break
                    delay(100)
                }
            }
            assertTrue(server.requestCount > 1)
            server.shutdown()
            withContext(Dispatchers.Main) {
                player = ExoPlayer.Builder(context).setMediaSourceFactory(DefaultMediaSourceFactory(engine.playbackDataSourceFactory())).build().apply {
                    setMediaItem(MediaItem.Builder().setUri(url).setMimeType(mime).build())
                    prepare(); play()
                }
            }
            withTimeout(12_000) {
                while (withContext(Dispatchers.Main) { player!!.currentPosition < 500 }) {
                    withContext(Dispatchers.Main) { check(player!!.playerError == null) { "Offline playback failed: ${player!!.playerError}" } }
                    delay(100)
                }
            }
        } finally {
            withContext(Dispatchers.Main) { player?.release() }
            engine.remove(id)
            runCatching { server.shutdown() }
        }
    }
}
