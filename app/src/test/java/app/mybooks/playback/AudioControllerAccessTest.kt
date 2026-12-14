package app.mybooks.playback

import org.junit.Assert.*
import org.junit.Test

class AudioControllerAccessTest {
    private val appUid = 12345

    @Test fun `app UID retains queue selection and private events`() {
        val access = access(uid = appUid)
        assertTrue(access.accepted)
        assertTrue(access.canSetMediaItems)
        assertTrue(access.receivesPrivateEvents)
    }

    @Test fun `ordinary other UID receives no session queue access or private events`() {
        val access = access()
        assertFalse(access.accepted)
        assertFalse(access.canSetMediaItems)
        assertFalse(access.receivesPrivateEvents)
    }

    @Test fun `trusted platform transport cannot choose queue position or receive private events`() {
        val access = access(platform = true)
        assertTrue(access.accepted)
        assertFalse(access.canSetMediaItems)
        assertFalse(access.receivesPrivateEvents)
    }

    @Test fun `verified driving host retains catalog selection without private events`() {
        val access = access(driving = true)
        assertTrue(access.accepted)
        assertTrue(access.canSetMediaItems)
        assertFalse(access.receivesPrivateEvents)
    }

    @Test fun `unknown UID cannot gain transport authority from trust flags`() {
        val access = access(uid = -1, platform = true, driving = true)
        assertFalse(access.accepted)
        assertFalse(access.canSetMediaItems)
        assertFalse(access.receivesPrivateEvents)
    }

    @Test fun `legacy routing sentinel routes without authorizing a client`() {
        val access = legacyCaller("android.media.session.MediaController", version = 0, interfaceVersion = 0)
        assertTrue(access.canRouteToSession)
        assertFalse(access.accepted)
        assertFalse(access.canResumeSavedPlayback)
        assertFalse(access.canSetMediaItems)
        assertFalse(access.receivesPrivateEvents)
    }

    @Test fun `media button fallback can only resume saved playback`() {
        for (pkg in listOf("no.nixo.kvekk", "androidx.media3.session.MediaSessionService")) {
            val access = legacyCaller(pkg)
            assertTrue(access.canResumeSavedPlayback)
            assertFalse(access.canRouteToSession)
            assertFalse(access.accepted)
            assertFalse(access.canSetMediaItems)
            assertFalse(access.receivesPrivateEvents)
        }
    }

    @Test fun `external unknown UID does not gain fallback or routing authority`() {
        val access = legacyCaller("other.app")
        assertFalse(access.canRouteToSession)
        assertFalse(access.canResumeSavedPlayback)
        assertFalse(access.accepted)
        assertFalse(legacyCaller("no.nixo.kvekk", version = 0).canResumeSavedPlayback)
        assertFalse(legacyCaller("no.nixo.kvekk", interfaceVersion = 0).canResumeSavedPlayback)
    }

    @Test fun `real trusted legacy client connects and resumes without selecting items`() {
        val access = access(platform = true)
        assertTrue(access.canRouteToSession)
        assertTrue(access.accepted)
        assertTrue(access.canResumeSavedPlayback)
        assertFalse(access.canSetMediaItems)
        assertFalse(access.receivesPrivateEvents)
    }

    @Test fun `trusted flag whose declared package the UID does not own is rejected`() {
        val access = access(platform = true, platformPackageOwned = false)
        assertFalse(access.accepted)
        assertFalse(access.canRouteToSession)
        assertFalse(access.canResumeSavedPlayback)
        assertFalse(access.canSetMediaItems)
        assertFalse(access.receivesPrivateEvents)
    }

    @Test fun `own UID and verified driving host do not depend on platform trust`() {
        assertTrue(access(uid = appUid, platform = true, platformPackageOwned = false).accepted)
        assertTrue(access(driving = true, platform = true, platformPackageOwned = false).accepted)
    }

    @Test fun `package ownership follows PackageManager for the caller UID`() {
        val packagesForUid: (Int) -> Array<String>? = { if (it == 10_234) arrayOf("com.attacker.app") else null }
        assertFalse(callerOwnsPackage(ANDROID_AUTO_PACKAGE, 10_234, packagesForUid))
        assertTrue(callerOwnsPackage("com.attacker.app", 10_234, packagesForUid))
        assertFalse(callerOwnsPackage(ANDROID_AUTO_PACKAGE, 10_999, packagesForUid))
        assertFalse(callerOwnsPackage(ANDROID_AUTO_PACKAGE, -1) { arrayOf(ANDROID_AUTO_PACKAGE) })
        assertFalse(callerOwnsPackage(ANDROID_AUTO_PACKAGE, 10_234) { throw SecurityException() })
    }

    private fun legacyCaller(pkg: String, version: Int = 1008000300, interfaceVersion: Int = 7) =
        AudioControllerAccess(-1, appUid, false, false, pkg, "no.nixo.kvekk",
            version, interfaceVersion, 1008000300)

    private fun access(uid: Int = appUid + 1, platform: Boolean = false, driving: Boolean = false,
        platformPackageOwned: Boolean = platform) =
        AudioControllerAccess(uid, appUid, platform, driving, platformTrustedPackageOwned = platformPackageOwned)
}
