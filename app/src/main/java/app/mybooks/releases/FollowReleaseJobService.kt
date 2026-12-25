package app.mybooks.releases

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import app.mybooks.AudiobookApp
import app.mybooks.MainActivity
import app.mybooks.data.LanguagePreferences
import app.mybooks.data.ReleaseRepository
import app.mybooks.data.followAlertEntries
import app.mybooks.sources.discoveryFollows
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeout
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.concurrent.atomic.AtomicBoolean

enum class FollowJobReconcileAction { CANCEL, KEEP_EXISTING, SCHEDULE }

fun shouldScheduleFollowJob(state: app.mybooks.data.ReleaseState): Boolean = state.subscribedFollows.isNotEmpty()
fun shouldRunFollowJob(state: app.mybooks.data.ReleaseState, notificationsAllowed: Boolean): Boolean =
    notificationsAllowed && shouldScheduleFollowJob(state)

fun followJobReconcileAction(state: app.mybooks.data.ReleaseState, hasPendingJob: Boolean): FollowJobReconcileAction = when {
    !shouldScheduleFollowJob(state) -> FollowJobReconcileAction.CANCEL
    hasPendingJob -> FollowJobReconcileAction.KEEP_EXISTING
    else -> FollowJobReconcileAction.SCHEDULE
}

internal fun followAlertNotificationText(entries: List<app.mybooks.sources.ReleaseEntry>): Pair<String, String> {
    if (entries.size == 1) {
        val entry = entries.single()
        val author = entry.book.author.takeIf { it.isNotBlank() && !it.equals("Unknown author", ignoreCase = true) }
        val date = entry.day?.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)) ?: entry.date
        val body = listOfNotNull(author, date?.takeIf { it.isNotBlank() }).joinToString(" · ")
            .ifBlank { "A followed author or series has a new audiobook date." }
        return "New release: ${entry.book.title}" to body
    }
    val preview = entries.take(2).joinToString(", ") { it.book.title }
    val remaining = entries.size - 2
    val body = if (remaining > 0) "$preview and $remaining more" else preview
    return "${entries.size} new releases from your follows" to body
}

/** Periodically refreshes followed catalogs and posts local alerts; Android owns execution timing. */
class FollowReleaseJobService : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var running: Job? = null
    private var stoppedBySystem = AtomicBoolean(false)

    override fun onStartJob(params: JobParameters): Boolean {
        val app = application as AudiobookApp
        val repository = ReleaseRepository(app)
        if (!shouldRunFollowJob(repository.state.value, ReleaseAlarmReceiver.notificationsAllowed(app, CHANNEL))) {
            jobFinished(params, false)
            return false
        }
        val stopped = AtomicBoolean(false)
        stoppedBySystem = stopped
        running?.cancel()
        running = scope.launch {
            var reschedule = false
            try {
                withTimeout(MAX_RUN_MS) {
                    val follows = app.library.dao.allFollows()
                    val targets = discoveryFollows(follows).filter { it.key in repository.state.value.subscribedFollows }
                    val semaphore = Semaphore(MAX_CONCURRENT)
                    val results = targets.map { target -> async {
                        semaphore.withPermit {
                            target to runCatching { app.discovery.load(target, force = true) }
                                .onFailure { if (it is CancellationException) throw it }
                                .getOrNull()
                        }
                    } }.awaitAll()
                    val cleanResults = results.mapNotNull { (target, result) ->
                        if (result != null && result.warning == null) target to result else null
                    }
                    val refreshedTargets = cleanResults.map { (target, _) -> target }
                    val freshBooks = cleanResults.flatMap { (_, result) -> result.books }
                    if (targets.isNotEmpty() && refreshedTargets.isEmpty()) {
                        reschedule = true
                    }
                    val region = app.sources.audible.signedInMarket()?.id ?: "us"
                    val enabledSources = app.sources.sources.value
                        .filter { app.sources.discoveryEnabled(it.id) }
                        .map { it.id }
                        .toSet()
                    if (refreshedTargets.isNotEmpty()) {
                        val saved = app.library.dao.allBooks()
                        repository.observeSubscribedRefresh(refreshedTargets, freshBooks, saved, follows, region)
                    }
                    repository.reconcileScope(enabledSources, region, follows)
                    val languageFilter = LanguagePreferences.get(app).filter.value
                    val entries = followAlertEntries(repository.state.value, follows, LocalDate.now(), languageFilter)
                    if (entries.isNotEmpty() && ReleaseAlarmReceiver.notificationsAllowed(app, CHANNEL)) {
                        val manager = app.getSystemService(NotificationManager::class.java)
                        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Followed author & series alerts", NotificationManager.IMPORTANCE_DEFAULT))
                        val open = Intent(app, MainActivity::class.java).apply {
                            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                            putExtra(ReleaseAlarmReceiver.EXTRA_RELEASE_AGENDA, true)
                            if (entries.size == 1) putExtra(ReleaseAlarmReceiver.EXTRA_RELEASE_KEY, entries.single().key)
                        }
                        val tap = android.app.PendingIntent.getActivity(app, NOTIFICATION_ID, open,
                            android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE)
                        val (title, body) = followAlertNotificationText(entries)
                        val notification = NotificationCompat.Builder(app, CHANNEL)
                            .setSmallIcon(android.R.drawable.ic_popup_reminder)
                            .setContentTitle(title)
                            .setContentText(body)
                            .setContentIntent(tap).setAutoCancel(true).build()
                        try {
                            NotificationManagerCompat.from(app).notify(NOTIFICATION_ID, notification)
                            repository.acknowledgeFollowDelivery(entries)
                        } catch (_: SecurityException) { /* Permission can change after the gate. */ }
                    }
                }
            } catch (_: TimeoutCancellationException) {
                reschedule = true
            } catch (_: CancellationException) {
                if (!stopped.get()) reschedule = true
            } catch (_: Exception) {
                reschedule = true
            } finally {
                if (!stopped.get()) jobFinished(params, reschedule)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        stoppedBySystem.set(true)
        running?.cancel()
        return true
    }

    override fun onDestroy() {
        stoppedBySystem.set(true)
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val JOB_ID = 0x4b564652
        const val INTERVAL_MS = 12 * 60 * 60 * 1000L
        const val CHANNEL = "follow-release-alerts"
        private const val NOTIFICATION_ID = 7092
        private const val MAX_CONCURRENT = 2
        private const val MAX_RUN_MS = 90_000L

        fun reconcile(context: Context, state: app.mybooks.data.ReleaseState): Boolean {
            val scheduler = context.getSystemService(JobScheduler::class.java)
            return when (followJobReconcileAction(state, scheduler.getPendingJob(JOB_ID) != null)) {
                FollowJobReconcileAction.CANCEL -> {
                    scheduler.cancel(JOB_ID)
                    false
                }
                FollowJobReconcileAction.KEEP_EXISTING -> true
                FollowJobReconcileAction.SCHEDULE -> {
                    val job = JobInfo.Builder(JOB_ID, ComponentName(context, FollowReleaseJobService::class.java))
                        .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                        .setPersisted(true)
                        .setPeriodic(INTERVAL_MS)
                        .build()
                    scheduler.schedule(job) == JobScheduler.RESULT_SUCCESS
                }
            }
        }
    }
}
