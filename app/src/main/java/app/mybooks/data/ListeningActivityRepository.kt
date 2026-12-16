package app.mybooks.data

import app.mybooks.AudiobookApp
import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import app.mybooks.sources.catalogWorkKey
import app.mybooks.sources.discoveryBook
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class ListeningDay(val date: String, val durationMs: Long)
data class ListeningCompletion(val workKey: String, val day: String, val kind: String, val bookId: String? = null, val title: String = "", val completedAt: Long? = null, val sessionId: String? = null)
data class ListeningSession(val id: String, val bookId: String, val title: String, val startedAt: Long, val durationMs: Long, val day: String = "", val recordedHour: Int? = null)
data class ListeningActivityState(
    val trackingStartedAt: Long = 0,
    val enabled: Boolean = true,
    val trackingStartedDay: String = "",
    val days: List<ListeningDay> = emptyList(),
    val completions: List<ListeningCompletion> = emptyList(),
    val sessions: List<ListeningSession> = emptyList(),
    val error: String? = null,
)

enum class ListeningPeriod(val label: String) { WEEK("Last 7 days"), MONTH("Last 30 days"), SIX_MONTHS("Last 6 months"), TWELVE_MONTHS("Last 12 months"), YEAR("This year"), ALL("All retained") }
data class ListeningTotals(val durationMs: Long, val finishedWorks: Int)
fun listeningPeriodStart(period: ListeningPeriod, today: LocalDate): LocalDate? = when (period) {
    ListeningPeriod.WEEK -> today.minusDays(6)
    ListeningPeriod.MONTH -> today.minusDays(29)
    ListeningPeriod.SIX_MONTHS -> today.minusMonths(6).plusDays(1)
    ListeningPeriod.TWELVE_MONTHS -> today.minusMonths(12).plusDays(1)
    ListeningPeriod.YEAR -> today.withDayOfYear(1)
    ListeningPeriod.ALL -> null
}
fun listeningTotals(state: ListeningActivityState, period: ListeningPeriod, today: LocalDate): ListeningTotals {
    val start = listeningPeriodStart(period, today)?.toString()
    fun includes(day: String) = (start == null || day >= start) && day <= today.toString()
    return ListeningTotals(state.days.filter { includes(it.date) }.sumOf { it.durationMs },
        state.completions.filter { it.kind == "playback" && includes(it.day) }.map { it.workKey }.distinct().size)
}

/** Calendar buckets retain the listening-time date, including after timezone travel. */
data class ListeningBucket(val start: LocalDate, val end: LocalDate, val durationMs: Long)
fun listeningBuckets(state: ListeningActivityState, period: ListeningPeriod, today: LocalDate): List<ListeningBucket> {
    val start = listeningPeriodStart(period, today) ?: maxOf(today.minusMonths(12).plusDays(1),
        state.trackingStartedDay.takeIf { it.isNotBlank() }?.let(LocalDate::parse) ?: today.minusMonths(12).plusDays(1))
    if (start > today) return emptyList()
    return buildList {
        var cursor = start
        while (cursor <= today) {
            val end = minOf(today, when (period) {
                ListeningPeriod.WEEK -> cursor
                ListeningPeriod.MONTH -> cursor.plusDays(6)
                ListeningPeriod.SIX_MONTHS, ListeningPeriod.TWELVE_MONTHS, ListeningPeriod.YEAR, ListeningPeriod.ALL -> cursor.withDayOfMonth(1).plusMonths(1).minusDays(1)
            })
            add(ListeningBucket(cursor, end, state.days.filter { it.date >= cursor.toString() && it.date <= end.toString() }.sumOf { it.durationMs }))
            cursor = end.plusDays(1)
        }
    }
}

fun activityWorkKey(book: Book): String = if (book.author.isBlank() || book.author.equals("Unknown author", ignoreCase = true))
    "recording:${book.sourceId.orEmpty()}:${book.sourceBookId ?: book.id}" else catalogWorkKey(book.discoveryBook())

/** Split monotonic measured duration at the calendar boundaries captured at playback time. */
fun splitListeningDays(startedAt: Long, durationMs: Long, zone: ZoneId): List<ListeningDay> {
    if (durationMs <= 0) return emptyList()
    var cursor = Instant.ofEpochMilli(startedAt)
    var remaining = durationMs
    return buildList {
        while (remaining > 0) {
            val local = cursor.atZone(zone)
            val boundary = local.toLocalDate().plusDays(1).atStartOfDay(zone).toInstant()
            val size = minOf(remaining, java.time.Duration.between(cursor, boundary).toMillis().coerceAtLeast(1))
            add(ListeningDay(local.toLocalDate().toString(), size))
            remaining -= size
            cursor = cursor.plusMillis(size)
        }
    }
}

