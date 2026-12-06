package app.mybooks.playback

import android.os.Bundle
import app.mybooks.R
import androidx.media3.session.CommandButton
import androidx.media3.session.SessionCommand

/** Four transport actions, in addition to Android's central play/pause control. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal object SystemMediaControls {
    val previous by lazy { SessionCommand("app.mybooks.media.PREVIOUS_CHAPTER", Bundle.EMPTY) }
    val next by lazy { SessionCommand("app.mybooks.media.NEXT_CHAPTER", Bundle.EMPTY) }
    val rewind by lazy { SessionCommand("app.mybooks.media.REWIND", Bundle.EMPTY) }
    val forward by lazy { SessionCommand("app.mybooks.media.FORWARD", Bundle.EMPTY) }
    val commands by lazy { listOf(previous, next, rewind, forward) }

    fun buttons(intervals: SeekIntervals): List<CommandButton> = listOf(
        button(previous, CommandButton.ICON_PREVIOUS, "Previous chapter", CommandButton.SLOT_BACK),
        button(next, CommandButton.ICON_NEXT, "Next chapter", CommandButton.SLOT_FORWARD),
        seekButton(rewind, intervals.backSeconds, false),
        seekButton(forward, intervals.forwardSeconds, true),
    )

    private fun button(command: SessionCommand, icon: Int, label: String, slot: Int) =
        CommandButton.Builder(icon).setSessionCommand(command).setDisplayName(label).setSlots(slot).build()

    private fun seekButton(command: SessionCommand, seconds: Int, forward: Boolean): CommandButton =
        CommandButton.Builder(CommandButton.ICON_UNDEFINED)
            .setCustomIconResId(seekIcon(seconds, forward))
            .setSessionCommand(command)
            .setDisplayName("${if (forward) "Forward" else "Rewind"} ${seconds}s")
            .setSlots(CommandButton.SLOT_OVERFLOW).build()

    // Supply the exact numbered resource, including intervals without a built-in Media3 glyph.
    internal fun seekIcon(seconds: Int, forward: Boolean): Int = if (forward) when (seconds) {
        5 -> R.drawable.ic_media_forward_5
        10 -> R.drawable.ic_media_forward_10
        15 -> R.drawable.ic_media_forward_15
        20 -> R.drawable.ic_media_forward_20
        45 -> R.drawable.ic_media_forward_45
        60 -> R.drawable.ic_media_forward_60
        else -> R.drawable.ic_media_forward_30
    } else when (seconds) {
        5 -> R.drawable.ic_media_back_5
        10 -> R.drawable.ic_media_back_10
        15 -> R.drawable.ic_media_back_15
        20 -> R.drawable.ic_media_back_20
        45 -> R.drawable.ic_media_back_45
        60 -> R.drawable.ic_media_back_60
        else -> R.drawable.ic_media_back_30
    }
}

/** The service's own notification controller has the app UID, but must not expose scrubbing. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun mediaControllerCommands(isAppController: Boolean, isNotificationController: Boolean): androidx.media3.common.Player.Commands {
    val commands = androidx.media3.common.Player.Commands.Builder().addAllCommands()
    if (!isAppController || isNotificationController) commands
        .remove(androidx.media3.common.Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
        .remove(androidx.media3.common.Player.COMMAND_SEEK_TO_MEDIA_ITEM)
        // MediaSessionImpl gives the notification controller's commands to the legacy platform bridge.
        // GET_TIMELINE publishes a redundant file queue there, even for a single M4B.
        .remove(androidx.media3.common.Player.COMMAND_GET_TIMELINE)
    return commands.build()
}
