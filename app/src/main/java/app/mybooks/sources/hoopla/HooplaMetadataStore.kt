package app.mybooks.sources.hoopla

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/**
 * Non-secret metadata cache for borrowed Hoopla audiobooks, remaining borrow counts, and chapters.
 * Entries are keyed only by the SHA-256 fingerprint of the session token; secrets never touch disk here.
 */
internal class HooplaMetadataStore internal constructor(private val prefs: SharedPreferences) {
    constructor(context: Context) : this(
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
    )

    private val lock = Any()

    fun read(token: String): HooplaMetadataCache? {
        if (token.isBlank()) return null
        val key = entryKey(token)
        val raw = synchronized(lock) { prefs.getString(key, null) } ?: return null
        return decodeCache(raw)
    }

    fun write(
        token: String,
        borrowed: List<HooplaBorrowedBook>,
        remainingBorrows: HooplaRemainingBorrows?,
        chaptersByTitleId: Map<String, List<HooplaChapter>>? = null,
        updatedAtMs: Long = System.currentTimeMillis(),
    ) {
        if (token.isBlank()) return
        val key = entryKey(token)
        synchronized(lock) {
            val existing = prefs.getString(key, null)?.let(::decodeCache)
            val mergedChapters = buildMap {
                existing?.chaptersByTitleId?.let(::putAll)
                borrowed.forEach { if (it.chapters.isNotEmpty()) put(it.id, it.chapters) }
                chaptersByTitleId?.forEach { (titleId, chapters) -> if (chapters.isNotEmpty()) put(titleId, chapters) }
            }
            val activeIds = borrowed.mapTo(mutableSetOf()) { it.id }
            val prunedChapters = mergedChapters.filterKeys { it in activeIds }
            val encoded = encodeCache(
                HooplaMetadataCache(
                    borrowed = borrowed,
                    remainingBorrows = remainingBorrows,
                    chaptersByTitleId = prunedChapters,
                    updatedAtMs = updatedAtMs,
                ),
            )
            val editor = prefs.edit()
            prefs.all.keys.filter { it.startsWith(KEY_PREFIX) && it != key }.forEach(editor::remove)
            editor.putString(key, encoded).apply()
        }
    }

    fun mergeChapters(token: String, titleId: String, chapters: List<HooplaChapter>) {
        if (token.isBlank() || !HooplaIds.isValidTitleId(titleId) || chapters.isEmpty()) return
        val key = entryKey(token)
        synchronized(lock) {
            val existing = prefs.getString(key, null)?.let(::decodeCache) ?: HooplaMetadataCache(
                borrowed = emptyList(),
                remainingBorrows = null,
                chaptersByTitleId = emptyMap(),
                updatedAtMs = System.currentTimeMillis(),
            )
            val updatedChapters = existing.chaptersByTitleId.toMutableMap().apply { put(titleId, chapters) }
            val updatedBorrowed = existing.borrowed.map { item ->
                if (item.id == titleId) item.copy(chapters = chapters) else item
            }
            prefs.edit()
                .putString(
                    key,
                    encodeCache(
                        existing.copy(
                            borrowed = updatedBorrowed,
                            chaptersByTitleId = updatedChapters,
                        ),
                    ),
                )
                .apply()
        }
    }

    fun chapters(token: String, titleId: String): List<HooplaChapter>? {
        if (token.isBlank() || !HooplaIds.isValidTitleId(titleId)) return null
        val cache = read(token) ?: return null
        return cache.chaptersByTitleId[titleId]?.takeIf { it.isNotEmpty() }
            ?: cache.borrowed.firstOrNull { it.id == titleId }?.chapters?.takeIf { it.isNotEmpty() }
    }

    fun clear() {
        synchronized(lock) {
            prefs.edit().clear().apply()
        }
    }

    private fun entryKey(token: String): String = "$KEY_PREFIX${tokenFingerprint(token)}"

