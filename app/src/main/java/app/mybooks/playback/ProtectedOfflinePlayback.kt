package app.mybooks.playback

import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.session.SessionCommand

private val PROTECTED_URI_PREFIXES = listOf(
    "audible-offline:",
    "audible-encrypted:",
    "hoopla-offline:",
    "hoopla-offline-drm:",
    "hoopla-stream:",
    "hoopla-drm:",
)

internal fun canCastAudioUri(uri: String, hasDrm: Boolean = false): Boolean =
    !hasDrm && PROTECTED_URI_PREFIXES.none { uri.startsWith(it, ignoreCase = true) }

internal object ProtectedOfflinePlayback {
    const val ORIGINAL_URI = "app.mybooks.protected_offline_uri"
    const val NOTICE = "app.mybooks.playback.notice"
    const val MESSAGE = "message"
    const val BOOK_ID = "book_id"
    const val START_GENERATION = "start_generation"
    const val CAST_ERROR = "This protected offline book can play only on this device."
    const val CAST_STOPPED_ERROR = "This protected offline book can play only on this device. Casting was stopped; tap Play again."
    val notice by lazy { SessionCommand(NOTICE, Bundle.EMPTY) }

    fun originalUri(item: MediaItem): String? = item.mediaMetadata.extras?.getString(ORIGINAL_URI)
        ?: item.localConfiguration?.uri?.toString()
    fun canCast(item: MediaItem): Boolean = canCastAudioUri(originalUri(item).orEmpty(), item.localConfiguration?.drmConfiguration != null)
}
