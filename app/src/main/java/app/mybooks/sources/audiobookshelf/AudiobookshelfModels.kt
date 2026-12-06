package app.mybooks.sources.audiobookshelf

import kotlinx.serialization.json.*
import java.io.InputStream

class AudiobookshelfCredentials(val accessToken: String, val refreshToken: String? = null, val userId: String? = null, val apiKey: Boolean = false) {
    init { require(accessToken.isNotBlank() && accessToken.none { it == '\r' || it == '\n' }) }
    override fun toString() = "AudiobookshelfCredentials(redacted)"
}
data class AudiobookshelfUser(val id: String, val username: String, val type: String, val canDownload: Boolean, val canUpload: Boolean, val raw: JsonObject)
data class AudiobookshelfFolder(val id: String, val fullPath: String)
data class AudiobookshelfLibrary(val id: String, val name: String, val mediaType: String, val folders: List<AudiobookshelfFolder>)
data class AudiobookshelfTrack(val index: Int, val name: String, val contentUrl: String, val durationSeconds: Double, val startOffsetSeconds: Double, val mimeType: String?, val ino: String? = null)
data class AudiobookshelfChapter(val id: Int, val title: String, val startSeconds: Double, val endSeconds: Double)
data class AudiobookshelfItem(val id: String, val libraryId: String, val title: String, val author: String, val narrator: String?, val description: String, val series: String?, val coverPath: String?, val durationSeconds: Double, val sizeBytes: Long, val tracks: List<AudiobookshelfTrack>, val chapters: List<AudiobookshelfChapter>, val raw: JsonObject)
data class AudiobookshelfPage(val items: List<AudiobookshelfItem>, val total: Int, val page: Int, val limit: Int)
data class AudiobookshelfProgress(val itemId: String, val currentTimeSeconds: Double, val durationSeconds: Double, val isFinished: Boolean, val lastUpdate: Long?, val finishedAt: Long?, val raw: JsonObject)
data class AudiobookshelfProgressUpdate(val currentTimeSeconds: Double? = null, val durationSeconds: Double? = null, val isFinished: Boolean? = null)
data class AudiobookshelfSession(val id: String, val currentTimeSeconds: Double, val durationSeconds: Double, val tracks: List<AudiobookshelfTrack>, val raw: JsonObject)
/** openStream must return a fresh stream for each invocation. Never buffers the entire file. */
data class AudiobookshelfUpload(val name: String, val mimeType: String, val sizeBytes: Long = -1, val openStream: () -> InputStream)
class AudiobookshelfException(val statusCode: Int? = null, message: String = "Audiobookshelf request failed") : java.io.IOException(message)

internal fun JsonObject.text(key: String): String? = (get(key) as? JsonPrimitive)?.contentOrNull
internal fun JsonObject.number(key: String): Double = (get(key) as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() } ?: 0.0
internal fun JsonObject.longValue(key: String): Long? = (get(key) as? JsonPrimitive)?.longOrNull
internal fun JsonObject.flag(key: String): Boolean = (get(key) as? JsonPrimitive)?.booleanOrNull == true
internal fun JsonObject.obj(key: String): JsonObject = get(key) as? JsonObject ?: JsonObject(emptyMap())
internal fun JsonObject.objects(key: String): List<JsonObject> = (get(key) as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
internal fun parseUser(o: JsonObject): AudiobookshelfUser {
    val p = o.obj("permissions")
    return AudiobookshelfUser(o.text("id") ?: throw AudiobookshelfException(message = "Server returned no account identity"), o.text("username").orEmpty(), o.text("type").orEmpty(), p.flag("download"), p.flag("upload"), JsonObject(o.filterKeys { it !in setOf("token", "accessToken", "refreshToken") }))
}
internal fun parseTrack(o: JsonObject, index: Int) = AudiobookshelfTrack(o.number("index").toInt().takeIf { it > 0 } ?: index + 1, o.text("title") ?: o.obj("metadata").text("filename") ?: "Track ${index + 1}", o.text("contentUrl").orEmpty(), o.number("duration"), o.number("startOffset"), o.text("mimeType"), o.text("ino"))
internal fun parseItem(o: JsonObject): AudiobookshelfItem {
    val m = o.obj("media"); val md = m.obj("metadata")
    val tracks = m.objects("tracks").mapIndexed { i, t -> parseTrack(t, i) }
    return AudiobookshelfItem(o.text("id") ?: throw AudiobookshelfException(message = "Server returned an invalid book"), o.text("libraryId").orEmpty(), md.text("title").orEmpty(), md.text("authorName") ?: md.objects("authors").mapNotNull { it.text("name") }.joinToString(", "), md.text("narratorName") ?: (md["narrators"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }?.joinToString(", "), md.text("description").orEmpty(), md.text("seriesName") ?: md.objects("series").mapNotNull { it.text("name") }.joinToString(", ").ifBlank { null }, if (m.text("coverPath").isNullOrBlank()) null else "api/items/${o.text("id")}/cover", m.number("duration"), m.longValue("size") ?: o.longValue("size") ?: 0, tracks, m.objects("chapters").mapIndexed { i, c -> AudiobookshelfChapter(c.number("id").toInt().takeIf { it != 0 } ?: i, c.text("title").orEmpty(), c.number("start"), c.number("end")) }, o)
}
internal fun parseProgress(o: JsonObject, itemId: String) = AudiobookshelfProgress(o.text("libraryItemId") ?: itemId, o.number("currentTime"), o.number("duration"), o.flag("isFinished"), o.longValue("lastUpdate"), o.longValue("finishedAt"), o)
