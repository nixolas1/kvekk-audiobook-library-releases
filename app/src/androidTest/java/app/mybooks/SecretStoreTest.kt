package app.mybooks

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.sources.auth.AndroidSecretStore
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class SecretStoreTest {
    @Test fun secretsSurviveReloadButAreEncryptedAndBoundToTheirKey() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val key = "test.${UUID.randomUUID()}"
        val other = "$key.other"
        val secret = "private-session-${UUID.randomUUID()}"
        val store = AndroidSecretStore(context)
        val file = File(context.noBackupFilesDir, "provider-secrets/$key.json")
        val otherFile = File(context.noBackupFilesDir, "provider-secrets/$other.json")
        try {
            store.write(key, secret)
            assertFalse(file.readText().contains(secret))
            assertEquals(secret, AndroidSecretStore(context).read(key))
            file.copyTo(otherFile)
            val failure = runCatching { store.read(other) }.exceptionOrNull()
            assertTrue(failure is IllegalStateException)
            assertFalse(failure!!.message.orEmpty().contains(secret))
            store.delete(key)
            assertNull(AndroidSecretStore(context).read(key))
        } finally { store.delete(key); store.delete(other) }
    }
}
