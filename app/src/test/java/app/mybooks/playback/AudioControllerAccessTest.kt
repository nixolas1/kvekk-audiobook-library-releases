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

    private fun legacyCaller(pkg: String, version: Int = 1008000300, interfaceVersion: Int = 7) =
        AudioControllerAccess(-1, appUid, false, false, pkg, "no.nixo.kvekk",
            version, interfaceVersion, 1008000300)

    private fun access(uid: Int = appUid + 1, platform: Boolean = false, driving: Boolean = false) =
        AudioControllerAccess(uid, appUid, platform, driving)
}
