package app.mybooks.downloads.audible

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Explicit opt-in for new native acquisitions; existing private packages keep their own lifecycle. */
class NativeAudiblePreference internal constructor(private val prefs: SharedPreferences) {
    private val mutable = MutableStateFlow(prefs.getBoolean("enabled", false))
    val state = mutable.asStateFlow()
    val enabled get() = mutable.value
    fun setEnabled(value: Boolean) {
        prefs.edit().putBoolean("enabled", value).apply()
        mutable.value = value
    }
    companion object {
        @Volatile private var instance: NativeAudiblePreference? = null
        fun get(context: Context): NativeAudiblePreference = instance ?: synchronized(this) {
            instance ?: NativeAudiblePreference(context.applicationContext.getSharedPreferences("native_audible", Context.MODE_PRIVATE)).also { instance = it }
        }
    }
}
