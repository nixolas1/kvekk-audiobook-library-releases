package app.mybooks.data

import android.content.Context
import app.mybooks.sources.CatalogBook
import app.mybooks.sources.catalogWorkKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext

/** Dismissal is independent of taste and read status. */
internal class RecommendationArchive private constructor(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("recommendation-archive", Context.MODE_PRIVATE)
    private val mutable = MutableStateFlow(prefs.getStringSet("works", emptySet()).orEmpty().toSet())
    val keys: StateFlow<Set<String>> = mutable
    suspend fun archive(book: CatalogBook) = withContext(Dispatchers.IO) {
        synchronized(this@RecommendationArchive) {
            val updated = mutable.value + catalogWorkKey(book)
            check(prefs.edit().putStringSet("works", updated).commit())
            mutable.value = updated
        }
    }
    companion object {
        @Volatile private var instance: RecommendationArchive? = null
        fun get(context: Context): RecommendationArchive = instance ?: synchronized(this) {
            instance ?: RecommendationArchive(context).also { instance = it }
        }
    }
}
