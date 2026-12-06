package app.mybooks.downloads

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Which networks may carry new transfers. [ANY] is the historical behavior. */
enum class DownloadNetworkMode(val key: String) {
    ANY("any"),
    /** Only networks the system reports as not metered. That is usually Wi-Fi, but not always. */
    UNMETERED_ONLY("unmetered");

    companion object {
        fun fromKey(key: String?): DownloadNetworkMode = entries.firstOrNull { it.key == key } ?: ANY
    }
}

/** What the policy needs to know about the device's connection. */
internal interface NetworkWatcher {
    /** True only when there is a default network and it is metered. Offline is not "metered". */
    fun isMetered(): Boolean

    /** Calls [onChange] whenever the default network or its capabilities change. Returns the unregister action. */
    fun register(onChange: () -> Unit): () -> Unit
}

private class AndroidNetworkWatcher(context: Context) : NetworkWatcher {
    private val manager = context.getSystemService(ConnectivityManager::class.java)

    override fun isMetered(): Boolean {
        val m = manager ?: return false
        val caps = runCatching { m.getNetworkCapabilities(m.activeNetwork) }.getOrNull() ?: return false
        return !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    override fun register(onChange: () -> Unit): () -> Unit {
        val m = manager ?: return {}
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = onChange()
            override fun onLost(network: Network) = onChange()
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = onChange()
        }
        val registered = runCatching { m.registerDefaultNetworkCallback(callback) }.isSuccess
        return { if (registered) runCatching { m.unregisterNetworkCallback(callback) } }
    }
}

/**
 * User preference plus live check for whether new transfers may use the current connection.
 *
 * The preference lives in its own SharedPreferences file ([PREFS_NAME]). The system callback is registered only
 * while at least one listener is attached (the coordinator, or the settings UI while visible).
 * [exportState] / [importState] let portable settings backup carry the choice without knowing its storage.
 */
class DownloadNetworkPolicy internal constructor(
    private val read: () -> String?,
    private val write: (String) -> Unit,
    private val network: NetworkWatcher,
) {
    private val lock = Any()
    private val listeners = LinkedHashMap<Any, () -> Unit>()
    private var unregister: (() -> Unit)? = null
    private var lastBlocked = false
    private val _mode = MutableStateFlow(DownloadNetworkMode.fromKey(read()))

    val mode: StateFlow<DownloadNetworkMode> = _mode.asStateFlow()

    fun setMode(mode: DownloadNetworkMode) {
        if (_mode.value == mode) return
        write(mode.key)
        _mode.value = mode
        reevaluate()
    }

    /** Null when new transfers may use the current network, otherwise a sentence explaining the wait. */
    fun blockReason(): String? = if (isBlocked()) BLOCKED_REASON else null

    fun isBlocked(): Boolean = _mode.value == DownloadNetworkMode.UNMETERED_ONLY && network.isMetered()

    /** Value for portable backup. Null-safe counterpart of [importState]. */
    fun exportState(): String = _mode.value.key

    /** Restores a value from [exportState]. Missing or unknown values fall back to the default ([DownloadNetworkMode.ANY]). */
    fun importState(value: String?) = setModeFromImport(DownloadNetworkMode.fromKey(value))

    private fun setModeFromImport(mode: DownloadNetworkMode) {
        write(mode.key)
        if (_mode.value != mode) { _mode.value = mode; reevaluate() }
    }

    /**
     * Calls [listener] when [isBlocked] flips (a network change or a mode change). It may run on any thread and must be
     * cheap. Returns the action that removes it.
     */
    fun addListener(listener: () -> Unit): () -> Unit {
        val token = Any()
        synchronized(lock) {
            if (listeners.isEmpty()) {
                lastBlocked = isBlocked()
                unregister = network.register(::reevaluate)
            }
            listeners[token] = listener
        }
        return {
            synchronized(lock) {
                listeners.remove(token)
                if (listeners.isEmpty()) { unregister?.invoke(); unregister = null }
            }
        }
    }

    private fun reevaluate() {
        val toNotify = synchronized(lock) {
            val now = isBlocked()
            if (now == lastBlocked) emptyList() else { lastBlocked = now; listeners.values.toList() }
        }
        toNotify.forEach { runCatching(it) }
    }

    companion object {
        const val PREFS_NAME = "download_network_policy"
        private const val KEY_MODE = "mode"

        const val BLOCKED_REASON =
            "Downloads are set to use unmetered networks only, and this connection is metered. " +
                "Switch networks or change the setting in Downloads settings, then tap resume."

        @Volatile private var instance: DownloadNetworkPolicy? = null

        /** Shared instance, so the coordinator and the settings UI see the same state. */
        fun get(context: Context): DownloadNetworkPolicy = instance ?: synchronized(this) {
            instance ?: create(context.applicationContext).also { instance = it }
        }

        private fun create(context: Context): DownloadNetworkPolicy {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            return DownloadNetworkPolicy(
                read = { prefs.getString(KEY_MODE, null) },
                write = { prefs.edit().putString(KEY_MODE, it).apply() },
                network = AndroidNetworkWatcher(context),
            )
        }
    }
}
