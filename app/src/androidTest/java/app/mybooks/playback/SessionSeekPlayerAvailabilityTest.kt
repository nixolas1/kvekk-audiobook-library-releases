package app.mybooks.playback

import androidx.media3.common.Player
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Test

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class SessionSeekPlayerAvailabilityTest {
    @Test fun availabilityEventsAreMappedAndListenerRemovalUsesTheSameDelegate() {
        var registered: Player.Listener? = null
        var removed: Player.Listener? = null
        val raw = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, method, args ->
            when (method.name) {
                "addListener" -> registered = args!![0] as Player.Listener
                "removeListener" -> removed = args!![0] as Player.Listener
                else -> error("Unexpected underlying call: ${method.name}")
            }
            null
        } as Player
        val session = SessionSeekPlayer(raw, {}, { SeekIntervals() }, {})
        var advertised = Player.Commands.EMPTY
        var state = -1
        val listener = object : Player.Listener {
            override fun onAvailableCommandsChanged(availableCommands: Player.Commands) { advertised = availableCommands }
            override fun onPlaybackStateChanged(playbackState: Int) { state = playbackState }
        }
        session.addListener(listener)
        val firstRegistration = registered
        session.addListener(listener)
        assertEquals(firstRegistration, registered)
        registered!!.onAvailableCommandsChanged(Player.Commands.Builder().add(Player.COMMAND_SEEK_FORWARD).build())
        assertEquals(true, advertised.contains(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM))
        assertEquals(false, advertised.contains(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM))
        registered!!.onAvailableCommandsChanged(Player.Commands.EMPTY)
        assertEquals(false, advertised.contains(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM))
        registered!!.onPlaybackStateChanged(Player.STATE_READY)
        assertEquals(Player.STATE_READY, state)
        session.removeListener(listener)
        assertEquals(registered, removed)
    }

    @Test fun nextAndPreviousAvailabilityFollowsTimedSeekSupportAtQueueEdges() {
        var rawCommands = Player.Commands.EMPTY
        val raw = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, method, _ ->
            when (method.name) {
                "getAvailableCommands" -> rawCommands
                else -> error("Unexpected underlying call: ${method.name}")
            }
        } as Player
        val session = SessionSeekPlayer(raw, {}, { SeekIntervals() }, {})
        val previous = listOf(Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
        val next = listOf(Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
        for (back in listOf(false, true)) for (forward in listOf(false, true)) for (rawChapterCommands in listOf(false, true)) {
            rawCommands = Player.Commands.Builder()
                .add(Player.COMMAND_PLAY_PAUSE)
                .addIf(Player.COMMAND_SEEK_TO_PREVIOUS, rawChapterCommands)
                .addIf(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM, rawChapterCommands)
                .addIf(Player.COMMAND_SEEK_TO_NEXT, rawChapterCommands)
                .addIf(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, rawChapterCommands)
                .addIf(Player.COMMAND_SEEK_BACK, back)
                .addIf(Player.COMMAND_SEEK_FORWARD, forward)
                .build()
            for (command in previous + next) {
                val expected = if (command in previous) back else forward
                assertEquals(expected, session.availableCommands.contains(command))
                assertEquals(expected, session.isCommandAvailable(command))
            }
            assertEquals(true, session.isCommandAvailable(Player.COMMAND_PLAY_PAUSE))
        }
    }

}
