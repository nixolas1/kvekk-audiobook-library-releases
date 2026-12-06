package app.mybooks.playback

import android.media.MediaExtractor
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.downloads.audible.NativeAudioPolicy
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Public Fraunhofer xHE channel-ID fixture, pushed at runtime; never copyrighted book audio. */
@RunWith(AndroidJUnit4::class)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class NativeXhePlaybackFixtureTest {
    @Test fun xheAdvancesAndSeeksThroughProductionSoundRendererMuted() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(context.packageName == "app.mybooks.redesignqa" && InstrumentationRegistry.getArguments().getString("nativeFidelityFixture") == "yes")
        val file = File(context.getExternalFilesDir(null), "fidelity/xHEchID.mp4")
        assertTrue("Push documented public fixture before this dedicated test", file.isFile)
        val extractor = MediaExtractor()
        val report = JSONObject()
        var player: ExoPlayer? = null
        try {
            extractor.setDataSource(file.path)
            val format = (0 until extractor.trackCount).map(extractor::getTrackFormat).first { it.getString("mime")?.startsWith("audio/") == true }
            val csd = requireNotNull(format.getByteBuffer("csd-0")).duplicate()
            val asc = ByteArray(csd.remaining()).also(csd::get)
            assertEquals(42, NativeAudioPolicy.audioObjectType(asc))
            report.put("audio_object_type", 42).put("input_rate_hz", format.getInteger("sample-rate"))
            withContext(Dispatchers.Main) {
                player = ExoPlayer.Builder(context, SoundRenderersFactory(context, SoundAudioProcessor())).build().also {
                    it.volume = 0f
                    it.setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
                    it.prepare(); it.play()
                }
            }
            suspend fun await(test: (ExoPlayer) -> Boolean) = withTimeout(15_000) {
                while (!withContext(Dispatchers.Main) { player!!.playerError?.let { throw it }; test(player!!) }) delay(50)
            }
            await { it.isPlaying && it.currentPosition >= 1500 }
            withContext(Dispatchers.Main) {
                val p = player!!
                assertEquals(1f, p.playbackParameters.speed, 0f); assertEquals(1f, p.playbackParameters.pitch, 0f)
                report.put("initial_position_ms", p.currentPosition)
                p.seekTo(5000)
            }
            await { it.isPlaying && it.currentPosition >= 6500 }
            withContext(Dispatchers.Main) {
                val p = player!!
                report.put("after_seek_position_ms", p.currentPosition)
                    .put("rendered_output_buffers", p.audioDecoderCounters?.renderedOutputBufferCount ?: 0)
                assertTrue((p.audioDecoderCounters?.renderedOutputBufferCount ?: 0) > 0)
            }
            report.put("muted", true).put("complete", true)
        } catch (failure: Throwable) {
            report.put("complete", false).put("failure_type", failure.javaClass.simpleName)
            throw failure
        } finally {
            withContext(Dispatchers.Main) { player?.release() }
            extractor.release()
            File(file.parentFile, "xhe-playback-report.json").writeText(report.toString(2))
        }
        Unit
    }
}
