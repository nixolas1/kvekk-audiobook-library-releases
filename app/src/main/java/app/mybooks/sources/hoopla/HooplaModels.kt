package app.mybooks.sources.hoopla

import app.mybooks.playback.AudioChapter
import app.mybooks.playback.ChapterBuilder
import app.mybooks.sources.CatalogBook
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToLong

/** Validation and canonical URL helpers for Hoopla Digital identifiers and assets. */
internal object HooplaIds {
    val TITLE_ID_REGEX = Regex("[A-Za-z0-9._-]{1,64}")
    val ART_KEY_REGEX = Regex("[A-Za-z0-9._-]{1,120}")
    val MEDIA_KEY_REGEX = Regex("[A-Za-z0-9._-]{1,160}")
    val SAFE_ID_REGEX = Regex("[A-Za-z0-9._-]{1,120}")
    private val ISO_DATE_PREFIX = Regex("""^(\d{4}-\d{2}-\d{2}).*""")

    fun isValidTitleId(value: String?): Boolean = !value.isNullOrBlank() && TITLE_ID_REGEX.matches(value.trim())

    fun isValidMediaKey(value: String?): Boolean = !value.isNullOrBlank() && MEDIA_KEY_REGEX.matches(value.trim())

    fun isValidSafeId(value: String?): Boolean = !value.isNullOrBlank() && SAFE_ID_REGEX.matches(value.trim())

    fun coverUrl(artKey: String?): String? {
        val key = artKey?.trim()?.takeIf { ART_KEY_REGEX.matches(it) } ?: return null
        return "https://marvel-b1-cdn.bc0a.com/f00000000280066/cover.hoopladigital.com/${key}_540.jpeg"
    }

    fun productUrl(titleId: String): String {
        val clean = titleId.trim()
        require(isValidTitleId(clean)) { "Invalid Hoopla title identifier." }
        return "https://www.hoopladigital.com/audiobook/-/$clean"
    }

    fun canonicalProduct(raw: String): String? {
        val url = raw.toHttpUrlOrNull() ?: return null
        if (!url.isHttps || url.host != "www.hoopladigital.com" || url.port != 443 ||
            url.username.isNotEmpty() || url.password.isNotEmpty()
        ) return null
        val match = Regex("""^/audiobook/[^/]+/([A-Za-z0-9._-]{1,64})/?$""").matchEntire(url.encodedPath) ?: return null
        return productUrl(match.groupValues[1])
    }

    fun dashManifestUrl(mediaKey: String): String {
        val clean = mediaKey.trim()
        require(isValidMediaKey(clean)) { "Invalid Hoopla media key." }
        return "https://dash.hoopladigital.com/$clean/Manifest.mpd"
    }

    fun normalizeReleaseDate(raw: String?): String? {
        val trimmed = raw?.trim()?.takeIf(String::isNotBlank) ?: return null
        val match = ISO_DATE_PREFIX.matchEntire(trimmed) ?: return null
        val candidate = match.groupValues[1]
        return runCatching { LocalDate.parse(candidate); candidate }.getOrNull()
    }

    fun formatDueDate(raw: String?): String? {
        val trimmed = raw?.trim()?.takeIf(String::isNotBlank) ?: return null
        val date = runCatching { OffsetDateTime.parse(trimmed).toLocalDate() }.getOrNull()
            ?: normalizeReleaseDate(trimmed)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            ?: return null
        return date.format(DateTimeFormatter.ofPattern("MMM d", Locale.US))
    }

    fun cleanText(raw: String?): String? = raw?.trim()?.takeIf { it.isNotBlank() && !it.equals("null", ignoreCase = true) }
}

internal data class HooplaKind(val id: String, val name: String) {
    val isAudiobook: Boolean get() = name.equals("AUDIOBOOK", ignoreCase = true) || id == "8"
}

internal data class HooplaGenre(val id: String, val name: String)

