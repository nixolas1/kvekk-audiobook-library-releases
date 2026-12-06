package app.mybooks.playback

import androidx.media3.common.Player
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Player.Commands uses platform SparseBooleanArray, which is a no-op in local JVM tests. */
@RunWith(AndroidJUnit4::class)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class MediaControllerCommandsAndroidTest {
    @Test fun externalAndSameUidNotificationControllersCannotScrub() {
        listOf(false to false, true to true, false to true).forEach { (app, notification) ->
            val commands = mediaControllerCommands(app, notification)
            assertFalse(commands.contains(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM))
            assertFalse(commands.contains(Player.COMMAND_SEEK_TO_MEDIA_ITEM))
            assertTrue(commands.contains(Player.COMMAND_PLAY_PAUSE))
            assertTrue(commands.contains(Player.COMMAND_SEEK_BACK))
            assertTrue(commands.contains(Player.COMMAND_SEEK_FORWARD))
            assertTrue(commands.contains(Player.COMMAND_GET_CURRENT_MEDIA_ITEM))
        }
    }

    @Test fun appControllerRetainsExplicitSeeking() {
        val commands = mediaControllerCommands(true, false)
        assertTrue(commands.contains(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM))
        assertTrue(commands.contains(Player.COMMAND_SEEK_TO_MEDIA_ITEM))
    }

}
