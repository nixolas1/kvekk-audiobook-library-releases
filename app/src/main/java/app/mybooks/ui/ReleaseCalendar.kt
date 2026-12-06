package app.mybooks.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import java.time.Duration
import java.time.LocalDate
import java.time.ZonedDateTime
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/** Recompute at calendar boundaries, clock/zone changes and every foreground resume. */
@Composable internal fun rememberReleaseCalendar(
    now: () -> ZonedDateTime = { ZonedDateTime.now() },
    onRefresh: () -> Unit,
): LocalDate {
    val currentNow by rememberUpdatedState(now)
    val refresh by rememberUpdatedState(onRefresh)
    var today by remember { mutableStateOf(now().toLocalDate()) }
    var clockRevision by remember { mutableIntStateOf(0) }
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) { clockRevision++ }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_DATE_CHANGED)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        onDispose { context.unregisterReceiver(receiver) }
    }
    LaunchedEffect(lifecycle, clockRevision) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (isActive) {
                val instant = currentNow()
                today = instant.toLocalDate()
                refresh()
                delay(millisUntilReleaseDayBoundary(instant))
            }
        }
    }
    return today
}

internal fun millisUntilReleaseDayBoundary(now: ZonedDateTime): Long =
    Duration.between(now.toInstant(), now.toLocalDate().plusDays(1).atStartOfDay(now.zone).toInstant()).toMillis().coerceAtLeast(1L)
