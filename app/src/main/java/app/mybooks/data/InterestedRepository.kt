package app.mybooks.data

import android.content.Context
import app.mybooks.sources.CatalogBook
import app.mybooks.sources.catalogWorkKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** A separate local shortlist. Interest never changes taste, library membership, or acquisition. */
internal class InterestedRepository(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("interested-books-v1", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }
    private fun read(): List<CatalogBook> = json.decodeFromString(prefs.getString("books", "[]") ?: "[]")
    private val mutable = MutableStateFlow(runCatching { read() }.getOrDefault(emptyList()))
    val books: StateFlow<List<CatalogBook>> = mutable
    private val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "books") runCatching { read() }.onSuccess { mutable.value = it }
    }
    init { prefs.registerOnSharedPreferenceChangeListener(listener) }

    suspend fun toggle(book: CatalogBook) = withContext(Dispatchers.IO) { lock.withLock {
        val updated = toggleInterested(read(), book)
        check(prefs.edit().putString("books", json.encodeToString(updated)).commit()) { "Interested books could not be saved. Try again." }
        mutable.value = updated
    } }

    companion object {
        private val lock = Mutex()
        @Volatile private var instance: InterestedRepository? = null
        fun get(context: Context): InterestedRepository = instance ?: synchronized(this) {
            instance ?: InterestedRepository(context).also { instance = it }
        }
    }
}

internal fun toggleInterested(current: List<CatalogBook>, book: CatalogBook): List<CatalogBook> {
    val key = catalogWorkKey(book)
    return if (current.any { catalogWorkKey(it) == key }) current.filterNot { catalogWorkKey(it) == key }
    else listOf(book.copy(audioUrl = null)) + current
}
