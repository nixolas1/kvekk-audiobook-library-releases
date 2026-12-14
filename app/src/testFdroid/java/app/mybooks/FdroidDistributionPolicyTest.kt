package app.mybooks

import android.content.ContextWrapper
import app.mybooks.downloads.ProtectedAudioInput
import app.mybooks.playback.CastSupport
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FdroidDistributionPolicyTest {
    private val context = object : ContextWrapper(null) {
        override fun getApplicationContext() = this
    }

    @Test fun fdroidFlavorKeepsDirectSourcesWithoutUpdaterOrCast() {
        assertFalse(DistributionChannel.isPlayDistribution)
        assertFalse(DistributionChannel.supportsInAppUpdates)
        assertTrue(DistributionChannel.allowsAudibleDecrypt)
        assertFalse(DistributionChannel.supportsCast)
        assertNotNull(DistributionChannel.audiobookBayLogoRes())
        assertNotNull(
            DistributionChannel.createAudibleDecryptEngine(
                context,
                resolver = { ProtectedAudioInput("https://example.org/a", "00".repeat(16), "11".repeat(16)) },
            ),
        )
    }

    @Test fun fdroidFlavorUsesNoOpCastAndExcludesProprietaryDependencies() {
        val cast = CastSupport(context)
        assertFalse(cast.state.value.supported)
        assertNull(cast.volume.value)
        assertNull(cast.createPlaybackBridge(context).remotePlayer)
        cast.startDiscovery()()
        cast.connect("receiver-1")
        cast.disconnect()
        cast.setVolume(5)

        for (forbiddenClass in listOf(
            "com.google.android.gms.cast.framework.CastContext",
            "androidx.media3.cast.CastPlayer",
            "app.mybooks.updates.UpdateInstaller",
        )) {
            assertThrowsClassNotFound(forbiddenClass)
        }
    }

    private fun assertThrowsClassNotFound(name: String) {
        try {
            Class.forName(name)
            throw AssertionError("Expected $name to be absent from fdroid classpath")
        } catch (_: ClassNotFoundException) {
            // Expected in fdroid flavor.
        }
    }
}
