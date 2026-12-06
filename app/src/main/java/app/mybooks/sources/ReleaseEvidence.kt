package app.mybooks.sources

import app.mybooks.data.Book
import app.mybooks.data.Follow
import app.mybooks.sources.audible.AudibleMarkets
import java.net.URI
import java.time.LocalDate
import java.time.YearMonth
import kotlinx.serialization.Serializable

@Serializable
enum class ReleaseDatePrecision { DAY, MONTH, UNKNOWN, REMOVED }

/** Provider evidence stays with one recording and market. A scheduled day is not availability. */
@Serializable
data class ReleaseEntry(
    val key: String,
    val workKey: String,
    val book: CatalogBook,
    val region: String,
    val date: String?,
    val precision: ReleaseDatePrecision,
    val reason: String,
    val explicitFollow: Boolean,
    val checkedAt: Long,
    val available: Boolean = false,
    val releaseZone: String? = null,
    val attribution: String = book.sourceId,
) {
    val day: LocalDate? get() = if (precision == ReleaseDatePrecision.DAY) date?.let { runCatching { LocalDate.parse(it) }.getOrNull() } else null
}

fun releasePrecision(date: String?): ReleaseDatePrecision = when {
    date == null -> ReleaseDatePrecision.UNKNOWN
    runCatching { LocalDate.parse(date) }.isSuccess -> ReleaseDatePrecision.DAY
    runCatching { YearMonth.parse(date) }.isSuccess -> ReleaseDatePrecision.MONTH
    else -> ReleaseDatePrecision.UNKNOWN
}

fun releaseEntries(candidates: List<CatalogBook>, saved: List<Book>, follows: List<Follow>, region: String, checkedAt: Long): List<ReleaseEntry> {
    val explicit = discoveryFollows(follows).filter { it.kind == "author" || it.kind == "series" }
    val listenedBooks = saved.filter(PersonalDiscovery::hasListened)
    val listenedAuthors = listenedBooks.flatMap { LocalRecommender.authorsOf(it.author) }.map(::discoveryName).filter { it.isNotBlank() && it != "unknown author" }.toSet()
    return candidates.asSequence()
        .filter { hasReleaseProvenance(it, region) }
        .distinctBy { it.sourceId to it.id }
        .mapNotNull { book ->
            val follow = explicit.firstOrNull { matchesDiscoveryTarget(book, it) }
            val listened = LocalRecommender.authorsOf(book.author).any { discoveryName(it) in listenedAuthors }
            if (follow == null && !listened) return@mapNotNull null
            ReleaseEntry("${book.sourceId}:${book.id}:$region", catalogWorkKey(book), book.copy(audioUrl = null), region,
                book.releaseDate, releasePrecision(book.releaseDate),
                follow?.let { "Following ${it.name}" } ?: "An author you listened to", follow != null, checkedAt)
        }.toList()
}

/** Only this adapter currently carries verifiable recording-and-market release evidence.
 * Plugin/publication dates stay out until their adapter supplies equivalent provenance. */
fun hasReleaseProvenance(book: CatalogBook, region: String): Boolean {
    val market = AudibleMarkets.byId(region) ?: return false
    return book.sourceId == "audible" && runCatching { URI(book.sourceUrl ?: "").host == market.storeHost }.getOrDefault(false)
}