internal data class HooplaChapter(
    val chapter: String?,
    val title: String,
    val startSeconds: Double,
    val durationSeconds: Double,
    val ordinal: Int,
) {
    fun toAudioChapter(fallbackIndex: Int, nextStartMs: Long? = null): AudioChapter {
        val startMs = (startSeconds * 1000.0).roundToLong().coerceAtLeast(0L)
        val durationMs = (durationSeconds * 1000.0).roundToLong().coerceAtLeast(0L)
        val endMs = when {
            durationMs > 0L -> startMs + durationMs
            nextStartMs != null && nextStartMs > startMs -> nextStartMs
            else -> null
        }
        val cleaned = ChapterBuilder.cleanTitle(title)
            .ifBlank { ChapterBuilder.cleanTitle(chapter).takeIf { it.isNotBlank() }?.let { "Chapter $it" }.orEmpty() }
            .ifBlank { "Chapter ${fallbackIndex + 1}" }
        return AudioChapter(title = cleaned, trackIndex = 0, startMs = startMs, endMs = endMs)
    }
}

internal data class HooplaCirculation(
    val id: String,
    val borrowedDate: String?,
    val dueDate: String?,
    val isRenewable: Boolean,
    val licenseType: String?,
    val patronId: String?,
) {
    fun availabilityLabel(): String =
        HooplaIds.formatDueDate(dueDate)?.let { "Borrowed · due $it" } ?: "Borrowed"
}

internal data class HooplaRemainingBorrows(
    val borrowsRemaining: Int? = null,
    val borrowsRemainingMessage: String? = null,
    val flexBorrowsRemaining: Int? = null,
    val flexBorrowsRemainingMessage: String? = null,
    val instantBorrowsRemaining: Int? = null,
    val instantBorrowsRemainingMessage: String? = null,
) {
    fun summaryLine(): String? {
        val counts = listOfNotNull(
            (instantBorrowsRemaining ?: borrowsRemaining)?.let { "$it instant" },
            flexBorrowsRemaining?.let { "$it flex" },
        )
        if (counts.isNotEmpty()) return "${counts.joinToString(" · ")} borrows remaining"
        return listOfNotNull(
            HooplaIds.cleanText(instantBorrowsRemainingMessage),
            HooplaIds.cleanText(borrowsRemainingMessage),
            HooplaIds.cleanText(flexBorrowsRemainingMessage),
        ).distinct().joinToString(" · ").takeIf(String::isNotBlank)
    }
}

internal data class HooplaPatron(
    val id: String,
    val libraryId: String?,
    val libraryName: String,
)

internal data class HooplaUser(
    val userId: String,
    val email: String?,
    val patrons: List<HooplaPatron>,
)

internal data class HooplaAccountSession(
    val token: String,
    val userId: String,
    val email: String?,
    val patrons: List<HooplaPatron>,
    val activePatronId: String,
    val deviceId: String,
) {
    val activePatron: HooplaPatron?
        get() = patrons.firstOrNull { it.id == activePatronId } ?: patrons.firstOrNull()

    override fun toString(): String =
        "HooplaAccountSession(userId=$userId, activePatronId=$activePatronId, patrons=${patrons.size})"
}

