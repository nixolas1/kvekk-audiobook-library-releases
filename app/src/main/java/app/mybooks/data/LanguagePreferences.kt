package app.mybooks.data

import android.content.Context
import android.content.SharedPreferences
import app.mybooks.sources.LanguageFilter
import app.mybooks.sources.bookLanguages
import app.mybooks.sources.canonicalLanguage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

class LanguagePreferences internal constructor(private val prefs: SharedPreferences) {
    private val mutable = MutableStateFlow(LanguageFilter(
        prefs.getStringSet("allowed", emptySet()).orEmpty().toSet(),
        prefs.getBoolean("includeUnknown", true),
    ))
    val filter = mutable.asStateFlow()

    fun setAllLanguages(on: Boolean) {
        val allowed = when {
            on -> emptySet()
            mutable.value.active -> mutable.value.allowed
            else -> setOfNotNull("en", canonicalLanguage(Locale.getDefault().language)
                ?.takeIf { code -> bookLanguages.any { it.code == code } })
        }
        save(mutable.value.copy(allowed = allowed))
    }

    fun setLanguage(code: String, on: Boolean) {
        val canonical = canonicalLanguage(code)?.takeIf { value -> bookLanguages.any { it.code == value } } ?: return
        save(mutable.value.copy(allowed = if (on) mutable.value.allowed + canonical else mutable.value.allowed - canonical))
    }

    fun setIncludeUnknown(on: Boolean) = save(mutable.value.copy(includeUnknown = on))

    private fun save(value: LanguageFilter) {
        prefs.edit().putStringSet("allowed", value.allowed.toSet()).putBoolean("includeUnknown", value.includeUnknown).apply()
        mutable.value = value
    }

    companion object {
        @Volatile private var instance: LanguagePreferences? = null
        fun get(context: Context): LanguagePreferences = instance ?: synchronized(this) {
            instance ?: LanguagePreferences(context.applicationContext.getSharedPreferences(
                "discovery-languages-v1", Context.MODE_PRIVATE)).also { instance = it }
        }
    }
}
