package app.mybooks.playback

import android.content.Context
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.URI

internal data class BookPreviewState(
    val recordingKey: String? = null,
    val loading: Boolean = false,
    val playing: Boolean = false,
    val paused: Boolean = false,
    val durationMs: Long = 0,
    val positionMs: Long = 0,
    val error: String? = null,
)

/** A foreground sample has no audiobook session, repository, notification or persistent media identity. */
internal class BookPreviewPlayer(
    context: Context,
    private val pauseAudiobook: () -> Unit,
    private val createPlayer: () -> ExoPlayer = { ExoPlayer.Builder(context.applicationContext).build() },
) {
    private val mutable = MutableStateFlow(BookPreviewState())
    val state = mutable.asStateFlow()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val owners = mutableListOf<Any>()
    private var player: ExoPlayer? = null
    private var ticker: Job? = null
    private var foreground = true
    private var released = false
    private var stopping = false

    fun enter(owner: Any) {
        if (released || owner in owners) return
        stop()
        owners.add(owner)
    }
    fun leave(owner: Any) {
        if (owners.lastOrNull() === owner) stop()
        owners.remove(owner)
    }
    fun setForeground(value: Boolean) {
        foreground = value
        if (!value) stop()
    }
    fun toggle(owner: Any, recordingKey: String, url: String) {
        if (released || !foreground || owners.lastOrNull() !== owner) return
        if (mutable.value.recordingKey == recordingKey) {
            when {
                mutable.value.loading -> { stop(); return }
                mutable.value.playing -> { player?.pause(); publish(); return }
                mutable.value.paused -> { pauseAudiobook(); player?.play(); publish(); return }
            }
        }
        stop()
        if (!validPreviewUrl(url)) {
            mutable.value = BookPreviewState(recordingKey, error = "This audio sample is unavailable.")
            return
        }
        pauseAudiobook()
        mutable.value = BookPreviewState(recordingKey, loading = true)
        try {
            val engine = player ?: createPlayer().also { created ->
                player = created
                created.setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(), true)
                created.setHandleAudioBecomingNoisy(true)
                created.addListener(object : Player.Listener {
                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (stopping) return
                        if (playbackState == Player.STATE_ENDED) stop() else publish()
                    }
                    override fun onIsPlayingChanged(isPlaying: Boolean) { if (!stopping) publish() }
                    override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
                        if (!stopping && playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE) stop()
                    }
                    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                        if (!stopping && !playWhenReady && reason in setOf(Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS,
                                Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY)) stop()
                    }
                    override fun onPlayerError(error: PlaybackException) {
                        if (stopping) return
                        val key = mutable.value.recordingKey
                        stop()
                        mutable.value = BookPreviewState(key, error = "Could not play this sample. Try again.")
                    }
                })
            }
            engine.setMediaItem(MediaItem.Builder().setUri(url).setMediaId("preview").build())
            engine.prepare()
            engine.play()
            publish()
        } catch (_: Exception) {
            stop()
            mutable.value = BookPreviewState(recordingKey, error = "Could not play this sample. Try again.")
        }
    }
    private fun publish() {
        val engine = player ?: return
        if (mutable.value.recordingKey == null) return
        mutable.value = mutable.value.copy(playing = engine.isPlaying,
            paused = !engine.playWhenReady && engine.playbackState == Player.STATE_READY,
            loading = engine.playWhenReady && engine.playbackState in setOf(Player.STATE_IDLE, Player.STATE_BUFFERING),
            durationMs = engine.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: 0,
            positionMs = engine.currentPosition.coerceAtLeast(0))
        if (engine.isPlaying && ticker == null) ticker = scope.launch {
            while (isActive) { delay(1_000); publishPosition() }
        }
        if (!engine.isPlaying) { ticker?.cancel(); ticker = null }
    }
    private fun publishPosition() {
        val engine = player ?: return
        if (mutable.value.playing) mutable.value = mutable.value.copy(positionMs = engine.currentPosition.coerceAtLeast(0))
    }
    fun stop(owner: Any, recordingKey: String) {
        if (owners.lastOrNull() === owner && mutable.value.recordingKey == recordingKey) stop()
    }
    fun stop() {
        if (stopping) return
        stopping = true
        try {
            ticker?.cancel(); ticker = null
            val engine = player
            player = null
            engine?.release()
            mutable.value = BookPreviewState()
        } finally { stopping = false }
    }
    fun release() {
        if (released) return
        stop(); released = true; owners.clear(); scope.cancel()
    }
}

/** Preview URLs are explicit source metadata, never acquisition URLs or caller-supplied headers. */
internal fun validPreviewUrl(url: String): Boolean = runCatching {
    val uri = URI(url)
    uri.scheme.equals("https", true) && !uri.host.isNullOrBlank() && uri.userInfo == null &&
        uri.port in setOf(-1, 443) && uri.fragment == null && url.none(Char::isISOControl)
}.getOrDefault(false)
