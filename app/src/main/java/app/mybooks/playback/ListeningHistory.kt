package app.mybooks.playback

import android.content.Context
import app.mybooks.data.Book
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

@Serializable
data class HistoryPosition(val trackIndex: Int, val positionMs: Long, val chapter: String = "")

@Serializable
data class ListeningEvent(
    val id: String = UUID.randomUUID().toString(), val bookId: String, val action: String,
    val occurredAt: Long = System.currentTimeMillis(), val trackIndex: Int, val positionMs: Long,
    val chapter: String, val remainingMs: Long? = null,
    val before: HistoryPosition? = null,
)

internal val ListeningEvent.returnPosition: HistoryPosition
    get() = before ?: HistoryPosition(trackIndex, positionMs, chapter)

/** Unknown files never produce a misleading whole-book remaining time. */
internal fun historyRemaining(book: Book, trackIndex: Int, positionMs: Long, currentDurationMs: Long): Long? {
    if (trackIndex !in book.tracks.indices) return null
    val remainingTracks = book.tracks.drop(trackIndex).mapIndexed { offset, track ->
        if (offset == 0 && currentDurationMs > 0) currentDurationMs else track.durationMs
    }
    if (remainingTracks.any { it <= 0 }) return null
    return (remainingTracks.sum() - positionMs).coerceAtLeast(0)
}

/** One bounded local journal, independent of audio files and the service lifecycle. */
class ListeningHistory private constructor(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("listening_history", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }
    /** Essential writes finish even when the MediaSession service is torn down. */
    internal val persistenceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val removed = prefs.getStringSet("removed", emptySet()).orEmpty().toMutableSet()
    private val generations = runCatching {
        json.decodeFromString<Map<String, Long>>(prefs.getString("generations", "{}") ?: "{}")
    }.getOrDefault(emptyMap()).toMutableMap()
    private val mutable = MutableStateFlow(runCatching {
        json.decodeFromString<List<ListeningEvent>>(prefs.getString("events", "[]") ?: "[]").takeLast(MAX_EVENTS)
    }.getOrDefault(emptyList()))
    val events = mutable.asStateFlow()
    private val completed = MutableStateFlow(prefs.getString("pending_completion", null))
    val completedBookId = completed.asStateFlow()

    /** Capture when an event happens, not when its asynchronous write finally runs. */
    @Synchronized internal fun generation(bookId: String): Long? = if (bookId in removed) null else generations[bookId] ?: 0

    /** A deliberate new listen can reopen a restored book, without accepting events from its old lifetime. */
    @Synchronized fun beginPlayback(bookId: String) {
        if (!removed.remove(bookId)) return
        generations[bookId] = (generations[bookId] ?: 0) + 1
        prefs.edit().putStringSet("removed", removed.toSet()).putString("generations", json.encodeToString(generations)).apply()
    }

    @Synchronized fun append(event: ListeningEvent, expectedGeneration: Long? = generation(event.bookId)) {
        if (expectedGeneration == null || generation(event.bookId) != expectedGeneration) return
        val next = (mutable.value + event).takeLast(MAX_EVENTS)
        prefs.edit().putString("events", json.encodeToString(next)).apply()
        mutable.value = next
    }
    /** Optional metadata can refine an existing event, but can never recreate a removed event. */
    @Synchronized internal fun updateChapter(eventId: String, chapter: String, expectedGeneration: Long, beforeChapter: String? = null) {
        val event = mutable.value.firstOrNull { it.id == eventId } ?: return
        if (generation(event.bookId) != expectedGeneration) return
        val updated = event.copy(chapter = chapter.ifBlank { event.chapter },
            before = event.before?.let { it.copy(chapter = beforeChapter?.takeIf(String::isNotBlank) ?: it.chapter) })
        if (updated == event) return
        val next = mutable.value.map { if (it.id == eventId) updated else it }
        prefs.edit().putString("events", json.encodeToString(next)).apply()
        mutable.value = next
    }
    @Synchronized fun complete(bookId: String, expectedGeneration: Long? = generation(bookId)) {
        if (expectedGeneration == null || generation(bookId) != expectedGeneration) return
        prefs.edit().putString("pending_completion", bookId).apply()
        completed.value = bookId
    }
    @Synchronized fun acknowledgeCompletion(bookId: String) {
        if (completed.value != bookId) return
        prefs.edit().remove("pending_completion").apply()
        completed.value = null
    }
    @Synchronized fun removeBook(bookId: String) {
        removed.add(bookId)
        generations[bookId] = (generations[bookId] ?: 0) + 1
        val next = mutable.value.filterNot { it.bookId == bookId }
        prefs.edit().putString("events", json.encodeToString(next))
            .putStringSet("removed", removed.toSet()).putString("generations", json.encodeToString(generations)).apply()
        mutable.value = next
        acknowledgeCompletion(bookId)
    }
    companion object {
        const val MAX_EVENTS = 2000
        @Volatile private var instance: ListeningHistory? = null
        fun get(context: Context): ListeningHistory = instance ?: synchronized(this) {
            instance ?: ListeningHistory(context).also { instance = it }
        }
    }
}
