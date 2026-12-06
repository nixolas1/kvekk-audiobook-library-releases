package app.mybooks.playback

import androidx.media3.common.Player
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Commands use Android SparseBooleanArray, so their actual membership requires an Android runtime. */
@RunWith(AndroidJUnit4::class)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class SessionControllerCommandsTest {
    @Test fun onlyPhoneControllerKeepsFullTimelineAndPlaylistAccess() {
        val phone = mediaControllerCommands(isAppController = true, isNotificationController = false)
        val notification = mediaControllerCommands(isAppController = true, isNotificationController = true)
        val car = mediaControllerCommands(isAppController = false, isNotificationController = false)
        assertTrue(phone.contains(Player.COMMAND_GET_TIMELINE))
        assertTrue(phone.contains(Player.COMMAND_SEEK_TO_MEDIA_ITEM))
        for (external in listOf(notification, car)) {
            assertFalse(external.contains(Player.COMMAND_GET_TIMELINE))
            assertFalse(external.contains(Player.COMMAND_SEEK_TO_MEDIA_ITEM))
            assertTrue(external.contains(Player.COMMAND_GET_CURRENT_MEDIA_ITEM))
            assertTrue(external.contains(Player.COMMAND_GET_METADATA))
            assertTrue(external.contains(Player.COMMAND_PLAY_PAUSE))
        }
    }

}