/** Local-only rolling 12-month ledger. A single IO actor owns pending intervals and database writes. */
class ListeningActivityRepository private constructor(context: Context) {
    private val database = ActivityDatabase(context.applicationContext)
    private val app = context.applicationContext as AudiobookApp
    private val mutable = MutableStateFlow(ListeningActivityState())
    val state: StateFlow<ListeningActivityState> = mutable
    private val rewardProgress = MutableStateFlow(FrogProgress())
    internal val frogProgress: StateFlow<FrogProgress> = rewardProgress
    private sealed interface Event {
        data class Interval(val bookId: String, val duration: Long, val startedAt: Long, val zone: ZoneId) : Event
        data class Complete(val id: String, val book: Book, val at: Long, val automatic: Boolean, val zone: ZoneId) : Event
        data object Refresh : Event
        data object Flush : Event
        data class Barrier(val done: CompletableDeferred<Unit>) : Event
        data class Clear(val at: Long, val done: CompletableDeferred<Unit>) : Event
        data class Enable(val enabled: Boolean) : Event
        data class RemoveCompletion(val ids: Set<String>) : Event
    }
    private val events = Channel<Event>(Channel.UNLIMITED)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private data class Slice(val session: String, val book: Book, val day: String, val start: Long, val hour: Int, var duration: Long)
    init {
        var awaiting: CompletableDeferred<Unit>? = null
        val writer = scope.launch(CoroutineExceptionHandler { _, _ -> /* Published and propagated below. */ }) {
            val db = database.writableDatabase
            val started = System.currentTimeMillis()
            db.execSQL("INSERT OR IGNORE INTO activity_meta (id, startedAt, enabled, startedDay) VALUES (1, ?, 1, ?)", arrayOf(started, LocalDate.now().toString()))
            var enabled = true
            db.rawQuery("SELECT enabled FROM activity_meta WHERE id=1", null).use { if (it.moveToFirst()) enabled = it.getInt(0) != 0 }
            var session = UUID.randomUUID().toString()
            var lastBook: String? = null
            var cachedBook: Book? = null
            var lastEnd = 0L
            val pending = mutableListOf<Slice>()
            val rewards = FrogRewards(app)
            var tally = FrogListeningTally()
            fun updateRewards() {
                rewards.credit(tally.progress)
                rewardProgress.value = tally.progress
            }
            fun publish(reloadTally: Boolean = false) {
                val snapshot = readState(db)
                if (reloadTally) {
                    tally = FrogListeningTally(snapshot)
                    updateRewards()
                }
                mutable.value = snapshot
            }
            // Capture milestones even when Profile is closed. Rebuild only at a retention
            // boundary or clear, otherwise use the writer's already committed changes.
            fun committed(previousDay: LocalDate?, update: () -> Unit) {
                if (previousDay != lastPrunedDay) return publish(reloadTally = true)
                val before = tally.progress
                update()
                if (before != tally.progress) updateRewards()
                if (mutable.subscriptionCount.value > 0) publish()
            }
            fun flush(closeSession: Boolean = false) {
                if (pending.isNotEmpty()) {
                    val previousDay = lastPrunedDay
                    db.beginTransaction()
                    try {
                        pending.forEach { slice ->
                            // One compact row per session/day/hour; measured intervals never fill playback pauses.
                            val id = "${slice.session}:${slice.day}:${slice.hour}"
                            db.insertWithOnConflict("activity_slices", null, ContentValues().apply {
                                put("id", id); put("session", slice.session); put("bookId", slice.book.id)
                                put("title", slice.book.title); put("day", slice.day); put("hour", slice.hour); put("startedAt", slice.start); put("durationMs", 0)
                            }, SQLiteDatabase.CONFLICT_IGNORE)
                            db.execSQL("UPDATE activity_slices SET durationMs=durationMs+? WHERE id=?", arrayOf(slice.duration, id))
                        }
                        prune(db)
                        db.setTransactionSuccessful()
                    } finally { db.endTransaction() }
                    committed(previousDay) { pending.forEach { tally.add(it.day, it.duration) } }
                    pending.clear()
                }
                if (closeSession) { lastBook = null; session = UUID.randomUUID().toString() }
            }
            prune(db); publish(reloadTally = true)
            for (event in events) when (event) {
                is Event.Interval -> if (enabled && event.duration > 0) {
                    if (cachedBook?.id != event.bookId) cachedBook = app.library.dao.book(event.bookId)
                    val book = cachedBook ?: continue
                    if (lastBook != book.id || event.startedAt - lastEnd !in -5_000L..30_000L) { flush(true); session = UUID.randomUUID().toString() }
                    var offset = 0L
                    splitListeningHours(event.startedAt, event.duration, event.zone).forEach { part ->
                        val prior = pending.lastOrNull()
                        if (prior != null && prior.session == session && prior.day == part.date && prior.hour == part.hour) prior.duration += part.durationMs
                        else pending += Slice(session, book, part.date, event.startedAt + offset, part.hour, part.durationMs)
                        offset += part.durationMs
                    }
                    lastBook = book.id; lastEnd = event.startedAt + event.duration
                    if (pending.sumOf { it.duration } >= 30_000) flush()
                }
                is Event.Complete -> if (enabled) {
                    flush()
                    val day = Instant.ofEpochMilli(event.at).atZone(event.zone).toLocalDate().toString()
                    // Automatic callbacks for the same session are idempotent. Manual changes are distinct dated acts.
                    val id = if (event.automatic) "automatic:$session:${event.book.id}" else event.id
                    val work = activityWorkKey(event.book)
                    val kind = if (event.automatic) "playback" else "manual"
                    val inserted = db.insertWithOnConflict("activity_completions", null, ContentValues().apply {
                        put("id", id); put("workKey", work); put("day", day)
                        put("kind", kind)
                        put("bookId", event.book.id); put("title", event.book.title)
                        put("completedAt", event.at); put("sessionId", session)
                    }, SQLiteDatabase.CONFLICT_IGNORE)
                    // Keep callback idempotency; the next interval starts a fresh replay session.
                    if (event.automatic && lastBook == event.book.id) lastBook = null
                    val previousDay = lastPrunedDay
                    prune(db)
                    committed(previousDay) { if (inserted != -1L) tally.finish(work, kind) }
                }
                is Event.RemoveCompletion -> { event.ids.forEach { db.delete("activity_completions", "id=? AND kind='manual'", arrayOf(it)) }; publish() }
                Event.Refresh -> publish()
                Event.Flush -> flush(true)
                is Event.Barrier -> { awaiting = event.done; flush(); publish(); event.done.complete(Unit); awaiting = null }
                is Event.Clear -> {
                    awaiting = event.done
                    pending.clear(); lastBook = null; session = UUID.randomUUID().toString()
                    db.beginTransaction()
                    try { db.delete("activity_slices", null, null); db.delete("activity_completions", null, null)
                        db.execSQL("UPDATE activity_meta SET startedAt=?, startedDay=? WHERE id=1", arrayOf(event.at, LocalDate.now().toString())); db.setTransactionSuccessful()
                    } finally { db.endTransaction() }
                    publish(reloadTally = true); event.done.complete(Unit); awaiting = null
                }
                is Event.Enable -> { flush(true); enabled = event.enabled
                    db.execSQL("UPDATE activity_meta SET enabled=? WHERE id=1", arrayOf(if (enabled) 1 else 0)); publish() }
            }
        }
        writer.invokeOnCompletion { failure ->
            if (failure != null) {
                awaiting?.completeExceptionally(failure)
                mutable.value = mutable.value.copy(error = "Listening activity could not be saved. Restart the app to retry.")
                events.close(failure)
                while (true) {
                    when (val queued = events.tryReceive().getOrNull() ?: break) {
                        is Event.Clear -> queued.done.completeExceptionally(failure)
                        is Event.Barrier -> queued.done.completeExceptionally(failure)
                        else -> Unit
                    }
                }
            }
        }
        scope.launch { mutable.subscriptionCount.collect { if (it > 0) events.trySend(Event.Refresh) } }
    }
    fun recordInterval(bookId: String, durationMs: Long, startedAt: Long, zone: ZoneId = ZoneId.systemDefault()) {
        events.trySend(Event.Interval(bookId, durationMs.coerceIn(0, 5_000), startedAt, zone))
    }
    fun recordCompletion(book: Book, automatic: Boolean, at: Long = System.currentTimeMillis()): String {
        val id = UUID.randomUUID().toString()
        events.trySend(Event.Complete(id, book, at, automatic, ZoneId.systemDefault())); return id
    }
    fun undoManualCompletions(ids: Set<String>) { events.trySend(Event.RemoveCompletion(ids)) }
    fun flush() { events.trySend(Event.Flush) }
    suspend fun checkpoint() { val done = CompletableDeferred<Unit>(); events.send(Event.Barrier(done)); done.await() }
    fun setEnabled(enabled: Boolean) { events.trySend(Event.Enable(enabled)) }
    suspend fun clear() { val done = CompletableDeferred<Unit>(); events.send(Event.Clear(System.currentTimeMillis(), done)); done.await() }
    private var lastPrunedDay: LocalDate? = null
    private fun prune(db: SQLiteDatabase) {
        val today = LocalDate.now()
        if (lastPrunedDay == today) return
        val oldest = today.minusMonths(12).plusDays(1).toString()
        db.delete("activity_slices", "day < ?", arrayOf(oldest)); db.delete("activity_completions", "day < ?", arrayOf(oldest))
        lastPrunedDay = today
    }
    private fun readState(db: SQLiteDatabase): ListeningActivityState {
        var started = 0L; var enabled = true; var startedDay = ""
        db.rawQuery("SELECT startedAt,enabled,startedDay FROM activity_meta WHERE id=1", null).use { if (it.moveToFirst()) { started = it.getLong(0); enabled = it.getInt(1) != 0; startedDay = it.getString(2) } }
        val days = buildList { db.rawQuery("SELECT day,SUM(durationMs) FROM activity_slices GROUP BY day ORDER BY day", null).use { while (it.moveToNext()) add(ListeningDay(it.getString(0), it.getLong(1))) } }
        val completions = buildList { db.rawQuery("SELECT workKey,day,kind,bookId,title,id,completedAt,sessionId FROM activity_completions", null).use { while (it.moveToNext()) add(ListeningCompletion(it.getString(0), it.getString(1), it.getString(2), it.getString(3) ?: legacyCompletionBookId(it.getString(5)), it.getString(4).orEmpty(), if (it.isNull(6)) null else it.getLong(6), it.getString(7) ?: legacyCompletionSessionId(it.getString(5)))) } }
        val sessions = buildList { db.rawQuery("SELECT session,bookId,title,startedAt,durationMs,day,hour FROM activity_slices ORDER BY startedAt DESC", null).use {
            while (it.moveToNext()) add(ListeningSession(it.getString(0), it.getString(1), it.getString(2), it.getLong(3), it.getLong(4), it.getString(5), if (it.isNull(6)) null else it.getInt(6)))
        } }
        return ListeningActivityState(trackingStartedAt = started, enabled = enabled, trackingStartedDay = startedDay, days = days, completions = completions, sessions = sessions)
    }
    companion object {
        @Volatile private var instance: ListeningActivityRepository? = null
        fun get(context: Context): ListeningActivityRepository = instance ?: synchronized(this) { instance ?: ListeningActivityRepository(context).also { instance = it } }
    }
}

