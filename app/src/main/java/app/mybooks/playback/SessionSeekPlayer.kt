package app.mybooks.playback

import androidx.media3.common.Player
import androidx.media3.common.MediaMetadata
import androidx.media3.common.FlagSet

/** Standard headset transports use live skip intervals; explicit chapter commands stay separate. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal open class SessionSeekPlayer(
    player: Player,
    beforePlay: () -> Unit,
    private val intervals: () -> SeekIntervals,
    private val skipWithHistory: (Long) -> Unit,
    private val metadata: (MediaMetadata) -> MediaMetadata = { it },
) : ResumeBeforePlayPlayer(player, beforePlay) {
    private val listeners = java.util.IdentityHashMap<Player.Listener, Player.Listener>()

    override fun addListener(listener: Player.Listener) {
        val mapped = listeners.getOrPut(listener) {
            // Player.Listener uses Java default methods, which Kotlin interface delegation skips.
            java.lang.reflect.Proxy.newProxyInstance(
                Player.Listener::class.java.classLoader, arrayOf(Player.Listener::class.java)
            ) { proxy, method, args ->
                if (method.name == "equals") {
                    proxy === args?.get(0)
                } else if (method.name == "hashCode") {
                    System.identityHashCode(proxy)
                } else if (method.name == "toString") {
                    "SessionSeekPlayer.Listener@${System.identityHashCode(proxy).toString(16)}"
                } else if (method.name == "onMediaMetadataChanged") {
                    listener.onMediaMetadataChanged(mediaMetadata)
                    null
                } else if (method.name == "onAvailableCommandsChanged") {
                    listener.onAvailableCommandsChanged(seekCommands(args!![0] as Player.Commands))
                    null
                } else {
                    try {
                        method.invoke(listener, *(args ?: emptyArray()))
                    } catch (error: java.lang.reflect.InvocationTargetException) {
                        throw error.targetException
                    }
                }
            } as Player.Listener
        }
        super.addListener(mapped)
    }
    override fun removeListener(listener: Player.Listener) {
        super.removeListener(listeners.remove(listener) ?: listener)
    }

    private var publishedMetadata: MediaMetadata? = null
    override fun getMediaMetadata(): MediaMetadata = metadata(super.getMediaMetadata())

    /** Metadata can change inside one M4B without a playlist transition or extractor metadata event. */
    fun refreshMetadata() {
        val current = mediaMetadata
        if (current == publishedMetadata) return
        publishedMetadata = current
        val events = Player.Events(FlagSet.Builder().add(Player.EVENT_MEDIA_METADATA_CHANGED).build())
        listeners.keys.toList().forEach { listener ->
            listener.onMediaMetadataChanged(current)
            listener.onEvents(this, events)
        }
    }

    // These commands use book-relative skip intervals, including single-file books and queue edges.
    override fun getAvailableCommands(): Player.Commands = seekCommands(super.getAvailableCommands())

    private fun seekCommands(commands: Player.Commands): Player.Commands {
        return commands.buildUpon()
            .remove(Player.COMMAND_SEEK_TO_PREVIOUS)
            .remove(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
            .remove(Player.COMMAND_SEEK_TO_NEXT)
            .remove(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
            .addIf(Player.COMMAND_SEEK_TO_PREVIOUS, commands.contains(Player.COMMAND_SEEK_BACK))
            .addIf(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM, commands.contains(Player.COMMAND_SEEK_BACK))
            .addIf(Player.COMMAND_SEEK_TO_NEXT, commands.contains(Player.COMMAND_SEEK_FORWARD))
            .addIf(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, commands.contains(Player.COMMAND_SEEK_FORWARD))
            .build()
    }
    override fun isCommandAvailable(command: Int): Boolean = availableCommands.contains(command)

    override fun getSeekBackIncrement(): Long = intervals().backSeconds * 1000L
    override fun getSeekForwardIncrement(): Long = intervals().forwardSeconds * 1000L
    override fun seekBack() { skipWithHistory(-seekBackIncrement) }
    override fun seekForward() { skipWithHistory(seekForwardIncrement) }
    override fun seekToNextMediaItem() = seekForward()
    override fun seekToPreviousMediaItem() = seekBack()
    override fun seekToNext() = seekForward()
    override fun seekToPrevious() = seekBack()
}
