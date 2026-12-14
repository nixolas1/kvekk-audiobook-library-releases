package app.mybooks.sources.libby

import app.mybooks.playback.ChapterBuilder
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.parser.Parser
import java.io.IOException
import java.net.URLDecoder
import java.util.Base64

internal data class LibbyPart(val url: HttpUrl, val bytes: Long, val durationMs: Long = 0, val etag: String? = null, val browserVerified: Boolean = false, val browserSpineIndex: Int = -1, val browserManifestDurationsMs: List<Long> = emptyList(), val exactPathMatched: Boolean = false)
internal data class LibbyAudioPlan(val parts: List<LibbyPart>, val chapters: List<LibbyChapter>)

/** Wire-shape parsing is kept independent of Android for fixture verification. */
internal object LibbyProtocol {
    fun cards(sync: JSONObject, accountId: String = LibbyCard.DEFAULT_ACCOUNT_ID): List<LibbyCard> =
        (sync.optJSONArray("cards")?.objects() ?: emptyList()).mapNotNull { card ->
            val cardId = card.optCleanString("cardId") ?: return@mapNotNull null
            val library = card.optJSONObject("library")
            val counts = card.optJSONObject("counts")
            val limits = card.optJSONObject("limits")
            val expireTimeExpired = card.optCleanString("expireTime")?.let { raw ->
                runCatching { java.time.Instant.parse(raw).isBefore(java.time.Instant.now()) }.getOrDefault(false)
            } == true
            LibbyCard(
                cardId = cardId,
                cardName = card.optCleanString("cardName").orEmpty(),
                libraryKey = cardLibraryKey(card),
                libraryKeys = listOfNotNull(card.optCleanString("advantageKey"), library?.optCleanString("preferredKey"), library?.optCleanString("baseKey")).toSet(),
                libraryName = library?.optCleanString("name"),
                websiteId = library?.optCleanString("websiteId") ?: card.optCleanString("websiteId"),
                accountId = accountId,
                loanCount = counts?.optInt("loan", 0) ?: 0,
                loanLimit = limits?.optNullableInt("loan"),
                holdCount = counts?.optInt("hold", 0) ?: 0,
                holdLimit = limits?.optNullableInt("hold"),
                isExpired = card.optBoolean("isExpired") || expireTimeExpired,
                isSuspended = card.optBoolean("isSuspended"),
                isVisiting = card.optBoolean("isVisitingCard"),
            )
        }

    fun loans(sync: JSONObject, accountId: String? = null): List<LibbyLoan> {
        val cardsById = cards(sync, accountId ?: LibbyCard.DEFAULT_ACCOUNT_ID).associateBy { it.cardId }
        return (sync.optJSONArray("loans")?.objects() ?: emptyList()).filter {
            (it.optJSONObject("type")?.optString("id") ?: it.optString("type")) == "audiobook"
        }.map { item ->
            val cover = item.optJSONObject("covers")?.let { covers ->
                covers.keys().asSequence().mapNotNull { covers.optJSONObject(it) }.maxByOrNull { it.optInt("width") }?.optString("href")
            }?.takeIf { it.startsWith("https://") }
            val cardId = item.getString("cardId")
            val matchedCard = cardsById[cardId]
            LibbyLoan(
                id = item.getString("id"),
                cardId = cardId,
                title = item.getString("title"),
                author = item.optString("firstCreatorName"),
                cover = cover,
                libraryKey = matchedCard?.libraryKey,
                libraryKeys = matchedCard?.libraryKeys.orEmpty(),
                websiteId = matchedCard?.websiteId,
                dueAtEpochMs = runCatching { java.time.Instant.parse(item.optString("expireDate")).toEpochMilli() }.getOrNull(),
                libraryName = matchedCard?.libraryName,
                reserveId = normalizeLibbyReserveId(item.optString("reserveId")),
                cardName = matchedCard?.cardName?.takeIf { it.isNotBlank() },
                accountId = accountId,
            )
        }
    }

    /** Holds use the same id/cardId pairing as loans; a record without a card or id cannot be attributed and is skipped. */
    fun holds(sync: JSONObject, accountId: String? = null): List<LibbyHold> {
        val cardsById = cards(sync, accountId ?: LibbyCard.DEFAULT_ACCOUNT_ID).associateBy { it.cardId }
        return (sync.optJSONArray("holds")?.objects() ?: emptyList()).mapNotNull { item ->
            val cardId = item.optCleanString("cardId") ?: return@mapNotNull null
            val titleId = item.optCleanString("id") ?: return@mapNotNull null
            LibbyHold(
                cardId = cardId,
                titleId = titleId,
                title = item.optString("title"),
                holdListPosition = item.optNullableInt("holdListPosition"),
                libraryKey = cardsById[cardId]?.libraryKey,
                libraryKeys = cardsById[cardId]?.libraryKeys.orEmpty(),
                cardName = cardsById[cardId]?.cardName?.takeIf { it.isNotBlank() },
            )
        }
    }

