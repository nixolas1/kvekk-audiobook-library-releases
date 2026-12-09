package app.mybooks.sources

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Sources that stay out of discovery until the listener turns them on and accepts their terms. */
internal val OFF_BY_DEFAULT_SOURCES = setOf("audiobookbay", "soulseek")
/** Download-only sources excluded from general Explore / Discover / Pick-books queries (`sourceId == null`). */
internal val DOWNLOAD_ONLY_SOURCES = setOf("soulseek")
internal fun sourceRequiresTerms(id: String) = id in OFF_BY_DEFAULT_SOURCES

/** Null keeps installed sources on, except opt-in sources; an explicit empty selection means no discovery sources. */
internal fun sourceEnabled(selected: Set<String>?, id: String): Boolean = if (selected == null) id !in OFF_BY_DEFAULT_SOURCES else id in selected
/** A bundled source installed for the first time joins an explicit selection, unless it is opt-in; a null selection already covers it. */
internal fun selectionAfterBundledInstall(selected: Set<String>?, id: String): Set<String>? =
    if (selected == null || id in OFF_BY_DEFAULT_SOURCES) selected else selected + id
/** Visible controls in a restricted distribution must not erase selections for hidden direct sources. */
internal fun selectionAfterVisibleEdit(previous: Set<String>?, requested: Set<String>, visibleIds: Set<String>): Set<String> =
    requested + previous.orEmpty().filterNot { it in visibleIds }

internal class DiscoverySelection(context: Context, private val prefs: android.content.SharedPreferences = context.getSharedPreferences("discovery-sources", Context.MODE_PRIVATE)) {
    private val mutable = MutableStateFlow(prefs.getStringSet("enabled", null)?.toSet())
    val state = mutable.asStateFlow()
    fun update(ids: Set<String>) { prefs.edit().putStringSet("enabled", ids).apply(); mutable.value = ids.toSet() }
    fun termsAccepted(id: String) = !sourceRequiresTerms(id) || id in prefs.getStringSet("terms-accepted", emptySet()).orEmpty()
    fun acceptTerms(id: String) { prefs.edit().putStringSet("terms-accepted", prefs.getStringSet("terms-accepted", emptySet()).orEmpty() + id).apply() }
}