internal class ActivityDatabase(context: Context, name: String = "listening-activity-v1.db") : SQLiteOpenHelper(context, name, null, 3) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE activity_meta(id INTEGER PRIMARY KEY,startedAt INTEGER NOT NULL,enabled INTEGER NOT NULL,startedDay TEXT NOT NULL)")
        db.execSQL("CREATE TABLE activity_slices(id TEXT PRIMARY KEY,session TEXT NOT NULL,bookId TEXT NOT NULL,title TEXT NOT NULL,day TEXT NOT NULL,startedAt INTEGER NOT NULL,durationMs INTEGER NOT NULL,hour INTEGER)")
        db.execSQL("CREATE INDEX activity_day ON activity_slices(day)")
        db.execSQL("CREATE TABLE activity_completions(id TEXT PRIMARY KEY,workKey TEXT NOT NULL,day TEXT NOT NULL,kind TEXT NOT NULL,bookId TEXT,title TEXT NOT NULL DEFAULT '',completedAt INTEGER,sessionId TEXT)")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 3) db.execSQL("ALTER TABLE activity_slices ADD COLUMN hour INTEGER")
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE activity_completions ADD COLUMN bookId TEXT")
            db.execSQL("ALTER TABLE activity_completions ADD COLUMN title TEXT NOT NULL DEFAULT ''")
            db.execSQL("ALTER TABLE activity_completions ADD COLUMN completedAt INTEGER")
            db.execSQL("ALTER TABLE activity_completions ADD COLUMN sessionId TEXT")
        }
    }
}
