package app.mybooks.downloads

import app.mybooks.playback.ChapterBuilder
import app.mybooks.playback.RawChapter
import org.json.JSONArray
import org.json.JSONObject

/** Durable source chapters, independent of an evictable probe cache. */
object ChapterMetadata {
    const val MAX_BOOK_BYTES = 256 * 1024

    /** Share one encoder across all parts, including repeated carry-over chapters. */
    class Encoder {
        private var remaining = MAX_BOOK_BYTES

        fun encode(chapters: List<RawChapter>): JSONArray = JSONArray().apply {
            for (chapter in chapters) {
                if (remaining <= 0 || length() >= ChapterBuilder.MAX_CHAPTERS_PER_FILE) break
                val entry = JSONObject().put("t", ChapterBuilder.cleanTitle(chapter.title))
                    .put("s", chapter.startMs).put("e", chapter.endMs ?: -1)
                // Account for UTF-8, JSON escaping, and delimiters before retaining the entry.
                remaining -= entry.toString().toByteArray().size + 2
                if (remaining < 0) break
                put(entry)
            }
        }
    }

    fun decode(array: JSONArray?): List<RawChapter> = array?.let { a ->
        (0 until a.length()).map { i -> a.getJSONObject(i).let {
            RawChapter(it.optString("t"), it.getLong("s"), it.optLong("e", -1).takeIf { end -> end >= 0 })
        } }
    }.orEmpty()
}
