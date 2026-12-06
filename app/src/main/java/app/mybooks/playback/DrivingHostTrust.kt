package app.mybooks.playback

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.media.MediaSessionManager
import java.security.MessageDigest

/** Phone-projected Android Auto only; a package name by itself never grants library access. */
internal class DrivingHostTrust(private val context: Context) {
    @Suppress("DEPRECATION")
    fun allows(packageName: String, uid: Int, platformTrusted: Boolean? = null): Boolean {
        if (packageName != ANDROID_AUTO_PACKAGE || uid < 0) return false
        return runCatching {
            val manager = context.packageManager
            val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
            val info = manager.getPackageInfo(packageName, flags)
            val packageUid = info.applicationInfo?.uid ?: return false
            if (uid != packageUid) return false
            val trusted = platformTrusted ?: MediaSessionManager.getSessionManager(context).isTrustedForMediaControl(
                MediaSessionManager.RemoteUserInfo(packageName, -1, uid))
            if (trusted) return true // Retain the existing UID-bound privileged-host path.
            val signatures = if (Build.VERSION.SDK_INT >= 28) info.signingInfo?.let {
                if (it.hasMultipleSigners()) it.apkContentsSigners else it.signingCertificateHistory
            } else info.signatures
            val hashes = signatures.orEmpty().map { signature ->
                MessageDigest.getInstance("SHA-256").digest(signature.toByteArray()).joinToString("") { "%02x".format(it) }
            }
            drivingHostIdentityAllowed(packageName, uid, packageUid, false, hashes)
        }.getOrDefault(false)
    }
}

internal const val ANDROID_AUTO_PACKAGE = "com.google.android.projection.gearhead"

// Google UAMP's production and rotated-production Auto keys (no development/simulator keys):
// https://github.com/android/uamp/blob/main/common/src/main/res/xml/allowed_media_browser_callers.xml
internal val androidAutoReleaseSigners = setOf(
    "fdb00c43dbde8b51cb312aa81d3b5fa17713adb94b28f598d77f8eb89daceedf",
    "1ca8dcc0bed3cbd872d2cb791200c0292ca9975768a82d676b8b424fb65b5295",
)

internal fun drivingHostIdentityAllowed(packageName: String, callerUid: Int, packageUid: Int,
    platformTrusted: Boolean, signingLineage: List<String>): Boolean =
    packageName == ANDROID_AUTO_PACKAGE && callerUid >= 0 && callerUid == packageUid &&
        (platformTrusted || signingLineage.any { it in androidAutoReleaseSigners })

/**
 * Only call from browser load callbacks. AndroidX media 1.7's API26 backend substitutes this
 * exact sentinel after the framework has enforced onGetRoot's decision for that connection.
 * See MediaBrowserServiceCompat.java mConnectionFromFwk and MediaBrowserServiceImplApi26.
 * This is not a transport identity and must never authorize a session command.
 */
internal fun drivingFrameworkBrowseAllowed(sdk: Int, packageName: String, uid: Int): Boolean =
    sdk in 26..27 && uid == -1 && packageName == "android.media.session.MediaController"
