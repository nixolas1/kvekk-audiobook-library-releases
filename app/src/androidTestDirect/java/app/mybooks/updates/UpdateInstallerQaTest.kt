package app.mybooks.updates

import android.content.Intent
import androidx.core.content.pm.PackageInfoCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.MainActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.Assume.assumeTrue
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest

/** Only explicit invocation: requires a newer same-ID/signer QA APK staged in target external files. */
@RunWith(AndroidJUnit4::class)
class UpdateInstallerQaTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext

    private fun fixture(allowPermissionPrompt: Boolean = false): Pair<UpdateManifest, File> {
        val explicitPath = InstrumentationRegistry.getArguments().getString("updateApk")
        assumeTrue("Explicit updateApk fixture argument required", !explicitPath.isNullOrBlank())
        assumeTrue("Isolated DEBUG QA package required", app.mybooks.BuildConfig.DEBUG && context.packageName.endsWith("qa"))
        val path = requireNotNull(explicitPath)
        check(allowPermissionPrompt || context.packageManager.canRequestPackageInstalls()) { "Grant REQUEST_INSTALL_PACKAGES app-op to isolated QA package first" }
        val file = File(path)
        // Android's package parser may reject external-storage paths even when the app can read them.
        val inspection = File.createTempFile("qa-update-inspect-", ".apk", context.cacheDir)
        val archive = try {
            file.inputStream().use { input -> inspection.outputStream().use { input.copyTo(it) } }
            context.packageManager.getPackageArchiveInfo(inspection.path, 0) ?: error("Invalid APK fixture")
        } finally { inspection.delete() }
        check(archive.packageName == context.packageName)
        val versionCode = PackageInfoCompat.getLongVersionCode(archive).toInt()
        check(versionCode > PackageInfoCompat.getLongVersionCode(context.packageManager.getPackageInfo(context.packageName, 0)))
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(65536)
            while (true) { val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) }
        }
        val url = "https://github.com/${UpdatePolicy.RELEASE_REPOSITORY}/releases/download/vqa/Kvekk-vqa.apk"
        return UpdateManifest(1, context.packageName, versionCode, "qa", url, url,
            artifacts = listOf(UpdateArtifact("universal", url, digest.digest().joinToString("") { "%02x".format(it) }, file.length()))) to file
    }

    /** Leaves the real Continue installation action visible; the device worker approves Android's installer. */
    @Test fun stageUpgradeForAndroidConfirmation() = runBlocking {
        val allowPermissionPrompt = InstrumentationRegistry.getArguments().getString("allowPermissionPrompt") == "true"
        val (release, file) = fixture(allowPermissionPrompt)
        ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).onActivity { activity ->
            // The fixture starts from Library; actual updater surfaces observe this same resume event.
            activity.lifecycle.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
                override fun onResume(owner: androidx.lifecycle.LifecycleOwner) { UpdateInstaller.resume(activity) }
            })
        }
        withContext(Dispatchers.Main) { UpdateInstaller.startFixture(context, release, file) }
        val state = withTimeout(120_000) { UpdateInstaller.state.first {
            it.confirmation || (!it.busy && !it.permission && it.message.isNotEmpty())
        } }
        assertTrue(state.message, state.confirmation)
        assertTrue(context.packageManager.packageInstaller.mySessions.isNotEmpty())
        // A completed instrumentation run kills the target process; keep it alive for device approval.
        val holdMs = InstrumentationRegistry.getArguments().getString("installerHoldMs")?.toLongOrNull() ?: 0L
        require(holdMs in 0L..300_000L) { "installerHoldMs must be 0..300000" }
        if (holdMs > 0) kotlinx.coroutines.delay(holdMs)
    }

    @Test fun corruptDigestAbandonsSession() = runBlocking {
        val (release, file) = fixture()
        withContext(Dispatchers.Main) {
            UpdateInstaller.startFixture(context, release.copy(artifacts = release.artifacts.map { it.copy(sha256 = "0".repeat(64)) }), file)
        }
        val state = withTimeout(120_000) { UpdateInstaller.state.first { !it.busy } }
        assertTrue(state.message, state.message.contains("verification failed"))
        assertTrue(context.packageManager.packageInstaller.mySessions.isEmpty())
    }

    @Test fun cancellingDownloadAbandonsSession() = runBlocking {
        val (release, file) = fixture()
        withContext(Dispatchers.Main) { UpdateInstaller.startFixture(context, release, file) }
        withTimeout(120_000) { UpdateInstaller.state.first { it.progress != null } }
        withContext(Dispatchers.Main) { UpdateInstaller.cancel(context) }
        withTimeout(10_000) {
            while (context.packageManager.packageInstaller.mySessions.isNotEmpty()) kotlinx.coroutines.delay(25)
        }
        assertEquals("Update cancelled", UpdateInstaller.state.value.message)
    }
}
