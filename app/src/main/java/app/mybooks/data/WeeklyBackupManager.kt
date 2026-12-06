package app.mybooks.data

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.util.AtomicFile
import app.mybooks.AudiobookApp
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** The destination is a document, not a folder: every run retains its provider document ID. */
data class WeeklyBackupState(
    val enabled: Boolean = false,
    val documentName: String? = null,
    val lastSuccessAt: Long? = null,
    val lastAttemptAt: Long? = null,
    val lastError: String? = null,
    val running: Boolean = false,
)

class WeeklyBackupManager(private val app: AudiobookApp) {
    private val prefs = app.getSharedPreferences("weekly-backup", Context.MODE_PRIVATE)
    private val mutex = Mutex()
    private val mutableState = MutableStateFlow(snapshot())
    val state = mutableState.asStateFlow()
    private val scheduler get() = app.getSystemService(JobScheduler::class.java)

    private fun snapshot() = WeeklyBackupState(
        enabled = prefs.getBoolean("enabled", false),
        documentName = prefs.getString("name", null),
        lastSuccessAt = prefs.getLong("success", 0).takeIf { it > 0 },
        lastAttemptAt = prefs.getLong("attempt", 0).takeIf { it > 0 },
        lastError = prefs.getString("error", null),
    )

    /** Only call overwriteConfirmed after the user explicitly agrees to replace this file. */
    suspend fun enable(uri: Uri, overwriteConfirmed: Boolean = false) = withContext(Dispatchers.IO) {
        mutex.withLock {
            require(uri.scheme == "content") { "Choose a document from the Android file picker." }
            attempt {
                try {
                    app.contentResolver.takePersistableUriPermission(uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                    check(app.contentResolver.persistedUriPermissions.any {
                        it.uri == uri && it.isReadPermission && it.isWritePermission
                    })
                } catch (_: Exception) {
                    error("This location cannot keep read and write access. Choose a file from another document provider.")
                }
                writeVerified(uri, overwriteConfirmed)
                val now = System.currentTimeMillis()
                check(prefs.edit().putBoolean("enabled", true).putString("uri", uri.toString())
                    .putString("name", documentName(uri)).putLong("success", now)
                    .putLong("attempt", now).remove("error").commit()) { "Cannot save the backup schedule." }
                scheduleNext()
            }
        }
    }

    suspend fun disable() = withContext(Dispatchers.IO) {
        mutex.withLock {
            check(prefs.edit().putBoolean("enabled", false).commit()) { "Cannot turn off weekly backup." }
            scheduler.cancel(JOB_ID)
            mutableState.value = snapshot()
        }
    }

    suspend fun runNow() = runBackup(scheduled = false)

    internal suspend fun runScheduled() = runBackup(scheduled = true)

    private suspend fun runBackup(scheduled: Boolean) = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (!prefs.getBoolean("enabled", false)) return@withLock
            val age = System.currentTimeMillis() - prefs.getLong("success", 0)
            if (scheduled && age in 0L until (WEEK_MS - FLEX_MS)) return@withLock
            attempt {
                val uri = Uri.parse(requireNotNull(prefs.getString("uri", null)))
                writeVerified(uri, overwriteConfirmed = false)
                check(prefs.edit().putLong("success", System.currentTimeMillis()).remove("error").commit())
            }
        }
    }

    private suspend fun attempt(action: suspend () -> Unit) {
        prefs.edit().putLong("attempt", System.currentTimeMillis()).apply()
        mutableState.value = snapshot().copy(running = true)
        try {
            action()
        } catch (failure: Exception) {
            if (failure is CancellationException) throw failure
            prefs.edit().putString("error", failure.message ?: "Backup failed. Check the selected file and try again.").commit()
            throw failure
        } finally {
            mutableState.value = snapshot()
        }
    }

    /** Android retains this periodic job after each run and across reboot, including process death. */
    fun scheduleNext() {
        if (!prefs.getBoolean("enabled", false)) return
        val job = JobInfo.Builder(JOB_ID, ComponentName(app, WeeklyBackupJobService::class.java))
            .setPersisted(true)
            .setPeriodic(WEEK_MS, FLEX_MS)
            .setBackoffCriteria(30 * 60 * 1000L, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
            .build()
        check(scheduler.schedule(job) == JobScheduler.RESULT_SUCCESS) { "Android could not schedule weekly backup. Try again." }
    }

    /** Called on app startup; persisted jobs themselves survive reboot without an app launch. */
    fun ensureScheduled() {
        if (prefs.getBoolean("enabled", false) && scheduler.getPendingJob(JOB_ID) == null) {
            runCatching { scheduleNext() }.onFailure {
                prefs.edit().putString("error", "Android could not schedule weekly backup. Try again.").apply()
                mutableState.value = snapshot()
            }
        }
    }

    private suspend fun writeVerified(uri: Uri, overwriteConfirmed: Boolean) {
        // Generate, validate and durably stage the entire new snapshot before touching the provider.
        val fresh = BackupCodec.encode(BackupRepository(app).create()).toByteArray(Charsets.UTF_8)
        require(fresh.size <= BackupCodec.MAX_BYTES) { "This backup is larger than 32 MB." }
        BackupCodec.decode(fresh.toString(Charsets.UTF_8))
        val key = MessageDigest.getInstance("SHA-256").digest(uri.toString().toByteArray())
            .joinToString("") { "%02x".format(it) }
        val directory = File(app.noBackupFilesDir, "weekly-backup").also { check(it.mkdirs() || it.isDirectory) }
        val staged = AtomicFile(File(directory, "$key.staged"))
        save(staged, fresh)
        val good = AtomicFile(File(directory, "$key.previous"))
        val pendingKey = "pending-$key"
        // A process death during a previous provider write leaves a durable recovery copy.
        if (prefs.getBoolean(pendingKey, false)) {
            check(good.baseFile.exists()) { "The last write was interrupted. Choose the backup file again." }
            val recovery = good.readFully()
            writeDocument(uri, recovery)
            check(readDocument(uri).contentEquals(recovery)) { "Cannot recover the interrupted backup. Choose another file." }
            check(prefs.edit().remove(pendingKey).commit())
        }
        val previous = readDocument(uri)
        if (previous.isNotEmpty() && !overwriteConfirmed) {
            try { BackupCodec.decode(previous.toString(Charsets.UTF_8)) } catch (_: Exception) {
                error("This file has changed or is not a Kvekk backup. Choose it again to confirm replacement.")
            }
        }
        save(good, previous)
        check(prefs.edit().putBoolean(pendingKey, true).commit())
        try {
            val bytes = staged.readFully()
            writeDocument(uri, bytes)
            check(readDocument(uri).contentEquals(bytes)) { "The backup file could not be verified." }
            check(prefs.edit().remove(pendingKey).commit())
            staged.delete()
            good.delete()
        } catch (failure: Exception) {
            val restored = runCatching {
                writeDocument(uri, previous)
                check(readDocument(uri).contentEquals(previous))
                check(prefs.edit().remove(pendingKey).commit())
            }.isSuccess
            if (!restored) error("Backup failed and this provider could not restore the previous file. A recovery copy is kept on this device. Reconnect the file and try again.")
            throw failure
        }
    }

    private fun save(target: AtomicFile, bytes: ByteArray) {
        val output = target.startWrite()
        try { output.write(bytes); target.finishWrite(output) } catch (failure: Exception) {
            target.failWrite(output)
            throw failure
        }
    }

    private fun writeDocument(uri: Uri, bytes: ByteArray) {
        app.contentResolver.openOutputStream(uri, "wt")?.use { it.write(bytes); it.flush() }
            ?: error("Cannot write the backup file. Choose it again.")
    }

    private fun readDocument(uri: Uri): ByteArray = app.contentResolver.openInputStream(uri)?.use { input ->
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            require(output.size() + count <= BackupCodec.MAX_BYTES) { "The selected file is larger than 32 MB. Choose a different file." }
            output.write(buffer, 0, count)
        }
        output.toByteArray()
    } ?: error("Cannot read the backup file. Choose it again.")

    private fun documentName(uri: Uri): String = runCatching {
        app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    }.getOrNull() ?: "Kvekk backup"

    companion object {
        const val JOB_ID = 0x4b56424b
        const val WEEK_MS = 7 * 24 * 60 * 60 * 1000L
        const val FLEX_MS = 6 * 60 * 60 * 1000L
    }
}

class WeeklyBackupJobService : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var running: kotlinx.coroutines.Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        running = scope.launch {
            val result = runCatching { (application as AudiobookApp).weeklyBackup.runScheduled() }
            if (result.exceptionOrNull() is CancellationException) return@launch
            jobFinished(params, result.isFailure)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        running?.cancel()
        return (application as AudiobookApp).weeklyBackup.state.value.enabled
    }

    override fun onDestroy() { scope.cancel(); super.onDestroy() }
}
