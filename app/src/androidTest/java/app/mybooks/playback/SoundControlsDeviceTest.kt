package app.mybooks.playback

import androidx.media3.exoplayer.ExoPlayer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.data.Preferences
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Persistence of sound settings and pitch/speed/sleep composition on a real player. Uses a throwaway prefs file; never touches app data. */
@RunWith(AndroidJUnit4::class)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class SoundControlsDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test fun settingsSurviveRecreationInRealSharedPreferences() {
        val name = "sound_controls_test"
        context.deleteSharedPreferences(name)
        try {
            SoundControls(context.getSharedPreferences(name, 0)).apply { setBand(1, 5f); setPitch(-3f); setBalance(.4f) }
            val s = SoundControls(context.getSharedPreferences(name, 0)).state.value
            assertTrue(s.enabled); assertEquals(5f, s.gainsDb[1]); assertEquals(-3f, s.pitchSemitones); assertEquals(.4f, s.balance)
        } finally { context.deleteSharedPreferences(name) }
    }

    @Test fun compressedPassthroughCannotBypassTheEqualizer() {
        instrumentation.runOnMainSync {
            val sink = SoundRenderersFactory(context, SoundAudioProcessor()).buildAudioSink(context, false, false)
            try {
                val raw = androidx.media3.common.Format.Builder().setSampleMimeType(androidx.media3.common.MimeTypes.AUDIO_RAW)
                    .setSampleRate(44100).setChannelCount(2).setPcmEncoding(androidx.media3.common.C.ENCODING_PCM_16BIT).build()
                assertTrue(sink.supportsFormat(raw))
                for (mime in listOf(androidx.media3.common.MimeTypes.AUDIO_AAC, androidx.media3.common.MimeTypes.AUDIO_AC3)) {
                    val compressed = raw.buildUpon().setSampleMimeType(mime).build()
                    assertFalse(sink.supportsFormat(compressed))
                    assertEquals(androidx.media3.exoplayer.audio.AudioSink.SINK_FORMAT_UNSUPPORTED, sink.getFormatSupport(compressed))
                }
            } finally { sink.reset() }
        }
    }

    @Test fun rendererFactoryBuildsAPlayerAndPitchComposesWithSpeedAndSleep() {
        lateinit var player: ExoPlayer
        instrumentation.runOnMainSync {
            player = ExoPlayer.Builder(context, SoundRenderersFactory(context, SoundAudioProcessor())).build()
            val prefs = Preferences(context)
            val sleep = app.mybooks.playback.SleepController(context, prefs)
            try {
                sleep.attach(player)
                sleep.setNormalPitch(1.2f)
                assertEquals(1.2f, player.playbackParameters.pitch, 1e-4f)
                sleep.setSpeed(1.5f)
                assertEquals("speed change keeps pitch", 1.2f, player.playbackParameters.pitch, 1e-4f)
                assertEquals(1.5f, player.playbackParameters.speed, 1e-4f)
                sleep.setSleepMode(true)
                assertEquals("sleep preference alone does not change pitch", 1.2f, player.playbackParameters.pitch, 1e-4f)
                sleep.start(5)
                assertEquals(prefs.state.value.sleepPitch * 1.2f, player.playbackParameters.pitch, 1e-4f)
                sleep.setNormalPitch(0.8f)
                assertEquals(prefs.state.value.sleepPitch * 0.8f, player.playbackParameters.pitch, 1e-4f)
                sleep.setSleepMode(false)
                assertEquals("leaving sleep restores chosen pitch", 0.8f, player.playbackParameters.pitch, 1e-4f)
                assertEquals(1.5f, player.playbackParameters.speed, 1e-4f)
                sleep.setNormalPitch(Float.NaN)
                assertEquals(0.8f, player.playbackParameters.pitch, 1e-4f)
            } finally { sleep.detach(); player.release() }
        }
    }
}
