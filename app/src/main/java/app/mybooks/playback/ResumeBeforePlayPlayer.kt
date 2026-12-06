package app.mybooks.playback

import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player

/** Every explicit resume submits its seek before enabling the underlying audio renderer. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal open class ResumeBeforePlayPlayer(player: Player, private val beforePlay: () -> Unit) : ForwardingPlayer(player) {
    override fun play() {
        beforePlay()
        super.play()
    }

    override fun setPlayWhenReady(playWhenReady: Boolean) {
        if (playWhenReady) beforePlay()
        super.setPlayWhenReady(playWhenReady)
    }
}
