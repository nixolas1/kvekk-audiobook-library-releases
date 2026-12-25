package app.mybooks.ui

import app.mybooks.data.Book
import app.mybooks.data.Follow
import app.mybooks.data.ReleaseState
import app.mybooks.sources.*
import java.time.LocalDate

/** A scheduled recording date never becomes an availability assertion. */
internal fun nextInlineRelease(state: ReleaseState, today: LocalDate, languageFilter: LanguageFilter = LanguageFilter()): ReleaseEntry? = state.entries
    .filter { languageFilter.allows(it.book) && it.key !in state.hidden }
    .filter { it.day?.let { day -> !day.isBefore(today) } == true && !it.available }
    .minByOrNull { it.day!! }
    ?: state.entries.filter { languageFilter.allows(it.book) && it.key !in state.hidden }
        .filter { isRecentRelease(it, today) }
        .maxByOrNull { it.day!! }

/** Named reasons use only their named seed. No popularity fallback may fill these shelves. */
internal fun forYouReasonShelves(candidates: List<CatalogBook>, saved: List<Book>, follows: List<Follow>, taste: List<Taste>, today: LocalDate = LocalDate.now(), market: String = "us"): List<PersonalShelf> {
    val negative = taste.filter { it.verdict != "liked" }.map { catalogWorkKey(it.book) }.toSet()
    val excluded = saved.map { catalogWorkKey(it.discoveryBook()) }.toSet() + negative
    val liked = taste.firstOrNull { it.verdict == "liked" }?.book
    val finished = saved.filter { it.finished && catalogWorkKey(it.discoveryBook()) !in negative }.maxByOrNull { it.lastPlayedAt }?.discoveryBook()
    val anchor = liked ?: finished
    val causal = anchor?.let { seed ->
        val rows = PersonalDiscovery.rank(candidates, emptyList(), emptyList(), emptyList(), seed)
            .filter { catalogWorkKey(it.group.book) !in excluded }.take(6)
            .map { PersonalRow(it.group, it.reason, "New to your library", it.group.book.series.orEmpty()) }
        PersonalShelf("Because you ${if (liked != null) "liked" else "finished"} ${seed.title}", rows)
            .takeIf { rows.isNotEmpty() }
    }
    // Filter before work grouping: another source's publication date cannot date an Audible recording.
    val audible = candidates.filter { hasReleaseProvenance(it, market) && it.releaseDate?.let { date ->
        runCatching { LocalDate.parse(date) }.getOrNull()?.let { !it.isAfter(today) && !it.isBefore(today.minusMonths(2)) }
    } == true }
    val recent = PersonalDiscovery.releases(audible, saved, follows, today)
        .filter { catalogWorkKey(it.group.book) !in excluded }.take(6)
        .mapNotNull { pick ->
            audibleRelevance(pick.group.book, saved, follows)?.let { reason ->
                PersonalRow(pick.group, reason, "", pick.group.book.series.orEmpty())
            }
        }
    return listOfNotNull(causal, PersonalShelf("New from Audible", recent).takeIf { recent.isNotEmpty() })
}

/** Name the matching input instead of repeating the recording date shown by the row. */
internal fun audibleRelevance(book: CatalogBook, saved: List<Book>, follows: List<Follow>): String? {
    discoveryFollows(follows).firstOrNull { it.kind in setOf("author", "series") && matchesDiscoveryTarget(book, it) }
        ?.let { return "You follow ${it.name}" }
    val series = discoverySeries(book.series)
    if (series != null && saved.any { discoveryName(discoverySeries(it.series).orEmpty()) == discoveryName(series) }) {
        return "$series is in your library"
    }
    saved.firstOrNull { PersonalDiscovery.hasListened(it) && matchesDiscoveryTarget(book, DiscoveryTarget("author", it.author)) }
        ?.let { return "You've listened to ${it.author}" }
    return null
}

/** Apply to retained rows too, so a settings change takes effect before ranking finishes. */
internal fun PersonalPage.filterLanguages(filter: LanguageFilter): PersonalPage = if (!filter.active) this else copy(
    shelves = shelves.mapNotNull { shelf ->
        if (shelf.title == "Already on your shelf") return@mapNotNull shelf
        val rows = shelf.rows.mapNotNull { row ->
            listOf(row.group).filterLanguages(filter).firstOrNull()?.let { row.copy(group = it) }
        }
        shelf.copy(rows = rows).takeIf { rows.isNotEmpty() }
    },
)