internal data class HooplaTitle(
    val id: String,
    val title: String,
    val subtitle: String? = null,
    val synopsis: String? = null,
    val artKey: String? = null,
    val status: String? = null,
    val licenseType: String? = null,
    val abridged: Boolean = false,
    val releaseDate: String? = null,
    val year: Int? = null,
    val isbn: String? = null,
    val durationSeconds: Long = 0L,
    val mediaKey: String? = null,
    val kind: HooplaKind? = null,
    val authors: List<String> = emptyList(),
    val readers: List<String> = emptyList(),
    val publisher: String? = null,
    val series: List<String> = emptyList(),
    val lendingMessage: String? = null,
    val chapters: List<HooplaChapter> = emptyList(),
    val circulation: HooplaCirculation? = null,
) {
    fun toAudioChapters(): List<AudioChapter> {
        if (chapters.isEmpty()) return emptyList()
        val ordered = chapters.sortedWith(compareBy<HooplaChapter> { it.ordinal }.thenBy { it.startSeconds })
        return ordered.mapIndexed { index, chapter ->
            val nextStart = ordered.getOrNull(index + 1)?.let { (it.startSeconds * 1000.0).roundToLong().coerceAtLeast(0L) }
            chapter.toAudioChapter(index, nextStart)
        }
    }

    fun toCatalogBook(authenticated: Boolean): CatalogBook {
        val descriptionParts = listOfNotNull(
            subtitle?.takeIf { it.isNotBlank() && synopsis?.startsWith(it, ignoreCase = true) != true },
            synopsis?.takeIf(String::isNotBlank),
        )
        val availability = if (!authenticated) null else circulation?.availabilityLabel()
            ?: licenseAvailabilityLabel(licenseType)
        val tags = buildList {
            if (abridged) add("Abridged")
            publisher?.takeIf(String::isNotBlank)?.let { add(it) }
        }
        return CatalogBook(
            sourceId = HooplaSource.ID,
            id = id,
            title = title,
            author = authors.joinToString(", ").ifBlank { "Unknown author" },
            description = descriptionParts.joinToString("\n\n"),
            coverUrl = HooplaIds.coverUrl(artKey),
            series = series.firstOrNull(),
            tags = tags,
            durationMs = (durationSeconds.coerceAtLeast(0L)) * 1000L,
            releaseDate = HooplaIds.normalizeReleaseDate(releaseDate)
                ?: year?.takeIf { it in 1900..2100 }?.let { "$it-01-01" },
            narrator = readers.joinToString(", ").takeIf(String::isNotBlank),
            availabilityLabel = availability,
            sourceUrl = HooplaIds.productUrl(id),
            isbn = isbn,
        )
    }

    fun toBorrowedBook(): HooplaBorrowedBook? {
        val active = circulation ?: return null
        return HooplaBorrowedBook(
            id = id,
            title = title,
            subtitle = subtitle,
            artKey = artKey,
            authors = authors,
            readers = readers,
            series = series,
            isbn = isbn,
            releaseDate = releaseDate,
            durationSeconds = durationSeconds,
            licenseType = licenseType ?: active.licenseType,
            status = status,
            mediaKey = mediaKey,
            circulation = active,
            chapters = chapters,
        )
    }

    companion object {
        fun licenseAvailabilityLabel(rawLicenseType: String?): String? = when (rawLicenseType?.trim()?.uppercase(Locale.ROOT)) {
            "PPU", "INSTANT" -> "Instant borrow"
            "EST", "FLEX" -> "Flex borrow"
            else -> null
        }

        fun isBorrowableLicenseType(rawLicenseType: String?): Boolean =
            rawLicenseType?.trim()?.uppercase(Locale.ROOT) in setOf("PPU", "INSTANT", "EST", "FLEX")
    }
}

internal data class HooplaBorrowedBook(
    val id: String,
    val title: String,
    val subtitle: String? = null,
    val artKey: String? = null,
    val authors: List<String> = emptyList(),
    val readers: List<String> = emptyList(),
    val series: List<String> = emptyList(),
    val isbn: String? = null,
    val releaseDate: String? = null,
    val durationSeconds: Long = 0L,
    val licenseType: String? = null,
    val status: String? = null,
    val mediaKey: String? = null,
    val circulation: HooplaCirculation,
    val chapters: List<HooplaChapter> = emptyList(),
) {
    fun toCatalogBook(): CatalogBook = CatalogBook(
        sourceId = HooplaSource.ID,
        id = id,
        title = title,
        author = authors.joinToString(", ").ifBlank { "Unknown author" },
        description = subtitle.orEmpty(),
        coverUrl = HooplaIds.coverUrl(artKey),
        series = series.firstOrNull(),
        durationMs = (durationSeconds.coerceAtLeast(0L)) * 1000L,
        releaseDate = HooplaIds.normalizeReleaseDate(releaseDate),
        narrator = readers.joinToString(", ").takeIf(String::isNotBlank),
        availabilityLabel = circulation.availabilityLabel(),
        sourceUrl = HooplaIds.productUrl(id),
        isbn = isbn,
    )
}

internal data class HooplaSearchResponse(val found: Int, val titles: List<HooplaTitle>)

internal data class HooplaCurrentlyBorrowedResponse(
    val borrowed: List<HooplaBorrowedBook>,
    val remainingBorrows: HooplaRemainingBorrows?,
)

internal data class HooplaMetadataCache(
    val borrowed: List<HooplaBorrowedBook>,
    val remainingBorrows: HooplaRemainingBorrows?,
    val chaptersByTitleId: Map<String, List<HooplaChapter>>,
    val updatedAtMs: Long,
)

internal data class HooplaPlaybackGrant(
    val titleId: String,
    val mediaKey: String,
    val circulationId: String,
    val patronId: String,
    val upfrontAuthToken: String,
    val licenseUrl: String,
    val expiresAtMs: Long,
) {
    override fun toString(): String =
        "HooplaPlaybackGrant(titleId=$titleId, circulationId=$circulationId, expiresAtMs=$expiresAtMs)"
}
