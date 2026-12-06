package app.mybooks.data

import app.mybooks.sources.CatalogBook
import app.mybooks.sources.Taste
import app.mybooks.sources.catalogWorkKey
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

internal data class RatingOverride(val book: CatalogBook, val verdict: String?, val request: Long, val pending: Boolean = true)
internal data class FinishedRatingState(
    val overrides: Map<String, RatingOverride> = emptyMap(),
    val undo: FinishedRatingUndo? = null,
    val message: String? = null,
    val error: String? = null,
)

/** App-owned writes survive leaving the picker. Intents commit in tap order, including Undo. */
internal class FinishedRatingActions(
    private val save: suspend (CatalogBook, String?) -> FinishedRatingUndo,
    private val restore: suspend (FinishedRatingUndo) -> Unit,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    private val lock = Any()
    private val mutable = MutableStateFlow(FinishedRatingState())
    val state: StateFlow<FinishedRatingState> = mutable
    private var serial = 0L
    private var tail: Job? = null
    private val intents = mutableMapOf<String, String?>()
    private val committed = mutableMapOf<String, String?>()
    private var pickerSessions = 0

    fun enterPicker() = synchronized(lock) { pickerSessions++ }
    fun leavePicker() = synchronized(lock) {
        pickerSessions = (pickerSessions - 1).coerceAtLeast(0)
        if (pickerSessions == 0 && tail?.isActive != true) { intents.clear(); committed.clear() }
    }

    fun rate(book: CatalogBook, verdict: String, storedVerdict: String?) = synchronized(lock) {
        val key = catalogWorkKey(book)
        val current = if (intents.containsKey(key)) intents[key] else
            mutable.value.overrides[key]?.verdict ?: storedVerdict.takeUnless { mutable.value.overrides.containsKey(key) }
        if (!committed.containsKey(key)) committed[key] = storedVerdict
        val desired = verdict.takeUnless { current == verdict }
        enqueue(book, desired) { save(book, desired) }
        Unit
    }

    /** Preview and other rating entry points use the same ordered writer as gesture toggles. */
    suspend fun assign(book: CatalogBook, verdict: String?, storedVerdict: String?): FinishedRatingUndo {
        val result = synchronized(lock) {
            val key = catalogWorkKey(book)
            if (!committed.containsKey(key)) committed[key] = storedVerdict
            enqueue(book, verdict) { save(book, verdict) }
        }
        return checkNotNull(result.await())
    }

    fun undo() = synchronized(lock) {
        val undo = mutable.value.undo ?: return@synchronized
        val book = mutable.value.overrides[undo.after.workKey]?.book
            ?: ratingCatalog(undo.after)
        val previous = undo.previous?.verdict?.takeIf { it == "liked" || it == "disliked" }
        enqueue(book, previous) { restore(undo); null }
        Unit
    }

    private fun enqueue(book: CatalogBook, verdict: String?, persist: suspend () -> FinishedRatingUndo?): Deferred<FinishedRatingUndo?> {
        val id = ++serial
        val key = catalogWorkKey(book)
        intents[key] = verdict
        val result = CompletableDeferred<FinishedRatingUndo?>()
        mutable.value = mutable.value.copy(overrides = mutable.value.overrides + (key to RatingOverride(book, verdict, id)), undo = null, message = null, error = null)
        val prior = tail
        tail = scope.launch {
            prior?.join()
            try {
                val undo = persist()
                synchronized(lock) {
                    val current = mutable.value
                    committed[key] = verdict
                    val same = current.overrides[key]?.request == id
                    mutable.value = current.copy(
                        overrides = if (same) current.overrides + (key to RatingOverride(book, verdict, id, false)) else current.overrides,
                        undo = if (serial == id) undo else current.undo,
                        message = if (serial == id) if (undo == null) "Rating restored" else if (verdict == null) "Rating cleared" else "Saved as Finished · $verdict" else current.message,
                        error = if (serial == id) null else current.error,
                    )
                    if (pickerSessions == 0 && serial == id) { intents.clear(); committed.clear() }
                }
                result.complete(undo)
            } catch (e: CancellationException) { result.completeExceptionally(e); throw e }
            catch (failure: Exception) {
                synchronized(lock) {
                    val current = mutable.value
                    if (current.overrides[key]?.request == id) intents[key] = committed[key]
                    mutable.value = current.copy(overrides = if (current.overrides[key]?.request == id) current.overrides - key else current.overrides,
                        error = "Your rating could not be saved. Try again.")
                    if (pickerSessions == 0 && serial == id) { intents.clear(); committed.clear() }
                }
                result.completeExceptionally(failure)
            }
        }
        return result
    }

    /** Keep the immediate badge until the database observer catches up, avoiding a save-time flash. */
    fun reconcile(taste: List<Taste>) {
        val stored = taste.associate { catalogWorkKey(it.book) to it.verdict.takeIf { value -> value == "liked" || value == "disliked" } }
        synchronized(lock) {
        // A picker session owns its latest local intent, including an explicit clear tombstone.
        // Delayed database projections may acknowledge writes but cannot rewrite the next toggle's base.
        val remaining = mutable.value.overrides.filter { (key, value) ->
            value.pending || pickerSessions > 0 && intents.containsKey(key) || stored[key] != value.verdict
        }
        if (remaining.size != mutable.value.overrides.size) mutable.value = mutable.value.copy(overrides = remaining)
        }
    }

    fun dismissNotice() = synchronized(lock) { mutable.value = mutable.value.copy(undo = null, message = null) }
}
