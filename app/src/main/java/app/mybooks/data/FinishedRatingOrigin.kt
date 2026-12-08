package app.mybooks.data

import app.mybooks.sources.CatalogBook
import app.mybooks.sources.normalizedMetadata
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import java.security.MessageDigest

/** Local identifiers and progress fences only. Never persist paths, audio or acquisition data in feedback. */
@Serializable internal data class RatingRecordOrigin(
    val id: String, val priorFinished: Boolean?, val track: Int, val position: Long, val playedAt: Long,
    val additionHash: String? = null, val retainMembership: Boolean = false, val ownsCompletion: Boolean = true,
)
@Serializable internal data class RatingOrigin(val records: List<RatingRecordOrigin>)
data class RatingBookChange(val before: Book?, val after: Book?)
private const val ORIGIN = "_kvekkFinishedRatingOrigin"
private const val EVENT = "_kvekkRatingEvent"
private val ratingJson = Json { ignoreUnknownKeys = true }
private val fingerprintJson = Json { encodeDefaults = true }

internal fun ratingCatalog(value: DiscoveryFeedback): CatalogBook {
    app.mybooks.sources.SourceJson.requireBounded(value.bookJson)
    return ratingJson.decodeFromString<CatalogBook>(value.bookJson).withoutFeedbackActions().normalizedMetadata()
}
internal fun CatalogBook.withoutFeedbackActions(): CatalogBook = copy(audioUrl = null, audioKind = null,
    coverUrl = null, goodreadsUrl = null, audibleUrl = null, sourceUrl = null, preview = null,
    booksellerRecommendations = emptyList(), availabilityLabel = null, libbyAvailability = null, abbEvidence = null)
internal fun ratingOrigin(value: DiscoveryFeedback?): RatingOrigin? = value?.let {
    runCatching { ratingJson.decodeFromJsonElement<RatingOrigin>(ratingJson.parseToJsonElement(it.bookJson).jsonObject.getValue(ORIGIN)) }.getOrNull()
}
internal fun withRatingOrigin(value: DiscoveryFeedback, origin: RatingOrigin?): DiscoveryFeedback {
    val fields = ratingJson.parseToJsonElement(value.bookJson).jsonObject.toMutableMap()
    fields.remove(ORIGIN)
    origin?.let { fields[ORIGIN] = ratingJson.encodeToJsonElement(it) }
    return value.copy(bookJson = JsonObject(fields).toString())
}
/** Portable feedback carries preferences, never authority to remove a destination library record. */
internal fun withoutRatingOrigin(value: DiscoveryFeedback): DiscoveryFeedback = runCatching { withRatingOrigin(value, null) }.getOrDefault(value)
internal fun newRatingEvent(value: DiscoveryFeedback): DiscoveryFeedback {
    val fields = ratingJson.parseToJsonElement(value.bookJson).jsonObject.toMutableMap()
    fields[EVENT] = JsonPrimitive(java.util.UUID.randomUUID().toString())
    return value.copy(bookJson = JsonObject(fields).toString())
}
internal fun portableRatingFeedback(value: DiscoveryFeedback): DiscoveryFeedback = runCatching {
    val fields = ratingJson.parseToJsonElement(withoutRatingOrigin(value).bookJson).jsonObject.toMutableMap()
    fields.remove(EVENT)
    value.copy(bookJson = JsonObject(fields).toString())
}.getOrDefault(value)
internal fun ratingEventMatches(current: DiscoveryFeedback?, expected: DiscoveryFeedback?): Boolean =
    current?.let(::withoutRatingOrigin) == expected?.let(::withoutRatingOrigin)

internal fun ratingFingerprint(book: Book): String = MessageDigest.getInstance("SHA-256")
    .digest(fingerprintJson.encodeToString(book).toByteArray()).joinToString("") { "%02x".format(it) }
internal fun ratingRecordOrigin(before: Book?, after: Book) = RatingRecordOrigin(after.id, before?.finished,
    after.trackIndex, after.positionMs, after.lastPlayedAt, if (before == null) ratingFingerprint(after) else null)
internal fun RatingRecordOrigin.unchangedProgress(now: Book) = now.trackIndex == track && now.positionMs == position && now.lastPlayedAt == playedAt
internal fun ratingRestoredFlag(origin: RatingRecordOrigin, now: Book): Boolean? =
    (origin.priorFinished ?: false).takeIf { origin.ownsCompletion && now.finished && origin.unchangedProgress(now) }
internal fun ratingAdditionIsPristine(origin: RatingRecordOrigin, now: Book): Boolean =
    origin.priorFinished == null && !origin.retainMembership && origin.additionHash != null && origin.additionHash == ratingFingerprint(now)

internal fun ratingIdPattern(id: String): String {
    val exact = "\"id\":" + ratingJson.encodeToString(id)
    return "%" + exact.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"
}

/** A cleared rating has no feedback row; fence its in-memory Undo against later explicit library acts. */
@Serializable internal data class RatingClearFence(val event: String, val ids: Set<String>,
    val retained: Set<String> = emptySet(), val completionOverrides: Set<String> = emptySet())
internal fun ratingClearKey(key: String) = "rating-clear:$key"
internal fun ratingEvent(value: DiscoveryFeedback): String? = runCatching {
    ratingJson.parseToJsonElement(value.bookJson).jsonObject[EVENT]?.jsonPrimitive?.content
}.getOrNull()
internal fun ratingClearFence(cache: DiscoveryCache?): RatingClearFence? = cache?.let {
    runCatching { ratingJson.decodeFromString<RatingClearFence>(it.booksJson) }.getOrNull()
}
internal fun ratingClearCache(key: String, fence: RatingClearFence, now: Long) = DiscoveryCache(ratingClearKey(key), ratingJson.encodeToString(fence), now)
