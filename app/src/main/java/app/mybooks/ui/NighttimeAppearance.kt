package app.mybooks.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.mybooks.data.ListeningSettings
import app.mybooks.data.ThemeMode
import app.mybooks.data.effectiveTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import java.time.LocalTime

/** Resolves the active theme, attaching a live clock observer only while nighttime black theme can activate. */
@Composable
internal fun resolvedAppTheme(
    settings: ListeningSettings,
    now: () -> LocalTime = { LocalTime.now() },
    clockMillis: () -> Long = { System.currentTimeMillis() },
): ThemeMode {
    val hour = if (settings.autoSleep && settings.nighttimeBlackTheme) currentLocalHour(now, clockMillis) else 0
    return effectiveTheme(settings, hour)
}

/** Shared theme host for launcher loading/recovery branches and [MyAudiobooks]. */
@Composable
internal fun NighttimeAppTheme(
    settings: ListeningSettings,
    now: () -> LocalTime = { LocalTime.now() },
    clockMillis: () -> Long = { System.currentTimeMillis() },
    content: @Composable () -> Unit,
) {
    AppTheme(resolvedAppTheme(settings, now, clockMillis), content)
}

/** Re-evaluate on minute boundaries, resume, clock edits, and timezone changes. */
@Composable
internal fun currentLocalHour(
    now: () -> LocalTime = { LocalTime.now() },
    clockMillis: () -> Long = { System.currentTimeMillis() },
): Int {
    val currentNow by rememberUpdatedState(now)
    val currentClockMillis by rememberUpdatedState(clockMillis)
    var hour by remember { mutableIntStateOf(currentNow().hour) }
    var clockRevision by remember { mutableIntStateOf(0) }
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(context, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) hour = currentNow().hour
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                hour = currentNow().hour
                clockRevision++
            }
        }
        lifecycle.addObserver(observer)
        ContextCompat.registerReceiver(context, receiver, IntentFilter().apply {
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
        onDispose { lifecycle.removeObserver(observer); context.unregisterReceiver(receiver) }
    }
    LaunchedEffect(lifecycle, clockRevision) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                hour = currentNow().hour
                delay(60_000L - currentClockMillis().mod(60_000L))
            }
        }
    }
    return hour
}
