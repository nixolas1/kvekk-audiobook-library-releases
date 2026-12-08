package app.mybooks.downloads

import app.mybooks.playback.RawChapter
import org.json.JSONArray
import org.json.JSONObject

/** Durable source chapters, independent of an evictable probe cache. */
object ChapterMetadata {
    fun encode(chapters: List<RawChapter>): JSONArray = JSONArray().apply {
        chapters.forEach { put(JSONObject().put("t", it.title).put("s", it.startMs).put("e", it.endMs ?: -1)) }
    }
    fun decode(array: JSONArray?): List<RawChapter> = array?.let { a ->
        (0 until a.length()).map { i -> a.getJSONObject(i).let {
            RawChapter(it.optString("t"), it.getLong("s"), it.optLong("e", -1).takeIf { end -> end >= 0 })
        } }
    }.orEmpty()
}
