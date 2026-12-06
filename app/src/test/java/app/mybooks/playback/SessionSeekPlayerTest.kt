package app.mybooks.playback

import androidx.media3.common.Player
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Test

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class SessionSeekPlayerTest {
    @Test fun `every standard transport uses live asymmetric intervals without raw chapter or play calls`() {
        val rawCalls = mutableListOf<String>()
        val raw = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, method, _ ->
            rawCalls.add(method.name)
            null
        } as Player
        var intervals = SeekIntervals(5, 45)
        val skips = mutableListOf<Long>()
        val session = SessionSeekPlayer(raw, { error("Seeking must not resume playback") }, { intervals }, { skips.add(it) })
        val commands = listOf<Pair<(Player) -> Unit, Boolean>>(
            { p: Player -> p.seekToNext() } to true,
            { p: Player -> p.seekToNextMediaItem() } to true,
            { p: Player -> p.seekForward() } to true,
            { p: Player -> p.seekToPrevious() } to false,
            { p: Player -> p.seekToPreviousMediaItem() } to false,
            { p: Player -> p.seekBack() } to false,
        )
        for ((command, forward) in commands) {
            for (setting in listOf(SeekIntervals(5, 45), SeekIntervals(60, 10))) {
                intervals = setting
                assertEquals(setting.backSeconds * 1000L, session.seekBackIncrement)
                assertEquals(setting.forwardSeconds * 1000L, session.seekForwardIncrement)
                command(session)
                assertEquals(if (forward) setting.forwardSeconds * 1000L else -setting.backSeconds * 1000L, skips.last())
            }
        }
        assertEquals(12, skips.size)
        assertEquals(emptyList<String>(), rawCalls)
    }
}
