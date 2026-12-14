package app.mybooks

import app.mybooks.downloads.ProtectedAudioInput
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayDistributionPolicyTest {
    @Test fun playFlavorDisablesInAppUpdatesAndAudibleDecryption() {
        assertTrue(DistributionChannel.isPlayDistribution)
        assertFalse(DistributionChannel.supportsInAppUpdates)
        assertFalse(DistributionChannel.allowsAudibleDecrypt)
        assertTrue(DistributionChannel.supportsCast)
        assertNull(DistributionChannel.createAudibleDecryptEngine(
            object : android.content.ContextWrapper(null) {
                override fun getApplicationContext() = this
            },
            resolver = { ProtectedAudioInput("https://example.org/a", "00".repeat(16), "11".repeat(16)) },
        ))
    }
}
