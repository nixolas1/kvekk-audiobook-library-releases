package app.mybooks.playback

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

data class SeekIntervals(val backSeconds: Int = 20, val forwardSeconds: Int = 30)

class SeekPreference private constructor(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("seek_intervals", Context.MODE_PRIVATE)
    private fun read() = SeekIntervals(clean(prefs.getInt("back", 20), 20), clean(prefs.getInt("forward", 30), 30))
    private val mutable = MutableStateFlow(read())
    val state = mutable.asStateFlow()
    val current get() = read()
    fun update(value: SeekIntervals) {
        val clean = SeekIntervals(clean(value.backSeconds, 20), clean(value.forwardSeconds, 30))
        prefs.edit().putInt("back", clean.backSeconds).putInt("forward", clean.forwardSeconds).apply()
        mutable.value = clean
    }
    companion object {
        @Volatile private var instance: SeekPreference? = null
        fun get(context: Context): SeekPreference = instance ?: synchronized(this) {
            instance ?: SeekPreference(context.applicationContext).also { instance = it }
        }
        val OPTIONS = listOf(5, 10, 15, 20, 30, 45, 60)
        internal fun clean(value: Int, fallback: Int) = value.takeIf { it in OPTIONS } ?: fallback
    }
}
