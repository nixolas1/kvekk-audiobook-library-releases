package app.mybooks.support

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Mirrors `assets/notices/index.json`, written by `scripts/generate_dependency_notices.py`. */
@Serializable internal data class NoticeIndex(
    val disclaimer: String, val licenses: List<NoticeLicense>, val components: List<NoticeComponent>,
    val native: List<NoticeComponent>, val gaps: List<String>,
)

@Serializable internal data class NoticeLicense(val id: String, val name: String, val spdx: String, val file: String, val source: String)

/** [evidence] is `pom`, `artifact` or `publisher` for Maven components; native entries describe theirs in prose. */
@Serializable internal data class NoticeComponent(
    val id: String, val name: String, val licenses: List<String>, val evidence: String, val version: String? = null,
    val via: String? = null, val url: String? = null,
)

private val lenient = Json { ignoreUnknownKeys = true }

internal fun parseNoticeIndex(json: String): NoticeIndex = lenient.decodeFromString(NoticeIndex.serializer(), json)

/** Components under each licence, largest group first, for a short summary above the full list. */
internal fun NoticeIndex.countByLicense(): List<Pair<NoticeLicense, Int>> {
    val byId = licenses.associateBy { it.id }
    return (components + native).flatMap { it.licenses }.groupingBy { it }.eachCount()
        .mapNotNull { (id, n) -> byId[id]?.let { it to n } }.sortedWith(compareByDescending<Pair<NoticeLicense, Int>> { it.second }.thenBy { it.first.name })
}

/** Licence texts ship as assets so notices read offline. Returns null when an asset is missing instead of throwing. */
internal fun Context.readNoticeAsset(path: String): String? = runCatching { assets.open(path).bufferedReader().use { it.readText() } }.getOrNull()

internal fun Context.loadNoticeIndex(): NoticeIndex? = readNoticeAsset("notices/index.json")?.let { runCatching { parseNoticeIndex(it) }.getOrNull() }