    fun audio(book: JSONObject, web: HttpUrl): LibbyAudioPlan {
        val spine = book.getJSONArray("spine").objects().sortedBy { it.getInt("-odread-spine-position") }
        if (spine.isEmpty()) throw IOException("Libby returned no audiobook parts.")
        val offsets = mutableMapOf<String, Long>()
        var offset = 0L
        val parts = spine.map { part ->
            offsets[normalizePath(part.getString("-odread-original-path"))] = offset
            offset += (part.getDouble("audio-duration") * 1000).toLong()
            val position = part.getInt("-odread-spine-position")
            val raw = web.resolve(part.getString("path")) ?: throw IOException("Invalid Libby audio URL.")
            val signature = book.optJSONArray("-odread-cmpt-params")?.optString(position).orEmpty()
            val url = if (signature.isNotBlank() && signature != "null") raw.newBuilder().encodedQuery(signature).build() else raw
            if (!url.isHttps || url.host != web.host) throw IOException("Invalid Libby audio host.")
            LibbyPart(url, part.optLong("-odread-file-bytes"), (part.getDouble("audio-duration") * 1000).toLong())
        }
        val chapters = mutableListOf<LibbyChapter>()
        fun visit(items: JSONArray, depth: Int = 0) {
            if (depth >= 32) return
            for (index in 0 until items.length()) {
                if (chapters.size >= ChapterBuilder.MAX_CHAPTERS_PER_FILE) return
                val item = items.optJSONObject(index) ?: continue
                val path = item.optString("path")
                val original = normalizePath(path.substringBefore('#'))
                offsets[original]?.let { start ->
                    val seconds = path.substringAfter('#', "0").toDoubleOrNull() ?: 0.0
                    if (seconds >= 0 && seconds.isFinite()) {
                        val title = ChapterBuilder.cleanTitle(Parser.unescapeEntities(item.optString("title"), false))
                        chapters += LibbyChapter(title, start + (seconds * 1000).toLong())
                    }
                }
                item.optJSONArray("contents")?.let { visit(it, depth + 1) }
            }
        }
        book.optJSONObject("nav")?.optJSONArray("toc")?.let { visit(it) }
        return LibbyAudioPlan(parts, chapters.distinctBy { it.title to it.startMs }.sortedBy { it.startMs })
    }

    /** Part sizes from the shell's roster session, keyed by signed media path so each spine part can be checked against it. */
    fun rosterSizes(roster: JSONArray): Map<String, Long> = (0 until roster.length()).flatMap { index ->
        val entries = roster.optJSONObject(index)?.optJSONArray("entries") ?: return@flatMap emptyList()
        (0 until entries.length()).mapNotNull { entryIndex ->
            val entry = entries.optJSONObject(entryIndex) ?: return@mapNotNull null
            val path = entry.optString("url").toHttpUrlOrNull()?.takeIf { it.isHttps }?.encodedPath ?: return@mapNotNull null
            path to entry.optLong("bytes")
        }
    }.filter { it.second > 0L }.toMap()

    fun decodePlayer(html: String, buid: String): JSONObject {
        // Parse only a JSON string array, never execute fetched JavaScript.
        val start = Regex("window\\.eData\\s*=\\s*").find(html)?.range?.last?.plus(1)
            ?: throw IOException("Libby's audiobook player changed. Update Kvekk and try again.")
        val array = runCatching { org.json.JSONTokener(html.substring(start)).nextValue() as? JSONArray }.getOrNull()
            ?: throw IOException("Libby's audiobook player changed. Update Kvekk and try again.")
        val encoded = (0 until array.length()).joinToString("\"") { array.getString(it) }
        val key = buid.reversed()
        if (key.isEmpty()) throw IOException("Missing Libby player identity.")
        val plain = buildString(encoded.length) {
            encoded.forEachIndexed { index, char ->
                val digit = key[index % key.length].digitToIntOrNull() ?: 0
                var value = char.code
                if (digit != 0) { value += (index + digit) % 94; if (value > 126) value = value % 126 + 32 }
                append(value.toChar())
            }
        }
        try { return JSONObject(String(Base64.getDecoder().decode(plain), Charsets.UTF_8)).getJSONObject("b") }
        catch (_: Exception) { throw IOException("Libby's audiobook metadata changed. Update Kvekk and try again.") }
    }
    // Sync cards carry their own advantage key and nest website identity under library.
    // Older fixture/catalog-shaped records may carry preferredKey or a direct websiteId.
    private fun cardLibraryKey(card: JSONObject?): String? {
        val library = card?.optJSONObject("library")
        return listOfNotNull(card?.optCleanString("advantageKey"), library?.optCleanString("baseKey"), library?.optCleanString("preferredKey"))
            .firstOrNull { it != "null" && LibbyLibrary.KEY.matches(it) }
    }
    private fun JSONObject?.optCleanString(key: String): String? =
        this?.optString(key)?.takeIf { it.isNotBlank() && it != "null" }
    private fun JSONObject.optNullableInt(key: String): Int? =
        if (has(key) && !isNull(key)) runCatching { getInt(key) }.getOrNull() else null
    private fun normalizePath(path: String) = URLDecoder.decode(path.substringBefore('?').removePrefix("/").replace("+", "%2B"), "UTF-8")
    private fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }
}

/** OverDrive's edition UUID must be complete; never derive it from a title or another loan. */
internal fun normalizeLibbyReserveId(value: String?): String? = value?.trim()?.takeIf {
    it.matches(Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"))
}?.lowercase(java.util.Locale.ROOT)
