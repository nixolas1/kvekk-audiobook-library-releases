package app.mybooks.playback

import android.content.Context
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** No-op Cast support for the FLOSS F-Droid distribution without Google Play Services. */
class CastSupport(@Suppress("UNUSED_PARAMETER") private val context: Context) {
    private val mutableVolume = MutableStateFlow<CastVolume?>(null)
    val volume: StateFlow<CastVolume?> = mutableVolume.asStateFlow()

    private val mutable = MutableStateFlow(CastUiState())
    val state: StateFlow<CastUiState> = mutable.asStateFlow()

    fun setVolume(@Suppress("UNUSED_PARAMETER") level: Int) = Unit

    fun startDiscovery(@Suppress("UNUSED_PARAMETER") active: Boolean = false): () -> Unit = {}

    fun connect(@Suppress("UNUSED_PARAMETER") id: String) = Unit

    fun disconnect() = Unit

    internal fun createPlaybackBridge(@Suppress("UNUSED_PARAMETER") context: Context): CastPlaybackBridge =
        NoOpCastPlaybackBridge
}

private object NoOpCastPlaybackBridge : CastPlaybackBridge {
    override val remotePlayer: Player? = null
    override fun start(onAvailable: (Player) -> Unit, onUnavailable: () -> Unit) = Unit
    override fun load(items: List<MediaItem>, startIndex: Int, startPositionMs: Long, playWhenReady: Boolean): Boolean = false
    override fun rememberPosition() = Unit
    override fun consumePosition(): Pair<Int, Long>? = null
    override fun clearPosition() = Unit
    override fun onReturnedToLocal() = Unit
    override fun release() = Unit
}
