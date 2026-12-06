package app.mybooks.sources

/** Public preview for one provider recording. This is never a full-audio acquisition reference. */
@kotlinx.serialization.Serializable
data class AudioPreview(
    val sourceId: String,
    val recordingId: String,
    val url: String,
    val sourceUrl: String? = null,
    /** Actual preview duration only. Full audiobook runtime must never populate this field. */
    val durationMs: Long? = null,
)

/** A provider-attributed bookseller recommendation, retaining the recording where it was published. */
@kotlinx.serialization.Serializable
data class BooksellerRecommendation(
    val text: String,
    val person: String,
    val bookshop: String,
    val sourceUrl: String,
    val sourceId: String,
    val recordingId: String,
)
