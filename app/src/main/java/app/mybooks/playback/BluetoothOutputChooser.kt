package app.mybooks.playback

import android.content.Context
import android.content.Intent
import android.media.MediaRouter2
import android.os.Build
import android.provider.Settings

/** Android owns device selection/reconnection; opening its chooser is never route confirmation.
 * Public output switcher API: https://developer.android.com/reference/android/media/MediaRouter2#showSystemOutputSwitcher()
 */
internal fun openAudioOutputChooser(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < 34) return false
    return dispatchAudioOutputChooser(Build.VERSION.SDK_INT) {
        MediaRouter2.getInstance(context).showSystemOutputSwitcher()
    }
}

/** Keep unavailable/failed chooser dispatch explicit so the UI can offer an honestly named fallback. */
internal fun dispatchAudioOutputChooser(sdk: Int, show: () -> Boolean): Boolean =
    sdk >= 34 && runCatching(show).getOrDefault(false)

internal fun openBluetoothSettings(context: Context): Boolean = runCatching {
    context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    true
}.getOrDefault(false)
