package app.mybooks.sources.librarything

import android.content.Context
import app.mybooks.sources.auth.AndroidSecretStore
import app.mybooks.sources.auth.SecretStore
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext

/** Credentials never enter Compose state, logs, portable backups or catalog caches. */
data class LibraryThingConnectionState(val configured: Boolean = false, val enabled: Boolean = false, val revision: Long = 0)
class LibraryThingSession internal constructor(internal val key: String, val revision: Long) {
    override fun toString() = "LibraryThingSession(redacted)"
}
class LibraryThingConnection private constructor(
    private val secrets: SecretStore,
    initial: LibraryThingConnectionState,
    private val persist: (LibraryThingConnectionState) -> Unit,
    private val invalidate: () -> Unit,
) {
    private val lock = Any()
    private val mutableState = MutableStateFlow(initial)
    val state: StateFlow<LibraryThingConnectionState> = mutableState
    suspend fun saveKey(key: String) = withContext(Dispatchers.IO) {
        require(key.trim().length in 8..256 && key.trim().all { it.isLetterOrDigit() || it in "_-" }) { "Enter a valid personal API key." }
        synchronized(lock) {
            secrets.write(SECRET, key.trim())
            val next = LibraryThingConnectionState(true, true, mutableState.value.revision + 1)
            try { persist(next); invalidate(); mutableState.value = next }
            catch (_: Exception) {
                // Never pair a newly written credential with an old account revision/cache.
                secrets.delete(SECRET); invalidate()
                mutableState.value = next.copy(configured = false, enabled = false)
                throw IllegalStateException("Could not save the connection. Enter your key again.")
            }
        }
    }
    suspend fun disconnect() = withContext(Dispatchers.IO) {
        synchronized(lock) {
            secrets.delete(SECRET)
            val next = LibraryThingConnectionState(false, false, mutableState.value.revision + 1)
            persist(next); invalidate(); mutableState.value = next
        }
    }
    suspend fun setEnabled(enabled: Boolean) = withContext(Dispatchers.IO) {
        synchronized(lock) {
            val old = mutableState.value
            val next = old.copy(enabled = enabled && old.configured, revision = old.revision + 1)
            persist(next); invalidate(); mutableState.value = next
        }
    }
    internal fun session(): LibraryThingSession? = synchronized(lock) {
        val snapshot = mutableState.value
        if (!snapshot.configured || !snapshot.enabled) null else secrets.read(SECRET)?.let { LibraryThingSession(it, snapshot.revision) }
    }
    internal fun isCurrent(session: LibraryThingSession) = synchronized(lock) {
        mutableState.value.configured && mutableState.value.enabled && mutableState.value.revision == session.revision
    }
    companion object {
        private const val SECRET = "librarything.personal-key"
        fun create(context: Context): LibraryThingConnection {
            val prefs = context.getSharedPreferences("librarything-connection", 0)
            val secrets = AndroidSecretStore(context)
            val configured = runCatching { secrets.read(SECRET) != null }.getOrDefault(false)
            val state = LibraryThingConnectionState(configured, configured && prefs.getBoolean("enabled", true), prefs.getLong("revision", 0))
            return LibraryThingConnection(secrets, state, { next ->
                check(prefs.edit().putBoolean("enabled", next.enabled).putLong("revision", next.revision).commit()) { "Could not save connection preferences." }
            }, { File(context.noBackupFilesDir, "librarything-recommendations").deleteRecursively() })
        }
        internal fun forTest(secrets: SecretStore, initial: LibraryThingConnectionState = LibraryThingConnectionState(), persist: (LibraryThingConnectionState) -> Unit = {}, invalidate: () -> Unit = {}) = LibraryThingConnection(secrets, initial, persist, invalidate)
    }
}
