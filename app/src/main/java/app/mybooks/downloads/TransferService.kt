package app.mybooks.downloads

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Foreground service (type `dataSync`, never `mediaPlayback`) that keeps the process alive while the
 * coordinator has work. It is started only by [DownloadCoordinator] in response to a user action
 * (enqueue, resume, file selection) and is never restarted by the system (START_NOT_STICKY).
 *
 * Target SDK 35+: dataSync services get a limited budget and receive [onTimeout]. The coordinator then
 * pauses every job (partial data is kept) and the service stops within the required few seconds; a user
 * tap on "resume" from the foreground app starts it again.
 */
class TransferService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var watcher: Job? = null
    private var lastStartId = 0
    private val trackedUploads = mutableMapOf<String, TransferJob>()
    private val activeUploadNotices = mutableSetOf<String>()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Audiobook transfers", NotificationManager.IMPORTANCE_LOW))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        val coordinator = (application as app.mybooks.AudiobookApp).transfers
        intent?.getStringExtra("cancel-upload")?.let { coordinator.cancel(it) }
        try {
            ServiceCompat.startForeground(
                this, NOTIFICATION_ID, notification(coordinator.jobs.value),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } catch (_: Exception) {
            coordinator.onServiceStartRefused()
            stopSelf(startId)
            return START_NOT_STICKY
        }
        watcher?.cancel()
        watcher = scope.launch {
            coordinator.jobs.collect { jobs ->
                refreshUploadNotifications(jobs)
                if (jobs.none(::busy)) {
                    delay(IDLE_GRACE_MS) // a job often finishes just before the next one is queued
                    if (coordinator.jobs.value.none(::busy)) {
                        ServiceCompat.stopForeground(this@TransferService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                        stopSelf(lastStartId)
                    }
                } else {
                    getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(jobs))
                    delay(1000)
                }
            }
        }
        return START_NOT_STICKY
    }

    /** Android 15+: the dataSync time budget is exhausted; we must stop quickly. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        (application as app.mybooks.AudiobookApp).transfers.onForegroundTimeout()
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(
            NOTIFICATION_ID + 1,
            NotificationCompat.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_warning)
                .setContentTitle("Downloads paused")
                .setContentText("Android limits background transfers. Open the app and tap resume.")
                .setContentIntent(launchIntent()).setAutoCancel(true).build(),
        )
        stopSelf()
    }

    override fun onDestroy() {
        (application as app.mybooks.AudiobookApp).transfers.releaseIdleTorrents()
        scope.cancel()
        val nm = getSystemService(NotificationManager::class.java)
        activeUploadNotices.forEach { nm.cancel(it, UPLOAD_NOTIFICATION_ID) }
        super.onDestroy()
    }

    private fun busy(j: TransferJob) = j.state == TransferStates.QUEUED || j.state in TransferStates.active

    private fun notification(jobs: List<TransferJob>): Notification {
        val active = jobs.filter(::busy)
        val b = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setOngoing(true).setOnlyAlertOnce(true).setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(launchIntent())
        val one = active.singleOrNull()
        if (one != null) {
            if (one.kind == TransferKind.UPLOAD) b.addAction(cancelUploadAction(one))
            val label = if (one.isStartingTransfer()) "Starting…" else if (one.state == TransferStates.PUBLISHING) "Saving audio to your folder"
                else one.detail ?: one.state.replaceFirstChar { it.uppercase() }
            val text = listOfNotNull(one.pipelineStepLabel(), label, one.progressSummary()).joinToString(" · ")
            b.setContentTitle(one.title).setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text))
            if (one.pipelineStep() != null || one.progressKnown) b.setProgress(100, (one.pipelineProgress * 100).toInt(), false)
            else b.setProgress(0, 0, true)
        } else {
            b.setContentTitle("Transferring audiobooks").setContentText("${active.size} transfers in progress")
                .setProgress(0, 0, active.isNotEmpty())
        }
        return b.build()
    }

    private fun cancelUploadAction(job: TransferJob) = NotificationCompat.Action(
        android.R.drawable.ic_menu_close_clear_cancel, "Cancel", PendingIntent.getService(this, 0,
            Intent(this, TransferService::class.java).setData(android.net.Uri.Builder().scheme("kvekk-upload-cancel").opaquePart(job.id).build())
                .putExtra("cancel-upload", job.id), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))

    /** Aggregate progress must never hide an individual upload's cancellation control. */
    private fun refreshUploadNotifications(jobs: List<TransferJob>) {
        val nm = getSystemService(NotificationManager::class.java)
        val activeCount = jobs.count(::busy)
        val uploads = jobs.filter { it.kind == TransferKind.UPLOAD }
        val repository = (application as app.mybooks.AudiobookApp).audiobookshelf
        uploads.forEach { job ->
            val tag = "upload:${job.id}"
            if (busy(job)) {
                trackedUploads[job.id] = job
                if (activeCount > 1) {
                    activeUploadNotices += tag
                    nm.notify(tag, UPLOAD_NOTIFICATION_ID, NotificationCompat.Builder(this, CHANNEL)
                        .setSmallIcon(android.R.drawable.stat_sys_upload).setContentTitle("Uploading · ${job.title}")
                        .setContentText(listOfNotNull(job.detail, job.progressSummary()).joinToString(" · "))
                        .setContentIntent(launchIntent()).setOngoing(true).setOnlyAlertOnce(true)
                        .setProgress(100, (job.progress * 100).toInt(), !job.progressKnown)
                        .addAction(cancelUploadAction(job)).build())
                } else if (activeUploadNotices.remove(tag)) nm.cancel(tag, UPLOAD_NOTIFICATION_ID)
            } else if (trackedUploads.remove(job.id) != null) {
                activeUploadNotices.remove(tag)
                val state = repository.state.value
                val upload = state.uploadJobs.firstOrNull { "abs-upload:${it.id}" == job.source }
                val receipt = upload?.let { record -> state.uploads.lastOrNull {
                    it.bookId == record.book.id && it.connectionId == record.connectionId &&
                        it.accountId == record.accountId && it.libraryId == record.libraryId
                } }
                val notice = uploadCompletionNotice(job.state, receipt?.status, receipt?.itemId != null, job.error)
                nm.notify(tag, UPLOAD_NOTIFICATION_ID, NotificationCompat.Builder(this, CHANNEL)
                    .setSmallIcon(if (notice.confirmed) android.R.drawable.stat_sys_upload_done else android.R.drawable.stat_sys_warning)
                    .setContentTitle("${notice.title} · ${job.title}").setContentText(notice.message)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(notice.message))
                    .setContentIntent(launchIntent()).setAutoCancel(true).build())
            }
        }
    }

    private fun launchIntent(): PendingIntent? = packageManager.getLaunchIntentForPackage(packageName)?.let {
        PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    companion object {
        private const val CHANNEL = "transfers"
        private const val NOTIFICATION_ID = 4101
        private const val UPLOAD_NOTIFICATION_ID = 4103
        private const val IDLE_GRACE_MS = 2500L

        /** Only call in response to a user action; starting dataSync services from the background is restricted. */
        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, TransferService::class.java))
        }
    }
}
