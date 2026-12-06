package app.mybooks.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Stable provider IDs only; accounts and discovery selections have separate owners. */
class SourceOrderPreferences(context: Context) {
    private val preferences = context.getSharedPreferences("source-order-v1", Context.MODE_PRIVATE)
    private val mutable = MutableStateFlow(normalizeSourceOrder(preferences.getString("order", "").orEmpty().split('\n')))
    val state = mutable.asStateFlow()

    fun update(ids: List<String>) {
        val order = normalizeSourceOrder(ids)
        preferences.edit().putString("order", order.joinToString("\n")).apply()
        mutable.value = order
    }
    fun reset() = update(emptyList())
}

val defaultSourceOrder = listOf("audible", "audiobookbay", "soulseek", "audiobookshelf", "no.deichman.libby", "hoopla", "downpour", "kobo", "librofm", "org.archive.librivox")

internal fun canonicalOrderedSource(id: String): String = when {
    id in setOf("audible.owned", "audible.library") -> "audible"
    id.startsWith("libby") -> "no.deichman.libby"
    else -> id
}

internal fun normalizeSourceOrder(ids: List<String>): List<String> = ids
    .filter { it.matches(Regex("[a-z0-9][a-z0-9._-]{1,127}")) }
    .map(::canonicalOrderedSource).distinct()

/** Missing providers retain their saved position; new providers follow in the default order. */
internal fun sourceOrderRank(id: String, preferred: List<String>): Int {
    val canonical = canonicalOrderedSource(id)
    return (normalizeSourceOrder(preferred) + defaultSourceOrder).distinct().indexOf(canonical)
        .takeIf { it >= 0 } ?: Int.MAX_VALUE
}

internal fun <T> orderSources(values: List<T>, preferred: List<String>, id: (T) -> String): List<T> =
    values.sortedBy { sourceOrderRank(id(it), preferred) }

internal fun movedSourceOrder(installed: List<String>, preferred: List<String>, id: String, offset: Int): List<String> {
    val visible = orderSources(installed.distinct(), preferred) { it }.toMutableList()
    val from = visible.indexOf(id)
    val to = from + offset
    if (from < 0 || to !in visible.indices) return preferred
    val other = visible[to]
    // Swap in the complete saved order so temporarily removed providers keep their positions.
    val complete = (normalizeSourceOrder(preferred) + defaultSourceOrder + visible).distinct().toMutableList()
    val first = complete.indexOf(canonicalOrderedSource(id))
    val second = complete.indexOf(canonicalOrderedSource(other))
    if (first < 0 || second < 0) return preferred
    complete[first] = canonicalOrderedSource(other)
    complete[second] = canonicalOrderedSource(id)
    return complete
}