    companion object {
        const val PREFS_NAME = "hoopla-library-meta"
        private const val KEY_PREFIX = "cache_"

        fun tokenFingerprint(token: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(token.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }
        }

        private fun encodeCache(cache: HooplaMetadataCache): String = JSONObject().apply {
            put("updatedAtMs", cache.updatedAtMs)
            cache.remainingBorrows?.let { put("remainingBorrows", encodeRemaining(it)) }
            put("borrowed", JSONArray().apply { cache.borrowed.forEach { put(encodeBorrowed(it)) } })
            put("chaptersByTitleId", JSONObject().apply {
                cache.chaptersByTitleId.forEach { (titleId, list) ->
                    put(titleId, JSONArray().apply { list.forEach { put(encodeChapter(it)) } })
                }
            })
        }.toString()

        private fun decodeCache(raw: String): HooplaMetadataCache? = runCatching {
            val root = JSONObject(raw)
            val updatedAtMs = root.optLong("updatedAtMs", 0L)
            val remaining = root.optJSONObject("remainingBorrows")?.let(HooplaClient::parseRemainingBorrows)
            val borrowedArr = root.optJSONArray("borrowed") ?: JSONArray()
            val borrowed = buildList {
                for (i in 0 until borrowedArr.length()) {
                    decodeBorrowed(borrowedArr.optJSONObject(i) ?: continue)?.let(::add)
                }
            }
            val chaptersObj = root.optJSONObject("chaptersByTitleId")
            val chaptersByTitleId = buildMap {
                chaptersObj?.keys()?.forEach { titleId ->
                    if (!HooplaIds.isValidTitleId(titleId)) return@forEach
                    val arr = chaptersObj.optJSONArray(titleId) ?: return@forEach
                    val parsed = decodeChapters(arr)
                    if (parsed.isNotEmpty()) put(titleId, parsed)
                }
            }
            HooplaMetadataCache(
                borrowed = borrowed,
                remainingBorrows = remaining,
                chaptersByTitleId = chaptersByTitleId,
                updatedAtMs = updatedAtMs,
            )
        }.getOrNull()

        private fun encodeBorrowed(book: HooplaBorrowedBook): JSONObject = JSONObject().apply {
            put("id", book.id)
            put("title", book.title)
            book.subtitle?.let { put("subtitle", it) }
            book.artKey?.let { put("artKey", it) }
            put("authors", JSONArray(book.authors))
            put("readers", JSONArray(book.readers))
            put("series", JSONArray(book.series))
            book.isbn?.let { put("isbn", it) }
            book.releaseDate?.let { put("releaseDate", it) }
            put("durationSeconds", book.durationSeconds)
            book.licenseType?.let { put("licenseType", it) }
            book.status?.let { put("status", it) }
            book.mediaKey?.let { put("mediaKey", it) }
            put("circulation", JSONObject().apply {
                put("id", book.circulation.id)
                book.circulation.borrowedDate?.let { put("borrowedDate", it) }
                book.circulation.dueDate?.let { put("dueDate", it) }
                put("isRenewable", book.circulation.isRenewable)
                book.circulation.licenseType?.let { put("licenseType", it) }
                book.circulation.patronId?.let { put("patronId", it) }
            })
            if (book.chapters.isNotEmpty()) {
                put("chapters", JSONArray().apply { book.chapters.forEach { put(encodeChapter(it)) } })
            }
        }

        private fun decodeBorrowed(obj: JSONObject): HooplaBorrowedBook? {
            val id = obj.optCleanString("id")?.takeIf { HooplaIds.isValidTitleId(it) } ?: return null
            val title = obj.optCleanString("title") ?: return null
            val circObj = obj.optJSONObject("circulation") ?: return null
            val circ = HooplaClient.parseCirculation(circObj, null) ?: return null
            return HooplaBorrowedBook(
                id = id,
                title = title,
                subtitle = obj.optCleanString("subtitle"),
                artKey = obj.optCleanString("artKey")?.takeIf { HooplaIds.ART_KEY_REGEX.matches(it) },
                authors = decodeStringList(obj.optJSONArray("authors")),
                readers = decodeStringList(obj.optJSONArray("readers")),
                series = decodeStringList(obj.optJSONArray("series")),
                isbn = obj.optCleanString("isbn"),
                releaseDate = obj.optCleanString("releaseDate"),
                durationSeconds = obj.optLong("durationSeconds", 0L).coerceAtLeast(0L),
                licenseType = obj.optCleanString("licenseType"),
                status = obj.optCleanString("status"),
                mediaKey = obj.optCleanString("mediaKey")?.takeIf { HooplaIds.isValidMediaKey(it) },
                circulation = circ,
                chapters = obj.optJSONArray("chapters")?.let(::decodeChapters).orEmpty(),
            )
        }

        private fun encodeChapter(ch: HooplaChapter): JSONObject = JSONObject().apply {
            ch.chapter?.let { put("chapter", it) }
            put("title", ch.title)
            put("startSeconds", ch.startSeconds)
            put("durationSeconds", ch.durationSeconds)
            put("ordinal", ch.ordinal)
        }

        private fun decodeChapters(arr: JSONArray): List<HooplaChapter> = buildList {
            for (i in 0 until minOf(arr.length(), 5000)) {
                val obj = arr.optJSONObject(i) ?: continue
                add(
                    HooplaChapter(
                        chapter = obj.optCleanString("chapter"),
                        title = obj.optCleanString("title") ?: "Chapter ${i + 1}",
                        startSeconds = obj.optDouble("startSeconds", 0.0).coerceAtLeast(0.0),
                        durationSeconds = obj.optDouble("durationSeconds", 0.0).coerceAtLeast(0.0),
                        ordinal = obj.optInt("ordinal", i),
                    ),
                )
            }
        }

        private fun encodeRemaining(rem: HooplaRemainingBorrows): JSONObject = JSONObject().apply {
            rem.borrowsRemaining?.let { put("borrowsRemaining", it) }
            rem.borrowsRemainingMessage?.let { put("borrowsRemainingMessage", it) }
            rem.flexBorrowsRemaining?.let { put("flexBorrowsRemaining", it) }
            rem.flexBorrowsRemainingMessage?.let { put("flexBorrowsRemainingMessage", it) }
            rem.instantBorrowsRemaining?.let { put("instantBorrowsRemaining", it) }
            rem.instantBorrowsRemainingMessage?.let { put("instantBorrowsRemainingMessage", it) }
        }

        private fun decodeStringList(arr: JSONArray?): List<String> {
            if (arr == null) return emptyList()
            return buildList {
                for (i in 0 until arr.length()) {
                    HooplaIds.cleanText(arr.optString(i))?.let(::add)
                }
            }
        }
    }
}
