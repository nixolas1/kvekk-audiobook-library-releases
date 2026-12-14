package app.mybooks.playback

import androidx.media3.common.MediaItem
import androidx.media3.common.Player

/** Decouples AudioService from the optional Google Cast player implementation. */
internal interface CastPlaybackBridge {
    val remotePlayer: Player?
    fun start(onAvailable: (Player) -> Unit, onUnavailable: () -> Unit)
    fun load(items: List<MediaItem>, startIndex: Int, startPositionMs: Long, playWhenReady: Boolean): Boolean
    fun rememberPosition()
    fun consumePosition(): Pair<Int, Long>?
    fun clearPosition()
    fun onReturnedToLocal()
    fun release()
}
