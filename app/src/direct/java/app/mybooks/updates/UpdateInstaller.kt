package app.mybooks.updates

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import androidx.core.content.pm.PackageInfoCompat
import android.net.Uri
import android.os.Build
import android.provider.Settings
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.OkHttpClient
import okhttp3.Request
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

internal data class InstallState(val busy: Boolean = false, val progress: Float? = null, val message: String = "", val permission: Boolean = false, val confirmation: Boolean = false)

/** Process-owned so leaving Profile does not interrupt a user-requested update. */
internal object UpdateInstaller {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutable = MutableStateFlow(InstallState())
    val state = mutable.asStateFlow()
    private var job: Job? = null
    private var pending: UpdateManifest? = null
    private var pendingFixture: (() -> java.io.InputStream)? = null
    @Volatile private var activeSession: Int? = null
    private var initialized = false
    @Volatile private var generation = 0
    private var confirmationIntent: Intent? = null
    private var automaticPrompt: FocusedUpdatePrompt? = null
    private class VerificationFailure : Exception()
    private class InstallFailure : Exception()
    private val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .connectTimeout(20, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()

    fun initialize(context: Context) {
        if (initialized) return
        initialized = true
        context.cacheDir.listFiles()?.filter { it.name.startsWith("update-verify-") }?.forEach { it.delete() }
        // Sessions from a killed download are private staging files, never reusable downloads.
        val abandoned = context.packageManager.packageInstaller.mySessions
        abandoned.forEach {
            runCatching { context.packageManager.packageInstaller.abandonSession(it.sessionId) }
        }
        if (abandoned.isNotEmpty()) mutable.value = InstallState(message = "Previous update interrupted. You can try again.")
    }

    fun cancel(context: Context) {
        generation++
        confirmationIntent = null
        automaticPrompt = null
        pending = null
        pendingFixture = null
        job?.cancel()
        activeSession?.let { runCatching { context.packageManager.packageInstaller.abandonSession(it) } }
        activeSession = null
        mutable.value = InstallState(message = "Update cancelled")
    }

    fun resume(context: Context) {
        if (pending != null && context.packageManager.canRequestPackageInstalls()) {
            val release = pending!!
            val fixture = pendingFixture
            pending = null
            pendingFixture = null
            startDownload(context, release, fixture)
        }
    }

    fun start(context: Context, release: UpdateManifest, prompt: FocusedUpdatePrompt? = null) {
        if (mutable.value.busy) return
        automaticPrompt = prompt
        startDownload(context, release, null)
    }

    /** Instrumentation-only byte source; production calls always use the pinned HTTPS transport. */
    internal fun startFixture(context: Context, release: UpdateManifest, file: java.io.File, prompt: FocusedUpdatePrompt? = null) {
        check(app.mybooks.BuildConfig.DEBUG && context.packageName.endsWith("qa"))
        if (mutable.value.busy) return
        automaticPrompt = prompt
        startDownload(context, release) { file.inputStream() }
    }

    private fun startDownload(context: Context, release: UpdateManifest, fixture: (() -> java.io.InputStream)?) {
        initialize(context)
        if (mutable.value.busy) return
        val app = context.applicationContext
        if (!app.packageManager.canRequestPackageInstalls()) {
            pending = release
            pendingFixture = fixture
            mutable.value = InstallState(message = "Allow Kvekk to install updates, then return here.", permission = true)
            runCatching { context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                .onFailure { mutable.value = InstallState(message = "Open Android settings and allow Kvekk to install updates.") }
            return
        }
        if (release.packageName != app.packageName || release.versionCode <= PackageInfoCompat.getLongVersionCode(app.packageManager.getPackageInfo(app.packageName, 0))) {
            mutable.value = InstallState(message = "This update is not newer than the installed app.")
            return
        }
        val artifact = release.artifact(Build.SUPPORTED_ABIS.toList())
        if (artifact == null) {
            mutable.value = InstallState(message = "This release needs a browser download. Open release notes to get it.")
            return
        }
        val token = ++generation
        val previous = job
        mutable.value = InstallState(busy = true, message = "Downloading update…")
        job = scope.launch {
            previous?.join()
            var sessionId: Int? = null
            try {
                withContext(Dispatchers.IO) {
                    val installer = app.packageManager.packageInstaller
                    val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                        setAppPackageName(app.packageName)
                        setSize(artifact.size)
                        if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
                    }
                    val id = installer.createSession(params)
                    sessionId = id
                    activeSession = id
                    installer.openSession(id).use { session ->
                        var url = artifact.url
                        var completed = false
                        if (fixture != null) {
                            fixture().use { stage(it, session, artifact, token) }
                            completed = true
                        }
                        repeat(6) {
                            if (completed) return@repeat
                            ensureActive()
                            val call = client.newCall(Request.Builder().url(url).build())
                            val cancellation = CoroutineScope(currentCoroutineContext()).launch(Dispatchers.IO) {
                                try { awaitCancellation() } finally { call.cancel() }
                            }
                            try { call.execute().use { response ->
                                if (response.code in listOf(301, 302, 303, 307, 308)) {
                                    val next = response.header("Location")?.let { response.request.url.resolve(it) }
                                        ?: error("Missing download redirect")
                                    require(UpdatePolicy.allowsApkRedirect(next.toString(), artifact))
                                    url = next.toString()
                                } else {
                                    check(response.isSuccessful)
                                    val body = response.body ?: error("Empty download")
                                    if (body.contentLength() >= 0) require(body.contentLength() == artifact.size)
                                    body.byteStream().use { stage(it, session, artifact, token) }
                                    completed = true
                                }
                            } } finally { cancellation.cancel() }
                        }
                        check(completed)
                        // SessionParams package name is advisory; inspect the staged APK before commit.
                        val verificationFile = java.io.File.createTempFile("update-verify-", ".apk", app.cacheDir)
                        try {
                            session.openRead("update.apk").use { input -> verificationFile.outputStream().use { output ->
                                val buffer = ByteArray(65536)
                                while (true) {
                                    ensureActive()
                                    val n = input.read(buffer)
                                    if (n < 0) break
                                    output.write(buffer, 0, n)
                                }
                            } }
                            val info = app.packageManager.getPackageArchiveInfo(verificationFile.path, 0) ?: throw VerificationFailure()
                            if (info.packageName != app.packageName || PackageInfoCompat.getLongVersionCode(info) != release.versionCode.toLong())
                                throw VerificationFailure()
                        } finally { verificationFile.delete() }
                        ensureActive()
                        val intent = Intent(app, UpdateInstallReceiver::class.java).putExtra("session", id)
                        val sender = PendingIntent.getBroadcast(app, id, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
                        if (token == generation) mutable.value = InstallState(busy = true, message = "Waiting for Android installer…")
                        try { session.commit(sender.intentSender) } catch (_: Exception) { throw InstallFailure() }
                    }
                }
            } catch (cancelled: CancellationException) {
                sessionId?.let { runCatching { app.packageManager.packageInstaller.abandonSession(it) } }
                throw cancelled
            } catch (error: Exception) {
                sessionId?.let { runCatching { app.packageManager.packageInstaller.abandonSession(it) } }
                if (token == generation) {
                    activeSession = null
                    mutable.value = InstallState(message = when (error) {
                        is VerificationFailure, is IllegalArgumentException -> "Update verification failed. Try downloading again."
                        is java.io.IOException -> "Update download interrupted. Check your connection and try again."
                        is InstallFailure -> "Android installer could not start. Try again."
                        else -> "Update download failed. Try again."
                    })
                }
            }
        }
    }

    private suspend fun stage(input: java.io.InputStream, session: PackageInstaller.Session, artifact: UpdateArtifact, token: Int) {
        val digest = MessageDigest.getInstance("SHA-256")
        var count = 0L
        session.openWrite("update.apk", 0, artifact.size).use { output ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                currentCoroutineContext().ensureActive()
                val n = input.read(buffer)
                if (n < 0) break
                count += n
                require(count <= artifact.size && count <= UpdatePolicy.MAX_APK_BYTES)
                digest.update(buffer, 0, n)
                output.write(buffer, 0, n)
                if (token == generation) mutable.value = InstallState(true, count.toFloat() / artifact.size, "Downloading update…")
            }
            session.fsync(output)
        }
        if (count != artifact.size || digest.digest().joinToString("") { "%02x".format(it) } != artifact.sha256) throw VerificationFailure()
    }

    fun continueInstallation(context: Context) {
        val intent = confirmationIntent ?: return
        runCatching { context.startActivity(Intent(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { mutable.value = mutable.value.copy(message = "Android installer could not open. Continue to try again.") }
    }

    fun result(context: Context, intent: Intent) {
        if (intent.getIntExtra("session", -1) != activeSession) return
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            @Suppress("DEPRECATION")
            val confirmation = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
            // Android can redeliver a pending-action result. Only its first delivery may launch.
            if (confirmationIntent != null) return
            confirmationIntent = confirmation
            if (confirmation != null) {
                mutable.value = InstallState(busy = true,
                    message = "Download verified. Continue to Android to approve installation.", confirmation = true)
                val prompt = automaticPrompt
                automaticPrompt = null
                prompt?.whenReady { continueInstallation(context) }
            } else cancel(context)
            return
        }
        confirmationIntent = null
        automaticPrompt = null
        activeSession = null
        mutable.value = InstallState(message = when (status) {
            PackageInstaller.STATUS_SUCCESS -> "Update installed"
            PackageInstaller.STATUS_FAILURE_ABORTED -> "Installation cancelled. You can try again."
            else -> "Android could not install the update. Your library is unchanged. Try again."
        })
    }
}

class UpdateInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = UpdateInstaller.result(context, intent)
}
