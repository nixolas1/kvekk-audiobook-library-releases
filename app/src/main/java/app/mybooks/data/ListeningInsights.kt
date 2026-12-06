package app.mybooks.data

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

data class ListeningBookActivity(
    val bookId: String, val title: String, val durationMs: Long,
    val sessionCount: Int, val activeDays: Int, val lastDay: LocalDate,
)
data class FinishedListeningBook(
    val workKey: String, val title: String, val bookId: String?, val finishedDay: LocalDate,
    val calendarDays: Long?, val sessionCount: Int, val durationMs: Long,
)
data class ListeningInsights(
    val finishedBooks: List<FinishedListeningBook>, val activity: List<ListeningBookActivity>,
    val averageDaysToFinish: Double?, val averageSessionsPerBook: Double?,
)

/** v1 automatic completion IDs encode the UUID session followed by the full recording ID. */
internal fun legacyCompletionBookId(id: String): String? =
    id.takeIf { it.startsWith("automatic:") && it.length > 47 && it[46] == ':' }?.substring(47)?.takeIf { it.isNotBlank() }

internal fun ListeningSession.calendarDay(): LocalDate = day.takeIf { it.isNotBlank() }?.let(LocalDate::parse)
    ?: Instant.ofEpochMilli(startedAt).atZone(ZoneId.systemDefault()).toLocalDate()

internal fun legacyCompletionSessionId(id: String): String? =
    id.takeIf { legacyCompletionBookId(it) != null }?.substring(10, 46)

/** Selected-period activity; finish spans use all retained sessions, even before the selection. */
fun listeningInsights(state: ListeningActivityState, books: List<Book>, period: ListeningPeriod, today: LocalDate): ListeningInsights {
    val start = listeningPeriodStart(period, today)
    fun includes(day: LocalDate) = (start == null || day >= start) && day <= today
    val booksById = books.associateBy { it.id }
    val bookIdsByWork = books.groupBy(::activityWorkKey).mapValues { (_, rows) -> rows.map { it.id } }
    val sessions = state.sessions.filter { it.durationMs > 0 }.map { DatedSession(it, it.calendarDay()) }.filter { it.day <= today }
    val sessionsByBook = sessions.groupBy { it.session.bookId }
    val sessionEndTimes = sessions.groupBy { it.session.id }.mapValues { (_, rows) -> rows.maxOf { it.session.startedAt + it.session.durationMs } }
    val activity = sessions.filter { includes(it.day) }.groupBy { it.session.bookId }.map { (id, rows) ->
        ListeningBookActivity(id, booksById[id]?.title ?: rows.maxBy { it.session.startedAt }.session.title,
            rows.sumOf { it.session.durationMs }, rows.map { it.session.id }.distinct().size,
            rows.map { it.day }.distinct().size, rows.maxOf { it.day })
    }.sortedWith(compareByDescending<ListeningBookActivity> { it.durationMs }.thenBy { it.title })
    val completionHistories = state.completions.filter { it.kind == "playback" }
        .map { DatedCompletion(it, LocalDate.parse(it.day)) }.filter { it.day <= today }
        .groupBy { it.completion.workKey }
    val finished = completionHistories.mapNotNull { (key, history) ->
        val ordered = history.sortedWith(compareBy<DatedCompletion> { it.day }.thenBy { it.completion.completedAt ?: sessionEndTimes[it.completion.sessionId] ?: Long.MIN_VALUE })
        val selected = ordered.lastOrNull { includes(it.day) } ?: return@mapNotNull null
        val completion = selected.completion
        val prior = ordered.takeWhile { it !== selected }.lastOrNull()
        val ids = (bookIdsByWork[key].orEmpty() + history.mapNotNull { it.completion.bookId }).toSet()
        val candidates = ids.flatMap { sessionsByBook[it].orEmpty() }
        val finishSessionStart = completion.sessionId?.let { id -> candidates.filter { it.session.id == id }.minOfOrNull { it.session.startedAt } }
        val priorSessionEnd = prior?.completion?.sessionId?.let { id -> candidates.filter { it.session.id == id }.maxOfOrNull { it.session.startedAt + it.session.durationMs } }
        val measured = candidates.filter { row ->
            val upper = when {
                completion.completedAt != null -> row.session.startedAt < completion.completedAt
                finishSessionStart != null -> row.session.id == completion.sessionId || row.session.startedAt < finishSessionStart
                else -> row.day <= selected.day
            }
            val lower = when {
                prior == null -> true
                prior.completion.completedAt != null -> row.session.startedAt >= prior.completion.completedAt && row.session.id != prior.completion.sessionId
                priorSessionEnd != null -> row.session.startedAt >= priorSessionEnd && row.session.id != prior.completion.sessionId
                else -> row.day > prior.day
            }
            upper && lower
        }
        val first = measured.minOfOrNull { it.day }
        val id = completion.bookId ?: measured.maxByOrNull { it.session.startedAt }?.session?.bookId ?: ids.firstOrNull()
        val title = completion.title.ifBlank { booksById[id]?.title ?: measured.maxByOrNull { it.session.startedAt }?.session?.title ?: "Removed book" }
        FinishedListeningBook(key, title, id, selected.day, first?.let { (ChronoUnit.DAYS.between(it, selected.day) + 1).coerceAtLeast(1) },
            measured.map { it.session.id }.distinct().size, measured.sumOf { row ->
                completion.completedAt?.let { (it - row.session.startedAt).coerceIn(0, row.session.durationMs) } ?: row.session.durationMs
            })
    }.sortedByDescending { it.finishedDay }
    val known = finished.filter { it.calendarDays != null }
    return ListeningInsights(finished, activity,
        known.takeIf { it.isNotEmpty() }?.map { it.calendarDays!!.toDouble() }?.average(),
        known.takeIf { it.isNotEmpty() }?.map { it.sessionCount.toDouble() }?.average())
}

private data class DatedSession(val session: ListeningSession, val day: LocalDate)
private data class DatedCompletion(val completion: ListeningCompletion, val day: LocalDate)
