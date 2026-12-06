package app.mybooks.sources.soulseek

import android.content.Context
import app.mybooks.sources.auth.AndroidSecretStore
import app.mybooks.sources.auth.SecretStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

data class SoulseekAccountState(
    val signedIn: Boolean = false,
    val username: String? = null,
    val serverHost: String = SoulseekServerConfig.DEFAULT_HOST,
    val serverPort: Int = SoulseekServerConfig.DEFAULT_PORT,
    val generation: Long = 0L,
)

/** Encrypted account store for Soulseek credentials. Passwords are never logged or exposed in state. */
class SoulseekAccount internal constructor(
    private val secrets: SecretStore,
) {
    private val lock = Any()
    private var generation = 0L
    private val _state = MutableStateFlow(readStateLocked())
    val state: StateFlow<SoulseekAccountState> = _state.asStateFlow()

    fun credentials(): SoulseekCredentials? = synchronized(lock) {
        readCredentialsLocked()
    }

    fun isSignedIn(): Boolean = credentials() != null

    fun save(credentials: SoulseekCredentials) {
        val username = credentials.username.trim()
        val host = credentials.serverHost.trim().ifEmpty { SoulseekServerConfig.DEFAULT_HOST }
        val port = credentials.serverPort
        val usernameError = SoulseekProtocol.validateUsername(username)
        require(usernameError == null) { usernameError!! }
        require(credentials.password.isNotEmpty()) { "Enter your Soulseek password." }
        require(port in 1..65535) { "Soulseek server port must be between 1 and 65535." }
        val payload = JSONObject()
            .put("username", username)
            .put("password", credentials.password)
            .put("host", host)
            .put("port", port)
            .toString()
        synchronized(lock) {
            secrets.write(KEY, payload)
            generation++
            _state.value = SoulseekAccountState(
                signedIn = true,
                username = username,
                serverHost = host,
                serverPort = port,
                generation = generation,
            )
        }
    }

    fun clear() {
        synchronized(lock) {
            secrets.delete(KEY)
            generation++
            _state.value = SoulseekAccountState(
                signedIn = false,
                username = null,
                serverHost = SoulseekServerConfig.DEFAULT_HOST,
                serverPort = SoulseekServerConfig.DEFAULT_PORT,
                generation = generation,
            )
        }
    }

    private fun readCredentialsLocked(): SoulseekCredentials? {
        val raw = runCatching { secrets.read(KEY) }.getOrNull() ?: return null
        return runCatching {
            val json = JSONObject(raw)
            val username = json.optString("username").trim()
            val password = json.optString("password")
            val host = json.optString("host").trim().ifEmpty { SoulseekServerConfig.DEFAULT_HOST }
            val port = json.optInt("port", SoulseekServerConfig.DEFAULT_PORT)
            if (username.isEmpty() || password.isEmpty() || port !in 1..65535) return@runCatching null
            SoulseekCredentials(
                username = username,
                password = password,
                serverHost = host,
                serverPort = port,
            )
        }.getOrNull()
    }

    private fun readStateLocked(): SoulseekAccountState {
        val creds = readCredentialsLocked() ?: return SoulseekAccountState(generation = generation)
        return SoulseekAccountState(
            signedIn = true,
            username = creds.username,
            serverHost = creds.serverHost,
            serverPort = creds.serverPort,
            generation = generation,
        )
    }

    companion object {
        const val KEY = "soulseek.account"

        @Volatile
        private var instance: SoulseekAccount? = null

        fun get(context: Context): SoulseekAccount = instance ?: synchronized(this) {
            instance ?: SoulseekAccount(AndroidSecretStore(context.applicationContext)).also { instance = it }
        }
    }
}
