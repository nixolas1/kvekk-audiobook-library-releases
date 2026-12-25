package app.mybooks.releases

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import app.mybooks.MainActivity
import app.mybooks.data.*
import java.time.LocalDate
import java.time.ZoneId

/** One inexact daytime alarm, reconciled after boot, clock changes and app entry. */
class ReleaseAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val repository = ReleaseRepository(context)
        if (intent.action == ACTION_DELIVER) {
            val now = java.time.ZonedDateTime.now()
            val entries = if (now.hour >= DELIVERY_HOUR) releaseNotificationEntries(repository.state.value, now.toLocalDate()) else emptyList()
            if (entries.isNotEmpty() && notificationsAllowed(context)) {
                val manager = context.getSystemService(NotificationManager::class.java)
                manager.createNotificationChannel(NotificationChannel(CHANNEL, "Release reminders", NotificationManager.IMPORTANCE_DEFAULT))
                val open = Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                    putExtra(EXTRA_RELEASE_AGENDA, true)
                    if (entries.size == 1) putExtra(EXTRA_RELEASE_KEY, entries.single().key)
                }
                val tap = PendingIntent.getActivity(context, 7091, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                val title = if (entries.size == 1) "Expected today: ${entries.single().book.title}" else "${entries.size} audiobook dates today"
                val notification = NotificationCompat.Builder(context, CHANNEL)
                    .setSmallIcon(android.R.drawable.ic_popup_reminder).setContentTitle(title)
                    .setContentText("Scheduled release dates. Check the source for availability.")
                    .setContentIntent(tap).setAutoCancel(true).build()
                try {
                    NotificationManagerCompat.from(context).notify(7091, notification)
                    // Acknowledge every same-work edition, including those coalesced out of display.
                    val keys = entries.map { it.workKey }.toSet()
                    repository.acknowledgeDelivery(repository.state.value.entries.filter { it.workKey in keys && it.day == now.toLocalDate() }.flatMap { listOf(releaseEventKey(it), releaseWorkEventKey(it)) }.toSet())
                } catch (_: SecurityException) { /* Permission may change between check and notify. */ }
            }
        }
        repository.reconcile()
    }

    companion object {
        const val DELIVERY_HOUR = 10
        const val EXTRA_RELEASE_AGENDA = "release-agenda"
        const val EXTRA_RELEASE_KEY = "release-recording-key"
        private const val CHANNEL = "release-reminders"
        private const val ACTION_DELIVER = "app.mybooks.RELEASE_DAY"
        fun notificationsAllowed(context: Context, channelId: String = CHANNEL): Boolean =
            (Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) &&
                NotificationManagerCompat.from(context).areNotificationsEnabled() &&
                (context.getSystemService(NotificationManager::class.java).getNotificationChannel(channelId)?.importance != NotificationManager.IMPORTANCE_NONE)

        fun schedule(context: Context, state: ReleaseState): Boolean {
            val manager = context.getSystemService(AlarmManager::class.java)
            val pending = PendingIntent.getBroadcast(context, 7090, Intent(context, ReleaseAlarmReceiver::class.java).setAction(ACTION_DELIVER), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val now = java.time.ZonedDateTime.now()
            val next = nextReleaseReminder(state, now.toLocalDate())
            if (next == null || !notificationsAllowed(context)) { manager.cancel(pending); return false }
            val start = next.atTime(DELIVERY_HOUR, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
            // Android may defer this window. No exact alarm or midnight promise.
            return try {
                manager.setWindow(AlarmManager.RTC_WAKEUP, maxOf(start, System.currentTimeMillis() + 60_000), 60 * 60_000L, pending)
                true
            } catch (_: SecurityException) { false }
        }
    }
}

fun nextReleaseReminder(state: ReleaseState, today: LocalDate): LocalDate? = state.entries.asSequence()
    .filter { it.key !in state.hidden && (it.key in state.reminders || entryMatchesSubscribedFollow(state, it)) }
    .filter { releaseEventKey(it) !in state.delivered && releaseWorkEventKey(it) !in state.delivered }
    .mapNotNull { it.day }.filter { !it.isBefore(today) }
    .minOrNull()
