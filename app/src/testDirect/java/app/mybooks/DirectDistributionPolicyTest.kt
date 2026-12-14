package app.mybooks

import app.mybooks.downloads.ProtectedAudioInput
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectDistributionPolicyTest {
    @Test fun directFlavorEnablesUpdatesAndAudibleConversion() {
        assertFalse(DistributionChannel.isPlayDistribution)
        assertTrue(DistributionChannel.supportsInAppUpdates)
        assertTrue(DistributionChannel.allowsAudibleDecrypt)
        assertTrue(DistributionChannel.supportsCast)
        assertNotNull(DistributionChannel.createAudibleDecryptEngine(
            object : android.content.ContextWrapper(null) {
                override fun getApplicationContext() = this
            },
            resolver = { ProtectedAudioInput("https://example.org/a", "00".repeat(16), "11".repeat(16)) },
        ))
    }
}
