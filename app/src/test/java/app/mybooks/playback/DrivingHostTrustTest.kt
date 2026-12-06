package app.mybooks.playback

import org.junit.Assert.*
import org.junit.Test

class DrivingHostTrustTest {
    private val uid = 12345
    @Test fun `exact uid-bound existing privileged host remains accepted`() {
        assertTrue(allowed(platform = true))
        assertFalse(allowed(packageName = "other.app", platform = true))
        assertFalse(allowed(callerUid = uid + 1, platform = true))
        assertFalse(allowed(callerUid = -1, platform = true))
    }
    @Test fun `production and rotated Auto signing lineage work without notification listener access`() {
        for (signer in androidAutoReleaseSigners) {
            assertTrue(allowed(signers = listOf(signer)))
            assertTrue(allowed(signers = listOf(signer, "new-descendant-key")))
        }
        assertFalse(allowed())
        assertFalse(allowed(signers = listOf("1975b2f17177bc89a5dff31f9e64a6cae281a53dc1d1d59b1d147fe1c82afa00")))
        assertFalse(allowed(signers = listOf("unknown-release-key")))
        assertFalse(allowed(packageName = "com.google.android.carassistant", signers = androidAutoReleaseSigners.toList()))
        assertFalse(allowed(callerUid = uid + 1, signers = androidAutoReleaseSigners.toList()))
    }
    @Test fun `legacy browse sentinel is scoped to the API26 and 27 framework backend`() {
        val sentinel = "android.media.session.MediaController"
        assertTrue(drivingFrameworkBrowseAllowed(26, sentinel, -1))
        assertTrue(drivingFrameworkBrowseAllowed(27, sentinel, -1))
        assertFalse(drivingFrameworkBrowseAllowed(28, sentinel, -1))
        assertFalse(drivingFrameworkBrowseAllowed(36, sentinel, -1))
        assertFalse(drivingFrameworkBrowseAllowed(27, "other.app", -1))
        assertFalse(drivingFrameworkBrowseAllowed(27, sentinel, uid))
        // The same sentinel cannot pass the root or transport identity check.
        assertFalse(allowed(packageName = sentinel, callerUid = -1, platform = true))
    }
    private fun allowed(packageName: String = ANDROID_AUTO_PACKAGE, callerUid: Int = uid,
        platform: Boolean = false, signers: List<String> = emptyList()) =
        drivingHostIdentityAllowed(packageName, callerUid, uid, platform, signers)
}
