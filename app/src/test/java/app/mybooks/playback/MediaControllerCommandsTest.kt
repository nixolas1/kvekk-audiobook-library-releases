package app.mybooks.playback

import androidx.media3.common.Player
import org.junit.Assert.*
import org.junit.Test

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class MediaControllerCommandsTest {
    @Test fun `every configured interval has its own numbered icon in either direction`() {
        assertEquals(SeekPreference.OPTIONS.size, SeekPreference.OPTIONS.map { SystemMediaControls.seekIcon(it, false) }.distinct().size)
        assertEquals(SeekPreference.OPTIONS.size, SeekPreference.OPTIONS.map { SystemMediaControls.seekIcon(it, true) }.distinct().size)
        SeekPreference.OPTIONS.forEach { assertNotEquals(SystemMediaControls.seekIcon(it, false), SystemMediaControls.seekIcon(it, true)) }
    }
}
