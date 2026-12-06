package app.mybooks.playback

import androidx.media3.common.Player
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Test

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class ResumeBeforePlayPlayerTest {
    @Test fun `play and play-when-ready both seek before audio can start`() {
        val calls = mutableListOf<String>()
        val raw = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, method, args ->
            when (method.name) {
                "play" -> calls.add("play")
                "setPlayWhenReady" -> calls.add("ready:${args!![0]}")
                "seekTo" -> calls.add("seek:${args!![0]}")
            }
            null
        } as Player
        val guarded = ResumeBeforePlayPlayer(raw) { raw.seekTo(30_000L) }
        guarded.play()
        assertEquals(listOf("seek:30000", "play"), calls)
        calls.clear()
        guarded.playWhenReady = true
        assertEquals(listOf("seek:30000", "ready:true"), calls)
        calls.clear()
        guarded.playWhenReady = false
        assertEquals(listOf("ready:false"), calls)
    }
}
