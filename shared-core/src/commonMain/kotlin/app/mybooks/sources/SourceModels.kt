package app.mybooks.sources

/**
 * A book candidate returned by a source. [audioUrl] and [audioKind] are only a *reference*
 * the source offers (see [AcquisitionPlanner]); nothing in this package downloads audio.
 *
 * [series] is display text, `"Name #label"` when the source reports a position.
 * [tags] are source-supplied genre/tag labels, unvalidated; see [BookProfile] before ranking on them.
 */
@kotlinx.serialization.Serializable
data class CatalogBook(
    val sourceId: String,
    val id: String,
    val title: String,
    val author: String,
    val description: String = "",
    val coverUrl: String? = null,
    val series: String? = null,
    val audioUrl: String? = null,
    val audioKind: String? = null,
    val tags: List<String> = emptyList(),
    /** 0 = unknown. */
    val durationMs: Long = 0,
    val sizeBytes: Long = 0,
    /** ISO yyyy-MM-dd, null = unknown. */
    val releaseDate: String? = null,
    val narrator: String? = null,
    /** Source-supplied availability text such as "Available to borrow now"; null = unknown. */
    val availabilityLabel: String? = null,
    /** Source-supplied display price such as "USD 7.99"; null = unknown or free. */
    val priceLabel: String? = null,
    /** Goodreads work rating, when verified for this exact title and author; never inferred from an edition. */
    val goodreadsRating: Double? = null,
    val goodreadsRatingCount: Int? = null,
    val goodreadsUrl: String? = null,
    /** Audible overall rating for this exact ASIN and marketplace, never another recording. */
    val audibleRating: Double? = null,
    val audibleRatingCount: Int? = null,
    val audibleUrl: String? = null,
    /** Exact source landing page for this recording, independent of ratings. */
    val sourceUrl: String? = null,
    val language: String? = null,
    /** ISO yyyy-MM-dd upload date; distinct from the recording's release date. */
    val uploadDate: String? = null,
    /** Source-reported seed count: null = unknown, zero = no seeders. */
    val seeders: Int? = null,
    /** Validated edition ISBN when explicitly supplied by its bibliographic provider. */
    val isbn: String? = null,
    /** Optional public sample for this exact recording; never used by acquisition or library audio. */
    val preview: AudioPreview? = null,
    /** Attributed provider recommendations for this recording; an absent list emits no section. */
    val booksellerRecommendations: List<BooksellerRecommendation> = emptyList(),
    /** Exact-page public ABB facts; checked again before comparison, never a library identity. */
    val abbEvidence: AbbRecordingEvidence? = null,
    /** Public queue facts for this exact Libby library/title; retained by catalog caches. */
    val libbyAvailability: LibbyCatalogAvailability? = null,
    /** Epoch millis of the provider's purchase instant for an owned library row; null = unknown, never inferred. */
    val purchasedAt: Long? = null,
)

data class SourceInfo(
    val id: String,
    val name: String,
    val description: String,
    val builtIn: Boolean,
)

/** What an installed source asks for; shown to the user before install/update. */
data class SourcePermissions(
    val domains: List<String>,
    val capabilities: List<String>,
    val allowsExternalImages: Boolean = false,
)

object AudioKinds {
    const val HTTP = "http"
    const val HLS = "hls"
    const val DASH = "dash"
    const val TORRENT = "torrent"
    val all = setOf(HTTP, HLS, DASH, TORRENT)
}

enum class StreamFormat { HLS, DASH }

/** A transport input for the core transfer engines. Plans never carry credentials. */
sealed interface TransferItem {
    val sourceId: String

    /** Opaque source reference. Credentials, signed URLs and audio keys are resolved only inside the queue. */
    data class ProtectedAudio(override val sourceId: String, val locator: String) : TransferItem

    data class HttpFile(
        override val sourceId: String,
        val url: String,
        val displayName: String? = null,
        val contentType: String? = null,
        val expectedBytes: Long? = null,
        val sha256: String? = null,
    ) : TransferItem

    /** At least one of [magnetUri] / [torrentUrl]. [infoHash] is lowercase hex or uppercase base32; empty when only a .torrent URL is known. */
    data class Torrent(
        override val sourceId: String,
        val infoHash: String,
        val magnetUri: String? = null,
        val torrentUrl: String? = null,
        val suggestedFileHints: List<String> = emptyList(),
    ) : TransferItem

    data class Stream(
        override val sourceId: String,
        val manifestUrl: String,
        val format: StreamFormat,
    ) : TransferItem
}

/** Result of resolving a book into something the core can act on. */
sealed interface AcquisitionPlan {
    /** [locator] is an opaque, credential-free reference to re-resolve the item later. */
    data class Ready(val items: List<TransferItem>, val locator: String) : AcquisitionPlan
    data class Pending(val remoteJobId: String, val progress: Float?, val pollAfterSeconds: Int?) : AcquisitionPlan
    data class ExternalAction(val url: String, val label: String) : AcquisitionPlan
    data class Unavailable(val reason: String, val retryable: Boolean) : AcquisitionPlan
}

/** Source-scoped catalog facts, never account-specific queue positions. */
@kotlinx.serialization.Serializable
data class LibbyCatalogAvailability(
    val libraryKey: String,
    val titleId: String,
    val holdsCount: Int? = null,
    val estimatedWaitDays: Int? = null,
)
